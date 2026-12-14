package com.example.nexremote.presentation.screens.devices

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticProvider
import com.example.nexremote.core.diagnostics.DiagnosticFailureCase
import com.example.nexremote.core.diagnostics.DiagnosticRequest
import com.example.nexremote.core.diagnostics.LatestDiagnosticStore
import com.example.nexremote.core.hardware.CecHardwareReport
import com.example.nexremote.core.hardware.IrHardwareReport
import com.example.nexremote.core.network.LanConnectivityState
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.domain.usecase.ManageSavedDevicesUseCase
import com.example.nexremote.drivers.AdbNetworkRemoteDriver
import com.example.nexremote.drivers.androidtv.AndroidTvProbeOutcome
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.samsung.SamsungProbeOutcome
import com.example.nexremote.drivers.samsung.SamsungTizenDeviceProbe
import com.example.nexremote.drivers.walton.DeviceGroupManager
import com.example.nexremote.drivers.walton.IrAvailabilityState
import com.example.nexremote.drivers.walton.IrCommandProfile
import com.example.nexremote.drivers.walton.IrPulseEncoder
import com.example.nexremote.presentation.components.ManualTargetMode
import com.example.nexremote.presentation.components.ManualVerificationOutcome
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DevicesUiState(
  val lanState: LanConnectivityState =
    LanConnectivityState(false, false, false, "Checking LAN"),
  val devices: List<TvDevice> = emptyList(),
  val waltonGroups: List<WaltonCompositeGroup> = emptyList(),
  val activeConnection: ConnectionState = ConnectionState.Disconnected,
  val cecReport: CecHardwareReport? = null,
  val irReport: IrHardwareReport? = null,
  val irAvailability: IrAvailabilityState? = null,
  val activeIrProfile: IrCommandProfile? = null,
)

@HiltViewModel
class DevicesViewModel @Inject constructor(
  @ApplicationContext private val context: Context,
  networkMonitor: NetworkMonitor,
  private val manageSavedDevicesUseCase: ManageSavedDevicesUseCase,
  private val connectToDeviceUseCase: ConnectToDeviceUseCase,
  private val sessionRepository: RemoteSessionRepository,
  private val driverRegistry: TvDriverRegistry,
  private val deviceGroupManager: DeviceGroupManager,
  private val protocolProbe: AndroidTvProtocolProbe,
  private val samsungProbe: SamsungTizenDeviceProbe,
  private val diagnosticProvider: ConnectionDiagnosticProvider,
  private val diagnosticStore: LatestDiagnosticStore,
) : ViewModel() {
  private val hardwareReports = deviceGroupManager.inspectSecondaryCapabilities()
  private val irAvailabilityFlow = MutableStateFlow<IrAvailabilityState?>(null)

  init {
    refreshIrAvailability()
  }

  private val baseFlow =
    combine(
      networkMonitor.state,
      manageSavedDevicesUseCase.observeDevices(),
      deviceGroupManager.observeGroups(),
      sessionRepository.activeConnection,
    ) { lan, devices, groups, conn ->
      DevicesUiState(
        lanState = lan,
        devices = devices,
        waltonGroups = groups,
        activeConnection = conn,
        cecReport = hardwareReports.first,
        irReport = hardwareReports.second,
      )
    }

  val uiState: StateFlow<DevicesUiState> =
    combine(baseFlow, deviceGroupManager.observeActiveIrProfile(), irAvailabilityFlow) {
        base,
        activeIr,
        irAvail ->
        base.copy(
          irAvailability = irAvail,
          activeIrProfile = activeIr,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue =
          DevicesUiState(
            cecReport = hardwareReports.first,
            irReport = hardwareReports.second,
          ),
      )

  fun refreshIrAvailability() {
    viewModelScope.launch {
      irAvailabilityFlow.value = deviceGroupManager.inspectIrAvailability()
    }
  }

  fun capabilityMatrixFor(device: TvDevice): List<CapabilityStatus> =
    driverRegistry.driverFor(device).capabilityMatrix()

  fun reconnect(device: TvDevice) {
    viewModelScope.launch { connectToDeviceUseCase(device) }
  }

  fun disconnect() {
    viewModelScope.launch { sessionRepository.disconnect() }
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

  fun addManualDevice(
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
        val result = connectToDeviceUseCase(device)
        if (result is ConnectionState.Connected) {
          onConnected?.invoke()
        }
      }
    }
  }

  fun connectDirectDevice(device: TvDevice, onConnected: () -> Unit) {
    viewModelScope.launch {
      val result = connectToDeviceUseCase(device)
      if (result is ConnectionState.Connected) {
        onConnected()
      }
    }
  }

  fun saveWaltonCompositeGroup(
    groupName: String,
    primaryBoxDeviceId: String,
    secondaryTvName: String,
    secondaryTvModel: String,
    preferIr: Boolean,
  ) {
    viewModelScope.launch {
      deviceGroupManager.createOrUpdateWaltonGroup(
        groupName = groupName,
        primaryBoxDeviceId = primaryBoxDeviceId,
        secondaryTvName = secondaryTvName,
        secondaryTvModel = secondaryTvModel,
        preferIrIfAvailable = preferIr,
      )
    }
  }

  fun saveVerifiedNecIrProfile(
    displayName: String,
    modelHint: String,
    addressHex: String,
    powerCmdHex: String,
    inputCmdHex: String?,
  ): String? {
    val address = addressHex.trim().removePrefix("0x").removePrefix("0X").toIntOrNull(16)
      ?: return "Enter a valid hexadecimal NEC address (e.g. 04 or 20DF)."
    val powerCmd = powerCmdHex.trim().removePrefix("0x").removePrefix("0X").toIntOrNull(16)
      ?: return "Enter a valid hexadecimal Power command (e.g. 08)."

    val patterns = mutableMapOf<String, List<Int>>()
    val extended = address > 0xFF
    patterns[RemoteKey.POWER.name] = IrPulseEncoder.encodeNecCommand(address, powerCmd, extended)

    if (!inputCmdHex.isNullOrBlank()) {
      val inputCmd = inputCmdHex.trim().removePrefix("0x").removePrefix("0X").toIntOrNull(16)
        ?: return "Invalid hexadecimal Input/Source command."
      patterns[RemoteKey.INPUT_SOURCE.name] =
        IrPulseEncoder.encodeNecCommand(address, inputCmd, extended)
    }

    val profile =
      IrCommandProfile(
        id = "ir_custom_${UUID.randomUUID()}",
        displayName = displayName.trim().ifBlank { "Verified Walton NEC Profile" },
        brand = "Walton",
        modelHint = modelHint.trim().ifBlank { "User-Verified IR Profile" },
        carrierFrequencyHz = IrPulseEncoder.NEC_CARRIER_HZ,
        isVerifiedForWalton = true,
        patternsMicros = patterns,
      )

    viewModelScope.launch {
      deviceGroupManager.saveVerifiedIrProfile(profile)
      refreshIrAvailability()
    }
    return null
  }

  fun clearVerifiedIrProfile() {
    viewModelScope.launch {
      deviceGroupManager.clearVerifiedIrProfile()
      refreshIrAvailability()
    }
  }

  fun deleteWaltonGroup(groupId: String) {
    viewModelScope.launch { deviceGroupManager.removeGroup(groupId) }
  }
}
