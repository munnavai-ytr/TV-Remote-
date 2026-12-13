package com.example.nexremote.presentation.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.presentation.theme.HairlineBorder
import kotlinx.coroutines.delay

@Composable
fun RemoteActionButton(
  onClick: () -> Unit,
  contentDescription: String,
  testTag: String,
  hapticsEnabled: Boolean = true,
  enabled: Boolean = true,
  onLongPressStart: (() -> Unit)? = null,
  onLongPressEnd: (() -> Unit)? = null,
  icon: ImageVector? = null,
  label: String? = null,
  tint: Color = MaterialTheme.colorScheme.onSurface,
  containerColor: Color = MaterialTheme.colorScheme.surface,
  borderColor: Color = HairlineBorder,
  shape: Shape = RoundedCornerShape(16.dp),
  size: Dp = 56.dp,
  modifier: Modifier = Modifier,
) {
  val haptic = LocalHapticFeedback.current
  val interactionSource = remember { MutableInteractionSource() }
  val pressed by interactionSource.collectIsPressedAsState()
  val scale by
    animateFloatAsState(
      targetValue = if (pressed && enabled) 0.93f else 1f,
      animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
      label = "remote_button_scale",
    )

  val latestLongStart by rememberUpdatedState(onLongPressStart)
  val latestLongEnd by rememberUpdatedState(onLongPressEnd)
  var longPressTriggered by remember { mutableStateOf(false) }

  LaunchedEffect(interactionSource, enabled) {
    if (!enabled || latestLongStart == null || latestLongEnd == null) return@LaunchedEffect
    var isHolding = false
    interactionSource.interactions.collect { interaction ->
      when (interaction) {
        is PressInteraction.Press -> {
          longPressTriggered = false
          isHolding = true
          delay(380L)
          if (isHolding) {
            longPressTriggered = true
            if (hapticsEnabled) {
              haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            latestLongStart?.invoke()
          }
        }
        is PressInteraction.Release,
        is PressInteraction.Cancel -> {
          isHolding = false
          if (longPressTriggered) {
            latestLongEnd?.invoke()
          }
        }
      }
    }
  }

  Surface(
    enabled = enabled,
    onClick = {
      if (longPressTriggered) {
        longPressTriggered = false
        return@Surface
      }
      if (hapticsEnabled) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
      }
      onClick()
    },
    interactionSource = interactionSource,
    shape = shape,
    color = containerColor,
    border = BorderStroke(1.dp, borderColor),
    modifier =
      modifier
        .minimumInteractiveComponentSize()
        .size(size)
        .scale(scale)
        .alpha(if (enabled) 1f else 0.45f)
        .testTag(testTag),
  ) {
    Column(
      modifier = Modifier.fillMaxSize().padding(4.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      if (icon != null) {
        Icon(
          imageVector = icon,
          contentDescription = contentDescription,
          tint = tint,
          modifier = Modifier.size(22.dp),
        )
      }
      if (!label.isNullOrBlank()) {
        if (icon != null) Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = label,
          style = MaterialTheme.typography.labelMedium,
          color = tint,
        )
      }
    }
  }
}

