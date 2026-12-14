package com.example.nexremote.data.repository

import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.common.NexRemoteError
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.core.discovery.LocalDiscoveryService
import com.example.nexremote.core.discovery.ProtocolDetector
import com.example.nexremote.core.network.LocalNetworkAccessStatus
import com.example.nexremote.core.network.LocalNetworkPermissionHelper
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.core.security.KeystoreCredentialVault
import com.example.nexremote.data.local.datastore.SettingsDataStore
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.AppSettings
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DefaultRemoteLayout
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.LanguagePreference
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.drivers.AdbNetworkRemoteDriver
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.repository.DiscoveryRepository
import com.example.nexremote.domain.repository.DiscoveryStatus
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.repository.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Singleton
class SettingsRepositoryImpl @Inject constructor(
  private val dataStore: SettingsDataStore
) : SettingsRepository {
  override val settings: Flow<AppSettings> = dataStore.settingsFlow

  override suspend fun setHapticFeedback(enabled: Boolean) = dataStore.setHapticFeedback(enabled)

  override suspend fun setSoundEffects(enabled: Boolean) = dataStore.setSoundEffects(enabled)

  override suspend fun setAutoReconnect(enabled: Boolean) = dataStore.setAutoReconnect(enabled)

  override suspend fun setKeepScreenAwake(enabled: Boolean) = dataStore.setKeepScreenAwake(enabled)

  override suspend fun setDefaultRemoteLayout(layout: DefaultRemoteLayout) =
    dataStore.setDefaultRemoteLayout(layout)

  override suspend fun setLanguagePreference(language: LanguagePreference) =
    dataStore.setLanguagePreference(language)
}

@Singleton
class CredentialRepositoryImpl @Inject constructor(
  private val vault: KeystoreCredentialVault,
  private val dispatchers: DispatcherProvider,
) : CredentialRepository {
  override suspend fun storeSecret(aliasId: String, tokenOrSecret: String): Result<String> =
    withContext(dispatchers.io) { vault.putSecret(aliasId, tokenOrSecret) }

  override suspend fun getSecret(credentialRefId: String): Result<String?> =
    withContext(dispatchers.io) { vault.getSecret(credentialRefId) }

  override suspend fun deleteSecret(credentialRefId: String): Result<Unit> =
    withContext(dispatchers.io) { vault.deleteSecret(credentialRefId) }

  override suspend fun hasCredential(credentialRefId: String): Boolean =
    withContext(dispatchers.io) { vault.exists(credentialRefId) }
}

