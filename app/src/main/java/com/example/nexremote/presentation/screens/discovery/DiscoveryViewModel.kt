package com.example.nexremote.presentation.screens.discovery

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticProvider
import com.example.nexremote.core.diagnostics.DiagnosticRequest
import com.example.nexremote.core.diagnostics.LatestDiagnosticStore
import com.example.nexremote.core.diagnostics.DiagnosticFailureCase
import com.example.nexremote.core.discovery.DefaultProtocolDetector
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
import com.example.nexremote.domain.model.DiscoveryScanFilter
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.DiscoveryRepository
import com.example.nexremote.domain.repository.DiscoveryStatus
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.domain.usecase.DiscoverDevicesUseCase
import com.example.nexremote.domain.usecase.ManageSavedDevicesUseCase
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DiscoveryUiState(
  val lanState: LanConnectivityState = LanConnectivityState(false, false, false, "Checking"),
  val status: DiscoveryStatus = DiscoveryStatus.Idle,
  val foundDevices: List<DiscoveredDevice> = emptyList(),
  val localNetworkAccess: LocalNetworkAccessStatus = LocalNetworkAccessStatus.Granted,
  val selectedFilter: DiscoveryScanFilter = DiscoveryScanFilter.AUTO_SMART,
  val subnetFallbackEnabled: Boolean = true,
  val elapsedSeconds: Float = 0f,
  val connectionFeedback: String? = null,
)

