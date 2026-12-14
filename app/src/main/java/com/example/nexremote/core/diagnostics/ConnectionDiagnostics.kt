package com.example.nexremote.core.diagnostics

import com.example.nexremote.domain.model.DeviceCompatibilityMatrix
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.EndpointProbeRecord
import com.example.nexremote.domain.model.ProtocolType
import kotlinx.serialization.Serializable

@Serializable
enum class DiagnosticStepStatus(val badge: String) {
  PASS("PASS"),
  FAIL("FAIL"),
  NOT_RUN("NOT RUN"),
  UNKNOWN("UNKNOWN"),
}

@Serializable
enum class DiagnosticFailureCase(val code: String, val title: String) {
  COMPATIBLE_READY("READY", "Compatible Device Verified"),
  CASE_A_PERMISSION_DENIED("CASE_A", "Local Network Permission Missing or Denied"),
  CASE_B_NO_WIFI_OR_LAN("CASE_B", "Phone Not Connected to Wi-Fi / LAN"),
  CASE_C_UNREACHABLE_OFFLINE("CASE_C", "Target Unreachable or IP Mismatch"),
  CASE_D_NO_ATV_V2_SERVICE("CASE_D", "Reachable Device Without Android TV Remote v2"),
  CASE_E_PROTOCOL_MISMATCH_OR_TLS_REJECTED(
    "CASE_E",
    "Port Open But Protocol Handshake or TLS Failed",
  ),
  CASE_F_CROSS_SUBNET("CASE_F", "Different Subnet / VLAN / Client Isolation"),
  CASE_G_MULTICAST_BLOCKED("CASE_G", "Broadcast / mDNS Blocked on Router or AP"),
  CASE_H_DEVICE_IN_STANDBY("CASE_H", "TV in Standby / Deep Sleep Mode"),
  CASE_ADB_PORT_CLOSED("ADB_CLOSED", "ADB Port 5555 Closed on Box"),
  CASE_ADB_AUTH_REQUIRED("ADB_AUTH", "ADB USB Debugging Authorization Required"),
}

@Serializable
data class DiagnosticDeviceInfo(
  val deviceName: String,
  val manufacturer: String,
  val model: String,
  val osLabel: String,
  val ipAddress: String,
  val controlPort: Int?,
  val pairingPort: Int?,
  val protocolExpected: String,
  val protocolDetected: String,
  val discoveryMethods: List<String>,
  val macAddress: String = "Unavailable (Android privacy restricted)",
)

@Serializable
data class DiagnosticTestItem(
  val group: String,
  val name: String,
  val status: DiagnosticStepStatus,
  val detail: String,
  val responseTimeMs: Long? = null,
  val errorCode: String? = null,
  val timestampIso: String,
)

@Serializable
data class DiagnosticTraceStep(
  val order: Int,
  val stepName: String,
  val status: DiagnosticStepStatus,
  val detail: String,
  val latencyMs: Long? = null,
)

@Serializable
data class SafeErrorDetails(
  val exceptionClass: String? = null,
  val safeMessage: String,
  val protocolStage: String,
  val endpointPort: Int? = null,
  val appVersion: String,
  val androidApiLevel: Int,
)

@Serializable
data class ConnectionDiagnosticReport(
  val reportId: String,
  val generatedAtIso: String,
  val failureCase: DiagnosticFailureCase,
  val isCompatible: Boolean,
  val plainSummary: String,
  val suggestedActions: List<String>,
  val phoneWifiConnected: Boolean,
  val phoneIp: String?,
  val phoneSubnetCidr: String?,
  val permissionStatus: String,
  val deviceInfo: DiagnosticDeviceInfo,
  val networkTests: List<DiagnosticTestItem>,
  val protocolTests: List<DiagnosticTestItem>,
  val endpointProbes: List<EndpointProbeRecord>,
  val traceSteps: List<DiagnosticTraceStep>,
  val errorDetails: SafeErrorDetails,
)

data class DiagnosticRequest(
  val targetHost: String,
  val targetName: String? = null,
  val preferredDeviceType: DeviceType? = null,
  val controlPortOverride: Int? = null,
  val pairingPortOverride: Int? = null,
  val discoveryMethodsUsed: Set<String> = emptySet(),
  val mdnsObserved: Boolean = false,
  val ssdpObserved: Boolean = false,
  val locationUrl: String? = null,
  val knownManufacturer: String? = null,
  val knownModel: String? = null,
  val knownOsLabel: String? = null,
  val knownMacAddress: String? = null,
  val deviceId: String? = null,
  val expectedProtocol: ProtocolType? = null,
)

data class DiagnosticRunBundle(
  val report: ConnectionDiagnosticReport,
  val compatibilityMatrix: DeviceCompatibilityMatrix,
)

interface ConnectionDiagnosticProvider {
  suspend fun runDiagnostics(request: DiagnosticRequest): DiagnosticRunBundle
}

interface DiagnosticReportExporter {
  fun toReadableText(report: ConnectionDiagnosticReport): String

  fun toJson(report: ConnectionDiagnosticReport): String
}
