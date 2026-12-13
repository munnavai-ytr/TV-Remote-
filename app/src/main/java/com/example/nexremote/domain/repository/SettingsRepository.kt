package com.example.nexremote.domain.repository

import com.example.nexremote.domain.model.AppSettings
import com.example.nexremote.domain.model.DefaultRemoteLayout
import com.example.nexremote.domain.model.LanguagePreference
import kotlinx.coroutines.flow.Flow

interface SettingsRepository {
  val settings: Flow<AppSettings>

  suspend fun setHapticFeedback(enabled: Boolean)

  suspend fun setSoundEffects(enabled: Boolean)

  suspend fun setAutoReconnect(enabled: Boolean)

  suspend fun setKeepScreenAwake(enabled: Boolean)

  suspend fun setDefaultRemoteLayout(layout: DefaultRemoteLayout)

  suspend fun setLanguagePreference(language: LanguagePreference)
}
