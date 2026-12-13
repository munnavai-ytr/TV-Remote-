package com.example.nexremote.core.diagnostics

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Singleton
class JsonDiagnosticReportExporter @Inject constructor() : DiagnosticReportExporter {
  private val prettyJson = Json {
    prettyPrint = true
    encodeDefaults = true
  }

  override fun toReadableText(report: ConnectionDiagnosticReport): String =
    redactSecrets(
      buildString {
        appendLine("NEXREMOTE DEVELOPER DIAGNOSTIC REPORT (DEV SOURCE)")
        appendLine("Report ID: ${report.reportId}")
        appendLine("Generated (UTC): ${report.generatedAtIso}")
        appendLine("Classification: ${report.failureCase.code} — ${report.failureCase.title}")
        appendLine("Compatible: ${if (report.isCompatible) "YES" else "NO"}")
        appendLine()
        appendLine("=== SUMMARY ===")
        appendLine(report.plainSummary)
        if (report.suggestedActions.isNotEmpty()) {
          appendLine("Suggested Next Steps:")
          report.suggestedActions.forEach { appendLine("  - $it") }
        }
        appendLine()
        appendLine("=== DEVICE & NETWORK INFO ===")
        appendLine("Phone Wi-Fi / LAN: ${if (report.phoneWifiConnected) "Connected" else "Unavailable"}")
        appendLine("Phone IP: ${report.phoneIp ?: "Unknown"} (${report.phoneSubnetCidr ?: "Unknown subnet"})")
        appendLine("Local Network Permission: ${report.permissionStatus}")
        appendLine("Target Name: ${report.deviceInfo.deviceName}")
        appendLine("Manufacturer / Model: ${report.deviceInfo.manufacturer} / ${report.deviceInfo.model}")
        appendLine("OS Label: ${report.deviceInfo.osLabel}")
        appendLine("Target IP: ${report.deviceInfo.ipAddress}")
        appendLine("Ports (Pairing / Control): ${report.deviceInfo.pairingPort ?: "-"} / ${report.deviceInfo.controlPort ?: "-"}")
        appendLine("Expected Protocol: ${report.deviceInfo.protocolExpected}")
        appendLine("Detected Protocol: ${report.deviceInfo.protocolDetected}")
        appendLine("Discovery Methods: ${report.deviceInfo.discoveryMethods.joinToString()}")
        appendLine("MAC Address: ${report.deviceInfo.macAddress}")
        appendLine()
        appendLine("=== NETWORK TESTS ===")
        report.networkTests.forEach { t ->
          appendLine("[${t.status.badge}] ${t.name}: ${t.detail}")
        }
        appendLine()
        appendLine("=== PROTOCOL & ENDPOINT TESTS ===")
        report.protocolTests.forEach { t ->
          val latency = t.responseTimeMs?.let { " (${it}ms)" }.orEmpty()
          appendLine("[${t.status.badge}] ${t.name}$latency: ${t.detail}")
        }
        appendLine()
        appendLine("=== CONNECTION TRACE ===")
        report.traceSteps.forEach { step ->
          val latency = step.latencyMs?.let { " (${it}ms)" }.orEmpty()
          appendLine("${step.order}. [${step.status.badge}] ${step.stepName}$latency — ${step.detail}")
        }
        appendLine()
        appendLine("=== ERROR DETAILS (SAFE) ===")
        appendLine("Stage: ${report.errorDetails.protocolStage}")
        appendLine("Exception: ${report.errorDetails.exceptionClass ?: "None"}")
        appendLine("Endpoint Port: ${report.errorDetails.endpointPort ?: "N/A"}")
        appendLine("Message: ${report.errorDetails.safeMessage}")
        appendLine("App Version: ${report.errorDetails.appVersion} | Android API: ${report.errorDetails.androidApiLevel}")
      }
    )

  override fun toJson(report: ConnectionDiagnosticReport): String =
    redactSecrets(prettyJson.encodeToString(report))

  companion object {
    private val tokenPattern =
      Regex("""(?i)(token|password|secret|private[_-]?key|certificate)\s*[:=]\s*["']?[^\s,"'}]+""")
    private val pemPattern =
      Regex("""-----BEGIN [A-Z ]+-----[\s\S]*?-----END [A-Z ]+-----""")

    fun redactSecrets(input: String): String =
      input
        .replace(pemPattern, "[REDACTED_PEM]")
        .replace(tokenPattern) { match ->
          val key = match.groupValues.getOrElse(1) { "secret" }
          "$key=[REDACTED]"
        }
  }
}