@HiltViewModel
class DiscoveryViewModel @Inject constructor(
  @ApplicationContext private val context: Context,
  private val networkMonitor: NetworkMonitor,
  private val discoveryRepository: DiscoveryRepository,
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
  private var scanJob: Job? = null
  private var timerJob: Job? = null

  private val selectedFilterFlow = MutableStateFlow(DiscoveryScanFilter.AUTO_SMART)
  private val subnetFallbackFlow = MutableStateFlow(true)
  private val elapsedSecondsFlow = MutableStateFlow(0f)
  private val connectionFeedbackFlow = MutableStateFlow<String?>(null)

  val uiState: StateFlow<DiscoveryUiState> =
    combine(
        networkMonitor.state,
        discoveryRepository.discoveryStatus,
        discoveryRepository.discoveredDevices,
        permissionHelper.accessStatus,
        selectedFilterFlow,
        subnetFallbackFlow,
        elapsedSecondsFlow,
        connectionFeedbackFlow,
      ) { values ->
        val lan = values[0] as LanConnectivityState
        val status = values[1] as DiscoveryStatus
        @Suppress("UNCHECKED_CAST")
        val devices = values[2] as List<DiscoveredDevice>
        val access = values[3] as LocalNetworkAccessStatus
        val filter = values[4] as DiscoveryScanFilter
        val fallback = values[5] as Boolean
        val elapsed = values[6] as Float
        val feedback = values[7] as String?
        DiscoveryUiState(
          lanState = lan,
          status = status,
          foundDevices = devices,
          localNetworkAccess = access,
          selectedFilter = filter,
          subnetFallbackEnabled = fallback,
          elapsedSeconds = elapsed,
          connectionFeedback = feedback,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DiscoveryUiState(localNetworkAccess = permissionHelper.checkLocalNetworkAccess()),
      )

  init {
    startScan()
  }

  fun setFilter(filter: DiscoveryScanFilter) {
    if (selectedFilterFlow.value != filter) {
      selectedFilterFlow.value = filter
      startScan()
    }
  }

  fun setSubnetFallback(enabled: Boolean) {
    subnetFallbackFlow.value = enabled
  }

  fun startScan() {
    scanJob?.cancel()
    timerJob?.cancel()
    val startedAt = System.currentTimeMillis()
    elapsedSecondsFlow.value = 0f

    timerJob =
      viewModelScope.launch {
        while (true) {
          delay(250L)
          elapsedSecondsFlow.value = (System.currentTimeMillis() - startedAt) / 1000f
          if (discoveryRepository.discoveryStatus.value !is DiscoveryStatus.Scanning) {
            break
          }
        }
      }

    scanJob =
      viewModelScope.launch {
        discoverDevicesUseCase(
            timeoutMs = 8_000L,
            filter = selectedFilterFlow.value,
            includeSubnetFallback = subnetFallbackFlow.value,
          )
          .collect {}
        elapsedSecondsFlow.value = (System.currentTimeMillis() - startedAt) / 1000f
        timerJob?.cancel()
      }
  }

  fun stopScan() {
    discoverDevicesUseCase.stop()
    scanJob?.cancel()
    timerJob?.cancel()
  }

  fun onLocalNetworkPermissionResult(granted: Boolean) {
    permissionHelper.onRuntimePermissionResult(granted)
    if (granted) {
      startScan()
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

    val knownDiscovered =
      discoveryRepository.discoveredDevices.value.firstOrNull { it.hostAddress == cleanHost }
    val bundle =
      diagnosticProvider.runDiagnostics(
        DiagnosticRequest(
          targetHost = cleanHost,
          targetName = name ?: knownDiscovered?.name,
          preferredDeviceType = mode.mappedType,
          controlPortOverride = portOverride,
          discoveryMethodsUsed =
            if (knownDiscovered != null) {
              knownDiscovered.discoveryMethods.map { it.label }.toSet()
            } else {
              setOf("Manual IP")
            },
          mdnsObserved = knownDiscovered?.serviceType?.contains("_") == true,
          ssdpObserved = knownDiscovered?.serviceType?.contains("ssdp") == true,
          locationUrl = knownDiscovered?.locationUrl,
          knownManufacturer = knownDiscovered?.manufacturer,
          knownModel = knownDiscovered?.model,
          deviceId = knownDiscovered?.id,
        )
      )
    diagnosticStore.recordReport(bundle.report, bundle.compatibilityMatrix)

    val detectedProtoName = bundle.report.deviceInfo.protocolDetected
    val isAdbResolved =
      bundle.report.deviceInfo.protocolExpected == ProtocolType.ADB_NETWORK.displayName ||
        detectedProtoName.contains("ADB", ignoreCase = true) ||
        bundle.report.failureCase == DiagnosticFailureCase.CASE_ADB_PORT_CLOSED ||
        bundle.report.failureCase == DiagnosticFailureCase.CASE_ADB_AUTH_REQUIRED
    val isSamsung = !isAdbResolved && detectedProtoName.contains("Samsung", ignoreCase = true)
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
        ?: knownDiscovered?.name?.takeIf { !it.startsWith("LAN Host") }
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
      detectedProtocolSummary =
        if (isAdbResolved) "ADB-over-network ($resolvedPort)" else detectedProtoName,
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
          "${outcome.info.name.ifBlank { "Samsung TV" }} is in standby. Power on the TV first."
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

  fun prepareEnvironmentDiagnostics(targetHost: String = "") {
    viewModelScope.launch {
      val bundle =
        diagnosticProvider.runDiagnostics(
          DiagnosticRequest(
            targetHost = targetHost,
            targetName = "Local Network Scan Environment",
            discoveryMethodsUsed = setOf("mDNS / NSD", "SSDP / UPnP"),
          )
        )
      diagnosticStore.recordReport(bundle.report, bundle.compatibilityMatrix)
    }
  }

  fun toTvDeviceAndSave(discovered: DiscoveredDevice): TvDevice {
    val isAdb =
      discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ADB_WIFI ||
        discovered.protocolHint == ProtocolType.ADB_NETWORK
    val resolvedProtocol =
      when {
        isAdb -> ProtocolType.ADB_NETWORK
        discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN ->
          ProtocolType.SAMSUNG_TIZEN_WS
        discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2 ||
          discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED ->
          if (discovered.inferredBrand == DeviceBrand.SAMSUNG) ProtocolType.SAMSUNG_TIZEN_WS
          else ProtocolType.ANDROID_TV_REMOTE_V2
        else -> discovered.protocolHint
      }
    val resolvedPort =
      if (resolvedProtocol == ProtocolType.ADB_NETWORK) AdbNetworkRemoteDriver.DEFAULT_ADB_PORT
      else discovered.port.takeIf { it > 0 } ?: resolvedProtocol.defaultPort
    val device =
      TvDevice(
        id = discovered.id,
        name = discovered.name,
        brand = if (isAdb) DeviceBrand.ANDROID_BOX else discovered.inferredBrand,
        deviceType = if (isAdb) DeviceType.ANDROID_TV_BOX else discovered.inferredDeviceType,
        ipAddress = discovered.hostAddress,
        port = resolvedPort,
        protocol = resolvedProtocol,
        lastConnectedEpochMs = null,
        isPaired = isAdb,
        capabilities = driverRegistry.driverForProtocol(resolvedProtocol).supportedCapabilities,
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
      connectionFeedbackFlow.value = null
      val isKnownAdb =
        discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ADB_WIFI ||
          discovered.protocolHint == ProtocolType.ADB_NETWORK
      if (isKnownAdb) {
        val device = toTvDeviceAndSave(discovered)
        when (val result = connectToDeviceUseCase(device)) {
          is ConnectionState.Connected -> onNavigateToRemote()
          is ConnectionState.Error -> connectionFeedbackFlow.value = result.message
          else -> Unit
        }
        return@launch
      }

      val isVerifiedRemoteOrSamsung =
        discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2 ||
          discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN
      if (isVerifiedRemoteOrSamsung) {
        val device = toTvDeviceAndSave(discovered)
        onNavigateToPairing(device)
        return@launch
      }

      // Smart Connect order: Remote v2 TLS -> ADB 5555 -> Samsung Tizen
      val detection = DefaultProtocolDetector(protocolProbe, samsungProbe).detectProtocols(discovered.hostAddress)
      val smartProtocol = detection.recommendedProtocol
      when (smartProtocol) {
        ProtocolType.ADB_NETWORK -> {
          val adbDevice =
            TvDevice(
              id = discovered.id,
              name = discovered.name,
              brand = DeviceBrand.ANDROID_BOX,
              deviceType = DeviceType.ANDROID_TV_BOX,
              ipAddress = discovered.hostAddress,
              port = AdbNetworkRemoteDriver.DEFAULT_ADB_PORT,
              protocol = ProtocolType.ADB_NETWORK,
              lastConnectedEpochMs = null,
              isPaired = true,
              capabilities = driverRegistry.driverForProtocol(ProtocolType.ADB_NETWORK).supportedCapabilities,
            )
          manageSavedDevicesUseCase.saveDevice(adbDevice)
          when (val result = connectToDeviceUseCase(adbDevice)) {
            is ConnectionState.Connected -> onNavigateToRemote()
            is ConnectionState.Error -> connectionFeedbackFlow.value = result.message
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
              id = discovered.id,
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
              lastConnectedEpochMs = null,
              isPaired = false,
              capabilities = driverRegistry.driverForProtocol(resolvedProto).supportedCapabilities,
            )
          manageSavedDevicesUseCase.saveDevice(device)
          onNavigateToPairing(device)
        }
        else -> {
          val labels = discovered.detectedProtocols.joinToString().ifBlank { "no remote control ports" }
          connectionFeedbackFlow.value =
            "${discovered.name} (${discovered.hostAddress}) responded on $labels, which does not expose Android TV Remote, ADB, or Samsung control."
        }
      }
    }
  }

  fun clearConnectionFeedback() {
    connectionFeedbackFlow.value = null
  }

  fun connectDirectDevice(device: TvDevice, onConnected: () -> Unit) {
    viewModelScope.launch {
      connectionFeedbackFlow.value = null
      when (val result = connectToDeviceUseCase(device)) {
        is ConnectionState.Connected -> onConnected()
        is ConnectionState.Error -> connectionFeedbackFlow.value = result.message
        else -> Unit
      }
    }
  }

  fun createManualDeviceAndSave(
    name: String,
    host: String,
    port: Int,
    brand: DeviceBrand,
    type: DeviceType,
    protocolOverride: ProtocolType? = null,
    onAdbConnected: (() -> Unit)? = null,
  ): TvDevice {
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
    viewModelScope.launch {
      manageSavedDevicesUseCase.saveDevice(device)
      if (isAdb) {
        val result = connectToDeviceUseCase(device)
        if (result is ConnectionState.Connected) {
          onAdbConnected?.invoke()
        }
      }
    }
    return device
  }

  override fun onCleared() {
    super.onCleared()
    stopScan()
  }
}
