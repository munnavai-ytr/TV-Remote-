package com.example.nexremote.presentation.screens.settings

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.nexremote.domain.model.DefaultRemoteLayout
import com.example.nexremote.domain.model.LanguagePreference
import com.example.nexremote.presentation.components.HairlineSurfaceCard
import com.example.nexremote.presentation.components.NexRemoteTopBar
import com.example.nexremote.presentation.components.SectionHeader
import com.example.nexremote.presentation.theme.HairlineSubtle
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  modifier: Modifier = Modifier,
  viewModel: SettingsViewModel = hiltViewModel(),
) {
  val settings by viewModel.settings.collectAsStateWithLifecycle()

  Column(
    modifier = modifier.fillMaxSize(),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    NexRemoteTopBar(
      title = "Settings",
      subtitle = "PREFERENCES & HARDWARE",
    )

    LazyColumn(
      modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
      contentPadding = PaddingValues(horizontal = NexSpacing.lg, vertical = NexSpacing.md),
      verticalArrangement = Arrangement.spacedBy(NexSpacing.lg),
    ) {
      item { SectionHeader(title = "Remote Feedback & Session") }

      item {
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          SettingSwitchRow(
            title = "Haptic Feedback",
            subtitle = "Tactile vibration on D-pad and button presses",
            checked = settings.hapticFeedbackEnabled,
            onCheckedChange = viewModel::setHapticFeedback,
            testTag = "setting_haptic_switch",
          )
          HorizontalDivider(color = HairlineSubtle)
          SettingSwitchRow(
            title = "Sound Effects",
            subtitle = "Subtle audio click for remote actions",
            checked = settings.soundEffectsEnabled,
            onCheckedChange = viewModel::setSoundEffects,
            testTag = "setting_sound_switch",
          )
          HorizontalDivider(color = HairlineSubtle)
          SettingSwitchRow(
            title = "Auto Reconnect",
            subtitle = "Reconnect to last paired TV on app launch",
            checked = settings.autoReconnectEnabled,
            onCheckedChange = viewModel::setAutoReconnect,
            testTag = "setting_reconnect_switch",
          )
          HorizontalDivider(color = HairlineSubtle)
          SettingSwitchRow(
            title = "Keep Screen Awake",
            subtitle = "Prevent display sleep while using remote controls",
            checked = settings.keepScreenAwake,
            onCheckedChange = viewModel::setKeepScreenAwake,
            testTag = "setting_awake_switch",
          )
        }
      }

      item { SectionHeader(title = "Default Remote Layout") }

      item {
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(NexSpacing.xs),
          ) {
            DefaultRemoteLayout.entries.forEach { layout ->
              FilterChip(
                selected = settings.defaultRemoteLayout == layout,
                onClick = { viewModel.setDefaultRemoteLayout(layout) },
                label = { Text(layout.label) },
              )
            }
          }
        }
      }

      item { SectionHeader(title = "Language Preference") }

      item {
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(NexSpacing.xs),
          ) {
            LanguagePreference.entries.forEach { language ->
              FilterChip(
                selected = settings.languagePreference == language,
                onClick = { viewModel.setLanguagePreference(language) },
                label = { Text(language.label) },
              )
            }
          }
        }
      }

      item { SectionHeader(title = "About NEXREMOTE") }

      item {
        HairlineSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Text(
            text = "NEXREMOTE Universal Smart TV Remote",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Spacer(modifier = Modifier.height(4.dp))
          Text(
            text = "Version ${BuildConfig.VERSION_NAME} · Universal Smart TV Remote",
            style = NexMonoTextStyle,
            color = MaterialTheme.colorScheme.primary,
          )
          Spacer(modifier = Modifier.height(NexSpacing.sm))
          Text(
            text =
              "Built for Android TV, Google TV, Android TV Boxes, Samsung Tizen Smart TVs, and Walton TV + External Android TV Box composite setups. All pairing credentials are isolated in Android Keystore.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
}

@Composable
private fun SettingSwitchRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  testTag: String,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.titleMedium)
      Text(
        subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      modifier = Modifier.testTag(testTag),
    )
  }
}
