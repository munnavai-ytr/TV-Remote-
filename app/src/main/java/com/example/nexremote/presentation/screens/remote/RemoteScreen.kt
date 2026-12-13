package com.example.nexremote.presentation.screens.remote

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Input
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.TvOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.drivers.walton.IrAvailabilityState
import com.example.nexremote.presentation.components.ConnectionStatusPill
import com.example.nexremote.presentation.components.DirectionalPad
import com.example.nexremote.presentation.components.EmptyStatePanel
import com.example.nexremote.presentation.components.ErrorStateBanner
import com.example.nexremote.presentation.components.HairlineSurfaceCard
import com.example.nexremote.presentation.components.RemoteActionButton
import com.example.nexremote.presentation.components.VolumeRockerPill
import com.example.nexremote.presentation.theme.AmberSignal
import com.example.nexremote.presentation.theme.CoralDanger
import com.example.nexremote.presentation.theme.EmeraldOnline
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing

@Composable
fun RemoteScreen(
  onConnectPromptClick: () -> Unit,
  onOpenTouchpad: () -> Unit,
  onOpenKeyboard: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: RemoteViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val conn = state.connectionState
  val isConnected = conn is ConnectionState.Connected
  val isBoxUnsupported = conn is ConnectionState.Unsupported
  val haptics = state.settings.hapticFeedbackEnabled

  fun isCapSupported(cap: DeviceCapability): Boolean =
    when {
      isBoxUnsupported -> false
      isConnected -> cap in state.activeCapabilities
      else -> true
    }

  val showWaltonSecondaryCard =
    state.activeDevice?.deviceType == DeviceType.WALTON_TV_WITH_BOX ||
      state.linkedWaltonGroup != null

  val irState = state.irAvailability
  val cecSupported =
    state.cecReport?.let { it.isDirectCecAvailable || it.isVerifiedBridgeAvailable } == true
  val irSupported = irState is IrAvailabilityState.Ready
  val secondaryDisplayCapable = cecSupported || irSupported

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Column(
      modifier =
        Modifier
          .widthIn(max = 560.dp)
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = NexSpacing.lg, vertical = NexSpacing.lg),
      verticalArrangement = Arrangement.spacedBy(NexSpacing.lg),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = state.activeDevice?.name ?: "Remote Control",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
          )
          val subtitle =
            when (conn) {
              is ConnectionState.Connected ->
                if (conn.latencyMs != null) {
                  "${conn.device.deviceType.displayName} · ${conn.latencyMs} ms"
                } else {
                  conn.device.deviceType.displayName
                }
              else -> state.activeDevice?.deviceType?.displayName ?: "No active TV target"
            }
          Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Spacer(modifier = Modifier.width(NexSpacing.sm))
        ConnectionStatusPill(connectionState = conn)
      }

      when (conn) {
        ConnectionState.Disconnected -> {
          EmptyStatePanel(
            icon = Icons.Rounded.TvOff,
            title = "Connect a TV to Control",
            message =
              "Select a paired device or scan your local Wi-Fi network. Controls below remain wired to the shared driver architecture and report real status.",
            actionLabel = "Select or Scan TV",
            onAction = onConnectPromptClick,
            modifier = Modifier.testTag("remote_connect_prompt"),
          )
        }
        is ConnectionState.Reconnecting -> {
          ErrorStateBanner(
            message =
              "Reconnecting to ${conn.device.name} (attempt ${conn.attempt}/${conn.maxAttempts})...",
            isWarning = true,
            modifier = Modifier.testTag("remote_reconnecting_banner"),
          )
        }
        is ConnectionState.AuthenticationFailed -> {
          ErrorStateBanner(
            message = conn.reason,
            isWarning = false,
            actionLabel = "Pair Again",
            onAction = onConnectPromptClick,
            modifier = Modifier.testTag("remote_auth_failed_banner"),
          )
        }
        is ConnectionState.PairingRequired -> {
          ErrorStateBanner(
            message = "${conn.device.name} requires pairing before remote commands can be sent.",
            isWarning = true,
            actionLabel = "Pair",
            onAction = onConnectPromptClick,
            modifier = Modifier.testTag("remote_pairing_required_banner"),
          )
        }
        is ConnectionState.Unsupported -> {
          ErrorStateBanner(
            message = conn.reason,
            isWarning = false,
            actionLabel = "Switch TV",
            onAction = onConnectPromptClick,
            modifier = Modifier.testTag("remote_unsupported_banner"),
          )
        }
        is ConnectionState.Error -> {
          ErrorStateBanner(
            message = conn.message,
            isWarning = conn.isProtocolPending,
            actionLabel = if (state.activeDevice != null) "Retry" else "Select TV",
            onAction = {
              if (state.activeDevice != null) viewModel.retryActiveConnection()
              else onConnectPromptClick()
            },
            modifier = Modifier.testTag("remote_connection_error_banner"),
          )
        }
        is ConnectionState.Connecting,
        is ConnectionState.Connected -> Unit
      }

      if (!state.feedbackMessage.isNullOrBlank()) {
        ErrorStateBanner(
          message = state.feedbackMessage!!,
          isWarning = state.isWarningFeedback,
          actionLabel = "OK",
          onAction = { viewModel.dismissFeedback() },
          modifier = Modifier.testTag("remote_feedback_banner"),
        )
      }

      if (showWaltonSecondaryCard) {
        val group = state.linkedWaltonGroup
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth().testTag("walton_secondary_card")) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
              modifier = Modifier.weight(1f),
            ) {
              Icon(
                imageVector = Icons.Rounded.DesktopWindows,
                contentDescription = null,
                tint = if (secondaryDisplayCapable) EmeraldOnline else AmberSignal,
              )
              Column {
                Text(
                  text = group?.secondaryTvName ?: "Walton TV Display (Secondary)",
                  style = MaterialTheme.typography.titleMedium,
                )
                Text(
                  text =
                    "Primary Box: ${state.activeDevice?.name ?: group?.primaryBoxDevice?.name ?: "Android Box"}",
                  style = NexMonoTextStyle,
                  color = MaterialTheme.colorScheme.primary,
                )
              }
            }
          }
          Spacer(modifier = Modifier.height(NexSpacing.xs))
          Text(
            text = state.cecReport?.statusMessage ?: "HDMI-CEC unavailable",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text = irState?.summary ?: "Checking phone IR emitter...",
            style = MaterialTheme.typography.bodySmall,
            color = if (irSupported) EmeraldOnline else MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Spacer(modifier = Modifier.height(NexSpacing.md))
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
          ) {
            OutlinedButton(
              enabled = secondaryDisplayCapable,
              onClick = { viewModel.sendSecondaryDisplayKey(RemoteKey.POWER) },
              border = BorderStroke(1.dp, HairlineBorder),
              modifier = Modifier.weight(1f).testTag("walton_tv_power_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.PowerSettingsNew,
                contentDescription = "Walton TV Power",
                modifier = Modifier.size(16.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text("TV Power")
            }
            OutlinedButton(
              enabled = secondaryDisplayCapable,
              onClick = { viewModel.sendSecondaryDisplayKey(RemoteKey.INPUT_SOURCE) },
              border = BorderStroke(1.dp, HairlineBorder),
              modifier = Modifier.weight(1f).testTag("walton_tv_input_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Rounded.Input,
                contentDescription = "Walton TV HDMI Input",
                modifier = Modifier.size(16.dp),
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text("TV Input")
            }
          }
        }
      }

      // Top bar: Power (primary TV/Box), Touchpad, Keyboard
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        RemoteActionButton(
          enabled = isCapSupported(DeviceCapability.POWER_CONTROL),
          onClick = { viewModel.sendKey(RemoteKey.POWER) },
          onLongPressStart = { viewModel.sendKey(RemoteKey.POWER, KeyAction.START_LONG) },
          onLongPressEnd = { viewModel.sendKey(RemoteKey.POWER, KeyAction.END_LONG) },
          contentDescription = if (showWaltonSecondaryCard) "Box Power" else "Power",
          testTag = "remote_power_button",
          hapticsEnabled = haptics,
          icon = Icons.Rounded.PowerSettingsNew,
          tint = CoralDanger,
          shape = CircleShape,
          size = 56.dp,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm)) {
          OutlinedButton(
            enabled = isCapSupported(DeviceCapability.TOUCHPAD_POINTER),
            onClick = onOpenTouchpad,
            border = BorderStroke(1.dp, HairlineBorder),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier.testTag("remote_touchpad_button"),
          ) {
            Icon(Icons.Rounded.TouchApp, contentDescription = null)
            Spacer(modifier = Modifier.width(6.dp))
            Text("Touchpad")
          }
          Button(
            enabled = isCapSupported(DeviceCapability.TEXT_INPUT),
            onClick = onOpenKeyboard,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier.testTag("remote_keyboard_button"),
          ) {
            Icon(Icons.Rounded.Keyboard, contentDescription = null)
            Spacer(modifier = Modifier.width(6.dp))
            Text("Keyboard")
          }
        }
      }

      // D-Pad center (supports both short click and press-and-hold navigation)
      DirectionalPad(
        enabled = isCapSupported(DeviceCapability.DPAD_NAVIGATION),
        onKeyPress = { key -> viewModel.sendKey(key) },
        onKeyAction = { key, action -> viewModel.sendKey(key, action) },
        hapticsEnabled = haptics,
      )

      // Navigation row: Back, Home, Menu
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        RemoteActionButton(
          enabled = isCapSupported(DeviceCapability.DPAD_NAVIGATION),
          onClick = { viewModel.sendKey(RemoteKey.BACK) },
          contentDescription = "Back",
          testTag = "remote_back_button",
          hapticsEnabled = haptics,
          icon = Icons.AutoMirrored.Rounded.ArrowBack,
          label = "Back",
          size = 68.dp,
        )
        RemoteActionButton(
          enabled = isCapSupported(DeviceCapability.DPAD_NAVIGATION),
          onClick = { viewModel.sendKey(RemoteKey.HOME) },
          onLongPressStart = { viewModel.sendKey(RemoteKey.HOME, KeyAction.START_LONG) },
          onLongPressEnd = { viewModel.sendKey(RemoteKey.HOME, KeyAction.END_LONG) },
          contentDescription = "Home",
          testTag = "remote_home_button",
          hapticsEnabled = haptics,
          icon = Icons.Rounded.Home,
          label = "Home",
          size = 68.dp,
        )
        RemoteActionButton(
          enabled = isCapSupported(DeviceCapability.DPAD_NAVIGATION),
          onClick = { viewModel.sendKey(RemoteKey.MENU) },
          contentDescription = "Menu",
          testTag = "remote_menu_button",
          hapticsEnabled = haptics,
          icon = Icons.Rounded.Menu,
          label = "Menu",
          size = 68.dp,
        )
      }

      // Volume + Channel/Media row
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        VolumeRockerPill(
          enabled = isCapSupported(DeviceCapability.VOLUME_CONTROL),
          onVolumeUp = { viewModel.sendKey(RemoteKey.VOLUME_UP) },
          onVolumeDown = { viewModel.sendKey(RemoteKey.VOLUME_DOWN) },
          onVolumeKeyAction = { key, action -> viewModel.sendKey(key, action) },
          hapticsEnabled = haptics,
        )

        Column(
          verticalArrangement = Arrangement.spacedBy(NexSpacing.md),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          RemoteActionButton(
            enabled = isCapSupported(DeviceCapability.VOLUME_CONTROL),
            onClick = { viewModel.sendKey(RemoteKey.MUTE) },
            contentDescription = "Mute",
            testTag = "remote_mute_button",
            hapticsEnabled = haptics,
            icon = Icons.AutoMirrored.Rounded.VolumeOff,
            label = "Mute",
            size = 72.dp,
          )
          RemoteActionButton(
            enabled = isCapSupported(DeviceCapability.MEDIA_PLAYBACK),
            onClick = { viewModel.sendKey(RemoteKey.PLAY_PAUSE) },
            contentDescription = "Play / Pause",
            testTag = "remote_play_pause_button",
            hapticsEnabled = haptics,
            icon = Icons.Rounded.PlayArrow,
            label = "Play",
            size = 72.dp,
          )
        }

        Column(
          verticalArrangement = Arrangement.spacedBy(NexSpacing.md),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          RemoteActionButton(
            enabled = isCapSupported(DeviceCapability.MEDIA_PLAYBACK),
            onClick = { viewModel.sendKey(RemoteKey.CHANNEL_UP) },
            contentDescription = "Channel Up",
            testTag = "remote_ch_up_button",
            hapticsEnabled = haptics,
            icon = Icons.Rounded.KeyboardArrowUp,
            label = "CH+",
            size = 72.dp,
          )
          RemoteActionButton(
            enabled = isCapSupported(DeviceCapability.MEDIA_PLAYBACK),
            onClick = { viewModel.sendKey(RemoteKey.CHANNEL_DOWN) },
            contentDescription = "Channel Down",
            testTag = "remote_ch_down_button",
            hapticsEnabled = haptics,
            icon = Icons.Rounded.KeyboardArrowDown,
            label = "CH-",
            size = 72.dp,
          )
        }
      }

      // Extended media transport bar (Rewind, Stop, Fast Forward)
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        RemoteActionButton(
          enabled = isCapSupported(DeviceCapability.MEDIA_PLAYBACK),
          onClick = { viewModel.sendKey(RemoteKey.REWIND) },
          contentDescription = "Rewind",
          testTag = "remote_rewind_button",
          hapticsEnabled = haptics,
          icon = Icons.Rounded.FastRewind,
          size = 56.dp,
        )
        RemoteActionButton(
          enabled = isCapSupported(DeviceCapability.MEDIA_PLAYBACK),
          onClick = { viewModel.sendKey(RemoteKey.STOP) },
          contentDescription = "Stop",
          testTag = "remote_stop_button",
          hapticsEnabled = haptics,
          icon = Icons.Rounded.Stop,
          size = 56.dp,
        )
        RemoteActionButton(
          enabled = isCapSupported(DeviceCapability.MEDIA_PLAYBACK),
          onClick = { viewModel.sendKey(RemoteKey.FAST_FORWARD) },
          contentDescription = "Fast Forward",
          testTag = "remote_ff_button",
          hapticsEnabled = haptics,
          icon = Icons.Rounded.FastForward,
          size = 56.dp,
        )
      }

      Spacer(modifier = Modifier.height(NexSpacing.md))
    }
  }
}