@Composable
fun DirectionalPad(
  onKeyPress: (RemoteKey) -> Unit,
  hapticsEnabled: Boolean,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  onKeyAction: ((RemoteKey, KeyAction) -> Unit)? = null,
) {
  val haptic = LocalHapticFeedback.current

  fun trigger(key: RemoteKey) {
    if (hapticsEnabled) {
      haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    if (onKeyAction != null) {
      onKeyAction(key, KeyAction.SHORT)
    } else {
      onKeyPress(key)
    }
  }

  Surface(
    modifier = modifier.size(236.dp).testTag("directional_pad"),
    shape = CircleShape,
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.5.dp, HairlineBorder),
  ) {
    Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
      RemoteActionButton(
        enabled = enabled,
        onClick = { trigger(RemoteKey.UP) },
        onLongPressStart = onKeyAction?.let { cb -> { cb(RemoteKey.UP, KeyAction.START_LONG) } },
        onLongPressEnd = onKeyAction?.let { cb -> { cb(RemoteKey.UP, KeyAction.END_LONG) } },
        contentDescription = "Navigate Up",
        testTag = "dpad_up",
        hapticsEnabled = false,
        icon = Icons.Rounded.KeyboardArrowUp,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        shape = CircleShape,
        size = 56.dp,
        modifier = Modifier.align(Alignment.TopCenter),
      )

      RemoteActionButton(
        enabled = enabled,
        onClick = { trigger(RemoteKey.DOWN) },
        onLongPressStart = onKeyAction?.let { cb -> { cb(RemoteKey.DOWN, KeyAction.START_LONG) } },
        onLongPressEnd = onKeyAction?.let { cb -> { cb(RemoteKey.DOWN, KeyAction.END_LONG) } },
        contentDescription = "Navigate Down",
        testTag = "dpad_down",
        hapticsEnabled = false,
        icon = Icons.Rounded.KeyboardArrowDown,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        shape = CircleShape,
        size = 56.dp,
        modifier = Modifier.align(Alignment.BottomCenter),
      )

      RemoteActionButton(
        enabled = enabled,
        onClick = { trigger(RemoteKey.LEFT) },
        onLongPressStart = onKeyAction?.let { cb -> { cb(RemoteKey.LEFT, KeyAction.START_LONG) } },
        onLongPressEnd = onKeyAction?.let { cb -> { cb(RemoteKey.LEFT, KeyAction.END_LONG) } },
        contentDescription = "Navigate Left",
        testTag = "dpad_left",
        hapticsEnabled = false,
        icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        shape = CircleShape,
        size = 56.dp,
        modifier = Modifier.align(Alignment.CenterStart),
      )

      RemoteActionButton(
        enabled = enabled,
        onClick = { trigger(RemoteKey.RIGHT) },
        onLongPressStart = onKeyAction?.let { cb -> { cb(RemoteKey.RIGHT, KeyAction.START_LONG) } },
        onLongPressEnd = onKeyAction?.let { cb -> { cb(RemoteKey.RIGHT, KeyAction.END_LONG) } },
        contentDescription = "Navigate Right",
        testTag = "dpad_right",
        hapticsEnabled = false,
        icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        shape = CircleShape,
        size = 56.dp,
        modifier = Modifier.align(Alignment.CenterEnd),
      )

      RemoteActionButton(
        enabled = enabled,
        onClick = { trigger(RemoteKey.OK) },
        onLongPressStart = onKeyAction?.let { cb -> { cb(RemoteKey.OK, KeyAction.START_LONG) } },
        onLongPressEnd = onKeyAction?.let { cb -> { cb(RemoteKey.OK, KeyAction.END_LONG) } },
        contentDescription = "Select OK",
        testTag = "dpad_ok",
        hapticsEnabled = false,
        label = "OK",
        tint = MaterialTheme.colorScheme.onPrimaryContainer,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
        shape = CircleShape,
        size = 76.dp,
        modifier = Modifier.align(Alignment.Center),
      )
    }
  }
}

@Composable
fun VolumeRockerPill(
  onVolumeUp: () -> Unit,
  onVolumeDown: () -> Unit,
  hapticsEnabled: Boolean,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  onVolumeKeyAction: ((RemoteKey, KeyAction) -> Unit)? = null,
) {
  Surface(
    modifier = modifier.width(72.dp).height(152.dp).testTag("volume_rocker"),
    shape = RoundedCornerShape(36.dp),
    color = MaterialTheme.colorScheme.surface,
    border = BorderStroke(1.dp, HairlineBorder),
  ) {
    Column(
      modifier = Modifier.fillMaxSize().padding(vertical = 8.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.SpaceBetween,
    ) {
      RemoteActionButton(
        enabled = enabled,
        onClick = {
          if (onVolumeKeyAction != null) onVolumeKeyAction(RemoteKey.VOLUME_UP, KeyAction.SHORT)
          else onVolumeUp()
        },
        onLongPressStart =
          onVolumeKeyAction?.let { cb -> { cb(RemoteKey.VOLUME_UP, KeyAction.START_LONG) } },
        onLongPressEnd =
          onVolumeKeyAction?.let { cb -> { cb(RemoteKey.VOLUME_UP, KeyAction.END_LONG) } },
        contentDescription = "Volume Up",
        testTag = "volume_up_button",
        hapticsEnabled = hapticsEnabled,
        icon = Icons.Rounded.Add,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        shape = CircleShape,
        size = 52.dp,
      )
      Text(
        text = "VOL",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      RemoteActionButton(
        enabled = enabled,
        onClick = {
          if (onVolumeKeyAction != null) onVolumeKeyAction(RemoteKey.VOLUME_DOWN, KeyAction.SHORT)
          else onVolumeDown()
        },
        onLongPressStart =
          onVolumeKeyAction?.let { cb -> { cb(RemoteKey.VOLUME_DOWN, KeyAction.START_LONG) } },
        onLongPressEnd =
          onVolumeKeyAction?.let { cb -> { cb(RemoteKey.VOLUME_DOWN, KeyAction.END_LONG) } },
        contentDescription = "Volume Down",
        testTag = "volume_down_button",
        hapticsEnabled = hapticsEnabled,
        icon = Icons.Rounded.Remove,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        shape = CircleShape,
        size = 52.dp,
      )
    }
  }
}
