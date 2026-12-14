package com.example.nexremote.presentation.screens.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material.icons.rounded.TvOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.example.nexremote.core.network.LocalNetworkAccessStatus
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.DiscoveryStatus
import com.example.nexremote.presentation.components.ConnectionStatusPill
import com.example.nexremote.presentation.components.DeviceCard
import com.example.nexremote.presentation.components.EmptyStatePanel
import com.example.nexremote.presentation.components.ErrorStateBanner
import com.example.nexremote.presentation.components.HairlineSurfaceCard
import com.example.nexremote.presentation.components.ManualIpDialog
import com.example.nexremote.presentation.components.NexRemoteTopBar
import com.example.nexremote.presentation.components.SectionHeader
import com.example.nexremote.presentation.theme.AmberSignal
import com.example.nexremote.presentation.theme.EmeraldOnline
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing

@Composable
fun HomeScreen(
  onNavigateToDiscovery: () -> Unit,
  onNavigateToPairing: (TvDevice) -> Unit,
  onNavigateToDeviceDetails: () -> Unit,
  onInspectDiscoveredDevice: (com.example.nexremote.domain.model.DiscoveredDevice) -> Unit = {},
  onOpenDiagnostics: (host: String?, name: String?) -> Unit = { _, _ -> },
  onNavigateToRemote: () -> Unit = {},
  onOpenDiagnosticsWithProtocol: (host: String?, name: String?, protocol: ProtocolType?) -> Unit = { h, n, _ ->
    onOpenDiagnostics(h, n)
  },
  modifier: Modifier = Modifier,
  viewModel: HomeViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var showManualDialog by remember { mutableStateOf(false) }
  var renameTarget by remember { mutableStateOf<TvDevice?>(null) }

  val localNetworkPermissionLauncher =
    androidx.activity.compose.rememberLauncherForActivityResult(
      androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
      viewModel.onLocalNetworkPermissionResult(granted)
    }

  val connectedDeviceId =
    (state.connectionState as? ConnectionState.Connected)?.device?.id
  val connectedDevices = state.savedDevices.filter { it.id == connectedDeviceId }
  val disconnectedDevices = state.savedDevices.filter { it.id != connectedDeviceId }
  val isScanning = state.discoveryStatus is DiscoveryStatus.Scanning

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    LazyColumn(
      modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
      contentPadding = PaddingValues(horizontal = NexSpacing.lg, vertical = NexSpacing.lg),
      verticalArrangement = Arrangement.spacedBy(NexSpacing.lg),
    ) {
      item {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column {
            Text(
              text = "NEXREMOTE",
              style = MaterialTheme.typography.displaySmall,
              color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
              text = "UNIVERSAL TV COMMAND",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
          ConnectionStatusPill(connectionState = state.connectionState)
        }
      }

      item {
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(NexSpacing.md),
            ) {
              Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.size(40.dp),
              ) {
                Icon(
                  imageVector =
                    if (state.lanState.isLocalNetworkAvailable) Icons.Rounded.Wifi
                    else Icons.Rounded.Lan,
                  contentDescription = state.lanState.transportLabel,
                  tint =
                    if (state.lanState.isLocalNetworkAvailable) EmeraldOnline
                    else MaterialTheme.colorScheme.error,
                  modifier = Modifier.padding(8.dp),
                )
              }
              Column {
                Text(
                  text = state.lanState.transportLabel,
                  style = MaterialTheme.typography.titleMedium,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                  text =
                    if (state.lanState.isLocalNetworkAvailable) {
                      "Phone ${state.lanState.localIpv4Address ?: "Wi-Fi"} · ${state.lanState.subnetCidr ?: "LAN Ready"}"
                    } else {
                      "Connect to Wi-Fi to reach local Smart TVs"
                    },
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }

          Spacer(modifier = Modifier.height(NexSpacing.lg))

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
          ) {
            Button(
              onClick = {
                if (isScanning) viewModel.stopScan() else onNavigateToDiscovery()
              },
              modifier = Modifier.weight(1f).testTag("scan_for_tvs_button"),
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = MaterialTheme.colorScheme.primary,
                  contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
              if (isScanning) {
                CircularProgressIndicator(
                  modifier = Modifier.size(16.dp),
                  strokeWidth = 2.dp,
                  color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.width(NexSpacing.sm))
                Text("Scanning...")
              } else {
                Icon(
                  imageVector = Icons.Rounded.Radar,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(NexSpacing.sm))
                Text("Scan for TVs")
              }
            }

            OutlinedButton(
              onClick = { showManualDialog = true },
              border = BorderStroke(1.dp, HairlineBorder),
              modifier = Modifier.testTag("home_manual_ip_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.SettingsEthernet,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text("Manual IP")
            }
          }
        }
      }

      when (val access = state.localNetworkAccess) {
        is LocalNetworkAccessStatus.RequiresRuntimeGrant -> {
          item {
            ErrorStateBanner(
              message = access.rationale,
              isWarning = true,
              actionLabel = "Grant Access",
              onAction = { localNetworkPermissionLauncher.launch(access.permissionName) },
            )
          }
        }
        is LocalNetworkAccessStatus.Denied -> {
          item {
            ErrorStateBanner(
              message = access.message,
              isWarning = false,
              actionLabel = "Retry",
              onAction = { localNetworkPermissionLauncher.launch(access.permissionName) },
            )
          }
        }
        else -> Unit
      }

      if (state.discoveryStatus is DiscoveryStatus.Error) {
        val discErr = state.discoveryStatus as DiscoveryStatus.Error
        item {
          ErrorStateBanner(
            message = discErr.message,
            isWarning = discErr.isNetworkUnavailable,
            actionLabel = "Retry",
            onAction = { viewModel.startQuickScan() },
          )
        }
      }

      if (!state.statusMessage.isNullOrBlank()) {
        item {
          Column(verticalArrangement = Arrangement.spacedBy(NexSpacing.xs)) {
            ErrorStateBanner(
              message = state.statusMessage!!,
              isWarning = !state.isError,
              actionLabel = "Dismiss",
              onAction = { viewModel.clearFeedback() },
            )
            if (state.isError) {
              OutlinedButton(
                onClick = { onOpenDiagnostics(null, "Connection Failure Diagnostics") },
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.fillMaxWidth().testTag("home_error_diagnostics_button"),
              ) {
                Text("Developer Diagnostics")
              }
            }
          }
        }
      }

      item {
        SectionHeader(
          title = "Nearby Devices",
          trailingLabel = if (isScanning) "Stop" else "Quick Scan",
          onTrailingClick = {
            if (isScanning) viewModel.stopScan() else viewModel.startQuickScan()
          },
        )
      }

      if (isScanning && state.nearbyDevices.isEmpty()) {
        item {
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(NexSpacing.md),
            ) {
              CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
              Text(
                text = "Listening for Android TV, Google TV, and Samsung Tizen broadcasts...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }
      } else if (state.nearbyDevices.isEmpty()) {
        item {
          EmptyStatePanel(
            icon = Icons.Rounded.Radar,
            title = "No Nearby TVs Found Yet",
            message =
              "Tap Scan for TVs to search your Wi-Fi network via mDNS and SSDP, or add a TV manually by IP.",
            actionLabel = "Open Full Discovery",
            onAction = onNavigateToDiscovery,
          )
        }
      } else {
        items(state.nearbyDevices, key = { it.id }) { discovered ->
          HairlineSurfaceCard(
            modifier =
              Modifier
                .fillMaxWidth()
                .clickable { onInspectDiscoveredDevice(discovered) }
                .testTag("home_discovered_${discovered.id}"),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = discovered.name,
                  style = MaterialTheme.typography.titleMedium,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                val protoTag =
                  discovered.detectedProtocols.joinToString(" · ").takeIf { it.isNotBlank() }
                Text(
                  text =
                    listOfNotNull(
                        discovered.inferredBrand.displayName,
                        discovered.inferredDeviceType.shortLabel,
                        protoTag,
                      )
                      .joinToString(" · "),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                  text = "${discovered.hostAddress}:${discovered.port}",
                  style = NexMonoTextStyle,
                  color = MaterialTheme.colorScheme.primary,
                )
                Text(
                  text = discovered.compatibilityStatus.label,
                  style = MaterialTheme.typography.labelSmall,
                  color =
                    when (discovered.compatibilityStatus) {
                      CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2,
                      CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN,
                      CompatibilityStatus.COMPATIBLE_ADB_WIFI,
                      CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED -> EmeraldOnline
                      CompatibilityStatus.UNSUPPORTED,
                      CompatibilityStatus.DEVICE_UNREACHABLE,
                      CompatibilityStatus.PERMISSION_REQUIRED -> MaterialTheme.colorScheme.error
                      else -> AmberSignal
                    },
                )
              }
              val isAdbDiscovered =
                discovered.protocolHint == ProtocolType.ADB_NETWORK ||
                  discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ADB_WIFI
              FilledTonalButton(
                onClick = {
                  viewModel.connectDiscoveredDevice(
                    discovered = discovered,
                    onNavigateToPairing = onNavigateToPairing,
                    onNavigateToRemote = onNavigateToRemote,
                  )
                },
                modifier = Modifier.testTag("pair_discovered_${discovered.id}"),
              ) {
                Text(if (isAdbDiscovered) "Connect" else "Pair")
              }
            }
          }
        }
      }

      item {
        SectionHeader(
          title = "Saved Devices (${state.savedDevices.size})",
          trailingLabel = "Add Device",
          onTrailingClick = { showManualDialog = true },
        )
      }

      if (state.savedDevices.isEmpty()) {
        item {
          EmptyStatePanel(
            icon = Icons.Rounded.TvOff,
            title = "No Saved TVs",
            message =
              "Add an Android TV, Google TV, Android TV Box, Samsung TV, or Walton TV + Box setup to manage it here.",
            actionLabel = "Add Device",
            onAction = { showManualDialog = true },
          )
        }
      } else {
        if (connectedDevices.isNotEmpty()) {
          item {
            Text(
              text = "ACTIVE CONNECTION",
              style = MaterialTheme.typography.labelSmall,
              color = EmeraldOnline,
            )
          }
          items(connectedDevices, key = { "connected_${it.id}" }) { device ->
            DeviceCard(
              device = device,
              isConnected = true,
              onPrimaryAction = { viewModel.connectOrDisconnect(device) },
              onPairClick = { onNavigateToPairing(device) },
              onDetailsClick = onNavigateToDeviceDetails,
              onRenameClick = { renameTarget = device },
              onForgetClick = { viewModel.forgetDevice(device.id) },
            )
          }
        }

        if (disconnectedDevices.isNotEmpty()) {
          item {
            Text(
              text = "DISCONNECTED",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          items(disconnectedDevices, key = { "saved_${it.id}" }) { device ->
            DeviceCard(
              device = device,
              isConnected = false,
              onPrimaryAction = { viewModel.connectOrDisconnect(device) },
              onPairClick = { onNavigateToPairing(device) },
              onDetailsClick = onNavigateToDeviceDetails,
              onRenameClick = { renameTarget = device },
              onForgetClick = { viewModel.forgetDevice(device.id) },
            )
          }
        }
      }

      item {
        OutlinedButton(
          onClick = { showManualDialog = true },
          border = BorderStroke(1.dp, HairlineBorder),
          modifier = Modifier.fillMaxWidth().testTag("home_add_device_button"),
        ) {
          Icon(imageVector = Icons.Rounded.Add, contentDescription = null)
          Spacer(modifier = Modifier.width(NexSpacing.sm))
          Text("Add Device Manually")
        }
      }
    }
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
        onOpenDiagnostics(host, name)
      },
      onOpenDiagnosticsWithMode = { host, name, protocol, _ ->
        showManualDialog = false
        onOpenDiagnosticsWithProtocol(host, name, protocol)
      },
      onConfirm = { name, host, port, brand, type ->
        showManualDialog = false
        viewModel.saveManualDevice(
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
        viewModel.saveManualDevice(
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

  renameTarget?.let { target ->
    var updatedName by remember(target.id) { mutableStateOf(target.name) }
    AlertDialog(
      onDismissRequest = { renameTarget = null },
      title = { Text("Rename Device") },
      text = {
        OutlinedTextField(
          value = updatedName,
          onValueChange = { updatedName = it },
          label = { Text("Device Name") },
          singleLine = true,
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            viewModel.renameDevice(target.id, updatedName)
            renameTarget = null
          }
        ) {
          Text("Save")
        }
      },
      dismissButton = {
        TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
      },
    )
  }
}
