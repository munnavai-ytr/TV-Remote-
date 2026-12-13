package com.example.nexremote.presentation.screens.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticReport
import com.example.nexremote.core.diagnostics.DiagnosticStepStatus
import com.example.nexremote.presentation.components.HairlineSurfaceCard
import com.example.nexremote.presentation.components.NexRemoteTopBar
import com.example.nexremote.presentation.theme.AmberSignal
import com.example.nexremote.presentation.theme.CoralDanger
import com.example.nexremote.presentation.theme.EmeraldOnline
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.MutedTertiary
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeveloperDiagnosticsScreen(
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: DeveloperDiagnosticsViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  var showRawJson by remember { mutableStateOf(false) }

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NexRemoteTopBar(
      title = "Developer Diagnostics",
      subtitle = "Dev Source · Network & Protocol Trace",
      onBackClick = onBackClick,
    )

    LazyColumn(
      modifier = Modifier.widthIn(max = 680.dp).fillMaxSize().testTag("diagnostics_lazy_list"),
      contentPadding = PaddingValues(horizontal = NexSpacing.lg, vertical = NexSpacing.md),
      verticalArrangement = Arrangement.spacedBy(NexSpacing.lg),
    ) {
      // Target IP + Re-run toolbar
      item {
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Text(
            text = "DIAGNOSTIC TARGET",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Spacer(modifier = Modifier.height(NexSpacing.sm))
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
          ) {
            OutlinedTextField(
              value = state.targetHostInput,
              onValueChange = { viewModel.updateTargetHost(it) },
              enabled = !state.isRunning,
              label = { Text("Target IP / Hostname") },
              placeholder = { Text("192.168.1.50") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
              modifier = Modifier.weight(1f).testTag("diagnostics_host_input"),
            )
            Button(
              onClick = { viewModel.runDiagnostics() },
              enabled = !state.isRunning,
              modifier = Modifier.testTag("diagnostics_rerun_button"),
            ) {
              if (state.isRunning) {
                CircularProgressIndicator(
                  modifier = Modifier.size(16.dp),
                  strokeWidth = 2.dp,
                  color = MaterialTheme.colorScheme.onPrimary,
                )
              } else {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Re-run")
              }
            }
          }

          if (state.report != null) {
            Spacer(modifier = Modifier.height(NexSpacing.md))
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
              verticalArrangement = Arrangement.spacedBy(NexSpacing.sm),
            ) {
              OutlinedButton(
                onClick = {
                  copyToClipboard(context, "NEXREMOTE Diagnostic Report", state.exportedText)
                  viewModel.setActionNotice("Copied plain-text diagnostic report to clipboard.")
                },
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.testTag("diagnostics_copy_button"),
              ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copy Report")
              }

              OutlinedButton(
                onClick = {
                  showRawJson = !showRawJson
                  copyToClipboard(context, "NEXREMOTE Diagnostic JSON", state.exportedJson)
                  viewModel.setActionNotice("Sanitized JSON exported and copied to clipboard.")
                },
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.testTag("diagnostics_export_json_button"),
              ) {
                Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Export JSON")
              }

              OutlinedButton(
                onClick = {
                  shareDiagnosticText(
                    context = context,
                    subject = "NEXREMOTE Diagnostics · ${state.report?.deviceInfo?.ipAddress ?: "LAN"}",
                    body = state.exportedText,
                  )
                },
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.testTag("diagnostics_share_button"),
              ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Share Report")
              }
            }
          }

          if (!state.actionNotice.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(NexSpacing.sm))
            Text(
              text = state.actionNotice!!,
              style = MaterialTheme.typography.bodySmall,
              color = EmeraldOnline,
              modifier = Modifier.testTag("diagnostics_action_notice"),
            )
          }
        }
      }

      val report = state.report
      if (report != null) {
        // Classification Banner
        item {
          DiagnosticSummaryCard(report = report)
        }

        // Section A: Device Information
        item {
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("diagnostics_section_device")) {
            SectionTitle("SECTION A · DEVICE INFORMATION")
            DiagRow("Device Name", report.deviceInfo.deviceName)
            DiagRow("Manufacturer", report.deviceInfo.manufacturer)
            DiagRow("Model", report.deviceInfo.model)
            DiagRow("OS Label", report.deviceInfo.osLabel)
            DiagRow("IP Address", report.deviceInfo.ipAddress)
            DiagRow(
              "Ports (Pairing / Control)",
              "${report.deviceInfo.pairingPort ?: "-"} / ${report.deviceInfo.controlPort ?: "-"}",
            )
            DiagRow("Expected Protocol", report.deviceInfo.protocolExpected)
            DiagRow("Detected Protocol", report.deviceInfo.protocolDetected)
            DiagRow("Discovery Methods", report.deviceInfo.discoveryMethods.joinToString())
            DiagRow("MAC Address", report.deviceInfo.macAddress)
          }
        }

        // Section B: Network Tests
        item {
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("diagnostics_section_network")) {
            SectionTitle("SECTION B · NETWORK TESTS")
            report.networkTests.forEach { test ->
              DiagnosticItemRow(
                badge = test.status.badge,
                status = test.status,
                title = test.name,
                detail = test.detail,
                latencyMs = test.responseTimeMs,
              )
            }
          }
        }

        // Section C: Protocol & Endpoint Tests
        item {
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("diagnostics_section_protocol")) {
            SectionTitle("SECTION C · PROTOCOL TESTS")
            report.protocolTests.forEach { test ->
              DiagnosticItemRow(
                badge = test.status.badge,
                status = test.status,
                title = test.name,
                detail = test.detail,
                latencyMs = test.responseTimeMs,
              )
            }
          }
        }

        // Section D: Connection Trace
        item {
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("diagnostics_section_trace")) {
            SectionTitle("SECTION D · CONNECTION TRACE")
            report.traceSteps.forEach { step ->
              DiagnosticItemRow(
                badge = step.status.badge,
                status = step.status,
                title = "${step.order}. ${step.stepName}",
                detail = step.detail,
                latencyMs = step.latencyMs,
              )
            }
          }
        }

        // Section E & F: Safe Error Details & App Build Info
        item {
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("diagnostics_section_errors")) {
            SectionTitle("SECTION E & F · SAFE ERROR & BUILD DETAILS")
            DiagRow("Report ID", report.reportId)
            DiagRow("Timestamp (UTC)", report.generatedAtIso)
            DiagRow("Protocol Stage", report.errorDetails.protocolStage)
            DiagRow("Exception Class", report.errorDetails.exceptionClass ?: "None")
            DiagRow("Endpoint Port", report.errorDetails.endpointPort?.toString() ?: "N/A")
            DiagRow("App Version", report.errorDetails.appVersion)
            DiagRow("Android API", report.errorDetails.androidApiLevel.toString())
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = report.errorDetails.safeMessage,
              style = NexMonoTextStyle,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        // Raw Sanitized JSON Preview (toggled when user clicks Export JSON)
        item {
          AnimatedVisibility(visible = showRawJson) {
            HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("diagnostics_json_preview")) {
              SectionTitle("SANITIZED JSON EXPORT (NO SECRETS / NO TOKENS)")
              Text(
                text = state.exportedJson,
                style = NexMonoTextStyle,
                color = MaterialTheme.colorScheme.primary,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun DiagnosticSummaryCard(report: ConnectionDiagnosticReport) {
  val accent = if (report.isCompatible) EmeraldOnline else CoralDanger
  HairlineSurfaceCard(
    modifier = Modifier.fillMaxWidth().testTag("diagnostics_classification_card"),
    borderColor = accent.copy(alpha = 0.6f),
  ) {
    Text(
      text = "${report.failureCase.code} · ${report.failureCase.title}",
      style = MaterialTheme.typography.titleMedium,
      color = accent,
    )
    Spacer(modifier = Modifier.height(6.dp))
    Text(
      text = report.plainSummary,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurface,
    )
    if (report.suggestedActions.isNotEmpty()) {
      Spacer(modifier = Modifier.height(8.dp))
      report.suggestedActions.forEach { tip ->
        Text(
          text = "• $tip",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun SectionTitle(title: String) {
  Text(
    text = title,
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(bottom = 8.dp),
  )
}

@Composable
private fun DiagRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(end = 12.dp),
    )
    Text(
      text = value,
      style = NexMonoTextStyle,
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}

@Composable
private fun DiagnosticItemRow(
  badge: String,
  status: DiagnosticStepStatus,
  title: String,
  detail: String,
  latencyMs: Long?,
) {
  val badgeColor =
    when (status) {
      DiagnosticStepStatus.PASS -> EmeraldOnline
      DiagnosticStepStatus.FAIL -> CoralDanger
      DiagnosticStepStatus.UNKNOWN -> AmberSignal
      DiagnosticStepStatus.NOT_RUN -> MutedTertiary
    }
  Column(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.weight(1f),
      ) {
        Surface(
          shape = MaterialTheme.shapes.extraSmall,
          color = badgeColor.copy(alpha = 0.16f),
          border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.6f)),
        ) {
          Text(
            text = badge,
            style = NexMonoTextStyle,
            color = badgeColor,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
          )
        }
        Text(
          text = title,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }
      if (latencyMs != null) {
        Text(
          text = "${latencyMs}ms",
          style = NexMonoTextStyle,
          color = MaterialTheme.colorScheme.primary,
        )
      }
    }
    Spacer(modifier = Modifier.height(2.dp))
    Text(
      text = detail,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
  runCatching {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
  }
}

private fun shareDiagnosticText(context: Context, subject: String, body: String) {
  runCatching {
    val sendIntent =
      Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, body)
      }
    val chooser = Intent.createChooser(sendIntent, "Share Developer Diagnostics")
    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
  }
}