@Singleton
class DiscoveryRepositoryImpl @Inject constructor(
  private val discoveryService: LocalDiscoveryService,
  private val networkMonitor: NetworkMonitor,
  private val permissionHelper: LocalNetworkPermissionHelper,
  private val diagnosticStore: com.example.nexremote.core.diagnostics.LatestDiagnosticStore =
    com.example.nexremote.core.diagnostics.LatestDiagnosticStore(),
) : DiscoveryRepository {
  private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
  override val discoveredDevices: StateFlow<List<DiscoveredDevice>> =
    _discoveredDevices.asStateFlow()

  private val _discoveryStatus = MutableStateFlow<DiscoveryStatus>(DiscoveryStatus.Idle)
  override val discoveryStatus: StateFlow<DiscoveryStatus> = _discoveryStatus.asStateFlow()

  override suspend fun startScan(timeoutMs: Long): Flow<List<DiscoveredDevice>> =
    startScan(
      timeoutMs = timeoutMs,
      filter = com.example.nexremote.domain.model.DiscoveryScanFilter.AUTO_SMART,
      includeSubnetFallback = true,
    )

  override suspend fun startScan(
    timeoutMs: Long,
    filter: com.example.nexremote.domain.model.DiscoveryScanFilter,
    includeSubnetFallback: Boolean,
  ): Flow<List<DiscoveredDevice>> {
    val scanStartMs = System.currentTimeMillis()
    _discoveryStatus.value =
      DiscoveryStatus.Scanning(
        activeProtocols = listOf("Checking Wi-Fi / LAN"),
        currentStage = com.example.nexremote.domain.model.DiscoveryScanStage.CHECKING_NETWORK,
        completedStages = emptySet(),
        elapsedMs = 0L,
        filter = filter,
        subnetFallbackEnabled = includeSubnetFallback,
      )

    networkMonitor.refresh()
    if (!networkMonitor.state.value.isLocalNetworkAvailable) {
      val err = NexRemoteError.NetworkUnavailable("No active Wi-Fi or Ethernet LAN")
      NexRemoteLogger.e("Discovery", err)
      _discoveredDevices.value = emptyList()
      _discoveryStatus.value =
        DiscoveryStatus.Error(
          message = err.userMessage,
          isNetworkUnavailable = true,
        )
      return _discoveredDevices
    }

    _discoveryStatus.value =
      DiscoveryStatus.Scanning(
        activeProtocols = listOf("Checking Permissions"),
        currentStage = com.example.nexremote.domain.model.DiscoveryScanStage.CHECKING_PERMISSIONS,
        completedStages = setOf(com.example.nexremote.domain.model.DiscoveryScanStage.CHECKING_NETWORK),
        elapsedMs = System.currentTimeMillis() - scanStartMs,
        filter = filter,
        subnetFallbackEnabled = includeSubnetFallback,
      )

    when (val perm = permissionHelper.checkLocalNetworkAccess()) {
      is LocalNetworkAccessStatus.MissingManifestPermission -> {
        _discoveryStatus.value =
          DiscoveryStatus.Error(
            message = "Missing ${perm.permissionName} permission.",
            isPermissionDenied = true,
          )
        return _discoveredDevices
      }
      is LocalNetworkAccessStatus.RequiresRuntimeGrant -> {
        _discoveryStatus.value =
          DiscoveryStatus.Error(
            message = perm.rationale,
            isPermissionDenied = true,
          )
        return _discoveredDevices
      }
      is LocalNetworkAccessStatus.Denied -> {
        _discoveryStatus.value =
          DiscoveryStatus.Error(
            message = perm.message,
            isPermissionDenied = true,
          )
        return _discoveredDevices
      }
      LocalNetworkAccessStatus.Granted -> Unit
    }

    val composite = discoveryService as? com.example.nexremote.core.discovery.CompositeLocalDiscoveryService
    val flow =
      if (composite != null) {
        composite.discoverWithOptions(
          com.example.nexremote.core.discovery.DiscoveryScanOptions(
            timeoutMs = timeoutMs,
            filter = filter,
            includeSubnetFallback = includeSubnetFallback,
          )
        )
      } else {
        discoveryService.discover(timeoutMs)
      }

    var stageWatcherJob: Job? = null
    if (composite != null) {
      stageWatcherJob =
        CoroutineScope(SupervisorJob()).launch {
          composite.liveProgress.collect { progress ->
            if (_discoveryStatus.value is DiscoveryStatus.Scanning) {
              _discoveryStatus.value =
                DiscoveryStatus.Scanning(
                  activeProtocols = progress.activeProtocols,
                  currentStage = progress.currentStage,
                  completedStages = progress.completedStages,
                  elapsedMs = (System.currentTimeMillis() - scanStartMs).coerceAtLeast(0L),
                  filter = filter,
                  subnetFallbackEnabled = includeSubnetFallback,
                )
            }
          }
        }
    } else {
      _discoveryStatus.value =
        DiscoveryStatus.Scanning(
          activeProtocols = listOf("mDNS (_androidtvremote2._tcp)", "SSDP / Samsung Tizen"),
          currentStage = com.example.nexremote.domain.model.DiscoveryScanStage.SEARCHING_ANDROID_TV_MDNS,
          completedStages =
            setOf(
              com.example.nexremote.domain.model.DiscoveryScanStage.CHECKING_NETWORK,
              com.example.nexremote.domain.model.DiscoveryScanStage.CHECKING_PERMISSIONS,
            ),
          elapsedMs = System.currentTimeMillis() - scanStartMs,
          filter = filter,
          subnetFallbackEnabled = includeSubnetFallback,
        )
    }

    return flow
      .onEach { list ->
        _discoveredDevices.value = list
        diagnosticStore.recordDiscoveredDevices(list)
      }
      .catch { error ->
        stageWatcherJob?.cancel()
        val wrapped =
          NexRemoteError.DiscoveryFailed(error.localizedMessage ?: "mDNS discovery error", error)
        NexRemoteLogger.e("Discovery", wrapped)
        _discoveryStatus.value =
          DiscoveryStatus.Error(error.localizedMessage ?: wrapped.userMessage)
      }
      .onCompletion { cause ->
        stageWatcherJob?.cancel()
        if (cause == null && _discoveryStatus.value is DiscoveryStatus.Scanning) {
          _discoveryStatus.value =
            DiscoveryStatus.Completed(
              count = _discoveredDevices.value.size,
              durationMs = (System.currentTimeMillis() - scanStartMs).coerceAtLeast(0L),
              completedStages =
                composite?.liveProgress?.value?.completedStages
                  ?: com.example.nexremote.domain.model.DiscoveryScanStage.entries.toSet(),
            )
        }
      }
  }

  override fun stopScan() {
    discoveryService.stop()
    if (_discoveryStatus.value is DiscoveryStatus.Scanning) {
      _discoveryStatus.value = DiscoveryStatus.Completed(_discoveredDevices.value.size)
    }
  }

  override fun clearResults() {
    _discoveredDevices.value = emptyList()
    _discoveryStatus.value = DiscoveryStatus.Idle
  }
}

