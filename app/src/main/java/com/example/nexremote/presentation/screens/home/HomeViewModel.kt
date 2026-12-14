package com.example.nexremote.presentation.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexremote.core.network.LanConnectivityState
import com.example.nexremote.core.network.LocalNetworkAccessStatus
import com.example.nexremote.core.network.LocalNetworkPermissionHelper
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.DiscoveryRepository
import com.example.nexremote.domain.repository.DiscoveryStatus
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.domain.usecase.DiscoverDevicesUseCase
import com.example.nexremote.domain.usecase.ManageSavedDevicesUseCase
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticProvider
import com.example.nexremote.core.diagnostics.DiagnosticFailureCase
import com.example.nexremote.core.diagnostics.DiagnosticRequest
import com.example.nexremote.core.diagnostics.LatestDiagnosticStore
import com.example.nexremote.core.discovery.DefaultProtocolDetector
import com.example.nexremote.drivers.AdbNetworkRemoteDriver
import com.example.nexremote.drivers.androidtv.AndroidTvProbeOutcome
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.samsung.SamsungProbeOutcome
import com.example.nexremote.drivers.samsung.SamsungTizenDeviceProbe
import com.example.nexremote.presentation.components.ManualTargetMode
import com.example.nexremote.presentation.components.ManualVerificationOutcome
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
  val lanState: LanConnectivityState =
    LanConnectivityState(false, false, false, "Checking LAN"),
  val connectionState: ConnectionState = ConnectionState.Disconnected,
  val discoveryStatus: DiscoveryStatus = DiscoveryStatus.Idle,
  val nearbyDevices: List<DiscoveredDevice> = emptyList(),
  val savedDevices: List<TvDevice> = emptyList(),
  val localNetworkAccess: LocalNetworkAccessStatus = LocalNetworkAccessStatus.Granted,
  val statusMessage: String? = null,
  val isError: Boolean = false,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
  @ApplicationContext private val context: android.content.Context,
  networkMonitor: NetworkMonitor,
  private val discoveryRepository: DiscoveryRepository,
  private val sessionRepository: RemoteSessionRepository,
  private val discoverDevicesUseCase: DiscoverDevicesUseCase,
  private val connectToDeviceUseCase: ConnectToDeviceUseCase,
  private val manageSavedDevicesUseCase: ManageSavedDevicesUseCase,
  private val driverRegistry: TvDriverRegistry,
  private val permissionHelper: LocalNetworkPermissionHelper,
  private val protocolProbe: AndroidTvProtocolProbe,
  private val samsungProbe: SamsungTizenDeviceProbe,
  private val diagnosticProvider: ConnectionDiagnosticProvider,
  private val diagnosticStore: LatestDiagnosticStore,
) : ViewModel() {
  private val localFeedback = MutableStateFlow<Pair<String, Boolean>?>(null)
  private var scanJob: Job? = null

  private val baseFlow =
    combine(
      networkMonitor.state,
      sessionRepository.activeConnection,
      discoveryRepository.discoveryStatus,
      discoveryRepository.discoveredDevices,
      manageSavedDevicesUseCase.observeDevices(),
    ) { lan, conn, discStatus, nearby, saved ->
      HomeUiState(
        lanState = lan,
        connectionState = conn,
        discoveryStatus = discStatus,
        nearbyDevices = nearby,
        savedDevices = saved,
      )
    }

  val uiState: StateFlow<HomeUiState> =
    combine(baseFlow, localFeedback, permissionHelper.accessStatus) { base, feedback, access ->
        val connMsg =
          when (val c = base.connectionState) {
            is ConnectionState.Error -> c.message to true
            is ConnectionState.AuthenticationFailed -> c.reason to true
            is ConnectionState.Unsupported -> c.reason to true
            is ConnectionState.PairingRequired ->
              "${c.device.name} requires PIN pairing before control." to false
            else -> null
          }
        val activeMsg = feedback ?: connMsg
        base.copy(
          localNetworkAccess = access,
          statusMessage = activeMsg?.first,
          isError = activeMsg?.second ?: false,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState(localNetworkAccess = permissionHelper.checkLocalNetworkAccess()),
      )

  fun startQuickScan() {
    scanJob?.cancel()
    localFeedback.value = null
    scanJob =
      viewModelScope.launch {
        discoverDevicesUseCase(timeoutMs = 7_500L, includeSubnetFallback = true).collect {}
      }
  }

  fun stopScan() {
    discoverDevicesUseCase.stop()
    scanJob?.cancel()
  }

  fun onLocalNetworkPermissionResult(granted: Boolean) {
    permissionHelper.onRuntimePermissionResult(granted)
    if (granted) {
      startQuickScan()
    }
  }

  suspend fun verifySmartManual(
    host: String,
    name: String?,
    mode: ManualTargetMode,
    portOverride: Int?,
  ): ManualVerificationOutcome {
    val cleanHost = host.trim()
    val isAdbWifi = mode == ManualTargetMode.ADB_WIFI || portOverride == 5555
    if (isAdbWifi) {
      val port = portOverride ?: AdbNetworkRemoteDriver.DEFAULT_ADB_PORT
      val outcome = AdbNetworkRemoteDriver.verifyAdb(context, cleanHost, port)
      if (outcome.isSuccess) {
        return ManualVerificationOutcome(
          isCompatible = true,
          resolvedHost = cleanHost,
          resolvedName = name?.takeIf { it.isNotBlank() } ?: "Android TV Box (ADB) ($cleanHost)",
          resolvedPort = port,
          resolvedBrand = DeviceBrand.ANDROID_BOX,
          resolvedType = DeviceType.ANDROID_TV_BOX,
          resolvedProtocol = ProtocolType.ADB_NETWORK,
          detectedProtocolSummary = "ADB-over-network ($port)",
          plainExplanation = outcome.friendlyMessage,
        )
      } else {
        return ManualVerificationOutcome(
          isCompatible = false,
          resolvedHost = cleanHost,
          resolvedName = name?.takeIf { it.isNotBlank() } ?: "Android TV Box (ADB) ($cleanHost)",
          resolvedPort = port,
          resolvedBrand = DeviceBrand.ANDROID_BOX,
          resolvedType = DeviceType.ANDROID_TV_BOX,
          resolvedProtocol = ProtocolType.ADB_NETWORK,
          detectedProtocolSummary = "ADB-over-network ($port)",
          plainExplanation = outcome.friendlyMessage,
          suggestedFix =
            when {
              outcome.isPortClosed -> "Turn on USB / Network Debugging in Developer Options on the box."
              outcome.isAuthTimeout -> "Watch the TV screen for the 'Allow USB debugging?' dialog and select Always allow."
              else -> "Verify both devices are on the same Wi-Fi network and confirm the box IP."
            },
          errorMessage = outcome.friendlyMessage,
          rawExceptionInfo = outcome.rawException,
        )
      }
    }

    val bundle =
      diagnosticProvider.runDiagnostics(
        DiagnosticRequest(
          targetHost = cleanHost,
          targetName = name,
          preferredDeviceType = mode.mappedType,
          controlPortOverride = portOverride,
          discoveryMethodsUsed = setOf("Manual IP"),
        )
      )
    diagnosticStore.recordReport(bundle.report, bundle.compatibilityMatrix)
    val detectedProto = bundle.report.deviceInfo.protocolDetected
    val isAdbResolved =
      bundle.report.deviceInfo.protocolExpected == ProtocolType.ADB_NETWORK.displayName ||
        detectedProto.contains("ADB", ignoreCase = true) ||
        bundle.report.failureCase == DiagnosticFailureCase.CASE_ADB_PORT_CLOSED ||
        bundle.report.failureCase == DiagnosticFailureCase.CASE_ADB_AUTH_REQUIRED
    val isSamsung = !isAdbResolved && detectedProto.contains("Samsung", ignoreCase = true)
    val resolvedType =
      when {
        isAdbResolved -> DeviceType.ANDROID_TV_BOX
        mode.mappedType != null -> mode.mappedType
        isSamsung -> DeviceType.SAMSUNG_SMART_TV
        else -> DeviceType.ANDROID_TV
      }
    val resolvedBrand =
      when (resolvedType) {
        DeviceType.ANDROID_TV -> DeviceBrand.ANDROID_TV
        DeviceType.GOOGLE_TV -> DeviceBrand.GOOGLE_TV
        DeviceType.ANDROID_TV_BOX -> DeviceBrand.ANDROID_BOX
        DeviceType.SAMSUNG_SMART_TV -> DeviceBrand.SAMSUNG
        DeviceType.WALTON_TV_WITH_BOX -> DeviceBrand.WALTON
      }
    val resolvedProtocol =
      when {
        isAdbResolved -> ProtocolType.ADB_NETWORK
        isSamsung -> ProtocolType.SAMSUNG_TIZEN_WS
        else -> driverRegistry.defaultProtocolFor(resolvedType)
      }
    val resolvedPort =
      portOverride
        ?: when {
          isAdbResolved -> AdbNetworkRemoteDriver.DEFAULT_ADB_PORT
          isSamsung -> 8002
          else -> 6466
        }
    val resolvedName =
      name?.takeIf { it.isNotBlank() }
        ?: if (isAdbResolved) "Android TV Box (ADB) ($cleanHost)" else "${resolvedType.shortLabel} ($cleanHost)"
    val safeDetails = bundle.report.errorDetails.safeMessage
    val friendlyError =
      if (!bundle.report.isCompatible && isAdbResolved && !safeDetails.isNullOrBlank()) {
        safeDetails.substringBefore(" | ").ifBlank { bundle.report.plainSummary }
      } else {
        bundle.report.plainSummary
      }
    val rawError =
      if (!bundle.report.isCompatible && isAdbResolved && safeDetails != null && safeDetails.contains(" | ")) {
        safeDetails.substringAfter(" | ").takeIf { it.isNotBlank() }
      } else null
    return ManualVerificationOutcome(
      isCompatible = bundle.report.isCompatible,
      resolvedHost = cleanHost,
      resolvedName = resolvedName,
      resolvedPort = resolvedPort,
      resolvedBrand = resolvedBrand,
      resolvedType = resolvedType,
      resolvedProtocol = resolvedProtocol,
      detectedProtocolSummary = if (isAdbResolved) "ADB-over-network ($resolvedPort)" else detectedProto,
      plainExplanation = friendlyError,
      suggestedFix = bundle.report.suggestedActions.firstOrNull(),
      errorMessage = if (bundle.report.isCompatible) null else friendlyError,
      rawExceptionInfo = rawError,
    )
  }

  suspend fun verifyManualEndpoint(host: String, port: Int, type: DeviceType): String? {
    if (port == 5555) {
      val outcome = AdbNetworkRemoteDriver.verifyAdb(context, host, port)
      return if (outcome.isSuccess) null else outcome.friendlyMessage
    }
    if (type == DeviceType.SAMSUNG_SMART_TV) {
      return when (val outcome = samsungProbe.probeHost(host, port)) {
        is SamsungProbeOutcome.Compatible -> null
        is SamsungProbeOutcome.TvInStandby ->
          "${outcome.info.name.ifBlank { "Samsung TV" }} is in standby. Power on the TV before saving."
        is SamsungProbeOutcome.UnsupportedModel -> outcome.reason
        is SamsungProbeOutcome.InvalidAddress -> outcome.reason
        is SamsungProbeOutcome.ConnectionTimeout -> outcome.error.userMessage
        is SamsungProbeOutcome.DeviceUnreachable -> outcome.error.userMessage
      }
    }
    return when (val outcome = protocolProbe.probeHost(host, port)) {
      is AndroidTvProbeOutcome.Compatible -> null
      is AndroidTvProbeOutcome.InvalidAddress -> outcome.reason
      is AndroidTvProbeOutcome.UnsupportedDevice -> outcome.error.userMessage
      is AndroidTvProbeOutcome.RemoteServiceNotAvailable -> outcome.error.userMessage
      is AndroidTvProbeOutcome.ConnectionTimeout -> outcome.error.userMessage
      is AndroidTvProbeOutcome.DeviceUnreachable -> outcome.error.userMessage
    }
  }

  fun connectOrDisconnect(device: TvDevice) {
    viewModelScope.launch {
      localFeedback.value = null
      val currentConn = sessionRepository.activeConnection.value
      val connectedId = (currentConn as? ConnectionState.Connected)?.device?.id
      val connectingId = (currentConn as? ConnectionState.Connecting)?.device?.id
      if (connectedId == device.id) {
        sessionRepository.disconnect()
      } else if (connectingId != device.id) {
        connectToDeviceUseCase(device)
      }
    }
  }

  fun saveManualDevice(
    name: String,
    host: String,
    port: Int,
    brand: DeviceBrand,
    type: DeviceType,
    protocolOverride: ProtocolType? = null,
    onConnected: (() -> Unit)? = null,
  ) {
    viewModelScope.launch {
      val protocol =
        protocolOverride
          ?: if (port == 5555) ProtocolType.ADB_NETWORK else driverRegistry.defaultProtocolFor(type)
      val isAdb = protocol == ProtocolType.ADB_NETWORK || port == 5555
      val device =
        TvDevice(
          id = "dev_${UUID.randomUUID()}",
          name = name,
          brand = brand,
          deviceType = type,
          ipAddress = host,
          port = port,
          protocol = protocol,
          lastConnectedEpochMs = null,
          isPaired = isAdb,
          capabilities = driverRegistry.driverForProtocol(protocol).supportedCapabilities,
        )
      manageSavedDevicesUseCase.saveDevice(device)
      if (isAdb) {
        when (val result = connectToDeviceUseCase(device)) {
          is ConnectionState.Connected -> {
            localFeedback.value = "Connected to $name ($host:$port)" to false
            onConnected?.invoke()
          }
          is ConnectionState.Error -> {
            localFeedback.value = result.message to true
          }
          else -> {
            localFeedback.value = "Saved $name ($host:$port)" to false
          }
        }
      } else {
        localFeedback.value = "Verified & saved $name ($host:$port)" to false
      }
    }
  }

  fun connectDirectDevice(device: TvDevice, onConnected: () -> Unit) {
    viewModelScope.launch {
      localFeedback.value = null
      when (val result = connectToDeviceUseCase(device)) {
        is ConnectionState.Connected -> onConnected()
        is ConnectionState.Error -> localFeedback.value = result.message to true
        else -> Unit
      }
    }
  }

  fun saveDiscoveredDevice(discovered: DiscoveredDevice): TvDevice {
    val isAdb =
      discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ADB_WIFI ||
        discovered.protocolHint == ProtocolType.ADB_NETWORK
    val resolvedProtocol =
      when {
        isAdb -> ProtocolType.ADB_NETWORK
        discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN ->
          ProtocolType.SAMSUNG_TIZEN_WS
        discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2 ->
          ProtocolType.ANDROID_TV_REMOTE_V2
        else -> discovered.protocolHint
      }
    val resolvedPort =
      if (resolvedProtocol == ProtocolType.ADB_NETWORK) AdbNetworkRemoteDriver.DEFAULT_ADB_PORT
      else discovered.port.takeIf { it > 0 } ?: resolvedProtocol.defaultPort
    val existingId =
      uiState.value.savedDevices.firstOrNull { it.ipAddress == discovered.hostAddress }?.id
    val device =
      TvDevice(
        id = existingId ?: discovered.id,
        name = discovered.name,
        brand = if (isAdb) DeviceBrand.ANDROID_BOX else discovered.inferredBrand,
        deviceType = if (isAdb) DeviceType.ANDROID_TV_BOX else discovered.inferredDeviceType,
        ipAddress = discovered.hostAddress,
        port = resolvedPort,
        protocol = resolvedProtocol,
        lastConnectedEpochMs = null,
        isPaired = isAdb,
        capabilities =
          driverRegistry.driverForProtocol(resolvedProtocol).supportedCapabilities,
      )
    viewModelScope.launch { manageSavedDevicesUseCase.saveDevice(device) }
    return device
  }

  fun connectDiscoveredDevice(
    discovered: DiscoveredDevice,
    onNavigateToPairing: (TvDevice) -> Unit,
    onNavigateToRemote: () -> Unit,
  ) {
    viewModelScope.launch {
      localFeedback.value = null
      val existing = uiState.value.savedDevices.firstOrNull { it.ipAddress == discovered.hostAddress }
      val isKnownAdb =
        discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ADB_WIFI ||
          discovered.protocolHint == ProtocolType.ADB_NETWORK
      if (isKnownAdb) {
        val device = saveDiscoveredDevice(discovered)
        when (val result = connectToDeviceUseCase(device)) {
          is ConnectionState.Connected -> onNavigateToRemote()
          is ConnectionState.Error -> localFeedback.value = result.message to true
          else -> Unit
        }
        return@launch
      }

      if (discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2 ||
        discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN
      ) {
        val device = saveDiscoveredDevice(discovered)
        if (existing?.isPaired == true && existing.protocol == device.protocol) {
          when (val result = connectToDeviceUseCase(existing)) {
            is ConnectionState.Connected -> onNavigateToRemote()
            is ConnectionState.PairingRequired -> onNavigateToPairing(result.device)
            is ConnectionState.Error -> localFeedback.value = result.message to true
            else -> Unit
          }
        } else {
          onNavigateToPairing(device)
        }
        return@launch
      }

      // Unified Smart Connect order: Remote v2 TLS -> ADB 5555 -> Samsung Tizen
      val detection = DefaultProtocolDetector(protocolProbe, samsungProbe).detectProtocols(discovered.hostAddress)
      when (val smartProtocol = detection.recommendedProtocol) {
        ProtocolType.ADB_NETWORK -> {
          val adbDevice =
            TvDevice(
              id = existing?.id ?: discovered.id,
              name = discovered.name,
              brand = DeviceBrand.ANDROID_BOX,
              deviceType = DeviceType.ANDROID_TV_BOX,
              ipAddress = discovered.hostAddress,
              port = AdbNetworkRemoteDriver.DEFAULT_ADB_PORT,
              protocol = ProtocolType.ADB_NETWORK,
              lastConnectedEpochMs = existing?.lastConnectedEpochMs,
              isPaired = true,
              capabilities = driverRegistry.driverForProtocol(ProtocolType.ADB_NETWORK).supportedCapabilities,
            )
          manageSavedDevicesUseCase.saveDevice(adbDevice)
          when (val result = connectToDeviceUseCase(adbDevice)) {
            is ConnectionState.Connected -> onNavigateToRemote()
            is ConnectionState.Error -> localFeedback.value = result.message to true
            else -> Unit
          }
        }
        ProtocolType.ANDROID_TV_REMOTE_V2,
        ProtocolType.ANDROID_BOX_BRIDGE,
        ProtocolType.SAMSUNG_TIZEN_WS -> {
          val resolvedProto =
            if (smartProtocol == ProtocolType.ANDROID_BOX_BRIDGE) ProtocolType.ANDROID_TV_REMOTE_V2
            else smartProtocol
          val device =
            TvDevice(
              id = existing?.id ?: discovered.id,
              name = discovered.name,
              brand =
                if (resolvedProto == ProtocolType.SAMSUNG_TIZEN_WS) DeviceBrand.SAMSUNG
                else discovered.inferredBrand,
              deviceType =
                if (resolvedProto == ProtocolType.SAMSUNG_TIZEN_WS) DeviceType.SAMSUNG_SMART_TV
                else discovered.inferredDeviceType,
              ipAddress = discovered.hostAddress,
              port = detection.recommendedPort ?: resolvedProto.defaultPort,
              protocol = resolvedProto,
              lastConnectedEpochMs = existing?.lastConnectedEpochMs,
              isPaired = existing?.isPaired == true && existing.protocol == resolvedProto,
              capabilities = driverRegistry.driverForProtocol(resolvedProto).supportedCapabilities,
            )
          manageSavedDevicesUseCase.saveDevice(device)
          if (device.isPaired) {
            when (val result = connectToDeviceUseCase(device)) {
              is ConnectionState.Connected -> onNavigateToRemote()
              is ConnectionState.PairingRequired -> onNavigateToPairing(result.device)
              is ConnectionState.Error -> localFeedback.value = result.message to true
              else -> Unit
            }
          } else {
            onNavigateToPairing(device)
          }
        }
        else -> {
          val labels = discovered.detectedProtocols.joinToString().ifBlank { "no remote control ports" }
          localFeedback.value =
            "${discovered.name} (${discovered.hostAddress}) responded on $labels, which does not expose Android TV Remote, ADB, or Samsung control." to true
        }
      }
    }
  }

  fun renameDevice(deviceId: String, newName: String) {
    viewModelScope.launch { manageSavedDevicesUseCase.renameDevice(deviceId, newName) }
  }

  fun forgetDevice(deviceId: String) {
    viewModelScope.launch {
      if (sessionRepository.activeDevice.value?.id == deviceId) {
        sessionRepository.disconnect()
      }
      manageSavedDevicesUseCase.forgetDevice(deviceId)
    }
  }

  fun clearFeedback() {
    localFeedback.value = null
  }
}
