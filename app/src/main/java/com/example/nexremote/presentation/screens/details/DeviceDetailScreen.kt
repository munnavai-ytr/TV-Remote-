package com.example.nexremote.presentation.screens.details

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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexremote.domain.model.CapabilitySupportState
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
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
fun DeviceDetailScreen(
  onBackClick: () -> Unit,
  onPairDevice: (TvDevice) -> Unit,
  onOpenDiagnostics: (host: String?, name: String?, deviceId: String?) -> Unit,
  onNavigateToRemote: () -> Unit = {},
  onOpenDiagnosticsWithProtocol: (host: String?, name: String?, deviceId: String?, protocol: ProtocolType?) -> Unit = { h, n, id, _ ->
    onOpenDiagnostics(h, n, id)
  },
  modifier: Modifier = Modifier,
  viewModel: DeviceDetailViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val matrix = state.matrix

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NexRemoteTopBar(
      title = state.deviceName.ifBlank { "Device Details" },
      subtitle = state.hostAddress.ifBlank { "No IP" },
      onBackClick = onBackClick,
    )

    LazyColumn(
      modifier = Modifier.widthIn(max = 640.dp).fillMaxSize().testTag("device_detail_lazy_list"),
      contentPadding = PaddingValues(horizontal = NexSpacing.lg, vertical = NexSpacing.md),
      verticalArrangement = Arrangement.spacedBy(NexSpacing.lg),
    ) {
      // Identity & Verification Summary
      item {
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = matrix?.overallStatusLabel ?: "Checking Compatibility...",
              style = MaterialTheme.typography.titleMedium,
              color =
                if (state.canPairOrConnect) EmeraldOnline
                else AmberSignal,
              modifier = Modifier.weight(1f),
            )
            if (state.isChecking) {
              CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
          }
          Spacer(modifier = Modifier.height(NexSpacing.sm))
          DetailMetaRow("IP Address", state.hostAddress.ifBlank { "Unknown" })
          DetailMetaRow("Manufacturer", state.manufacturer ?: "Unknown")
          DetailMetaRow("Model", state.model ?: "Unknown")
          DetailMetaRow("OS Label", state.osLabel ?: "Unknown")
          Spacer(modifier = Modifier.height(NexSpacing.sm))
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            state.discoveryMethods.forEach { method ->
              Surface(
                shape = MaterialTheme.shapes.extraSmall,
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, HairlineBorder),
              ) {
                Text(
                  text = method,
                  style = MaterialTheme.typography.labelSmall,
                  modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
              }
            }
          }
          Spacer(modifier = Modifier.height(NexSpacing.md))
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
          ) {
            val isAdbDevice =
              state.savedDevice?.protocol == ProtocolType.ADB_NETWORK ||
                state.discoveredDevice?.protocolHint == ProtocolType.ADB_NETWORK
            Button(
              onClick = {
                val target = viewModel.buildOrSaveTargetDevice()
                if (target.protocol == ProtocolType.ADB_NETWORK) {
                  viewModel.connectDirectDevice(target, onNavigateToRemote)
                } else {
                  onPairDevice(target)
                }
              },
              enabled = state.hostAddress.isNotBlank(),
              modifier = Modifier.weight(1f).testTag("device_detail_connect_button"),
            ) {
              Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                when {
                  isAdbDevice -> "Connect"
                  state.savedDevice?.isPaired == true -> "Reconnect / Pair"
                  else -> "Pair & Connect"
                }
              )
            }
            OutlinedButton(
              onClick = { viewModel.runCompatibilityCheck() },
              enabled = !state.isChecking,
              border = BorderStroke(1.dp, HairlineBorder),
              modifier = Modifier.testTag("device_detail_recheck_button"),
            ) {
              Icon(Icons.Rounded.Refresh, contentDescription = "Re-check compatibility", modifier = Modifier.size(18.dp))
            }
          }
        }
      }

      // Tested Endpoints
      if (state.testedEndpoints.isNotEmpty()) {
        item {
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("device_detail_endpoints_card")) {
            Text(
              text = "TESTED ENDPOINTS & PORTS",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(NexSpacing.sm))
            state.testedEndpoints.forEach { ep ->
              val epColor =
                when (ep.status) {
                  EndpointCheckStatus.OPEN_TLS_VERIFIED,
                  EndpointCheckStatus.OPEN_HTTP_VERIFIED,
                  EndpointCheckStatus.OPEN_TCP_ONLY -> EmeraldOnline
                  EndpointCheckStatus.NOT_TESTED -> MutedTertiary
                  else -> CoralDanger
                }
              Column(modifier = Modifier.padding(vertical = 4.dp)) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Text(ep.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                  Text(
                    text =
                      buildString {
                        append(ep.status.name)
                        ep.latencyMs?.let { append(" · ${it}ms") }
                      },
                    style = NexMonoTextStyle,
                    color = epColor,
                  )
                }
                Text(
                  text = ep.detail,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }
      }

      // Full Compatibility Matrix
      if (matrix != null) {
        item {
          Text(
            text = "COMPATIBILITY MATRIX",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        items(matrix.entries, key = { it.category.name }) { entry ->
          val (icon, tint) =
            when (entry.state) {
              CapabilitySupportState.SUPPORTED -> Icons.Rounded.CheckCircle to EmeraldOnline
              CapabilitySupportState.UNSUPPORTED -> Icons.Rounded.Close to CoralDanger
              CapabilitySupportState.UNKNOWN -> Icons.AutoMirrored.Rounded.HelpOutline to AmberSignal
              CapabilitySupportState.NOT_TESTED -> Icons.AutoMirrored.Rounded.HelpOutline to MutedTertiary
            }
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(icon, contentDescription = entry.state.label, tint = tint, modifier = Modifier.size(20.dp))
              Column(modifier = Modifier.weight(1f)) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                  Text(
                    text = entry.category.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                  )
                  Text(
                    text = entry.state.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = tint,
                  )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                  text = entry.evidence,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        }

        // Pairing instructions & limitations
        item {
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Text(
              text = "REQUIREMENTS & LIMITATIONS",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = matrix.pairingInstructions,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
            if (matrix.knownLimitations.isNotEmpty()) {
              Spacer(modifier = Modifier.height(8.dp))
              matrix.knownLimitations.forEach { limitation ->
                Text(
                  text = "• $limitation",
                  style = MaterialTheme.typography.bodySmall,
                  color = AmberSignal,
                )
              }
            }
          }
        }
      }

      // Developer Diagnostics Drilldown
      item {
        OutlinedButton(
          onClick = {
            val proto = state.savedDevice?.protocol ?: state.discoveredDevice?.protocolHint
            onOpenDiagnosticsWithProtocol(
              state.hostAddress.ifBlank { null },
              state.deviceName,
              state.deviceId,
              proto,
            )
          },
          border = BorderStroke(1.dp, HairlineBorder),
          modifier = Modifier.fillMaxWidth().testTag("device_detail_diagnostics_button"),
        ) {
          Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text("Open Developer Diagnostics (Dev Source)")
        }
      }
    }
  }
}

@Composable
private fun DetailMetaRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
      text = value,
      style = NexMonoTextStyle,
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}