@Singleton
class RemoteSessionRepositoryImpl @Inject constructor(
  private val driverRegistry: TvDriverRegistry,
  private val deviceRepository: DeviceRepository,
  private val protocolDetector: ProtocolDetector,
  dispatchers: DispatcherProvider,
) : RemoteSessionRepository {
  private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
  private var driverStateJob: Job? = null
  private var driverImeJob: Job? = null

  private val _activeConnection =
    MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
  override val activeConnection: StateFlow<ConnectionState> = _activeConnection.asStateFlow()

  private val _activeDevice = MutableStateFlow<TvDevice?>(null)
  override val activeDevice: StateFlow<TvDevice?> = _activeDevice.asStateFlow()

  private val _lastCommandFeedback = MutableStateFlow<CommandResult?>(null)
  override val lastCommandFeedback: StateFlow<CommandResult?> = _lastCommandFeedback.asStateFlow()

  private val _imeInputState = MutableStateFlow(ImeInputState())
  override val imeInputState: StateFlow<ImeInputState> = _imeInputState.asStateFlow()

  private val _isUserDisconnected = MutableStateFlow(false)
  override val isUserDisconnected: StateFlow<Boolean> = _isUserDisconnected.asStateFlow()

  private var currentDriver: TvRemoteDriver? = null

  override suspend fun connect(device: TvDevice): ConnectionState {
    _isUserDisconnected.value = false
    driverStateJob?.cancel()
    driverImeJob?.cancel()
    currentDriver?.disconnect()

    var effectiveDevice = device
    var driver = driverRegistry.driverFor(effectiveDevice)
    currentDriver = driver
    _activeDevice.value = effectiveDevice
    _activeConnection.value = ConnectionState.Connecting(effectiveDevice)
    _imeInputState.value = ImeInputState()

    var resultState = driver.connect(effectiveDevice)

    // Unified Smart Connect fallback: never stop at first failure for non-ADB/non-Walton devices
    if (resultState !is ConnectionState.Connected &&
      effectiveDevice.protocol != ProtocolType.ADB_NETWORK &&
      effectiveDevice.protocol != ProtocolType.WALTON_COMPOSITE &&
      effectiveDevice.deviceType != DeviceType.WALTON_TV_WITH_BOX &&
      !effectiveDevice.ipAddress.isNullOrBlank()
    ) {
      val detection = protocolDetector.detectProtocols(host = effectiveDevice.ipAddress!!)
      val resolvedProtocol = detection.recommendedProtocol
      val sameRemoteV2Stack =
        (resolvedProtocol == ProtocolType.ANDROID_TV_REMOTE_V2 ||
          resolvedProtocol == ProtocolType.ANDROID_BOX_BRIDGE) &&
          (effectiveDevice.protocol == ProtocolType.ANDROID_TV_REMOTE_V2 ||
            effectiveDevice.protocol == ProtocolType.ANDROID_BOX_BRIDGE)
      val shouldFallback =
        resolvedProtocol != null &&
          (resolvedProtocol == ProtocolType.ADB_NETWORK ||
            resultState !is ConnectionState.PairingRequired ||
            !sameRemoteV2Stack)
      if (shouldFallback && resolvedProtocol != null) {
        when (resolvedProtocol) {
          ProtocolType.ADB_NETWORK -> {
            driver.disconnect()
            val adbDriver = driverRegistry.driverForProtocol(ProtocolType.ADB_NETWORK)
            val adbDevice =
              effectiveDevice.copy(
                deviceType = DeviceType.ANDROID_TV_BOX,
                port = AdbNetworkRemoteDriver.DEFAULT_ADB_PORT,
                protocol = ProtocolType.ADB_NETWORK,
                isPaired = true,
                capabilities = adbDriver.supportedCapabilities,
              )
            driver = adbDriver
            currentDriver = adbDriver
            effectiveDevice = adbDevice
            _activeDevice.value = adbDevice
            _activeConnection.value = ConnectionState.Connecting(adbDevice)
            resultState = adbDriver.connect(adbDevice)
          }
          ProtocolType.ANDROID_TV_REMOTE_V2,
          ProtocolType.ANDROID_BOX_BRIDGE,
          ProtocolType.SAMSUNG_TIZEN_WS -> {
            if (resolvedProtocol != effectiveDevice.protocol) {
              driver.disconnect()
              val fallbackDriver = driverRegistry.driverForProtocol(resolvedProtocol)
              val fallbackDevice =
                effectiveDevice.copy(
                  port = detection.recommendedPort ?: resolvedProtocol.defaultPort,
                  protocol = resolvedProtocol,
                  capabilities = fallbackDriver.supportedCapabilities,
                )
              driver = fallbackDriver
              currentDriver = fallbackDriver
              effectiveDevice = fallbackDevice
              _activeDevice.value = fallbackDevice
              _activeConnection.value = ConnectionState.Connecting(fallbackDevice)
              resultState = fallbackDriver.connect(fallbackDevice)
            }
          }
          else -> Unit
        }
      }
    }

    _activeConnection.value = resultState
    if (resultState is ConnectionState.Connected) {
      val connectedDevice =
        resultState.device.copy(lastConnectedEpochMs = System.currentTimeMillis())
      _activeDevice.value = connectedDevice
      deviceRepository.saveOrUpdateDevice(connectedDevice)
    } else if (resultState is ConnectionState.AuthenticationFailed &&
      resultState.credentialsInvalidated
    ) {
      deviceRepository.clearPairing(resultState.device.id)
    }

    // Continuously mirror driver state & IME updates for live disconnect/auth/reconnect alerts
    driverStateJob =
      scope.launch {
        driver.connectionState.collect { liveState ->
          if (liveState is ConnectionState.AuthenticationFailed && liveState.credentialsInvalidated) {
            deviceRepository.clearPairing(liveState.device.id)
          }
          if (_activeConnection.value !is ConnectionState.Reconnecting ||
            liveState is ConnectionState.Connected ||
            liveState is ConnectionState.AuthenticationFailed ||
            liveState is ConnectionState.PairingRequired ||
            liveState is ConnectionState.Unsupported
          ) {
            _activeConnection.value = liveState
          }
        }
      }

    driver.imeInputState?.let { imeFlow ->
      driverImeJob =
        scope.launch {
          imeFlow.collect { _imeInputState.value = it }
        }
    }

    return resultState
  }

  override suspend fun setReconnecting(device: TvDevice, attempt: Int, maxAttempts: Int) {
    _activeDevice.value = device
    _activeConnection.value = ConnectionState.Reconnecting(device, attempt, maxAttempts)
  }

  override suspend fun disconnect() {
    _isUserDisconnected.value = true
    driverStateJob?.cancel()
    driverImeJob?.cancel()
    currentDriver?.disconnect()
    currentDriver = null
    _activeDevice.value = null
    _imeInputState.value = ImeInputState()
    _activeConnection.value = ConnectionState.Disconnected
  }

  override suspend fun sendCommand(command: RemoteCommand): CommandResult {
    val driver = currentDriver
    val result =
      if (driver == null || _activeDevice.value == null) {
        CommandResult.NotConnected
      } else {
        driver.sendCommand(command)
      }
    _lastCommandFeedback.value = result
    return result
  }

  override suspend fun sendText(text: String): CommandResult {
    val driver = currentDriver
    val result =
      if (driver == null || _activeDevice.value == null) {
        CommandResult.NotConnected
      } else {
        driver.sendText(text)
      }
    _lastCommandFeedback.value = result
    return result
  }

  override fun activeCapabilityMatrix(): List<CapabilityStatus> {
    val driver = currentDriver ?: return emptyList()
    return driver.capabilityMatrix()
  }

  override fun clearCommandFeedback() {
    _lastCommandFeedback.value = null
  }
}
