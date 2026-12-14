package com.example.nexremote.presentation.screens.devices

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.TvOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.presentation.components.DeviceCard
import com.example.nexremote.presentation.components.EmptyStatePanel
import com.example.nexremote.presentation.components.HairlineSurfaceCard
import com.example.nexremote.presentation.components.ManualIpDialog
import com.example.nexremote.presentation.components.NexRemoteTopBar
import com.example.nexremote.presentation.components.SectionHeader
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevicesScreen(
  onPairDevice: (TvDevice) -> Unit,
  onInspectDevice: (TvDevice) -> Unit = {},
  onOpenDiagnostics: (host: String?, name: String?, deviceId: String?) -> Unit = { _, _, _ -> },
  onNavigateToRemote: () -> Unit = {},
  onOpenDiagnosticsWithProtocol: (host: String?, name: String?, deviceId: String?, protocol: ProtocolType?) -> Unit = { h, n, id, _ ->
    onOpenDiagnostics(h, n, id)
  },
  modifier: Modifier = Modifier,
  viewModel: DevicesViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var renameTarget by remember { mutableStateOf<TvDevice?>(null) }
  var forgetTarget by remember { mutableStateOf<TvDevice?>(null) }
  var showManualDialog by remember { mutableStateOf(false) }
  var showWaltonDialog by remember { mutableStateOf(false) }
  var showIrProfileDialog by remember { mutableStateOf(false) }

  val connectedId = (state.activeConnection as? ConnectionState.Connected)?.device?.id
  val boxCandidates =
    state.devices.filter {
      it.deviceType == DeviceType.ANDROID_TV_BOX ||
        it.deviceType == DeviceType.WALTON_TV_WITH_BOX ||
        it.deviceType == DeviceType.ANDROID_TV
    }

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NexRemoteTopBar(
      title = "Saved Devices",
      subtitle = "${state.devices.size} configured",
      trailingContent = {
        IconButton(
          onClick = { showManualDialog = true },
          modifier = Modifier.testTag("devices_add_button"),
        ) {
          Icon(Icons.Rounded.Add, contentDescription = "Add Device")
        }
      },
    )

    LazyColumn(
      modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
      contentPadding = PaddingValues(horizontal = NexSpacing.lg, vertical = NexSpacing.md),
      verticalArrangement = Arrangement.spacedBy(NexSpacing.lg),
    ) {
      if (state.devices.isEmpty()) {
        item {
          EmptyStatePanel(
            icon = Icons.Rounded.TvOff,
            title = "No Saved Devices",
            message =
              "Add your Android TV, Google TV, Android TV Box, Samsung Tizen TV, or Walton TV + Box setup.",
            actionLabel = "Add Device",
            onAction = { showManualDialog = true },
          )
        }
      } else {
        items(state.devices, key = { it.id }) { device ->
          val isConnected = device.id == connectedId
          DeviceCard(
            device = device,
            isConnected = isConnected,
            onPrimaryAction = {
              if (isConnected) viewModel.disconnect() else viewModel.reconnect(device)
            },
            onPairClick = {
              if (device.protocol == ProtocolType.ADB_NETWORK) {
                viewModel.connectDirectDevice(device, onNavigateToRemote)
              } else {
                onPairDevice(device)
              }
            },
            onDetailsClick = { onInspectDevice(device) },
            onRenameClick = { renameTarget = device },
            onForgetClick = { forgetTarget = device },
          )
        }
      }

      item {
        SectionHeader(
          title = "Walton TV + Android Box Setup",
          trailingLabel = if (boxCandidates.isNotEmpty()) "Group" else null,
          onTrailingClick =
            if (boxCandidates.isNotEmpty()) {
              { showWaltonDialog = true }
            } else {
              null
            },
        )
      }

      item {
        val hasIrHardware = state.irReport?.hasIrEmitter == true
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
          ) {
            Icon(
              Icons.Rounded.DesktopWindows,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = "Composite Hardware Capabilities",
              style = MaterialTheme.typography.titleMedium,
            )
          }
          Spacer(modifier = Modifier.height(NexSpacing.sm))
          Text(
            text = state.cecReport?.statusMessage ?: "HDMI-CEC status unavailable",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text = state.irAvailability?.summary ?: state.irReport?.statusMessage ?: "IR hardware status unavailable",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (hasIrHardware) {
            Spacer(modifier = Modifier.height(NexSpacing.sm))
            Row(horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm)) {
              OutlinedButton(
                onClick = { showIrProfileDialog = true },
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.weight(1f).testTag("configure_walton_ir_button"),
              ) {
                Text(
                  if (state.activeIrProfile != null) "Edit IR Profile"
                  else "Load Verified IR Profile"
                )
              }
              if (state.activeIrProfile != null) {
                TextButton(
                  onClick = { viewModel.clearVerifiedIrProfile() },
                  modifier = Modifier.testTag("clear_walton_ir_button"),
                ) {
                  Text("Clear", color = MaterialTheme.colorScheme.error)
                }
              }
            }
          }
          if (boxCandidates.isNotEmpty()) {
            Spacer(modifier = Modifier.height(NexSpacing.md))
            OutlinedButton(
              onClick = { showWaltonDialog = true },
              border = BorderStroke(1.dp, HairlineBorder),
              modifier = Modifier.fillMaxWidth().testTag("setup_walton_group_button"),
            ) {
              Text("Link Android Box & Walton TV")
            }
          }
        }
      }

      items(state.waltonGroups, key = { it.groupId }) { group ->
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(group.name, style = MaterialTheme.typography.titleMedium)
              Text(
                text = "Primary Box: ${group.primaryBoxDevice.name}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
              )
              Text(
                text =
                  "Secondary Display: ${group.secondaryTvName} (${group.preferredSecondaryTransport.label})",
                style = NexMonoTextStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            IconButton(onClick = { viewModel.deleteWaltonGroup(group.groupId) }) {
              Icon(
                Icons.Rounded.DeleteOutline,
                contentDescription = "Remove Walton group",
                tint = MaterialTheme.colorScheme.error,
              )
            }
          }
        }
      }
    }
  }

  renameTarget?.let { target ->
    var newName by remember(target.id) { mutableStateOf(target.name) }
    AlertDialog(
      onDismissRequest = { renameTarget = null },
      title = { Text("Rename Device") },
      text = {
        OutlinedTextField(
          value = newName,
          onValueChange = { newName = it },
          label = { Text("Device Name") },
          singleLine = true,
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            viewModel.renameDevice(target.id, newName)
            renameTarget = null
          }
        ) {
          Text("Rename")
        }
      },
      dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
    )
  }

  forgetTarget?.let { target ->
    AlertDialog(
      onDismissRequest = { forgetTarget = null },
      title = { Text("Forget Device?") },
      text = {
        Text("Remove ${target.name} and delete any stored Android Keystore credential reference?")
      },
      confirmButton = {
        TextButton(
          onClick = {
            viewModel.forgetDevice(target.id)
            forgetTarget = null
          }
        ) {
          Text("Forget", color = MaterialTheme.colorScheme.error)
        }
      },
      dismissButton = { TextButton(onClick = { forgetTarget = null }) { Text("Cancel") } },
    )
  }

  if (showManualDialog) {
    ManualIpDialog(
      onDismiss = { showManualDialog = false },
      lanState = state.lanState,
      onVerifySmart = { host, name, mode, portOverride ->
        viewModel.verifySmartManual(host, name, mode, portOverride)
      },
      onVerifyProtocol = { host, port, type ->
        viewModel.verifyManualEndpoint(host, port, type)
      },
      onOpenDiagnostics = { host, name ->
        showManualDialog = false
        onOpenDiagnostics(host, name, null)
      },
      onOpenDiagnosticsWithMode = { host, name, protocol, _ ->
        showManualDialog = false
        onOpenDiagnosticsWithProtocol(host, name, null, protocol)
      },
      onConfirm = { name, host, port, brand, type ->
        showManualDialog = false
        viewModel.addManualDevice(
          name = name,
          host = host,
          port = port,
          brand = brand,
          type = type,
          onConnected = onNavigateToRemote,
        )
      },
      onConfirmOutcome = { ok ->
        showManualDialog = false
        viewModel.addManualDevice(
          name = ok.resolvedName,
          host = ok.resolvedHost,
          port = ok.resolvedPort,
          brand = ok.resolvedBrand,
          type = ok.resolvedType,
          protocolOverride = ok.resolvedProtocol,
          onConnected = onNavigateToRemote,
        )
      },
    )
  }

  if (showWaltonDialog && boxCandidates.isNotEmpty()) {
    var groupName by remember { mutableStateOf("Walton Living Room Setup") }
    var tvName by remember { mutableStateOf("Walton TV") }
    var tvModel by remember { mutableStateOf("Standard HDMI Display") }
    var selectedBox by remember { mutableStateOf(boxCandidates.first()) }
    var preferIr by remember { mutableStateOf(state.irReport?.hasIrEmitter == true) }

    AlertDialog(
      onDismissRequest = { showWaltonDialog = false },
      title = { Text("Walton Composite Setup") },
      text = {
        Column(
          modifier = Modifier.verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(NexSpacing.sm),
        ) {
          Text(
            "Primary Target: ${selectedBox.name} (${selectedBox.ipAddress ?: "No IP"})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
          )
          if (boxCandidates.size > 1) {
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
              verticalArrangement = Arrangement.spacedBy(NexSpacing.xs),
            ) {
              boxCandidates.forEach { candidate ->
                FilterChip(
                  selected = selectedBox.id == candidate.id,
                  onClick = { selectedBox = candidate },
                  label = { Text(candidate.name) },
                )
              }
            }
          }
          OutlinedTextField(
            value = groupName,
            onValueChange = { groupName = it },
            label = { Text("Group Name") },
            singleLine = true,
          )
          OutlinedTextField(
            value = tvName,
            onValueChange = { tvName = it },
            label = { Text("Secondary Walton TV Name") },
            singleLine = true,
          )
          OutlinedTextField(
            value = tvModel,
            onValueChange = { tvModel = it },
            label = { Text("Walton TV Model") },
            singleLine = true,
          )
          Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
              checked = preferIr,
              enabled = state.irReport?.hasIrEmitter == true,
              onCheckedChange = { preferIr = it },
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
              text =
                if (state.irReport?.hasIrEmitter == true) "Use IR blaster for TV power"
                else "Phone IR blaster unavailable",
              style = MaterialTheme.typography.bodySmall,
            )
          }
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            viewModel.saveWaltonCompositeGroup(
              groupName = groupName,
              primaryBoxDeviceId = selectedBox.id,
              secondaryTvName = tvName,
              secondaryTvModel = tvModel,
              preferIr = preferIr,
            )
            showWaltonDialog = false
          }
        ) {
          Text("Save Group")
        }
      },
      dismissButton = {
        TextButton(onClick = { showWaltonDialog = false }) { Text("Cancel") }
      },
    )
  }

  if (showIrProfileDialog) {
    var profileName by remember { mutableStateOf(state.activeIrProfile?.displayName ?: "") }
    var modelHint by remember { mutableStateOf(state.activeIrProfile?.modelHint ?: "") }
    var necAddressHex by remember { mutableStateOf("") }
    var necPowerHex by remember { mutableStateOf("") }
    var necInputHex by remember { mutableStateOf("") }
    var irError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
      onDismissRequest = { showIrProfileDialog = false },
      title = { Text("Verified Walton IR Profile") },
      text = {
        Column(
          modifier = Modifier.verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(NexSpacing.sm),
        ) {
          Text(
            text =
              "NEXREMOTE does not guess or ship unverified Walton TV IR codes. Enter the verified NEC hex address and command codes for your specific Walton model.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          OutlinedTextField(
            value = profileName,
            onValueChange = { profileName = it },
            label = { Text("Profile Name") },
            placeholder = { Text("Walton Living Room Display") },
            singleLine = true,
          )
          OutlinedTextField(
            value = modelHint,
            onValueChange = { modelHint = it },
            label = { Text("Walton TV Model") },
            singleLine = true,
          )
          OutlinedTextField(
            value = necAddressHex,
            onValueChange = {
              necAddressHex = it
              irError = null
            },
            label = { Text("NEC Address Hex (e.g. 04 or 20DF)") },
            singleLine = true,
            modifier = Modifier.testTag("walton_ir_address_input"),
          )
          OutlinedTextField(
            value = necPowerHex,
            onValueChange = {
              necPowerHex = it
              irError = null
            },
            label = { Text("NEC Power Command Hex (e.g. 08)") },
            singleLine = true,
            modifier = Modifier.testTag("walton_ir_power_input"),
          )
          OutlinedTextField(
            value = necInputHex,
            onValueChange = {
              necInputHex = it
              irError = null
            },
            label = { Text("NEC Input Command Hex (Optional)") },
            singleLine = true,
            modifier = Modifier.testTag("walton_ir_input_cmd_input"),
          )
          if (!irError.isNullOrBlank()) {
            Text(
              text = irError!!,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
            )
          }
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            val err =
              viewModel.saveVerifiedNecIrProfile(
                displayName = profileName,
                modelHint = modelHint,
                addressHex = necAddressHex,
                powerCmdHex = necPowerHex,
                inputCmdHex = necInputHex,
              )
            if (err != null) {
              irError = err
            } else {
              showIrProfileDialog = false
            }
          },
          modifier = Modifier.testTag("save_walton_ir_profile_button"),
        ) {
          Text("Save Verified Profile")
        }
      },
      dismissButton = {
        TextButton(onClick = { showIrProfileDialog = false }) { Text("Cancel") }
      },
    )
  }
}
