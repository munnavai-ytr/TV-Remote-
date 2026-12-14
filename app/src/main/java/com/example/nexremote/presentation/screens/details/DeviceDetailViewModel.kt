package com.example.nexremote.presentation.screens.details

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticProvider
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticReport
import com.example.nexremote.core.diagnostics.DiagnosticRequest
import com.example.nexremote.core.diagnostics.LatestDiagnosticStore
import com.example.nexremote.core.discovery.ConnectionCapabilityProvider
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceCompatibilityMatrix
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.EndpointProbeRecord
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.domain.usecase.ManageSavedDevicesUseCase
import com.example.nexremote.presentation.navigation.NexRemoteRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class DeviceDetailUiState(
  val deviceId: String = "",
  val deviceName: String = "",
  val hostAddress: String = "",
  val manufacturer: String? = null,
  val model: String? = null,
  val osLabel: String? = null,
  val discoveryMethods: List<String> = emptyList(),
  val testedEndpoints: List<EndpointProbeRecord> = emptyList(),
  val matrix: DeviceCompatibilityMatrix? = null,
  val latestDiagnostic: ConnectionDiagnosticReport? = null,
  val savedDevice: TvDevice? = null,
  val discoveredDevice: DiscoveredDevice? = null,
  val isChecking: Boolean = false,
  val canPairOrConnect: Boolean = false,
)

