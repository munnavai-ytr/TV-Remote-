package com.example.nexremote.presentation.screens.diagnostics

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticProvider
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticReport
import com.example.nexremote.core.diagnostics.DiagnosticReportExporter
import com.example.nexremote.core.diagnostics.DiagnosticRequest
import com.example.nexremote.core.diagnostics.LatestDiagnosticStore
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.presentation.navigation.NexRemoteRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class DeveloperDiagnosticsUiState(
  val targetHostInput: String = "",
  val targetName: String? = null,
  val report: ConnectionDiagnosticReport? = null,
  val exportedJson: String = "",
  val exportedText: String = "",
  val isRunning: Boolean = false,
  val actionNotice: String? = null,
)

@HiltViewModel
class DeveloperDiagnosticsViewModel @Inject constructor(
  savedStateHandle: SavedStateHandle,
  private val diagnosticProvider: ConnectionDiagnosticProvider,
  private val exporter: DiagnosticReportExporter,
  private val diagnosticStore: LatestDiagnosticStore,
  private val deviceRepository: DeviceRepository,
) : ViewModel() {
  private val args =
    runCatching { savedStateHandle.toRoute<NexRemoteRoute.Diagnostics>() }
      .getOrNull() ?: NexRemoteRoute.Diagnostics()

  private val explicitProtocol: ProtocolType? =
    args.protocol?.let { raw -> runCatching { ProtocolType.valueOf(raw) }.getOrNull() }

  private val _uiState =
    MutableStateFlow(
      DeveloperDiagnosticsUiState(
        targetHostInput = args.hostAddress.orEmpty(),
        targetName = args.deviceName,
      )
    )
  val uiState: StateFlow<DeveloperDiagnosticsUiState> = _uiState.asStateFlow()

  init {
    val cached = diagnosticStore.getReportForHost(args.hostAddress)
    val explicitAdb = explicitProtocol == ProtocolType.ADB_NETWORK
    val cachedMatchesAdb =
      cached?.deviceInfo?.protocolExpected?.contains("ADB", ignoreCase = true) == true

    if (cached != null && !explicitAdb && (args.deviceId == null || cachedMatchesAdb)) {
      applyReport(cached)
    } else if (cached != null && !explicitAdb && args.deviceId != null) {
      applyReport(cached)
      viewModelScope.launch {
        val saved = args.deviceId.let { deviceRepository.getDeviceById(it) }
        val discovered = args.deviceId.let { diagnosticStore.getDiscoveredDevice(it) }
        val isAdb =
          saved?.protocol == ProtocolType.ADB_NETWORK ||
            discovered?.protocolHint == ProtocolType.ADB_NETWORK
        if (isAdb) {
          executeDiagnostics(saved, discovered)
        }
      }
    } else {
      runDiagnostics()
    }
  }

  fun updateTargetHost(host: String) {
    _uiState.value = _uiState.value.copy(targetHostInput = host)
  }

  fun runDiagnostics() {
    viewModelScope.launch {
      val saved = args.deviceId?.let { deviceRepository.getDeviceById(it) }
      val discovered = args.deviceId?.let { diagnosticStore.getDiscoveredDevice(it) }
      executeDiagnostics(saved, discovered)
    }
  }

  private suspend fun executeDiagnostics(
    saved: TvDevice?,
    discovered: DiscoveredDevice?,
  ) {
    val current = _uiState.value
    _uiState.value = current.copy(isRunning = true, actionNotice = null)
    val targetProtocol =
      explicitProtocol ?: saved?.protocol ?: discovered?.protocolHint
    val portOverride =
      saved?.port?.takeIf { it > 0 }
        ?: discovered?.port?.takeIf { it > 0 && targetProtocol == ProtocolType.ADB_NETWORK }
        ?: if (targetProtocol == ProtocolType.ADB_NETWORK) 5555 else null

    val bundle =
      diagnosticProvider.runDiagnostics(
        DiagnosticRequest(
          targetHost = current.targetHostInput.trim().ifBlank { saved?.ipAddress.orEmpty() },
          targetName = current.targetName ?: saved?.name ?: discovered?.name,
          preferredDeviceType = saved?.deviceType ?: discovered?.inferredDeviceType,
          expectedProtocol = targetProtocol,
          controlPortOverride = portOverride,
          discoveryMethodsUsed =
            discovered?.discoveryMethods?.map { it.label }?.toSet()
              ?: if (saved != null) setOf("Saved Device") else emptySet(),
          mdnsObserved = discovered?.serviceType?.contains("_") == true,
          ssdpObserved = discovered?.serviceType?.contains("ssdp") == true,
          locationUrl = discovered?.locationUrl,
          knownManufacturer = discovered?.manufacturer,
          knownModel = discovered?.model,
          deviceId = args.deviceId,
        )
      )
    diagnosticStore.recordReport(bundle.report, bundle.compatibilityMatrix)
    applyReport(bundle.report)
  }

  fun setActionNotice(notice: String?) {
    _uiState.value = _uiState.value.copy(actionNotice = notice)
  }

  private fun applyReport(report: ConnectionDiagnosticReport) {
    _uiState.value =
      _uiState.value.copy(
        targetHostInput =
          if (_uiState.value.targetHostInput.isBlank() &&
            report.deviceInfo.ipAddress != "Not Entered"
          ) {
            report.deviceInfo.ipAddress
          } else {
            _uiState.value.targetHostInput
          },
        report = report,
        exportedText = exporter.toReadableText(report),
        exportedJson = exporter.toJson(report),
        isRunning = false,
      )
  }
}
