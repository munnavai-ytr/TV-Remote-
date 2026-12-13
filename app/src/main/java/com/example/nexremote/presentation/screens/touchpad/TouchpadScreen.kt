package com.example.nexremote.presentation.screens.touchpad

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexremote.domain.model.TouchDirection
import com.example.nexremote.presentation.components.ErrorStateBanner
import com.example.nexremote.presentation.components.NexRemoteTopBar
import com.example.nexremote.presentation.theme.ElectricTeal
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing
import kotlin.math.abs

@Composable
fun TouchpadScreen(
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: TouchpadViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var dragX by remember { mutableFloatStateOf(0f) }
  var dragY by remember { mutableFloatStateOf(0f) }

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NexRemoteTopBar(
      title = "Touchpad",
      subtitle = state.deviceName ?: "No active TV",
      onBackClick = onBackClick,
    )

    Column(
      modifier = Modifier.widthIn(max = 600.dp).fillMaxSize().padding(NexSpacing.lg),
      verticalArrangement = Arrangement.spacedBy(NexSpacing.md),
    ) {
      if (!state.statusBanner.isNullOrBlank()) {
        ErrorStateBanner(
          message = state.statusBanner!!,
          isWarning = true,
          modifier = Modifier.testTag("touchpad_status_banner"),
        )
      }

      Row(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(NexSpacing.md),
      ) {
        // Main swipe + tap gesture pad
        Surface(
          modifier =
            Modifier
              .weight(1f)
              .fillMaxHeight()
              .testTag("touchpad_surface")
              .pointerInput(Unit) {
                detectTapGestures(onTap = { viewModel.onTapSelect() })
              }
              .pointerInput(Unit) {
                detectDragGestures(
                  onDragStart = {
                    dragX = 0f
                    dragY = 0f
                  },
                  onDrag = { _, dragAmount ->
                    dragX += dragAmount.x
                    dragY += dragAmount.y
                  },
                  onDragEnd = {
                    val threshold = 48f
                    if (abs(dragX) > abs(dragY) && abs(dragX) > threshold) {
                      viewModel.onSwipe(
                        if (dragX > 0) TouchDirection.RIGHT else TouchDirection.LEFT
                      )
                    } else if (abs(dragY) > threshold) {
                      viewModel.onSwipe(
                        if (dragY > 0) TouchDirection.DOWN else TouchDirection.UP
                      )
                    }
                  },
                )
              },
          shape = MaterialTheme.shapes.large,
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, HairlineBorder),
        ) {
          Box(modifier = Modifier.fillMaxSize()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
              val step = 28.dp.toPx()
              var x = step
              while (x < size.width) {
                var y = step
                while (y < size.height) {
                  drawCircle(
                    color = ElectricTeal.copy(alpha = 0.09f),
                    radius = 1.5.dp.toPx(),
                    center = Offset(x, y),
                  )
                  y += step
                }
                x += step
              }
            }

            Column(
              modifier = Modifier.align(Alignment.Center).padding(NexSpacing.lg),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Icon(
                imageVector = Icons.Rounded.Swipe,
                contentDescription = "Touchpad Gesture Area",
                tint = ElectricTeal.copy(alpha = 0.75f),
              )
              Spacer(modifier = Modifier.height(NexSpacing.sm))
              Text(
                text = state.lastGestureLabel,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Spacer(modifier = Modifier.height(4.dp))
              Text(
                text = "Swipe to navigate · Tap to select",
                style = NexMonoTextStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        // Scroll strip placeholder
        Surface(
          modifier = Modifier.width(64.dp).fillMaxHeight().testTag("touchpad_scroll_strip"),
          shape = MaterialTheme.shapes.large,
          color = MaterialTheme.colorScheme.surface,
          border = BorderStroke(1.dp, HairlineBorder),
        ) {
          Column(
            modifier = Modifier.fillMaxSize().padding(vertical = NexSpacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
          ) {
            IconButton(
              onClick = { viewModel.onScroll(-1f) },
              modifier = Modifier.testTag("scroll_up_button"),
            ) {
              Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Scroll Up")
            }
            Text(
              text = "SCROLL",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            IconButton(
              onClick = { viewModel.onScroll(1f) },
              modifier = Modifier.testTag("scroll_down_button"),
            ) {
              Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Scroll Down")
            }
          }
        }
      }
    }
  }
}
