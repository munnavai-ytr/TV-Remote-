package com.example.nexremote.core.diagnostics

import com.example.nexremote.domain.model.DeviceCompatibilityMatrix
import com.example.nexremote.domain.model.DiscoveredDevice
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class LatestDiagnosticStore @Inject constructor() {
  private val _latestReport = MutableStateFlow<ConnectionDiagnosticReport?>(null)
  val latestReport: StateFlow<ConnectionDiagnosticReport?> = _latestReport.asStateFlow()

  private val reportsByHost = ConcurrentHashMap<String, ConnectionDiagnosticReport>()
  private val matricesByDeviceId = ConcurrentHashMap<String, DeviceCompatibilityMatrix>()
  private val discoveredById = ConcurrentHashMap<String, DiscoveredDevice>()

  fun recordReport(report: ConnectionDiagnosticReport, matrix: DeviceCompatibilityMatrix? = null) {
    _latestReport.value = report
    val host = report.deviceInfo.ipAddress
    if (host.isNotBlank() && host != "Not Entered") {
      reportsByHost[host] = report
    }
    if (matrix != null) {
      matricesByDeviceId[matrix.deviceId] = matrix
    }
  }

  fun recordDiscoveredDevices(devices: List<DiscoveredDevice>) {
    devices.forEach { d -> discoveredById[d.id] = d }
  }

  fun getDiscoveredDevice(deviceId: String): DiscoveredDevice? = discoveredById[deviceId]

  fun getReportForHost(host: String?): ConnectionDiagnosticReport? =
    if (host.isNullOrBlank()) _latestReport.value else reportsByHost[host] ?: _latestReport.value

  fun getMatrixForDevice(deviceId: String): DeviceCompatibilityMatrix? = matricesByDeviceId[deviceId]
}
