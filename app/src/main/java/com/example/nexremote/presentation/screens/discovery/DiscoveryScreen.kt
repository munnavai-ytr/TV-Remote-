package com.example.nexremote.presentation.screens.discovery

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexremote.core.network.LocalNetworkAccessStatus
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryScanFilter
import com.example.nexremote.domain.model.DiscoveryScanStage
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.DiscoveryStatus
import com.example.nexremote.presentation.components.EmptyStatePanel
import com.example.nexremote.presentation.components.ErrorStateBanner
import com.example.nexremote.presentation.components.HairlineSurfaceCard
import com.example.nexremote.presentation.components.ManualIpDialog
import com.example.nexremote.presentation.components.NexRemoteTopBar
import com.example.nexremote.presentation.theme.AmberSignal
import com.example.nexremote.presentation.theme.CoralDanger
import com.example.nexremote.presentation.theme.ElectricTeal
import com.example.nexremote.presentation.theme.EmeraldOnline
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.MutedTertiary
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiscoveryScreen(
  onBackClick: () -> Unit,
  onSelectForPairing: (TvDevice) -> Unit,
  onInspectDevice: (DiscoveredDevice) -> Unit = {},
  onOpenDiagnostics: (host: String?, name: String?) -> Unit = { _, _ -> },
  onNavigateToRemote: () -> Unit = {},
  onOpenDiagnosticsWithProtocol: (host: String?, name: String?, protocol: ProtocolType?) -> Unit = { h, n, _ ->
    onOpenDiagnostics(h, n)
  },
  modifier: Modifier = Modifier,
  viewModel: DiscoveryViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var showManualDialog by remember { mutableStateOf(false) }

  val localNetworkPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      viewModel.onLocalNetworkPermissionResult(granted)
    }

  val isScanning = state.status is DiscoveryStatus.Scanning
  val infiniteTransition = rememberInfiniteTransition(label = "radar_pulse")
  val pulse by
    infiniteTransition.animateFloat(
      initialValue = 0.2f,
      targetValue = 1f,
      animationSpec =
        infiniteRepeatable(
          animation = tween(durationMillis = 1600, easing = LinearEasing),
          repeatMode = RepeatMode.Restart,
        ),
      label = "radar_radius",
    )

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NexRemoteTopBar(
      title = "Find Your TV",
      subtitle = "Discover & verify Smart TVs on your local network",
      onBackClick = onBackClick,
      trailingContent = {
        IconButton(
          onClick = {
            viewModel.prepareEnvironmentDiagnostics()
            onOpenDiagnostics(null, "Discovery Scan Diagnostics")
          },
          modifier = Modifier.testTag("discovery_diagnostics_topbar_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.BugReport,
            contentDescription = "Developer Diagnostics",
            tint = MaterialTheme.colorScheme.primary,
          )
        }
      },
    )

    LazyColumn(
      modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
      contentPadding = PaddingValues(horizontal = NexSpacing.lg, vertical = NexSpacing.md),
      verticalArrangement = Arrangement.spacedBy(NexSpacing.lg),
    ) {
      // Top network bar & radar card
      item {
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(NexSpacing.md),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = state.lanState.transportLabel,
                  style = MaterialTheme.typography.titleMedium,
                  color =
                    if (state.lanState.isLocalNetworkAvailable) EmeraldOnline
                    else CoralDanger,
                )
                Text(
                  text =
                    "Phone: ${state.lanState.localIpv4Address ?: "No Wi-Fi IP"} · Subnet: ${state.lanState.subnetCidr ?: "Unknown"}",
                  style = NexMonoTextStyle,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }

              Box(
                modifier = Modifier.size(64.dp),
                contentAlignment = Alignment.Center,
              ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                  val maxR = size.minDimension / 2f
                  drawCircle(
                    color = ElectricTeal.copy(alpha = 0.2f),
                    radius = maxR * 0.9f,
                    style = Stroke(width = 1.5.dp.toPx()),
                  )
                  if (isScanning) {
                    drawCircle(
                      color = ElectricTeal.copy(alpha = (1f - pulse) * 0.75f),
                      radius = maxR * pulse,
                      style = Stroke(width = 2.dp.toPx()),
                    )
                  }
                }
                Icon(
                  imageVector = Icons.Rounded.Radar,
                  contentDescription = "Local TV Discovery Radar",
                  tint = ElectricTeal,
                  modifier = Modifier.size(26.dp),
                )
              }
            }

            // Status & timer
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text =
                  when (val s = state.status) {
                    is DiscoveryStatus.Scanning -> s.currentStage.label
                    is DiscoveryStatus.Completed ->
                      if (s.count == 0) "Scan Complete · No TVs Found"
                      else "Scan Complete · ${s.count} Device(s) Found"
                    is DiscoveryStatus.Error -> "Discovery Blocked or Failed"
                    DiscoveryStatus.Idle -> "Ready to Scan"
                  },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
              )
              Text(
                text = String.format(Locale.US, "%.1fs", state.elapsedSeconds),
                style = NexMonoTextStyle,
                color = MaterialTheme.colorScheme.primary,
              )
            }

            if (isScanning) {
              val scanState = state.status as DiscoveryStatus.Scanning
              val fraction = (scanState.currentStage.order.toFloat() / 8f).coerceIn(0.1f, 1f)
              LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().testTag("discovery_progress_indicator"),
                color = MaterialTheme.colorScheme.primary,
              )
            }

            // Scan type filters
            Row(
              modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
            ) {
              DiscoveryScanFilter.entries.forEach { filter ->
                FilterChip(
                  selected = state.selectedFilter == filter,
                  onClick = { viewModel.setFilter(filter) },
                  label = { Text(filter.label) },
                  modifier = Modifier.testTag("discovery_filter_${filter.name.lowercase()}"),
                )
              }
            }

            // Optional controlled subnet fallback switch
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = "Subnet Fallback Scan (Router AP Isolation)",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                  text = "Probes local /24 TV ports if mDNS/SSDP broadcasts are filtered",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Switch(
                checked = state.subnetFallbackEnabled,
                onCheckedChange = { viewModel.setSubnetFallback(it) },
                modifier = Modifier.testTag("discovery_subnet_fallback_switch"),
              )
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
            ) {
              Button(
                onClick = {
                  if (isScanning) viewModel.stopScan() else viewModel.startScan()
                },
                modifier = Modifier.weight(1f).testTag("discovery_retry_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Refresh,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(NexSpacing.sm))
                Text(if (isScanning) "Stop Scan" else "Scan Network")
              }

              OutlinedButton(
                onClick = { showManualDialog = true },
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.testTag("discovery_manual_ip_button"),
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
      }

      // Live 8-stage scan progress stepper
      if (state.status is DiscoveryStatus.Scanning || state.status is DiscoveryStatus.Completed) {
        val currentStage = (state.status as? DiscoveryStatus.Scanning)?.currentStage
        val completedStages =
          when (val s = state.status) {
            is DiscoveryStatus.Scanning -> s.completedStages
            is DiscoveryStatus.Completed -> s.completedStages
            else -> emptySet()
          }
        item {
          HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("discovery_stage_stepper")) {
            Text(
              text = "LIVE DISCOVERY PIPELINE",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(NexSpacing.sm))
            DiscoveryScanStage.entries.forEach { stage ->
              val isDone = stage in completedStages
              val isActive = stage == currentStage
              Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Icon(
                  imageVector =
                    if (isDone) Icons.Rounded.CheckCircle
                    else Icons.Rounded.RadioButtonUnchecked,
                  contentDescription = null,
                  tint =
                    when {
                      isDone -> EmeraldOnline
                      isActive -> ElectricTeal
                      else -> MutedTertiary
                    },
                  modifier = Modifier.size(16.dp),
                )
                Text(
                  text = "${stage.order}. ${stage.label}",
                  style = MaterialTheme.typography.bodySmall,
                  color =
                    when {
                      isDone -> MaterialTheme.colorScheme.onSurface
                      isActive -> ElectricTeal
                      else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
              }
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
              modifier = Modifier.testTag("discovery_local_network_permission_banner"),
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
              modifier = Modifier.testTag("discovery_local_network_denied_banner"),
            )
          }
        }
        else -> Unit
      }

      if (state.status is DiscoveryStatus.Error) {
        val err = state.status as DiscoveryStatus.Error
        item {
          Column(verticalArrangement = Arrangement.spacedBy(NexSpacing.sm)) {
            ErrorStateBanner(
              message = err.message,
              isWarning = err.isNetworkUnavailable,
              actionLabel = "Retry",
              onAction = { viewModel.startScan() },
            )
            OutlinedButton(
              onClick = {
                viewModel.prepareEnvironmentDiagnostics()
                onOpenDiagnostics(null, "Discovery Error Diagnostics")
              },
              border = BorderStroke(1.dp, HairlineBorder),
              modifier = Modifier.fillMaxWidth().testTag("discovery_error_diagnostics_button"),
            ) {
              Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Developer Diagnostics")
            }
          }
        }
      }

      if (!state.connectionFeedback.isNullOrBlank()) {
        item {
          ErrorStateBanner(
            message = state.connectionFeedback!!,
            isWarning = false,
            actionLabel = "Dismiss",
            onAction = { viewModel.clearConnectionFeedback() },
            modifier = Modifier.testTag("discovery_connection_error_banner"),
          )
        }
      }

      if (state.foundDevices.isEmpty() && !isScanning) {
        item {
          EmptyStatePanel(
            icon = Icons.Rounded.Tv,
            title = "No TVs Responded Yet",
            message =
              "Enable Subnet Fallback Scan if your router filters multicast, enter the IP shown in your TV's About / Status screen manually, or open Developer Diagnostics.",
            actionLabel = "Enter IP Manually",
            onAction = { showManualDialog = true },
          )
        }
        item {
          OutlinedButton(
            onClick = {
              viewModel.prepareEnvironmentDiagnostics()
              onOpenDiagnostics(null, "Discovery Scan Report")
            },
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier.fillMaxWidth().testTag("discovery_empty_diagnostics_button"),
          ) {
            Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Open Developer Diagnostics")
          }
        }
      } else {
        items(state.foundDevices, key = { it.id }) { discovered ->
          DiscoveredDeviceDetailCard(
            discovered = discovered,
            onInspectClick = { onInspectDevice(discovered) },
            onPairClick = {
              viewModel.connectDiscoveredDevice(
                discovered = discovered,
                onNavigateToPairing = onSelectForPairing,
                onNavigateToRemote = onNavigateToRemote,
              )
            },
            onDiagnoseClick = {
              onOpenDiagnosticsWithProtocol(
                discovered.hostAddress,
                discovered.name,
                discovered.protocolHint,
              )
            },
          )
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
        val device =
          viewModel.createManualDeviceAndSave(
            name = name,
            host = host,
            port = port,
            brand = brand,
            type = type,
            onAdbConnected = onNavigateToRemote,
          )
        if (device.protocol != ProtocolType.ADB_NETWORK) {
          onSelectForPairing(device)
        }
      },
      onConfirmOutcome = { ok ->
        showManualDialog = false
        val device =
          viewModel.createManualDeviceAndSave(
            name = ok.resolvedName,
            host = ok.resolvedHost,
            port = ok.resolvedPort,
            brand = ok.resolvedBrand,
            type = ok.resolvedType,
            protocolOverride = ok.resolvedProtocol,
            onAdbConnected = onNavigateToRemote,
          )
        if (device.protocol != ProtocolType.ADB_NETWORK) {
          onSelectForPairing(device)
        }
      },
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiscoveredDeviceDetailCard(
  discovered: DiscoveredDevice,
  onInspectClick: () -> Unit,
  onPairClick: () -> Unit,
  onDiagnoseClick: () -> Unit,
) {
  val compatColor =
    when (discovered.compatibilityStatus) {
      CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2,
      CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN,
      CompatibilityStatus.COMPATIBLE_ADB_WIFI,
      CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED -> EmeraldOnline
      CompatibilityStatus.PARTIALLY_COMPATIBLE,
      CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION,
      CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN,
      CompatibilityStatus.PENDING_DRIVER_PHASE -> AmberSignal
      CompatibilityStatus.UNSUPPORTED,
      CompatibilityStatus.DEVICE_UNREACHABLE,
      CompatibilityStatus.PERMISSION_REQUIRED -> CoralDanger
    }

  val isPairReady =
    discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2 ||
      discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN ||
      discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ADB_WIFI ||
      discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED ||
      discovered.compatibilityStatus == CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION

  HairlineSurfaceCard(
    modifier =
      Modifier
        .fillMaxWidth()
        .clickable { onInspectClick() }
        .testTag("discovered_card_${discovered.id}"),
    borderColor = if (isPairReady) HairlineBorder else CoralDanger.copy(alpha = 0.45f),
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          val hardwareMeta =
            listOfNotNull(
                discovered.manufacturer?.takeIf { it.isNotBlank() },
                discovered.model?.takeIf { it.isNotBlank() },
              )
              .joinToString(" · ")
          if (hardwareMeta.isNotBlank()) {
            Text(
              text = hardwareMeta,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        Text(
          text =
            if (discovered.port > 0) "${discovered.hostAddress}:${discovered.port}"
            else discovered.hostAddress,
          style = NexMonoTextStyle,
          color = MaterialTheme.colorScheme.primary,
        )
      }

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        discovered.discoveryMethods.forEach { method ->
          DiscoveryBadgeChip(label = method.label)
        }
        DiscoveryBadgeChip(label = discovered.inferredDeviceType.shortLabel)
        discovered.detectedProtocols.take(3).forEach { proto ->
          DiscoveryBadgeChip(label = proto)
        }
      }

      Text(
        text = discovered.compatibilityStatus.label,
        style = MaterialTheme.typography.labelLarge,
        color = compatColor,
      )

      discovered.readinessSummary?.let { summary ->
        Text(
          text = summary,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
      ) {
        OutlinedButton(
          onClick = onInspectClick,
          border = BorderStroke(1.dp, HairlineBorder),
          modifier = Modifier.weight(1f).testTag("discovered_details_${discovered.id}"),
        ) {
          Text("Details")
        }
        if (isPairReady) {
          val isAdbReady =
            discovered.protocolHint == ProtocolType.ADB_NETWORK ||
              discovered.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ADB_WIFI
          FilledTonalButton(
            onClick = onPairClick,
            modifier = Modifier.weight(1f).testTag("discovered_pair_${discovered.id}"),
          ) {
            Text(if (isAdbReady) "Connect" else "Pair")
          }
        } else {
          OutlinedButton(
            onClick = onDiagnoseClick,
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier.weight(1f).testTag("discovered_diagnose_${discovered.id}"),
          ) {
            Text("Diagnose")
          }
        }
      }
    }
  }
}

@Composable
private fun DiscoveryBadgeChip(label: String) {
  Surface(
    shape = MaterialTheme.shapes.extraSmall,
    color = MaterialTheme.colorScheme.surfaceVariant,
    border = BorderStroke(1.dp, HairlineBorder),
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    )
  }
}
