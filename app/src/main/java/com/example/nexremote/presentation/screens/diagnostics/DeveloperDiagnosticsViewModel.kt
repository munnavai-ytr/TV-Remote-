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
) : ViewModel() {
  private val args =
    runCatching { savedStateHandle.toRoute<NexRemoteRoute.Diagnostics>() }
      .getOrNull() ?: NexRemoteRoute.Diagnostics()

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
    if (cached != null) {
      applyReport(cached)
    } else {
      runDiagnostics()
    }
  }

  fun updateTargetHost(host: String) {
    _uiState.value = _uiState.value.copy(targetHostInput = host)
  }

  fun runDiagnostics() {
    val current = _uiState.value
    viewModelScope.launch {
      _uiState.value = current.copy(isRunning = true, actionNotice = null)
      val discovered = args.deviceId?.let { diagnosticStore.getDiscoveredDevice(it) }
      val bundle =
        diagnosticProvider.runDiagnostics(
          DiagnosticRequest(
            targetHost = current.targetHostInput.trim(),
            targetName = current.targetName ?: discovered?.name,
            preferredDeviceType = discovered?.inferredDeviceType,
            discoveryMethodsUsed =
              discovered?.discoveryMethods?.map { it.label }?.toSet().orEmpty(),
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
