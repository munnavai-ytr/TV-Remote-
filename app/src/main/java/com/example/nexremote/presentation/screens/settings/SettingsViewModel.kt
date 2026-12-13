package com.example.nexremote.presentation.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexremote.domain.model.AppSettings
import com.example.nexremote.domain.model.DefaultRemoteLayout
import com.example.nexremote.domain.model.LanguagePreference
import com.example.nexremote.domain.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
  private val settingsRepository: SettingsRepository
) : ViewModel() {
  val settings: StateFlow<AppSettings> =
    settingsRepository.settings.stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000),
      initialValue = AppSettings(),
    )

  fun setHapticFeedback(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setHapticFeedback(enabled) }
  }

  fun setSoundEffects(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setSoundEffects(enabled) }
  }

  fun setAutoReconnect(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setAutoReconnect(enabled) }
  }

  fun setKeepScreenAwake(enabled: Boolean) {
    viewModelScope.launch { settingsRepository.setKeepScreenAwake(enabled) }
  }

  fun setDefaultRemoteLayout(layout: DefaultRemoteLayout) {
    viewModelScope.launch { settingsRepository.setDefaultRemoteLayout(layout) }
  }

  fun setLanguagePreference(language: LanguagePreference) {
    viewModelScope.launch { settingsRepository.setLanguagePreference(language) }
  }
}
