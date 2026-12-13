package com.example.nexremote.presentation.screens.keyboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexremote.presentation.components.ErrorStateBanner
import com.example.nexremote.presentation.components.HairlineSurfaceCard
import com.example.nexremote.presentation.components.NexRemoteTopBar
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing

@Composable
fun KeyboardScreen(
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: KeyboardViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NexRemoteTopBar(
      title = "TV Keyboard",
      subtitle = state.activeDevice?.name ?: "No active TV",
      onBackClick = onBackClick,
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
      if (state.activeDevice != null && !state.supportsTextInput) {
        ErrorStateBanner(
          message =
            "${state.activeDevice!!.name} (${state.activeDevice!!.protocol.displayName}) does not report mobile text input support.",
          isWarning = false,
        )
      } else if (!state.isConnected) {
        ErrorStateBanner(
          message =
            "No TV is actively connected. Compose English or বাংলা (Bengali) Unicode text, and connect to a TV to send.",
          isWarning = true,
        )
      } else if (!state.imeState.isImeSessionReady) {
        ErrorStateBanner(
          message =
            "Connected to ${state.activeDevice?.name ?: "TV"}, waiting for Android TV IME service. Open a search or text field on the TV screen.",
          isWarning = true,
          modifier = Modifier.testTag("keyboard_ime_waiting_banner"),
        )
      }

      if (!state.statusMessage.isNullOrBlank()) {
        ErrorStateBanner(
          message = state.statusMessage!!,
          isWarning = true,
          modifier = Modifier.testTag("keyboard_status_banner"),
        )
      }

      HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Text(
          text = "English & বাংলা (Bengali Unicode)",
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text =
            when {
              state.isConnected && state.imeState.isFieldFocused ->
                "TV field active${state.imeState.fieldLabel?.let { " ($it)" }.orEmpty()} · Current TV text: \"${state.imeState.currentText}\""
              state.isConnected && state.imeState.isImeSessionReady ->
                "Android TV IME ready (counter=${state.imeState.imeCounter}). Focus a text box on TV and tap Send."
              state.activeDevice != null && !state.supportsUnicode ->
                "Note: Connected TV driver may only support ASCII text; Bengali Unicode will be verified per TV firmware."
              else ->
                "Full UTF-8 / Unicode text input enabled for search bars and login fields."
            },
          style = NexMonoTextStyle,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(NexSpacing.md))

        OutlinedTextField(
          value = state.text,
          onValueChange = viewModel::onTextChanged,
          label = { Text("Type text for TV") },
          placeholder = { Text("Search movies, YouTube, অথবা বাংলায় লিখুন...") },
          minLines = 3,
          maxLines = 5,
          modifier = Modifier.fillMaxWidth().testTag("keyboard_text_input"),
        )

        Spacer(modifier = Modifier.height(NexSpacing.md))

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
        ) {
          Button(
            onClick = viewModel::sendCurrentText,
            modifier = Modifier.weight(1f).testTag("keyboard_send_button"),
          ) {
            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null)
            Spacer(modifier = Modifier.width(6.dp))
            Text("Send")
          }
          OutlinedButton(
            onClick = viewModel::clearAll,
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier.testTag("keyboard_clear_button"),
          ) {
            Icon(Icons.Rounded.Clear, contentDescription = null)
            Spacer(modifier = Modifier.width(4.dp))
            Text("Clear")
          }
        }

        Spacer(modifier = Modifier.height(NexSpacing.sm))

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
        ) {
          OutlinedButton(
            onClick = viewModel::sendBackspace,
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier.weight(1f).testTag("keyboard_backspace_button"),
          ) {
            Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = null)
            Spacer(modifier = Modifier.width(6.dp))
            Text("Backspace")
          }
          OutlinedButton(
            onClick = viewModel::sendEnter,
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier.weight(1f).testTag("keyboard_enter_button"),
          ) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardReturn, contentDescription = null)
            Spacer(modifier = Modifier.width(6.dp))
            Text("Enter")
          }
        }
      }
    }
  }
}
