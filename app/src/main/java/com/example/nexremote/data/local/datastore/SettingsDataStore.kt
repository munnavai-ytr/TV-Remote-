package com.example.nexremote.data.local.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.nexremote.domain.model.AppSettings
import com.example.nexremote.domain.model.DefaultRemoteLayout
import com.example.nexremote.domain.model.LanguagePreference
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.nexRemoteSettingsDataStore: DataStore<Preferences> by
  preferencesDataStore(name = "nexremote_settings")

@Singleton
class SettingsDataStore @Inject constructor(@ApplicationContext private val context: Context) {
  private object Keys {
    val HAPTIC = booleanPreferencesKey("haptic_feedback")
    val SOUND = booleanPreferencesKey("sound_effects")
    val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
    val KEEP_AWAKE = booleanPreferencesKey("keep_screen_awake")
    val DEFAULT_LAYOUT = stringPreferencesKey("default_remote_layout")
    val LANGUAGE = stringPreferencesKey("language_preference")
  }

  val settingsFlow: Flow<AppSettings> =
    context.nexRemoteSettingsDataStore.data.map { prefs ->
      AppSettings(
        hapticFeedbackEnabled = prefs[Keys.HAPTIC] ?: true,
        soundEffectsEnabled = prefs[Keys.SOUND] ?: false,
        autoReconnectEnabled = prefs[Keys.AUTO_RECONNECT] ?: true,
        keepScreenAwake = prefs[Keys.KEEP_AWAKE] ?: true,
        defaultRemoteLayout =
          prefs[Keys.DEFAULT_LAYOUT]
            ?.let { raw -> runCatching { DefaultRemoteLayout.valueOf(raw) }.getOrNull() }
            ?: DefaultRemoteLayout.STANDARD,
        languagePreference =
          prefs[Keys.LANGUAGE]
            ?.let { raw -> runCatching { LanguagePreference.valueOf(raw) }.getOrNull() }
            ?: LanguagePreference.SYSTEM,
      )
    }

  suspend fun setHapticFeedback(enabled: Boolean) {
    context.nexRemoteSettingsDataStore.edit { it[Keys.HAPTIC] = enabled }
  }

  suspend fun setSoundEffects(enabled: Boolean) {
    context.nexRemoteSettingsDataStore.edit { it[Keys.SOUND] = enabled }
  }

  suspend fun setAutoReconnect(enabled: Boolean) {
    context.nexRemoteSettingsDataStore.edit { it[Keys.AUTO_RECONNECT] = enabled }
  }

  suspend fun setKeepScreenAwake(enabled: Boolean) {
    context.nexRemoteSettingsDataStore.edit { it[Keys.KEEP_AWAKE] = enabled }
  }

  suspend fun setDefaultRemoteLayout(layout: DefaultRemoteLayout) {
    context.nexRemoteSettingsDataStore.edit { it[Keys.DEFAULT_LAYOUT] = layout.name }
  }

  suspend fun setLanguagePreference(language: LanguagePreference) {
    context.nexRemoteSettingsDataStore.edit { it[Keys.LANGUAGE] = language.name }
  }
}