@HiltViewModel
class DeviceDetailViewModel @Inject constructor(
  savedStateHandle: SavedStateHandle,
  private val deviceRepository: DeviceRepository,
  private val manageSavedDevicesUseCase: ManageSavedDevicesUseCase,
  private val connectToDeviceUseCase: ConnectToDeviceUseCase,
  private val driverRegistry: TvDriverRegistry,
  private val capabilityProvider: ConnectionCapabilityProvider,
  private val diagnosticProvider: ConnectionDiagnosticProvider,
  private val diagnosticStore: LatestDiagnosticStore,
) : ViewModel() {
  private val args = savedStateHandle.toRoute<NexRemoteRoute.DeviceDetail>()

  private val _uiState = MutableStateFlow(DeviceDetailUiState(deviceId = args.deviceId))
  val uiState: StateFlow<DeviceDetailUiState> = _uiState.asStateFlow()

  init {
    loadInitial()
  }

  private fun loadInitial() {
    viewModelScope.launch {
      val saved = deviceRepository.getDeviceById(args.deviceId)
      val discovered = diagnosticStore.getDiscoveredDevice(args.deviceId)
      val host = saved?.ipAddress ?: discovered?.hostAddress ?: args.hostAddress.orEmpty()
      val cachedMatrix =
        diagnosticStore.getMatrixForDevice(args.deviceId)
          ?: capabilityProvider.buildCompatibilityMatrix(
            device = saved,
            discovered = discovered,
            detection = null,
            isPaired = saved?.isPaired == true,
          )
      val cachedReport = diagnosticStore.getReportForHost(host)

      _uiState.value =
        DeviceDetailUiState(
          deviceId = args.deviceId,
          deviceName = saved?.name ?: discovered?.name ?: "Target ($host)",
          hostAddress = host,
          manufacturer = discovered?.manufacturer,
          model = discovered?.model,
          osLabel = discovered?.osLabel,
          discoveryMethods =
            discovered?.discoveryMethods?.map { it.label }.orEmpty().ifEmpty {
              if (saved != null) listOf("Saved Device") else listOf("Manual Target")
            },
          testedEndpoints = cachedReport?.endpointProbes ?: discovered?.testedEndpoints.orEmpty(),
          matrix = cachedMatrix,
          latestDiagnostic = cachedReport,
          savedDevice = saved,
          discoveredDevice = discovered,
          isChecking = host.isNotBlank(),
          canPairOrConnect =
            saved?.isPaired == true ||
              saved?.protocol == ProtocolType.ADB_NETWORK ||
              discovered?.protocolHint == ProtocolType.ADB_NETWORK ||
              discovered != null,
        )

      if (host.isNotBlank()) {
        runCompatibilityCheck()
      }
    }
  }

  fun runCompatibilityCheck() {
    val current = _uiState.value
    if (current.hostAddress.isBlank()) return
    viewModelScope.launch {
      _uiState.value = _uiState.value.copy(isChecking = true)
      val saved = current.savedDevice
      val discovered = current.discoveredDevice
      val targetProtocol = saved?.protocol ?: discovered?.protocolHint
      val bundle =
        diagnosticProvider.runDiagnostics(
          DiagnosticRequest(
            targetHost = current.hostAddress,
            targetName = current.deviceName,
            preferredDeviceType = saved?.deviceType ?: discovered?.inferredDeviceType,
            expectedProtocol = targetProtocol,
            controlPortOverride =
              saved?.port?.takeIf { it > 0 }
                ?: discovered?.port?.takeIf { it > 0 && targetProtocol == ProtocolType.ADB_NETWORK },
            discoveryMethodsUsed = current.discoveryMethods.toSet(),
            mdnsObserved = discovered?.serviceType?.contains("_") == true,
            ssdpObserved = discovered?.serviceType?.contains("ssdp") == true,
            locationUrl = discovered?.locationUrl,
            knownManufacturer = current.manufacturer,
            knownModel = current.model,
            knownOsLabel = current.osLabel,
            deviceId = current.deviceId,
          )
        )
      diagnosticStore.recordReport(bundle.report, bundle.compatibilityMatrix)
      val paired = saved?.isPaired == true || targetProtocol == ProtocolType.ADB_NETWORK
      val adjustedMatrix =
        if (paired && targetProtocol != ProtocolType.ADB_NETWORK) {
          bundle.compatibilityMatrix.copy(overallStatusLabel = "Paired & Ready")
        } else {
          bundle.compatibilityMatrix
        }

      _uiState.value =
        _uiState.value.copy(
          testedEndpoints = bundle.report.endpointProbes,
          matrix = adjustedMatrix,
          latestDiagnostic = bundle.report,
          isChecking = false,
          canPairOrConnect = bundle.report.isCompatible || paired,
        )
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

  fun buildOrSaveTargetDevice(): TvDevice {
    val state = _uiState.value
    state.savedDevice?.let { return it }

    val discovered = state.discoveredDevice
    val protocol =
      when {
        state.latestDiagnostic?.deviceInfo?.protocolDetected?.contains("ADB", ignoreCase = true) == true ->
          ProtocolType.ADB_NETWORK
        state.latestDiagnostic?.deviceInfo?.protocolDetected?.contains("Samsung", ignoreCase = true) == true ->
          ProtocolType.SAMSUNG_TIZEN_WS
        discovered != null -> discovered.protocolHint
        else -> ProtocolType.ANDROID_TV_REMOTE_V2
      }
    val type =
      discovered?.inferredDeviceType
        ?: when (protocol) {
          ProtocolType.SAMSUNG_TIZEN_WS -> DeviceType.SAMSUNG_SMART_TV
          ProtocolType.ADB_NETWORK -> DeviceType.ANDROID_TV_BOX
          else -> DeviceType.ANDROID_TV
        }
    val brand =
      discovered?.inferredBrand
        ?: when (protocol) {
          ProtocolType.SAMSUNG_TIZEN_WS -> DeviceBrand.SAMSUNG
          ProtocolType.ADB_NETWORK -> DeviceBrand.ANDROID_BOX
          else -> DeviceBrand.ANDROID_TV
        }
    val port =
      state.latestDiagnostic?.deviceInfo?.controlPort?.takeIf { it > 0 }
        ?: discovered?.port?.takeIf { it > 0 }
        ?: protocol.defaultPort

    val tvDevice =
      TvDevice(
        id = state.deviceId,
        name = state.deviceName,
        brand = brand,
        deviceType = type,
        ipAddress = state.hostAddress,
        port = port,
        protocol = protocol,
        lastConnectedEpochMs = null,
        isPaired = protocol == ProtocolType.ADB_NETWORK,
        capabilities = driverRegistry.driverForProtocol(protocol).supportedCapabilities,
      )
    viewModelScope.launch { manageSavedDevicesUseCase.saveDevice(tvDevice) }
    return tvDevice
  }
}
