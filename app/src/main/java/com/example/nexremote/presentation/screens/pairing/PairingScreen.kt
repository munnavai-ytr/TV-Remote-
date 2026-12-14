package com.example.nexremote.presentation.screens.pairing

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.presentation.components.HairlineSurfaceCard
import com.example.nexremote.presentation.components.NexRemoteTopBar
import com.example.nexremote.presentation.theme.AmberSignal
import com.example.nexremote.presentation.theme.CoralDanger
import com.example.nexremote.presentation.theme.EmeraldOnline
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing

@Composable
fun PairingScreen(
  onBackClick: () -> Unit,
  onPairingFinished: () -> Unit,
  onOpenDiagnostics: (host: String?, name: String?, deviceId: String?) -> Unit = { _, _, _ -> },
  modifier: Modifier = Modifier,
  viewModel: PairingViewModel = hiltViewModel(),
) {
  val pairingState by viewModel.pairingState.collectAsStateWithLifecycle()
  val device = viewModel.targetDevice
  var pinInput by remember { mutableStateOf("") }

  LaunchedEffect(pairingState, device.protocol) {
    if (device.protocol == ProtocolType.ADB_NETWORK && pairingState is PairingState.Connected) {
      onPairingFinished()
    }
  }

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NexRemoteTopBar(
      title = "Device Pairing",
      subtitle = "${device.ipAddress ?: "No IP"}:${device.port}",
      onBackClick = {
        viewModel.cancelPairing()
        onBackClick()
      },
    )

    Column(
      modifier =
        Modifier
          .widthIn(max = 600.dp)
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(NexSpacing.lg),
      verticalArrangement = Arrangement.spacedBy(NexSpacing.lg),
    ) {
      HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Text(
          text = device.name,
          style = MaterialTheme.typography.titleLarge,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = "${device.brand.displayName} · ${device.deviceType.displayName}",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
          text = "Driver: ${device.protocol.displayName}",
          style = NexMonoTextStyle,
          color = MaterialTheme.colorScheme.primary,
        )
      }

      HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("pairing_state_card")) {
        when (val state = pairingState) {
          PairingState.Idle,
          is PairingState.DeviceFound -> {
            Icon(
              imageVector = Icons.Rounded.Tv,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(32.dp),
            )
            Spacer(modifier = Modifier.height(NexSpacing.md))
            Text("Device Found", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(NexSpacing.xs))
            Text(
              text =
                "NEXREMOTE will verify reachability on your LAN and initiate the ${device.protocol.displayName} handshake.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(NexSpacing.lg))
            Button(
              onClick = { viewModel.startPairing() },
              modifier = Modifier.fillMaxWidth().testTag("start_pairing_button"),
            ) {
              Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(NexSpacing.sm))
              Text("Begin Pairing Handshake")
            }
          }

          is PairingState.PairingRequired -> {
            Text("Pairing Required", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(NexSpacing.xs))
            Text(
              text = state.methodDescription,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(NexSpacing.lg))
            Button(
              onClick = { viewModel.startPairing() },
              modifier = Modifier.fillMaxWidth().testTag("pairing_required_start_button"),
            ) {
              Text("Start Authentication")
            }
          }

          is PairingState.WaitingForTvApproval -> {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(NexSpacing.md),
            ) {
              CircularProgressIndicator(
                modifier = Modifier.size(26.dp),
                strokeWidth = 2.5.dp,
                color = AmberSignal,
              )
              Text("Waiting for TV Approval", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(modifier = Modifier.height(NexSpacing.sm))
            Text(
              text = state.instructions,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(NexSpacing.lg))
            OutlinedButton(
              onClick = { viewModel.confirmTvApproval() },
              border = BorderStroke(1.dp, HairlineBorder),
              modifier = Modifier.fillMaxWidth().testTag("confirm_tv_approval_button"),
            ) {
              Text("I Approved on TV")
            }
          }

          is PairingState.PinRequired -> {
            Icon(
              imageVector = Icons.Rounded.Pin,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(32.dp),
            )
            Spacer(modifier = Modifier.height(NexSpacing.md))
            Text("Enter TV Pairing PIN", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(NexSpacing.xs))
            Text(
              text = state.prompt,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(NexSpacing.md))
            OutlinedTextField(
              value = pinInput,
              onValueChange = { raw ->
                pinInput = raw.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }.take(6)
              },
              label = { Text("6-Character Hex Code") },
              placeholder = { Text("A1B2C3") },
              supportingText = { Text("Matches the 6-character code shown on the TV screen") },
              singleLine = true,
              keyboardOptions =
                KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
              modifier = Modifier.fillMaxWidth().testTag("pairing_pin_input"),
            )
            Spacer(modifier = Modifier.height(NexSpacing.md))
            Button(
              onClick = { viewModel.submitPin(pinInput) },
              enabled = pinInput.length == 6,
              modifier = Modifier.fillMaxWidth().testTag("submit_pin_button"),
            ) {
              Text("Verify & Pair")
            }
          }

          is PairingState.Authenticating -> {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(NexSpacing.md),
            ) {
              CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
              Text(
                text =
                  if (device.protocol == ProtocolType.ADB_NETWORK) {
                    "Connecting via ADB (Wi-Fi)..."
                  } else {
                    "Performing TLS handshake with TV..."
                  },
                style = MaterialTheme.typography.titleMedium,
              )
            }
          }

          is PairingState.Connected -> {
            Icon(
              imageVector = Icons.Rounded.CheckCircle,
              contentDescription = null,
              tint = EmeraldOnline,
              modifier = Modifier.size(36.dp),
            )
            Spacer(modifier = Modifier.height(NexSpacing.md))
            Text("Connected & Paired", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(NexSpacing.lg))
            Button(
              onClick = onPairingFinished,
              modifier = Modifier.fillMaxWidth().testTag("pairing_done_button"),
            ) {
              Text("Open Remote")
            }
          }

          is PairingState.Failed -> {
            Icon(
              imageVector = Icons.Rounded.ErrorOutline,
              contentDescription = null,
              tint = CoralDanger,
              modifier = Modifier.size(32.dp),
            )
            Spacer(modifier = Modifier.height(NexSpacing.md))
            Text("Pairing Not Completed", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(NexSpacing.xs))
            Text(
              text = state.reason,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(NexSpacing.lg))
            if (state.recoverable) {
              Row(horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm)) {
                OutlinedButton(
                  onClick = { viewModel.startPairing() },
                  border = BorderStroke(1.dp, HairlineBorder),
                  modifier = Modifier.weight(1f).testTag("retry_pairing_button"),
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Retry")
                }
                OutlinedButton(
                  onClick = onBackClick,
                  border = BorderStroke(1.dp, HairlineBorder),
                  modifier = Modifier.weight(1f),
                ) {
                  Text("Close")
                }
              }
              Spacer(modifier = Modifier.height(NexSpacing.sm))
            }
            OutlinedButton(
              onClick = { onOpenDiagnostics(device.ipAddress, device.name, device.id) },
              border = BorderStroke(1.dp, HairlineBorder),
              modifier = Modifier.fillMaxWidth().testTag("pairing_diagnostics_button"),
            ) {
              Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Developer Diagnostics")
            }
          }

          is PairingState.RetryRequired -> {
            Icon(
              imageVector = Icons.Rounded.ErrorOutline,
              contentDescription = null,
              tint = AmberSignal,
              modifier = Modifier.size(32.dp),
            )
            Spacer(modifier = Modifier.height(NexSpacing.md))
            Text("Retry Required", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(NexSpacing.xs))
            Text(
              text = state.reason,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(NexSpacing.lg))
            Button(
              onClick = { viewModel.startPairing() },
              modifier = Modifier.fillMaxWidth().testTag("retry_required_button"),
            ) {
              Text("Retry Handshake")
            }
            Spacer(modifier = Modifier.height(NexSpacing.sm))
            OutlinedButton(
              onClick = { onOpenDiagnostics(device.ipAddress, device.name, device.id) },
              border = BorderStroke(1.dp, HairlineBorder),
              modifier = Modifier.fillMaxWidth().testTag("pairing_retry_diagnostics_button"),
            ) {
              Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Developer Diagnostics")
            }
          }
        }
      }
    }
  }
}
