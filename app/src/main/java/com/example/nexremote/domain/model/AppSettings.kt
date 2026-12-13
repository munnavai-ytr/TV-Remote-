package com.example.nexremote.domain.model

enum class DefaultRemoteLayout(val label: String) {
  STANDARD("Standard Remote"),
  TOUCHPAD("Touchpad Focus"),
  COMPACT("Compact D-Pad"),
}

enum class LanguagePreference(val label: String, val code: String) {
  SYSTEM("System Default", "system"),
  ENGLISH("English", "en"),
  BENGALI("বাংলা (Bengali)", "bn"),
}

data class AppSettings(
  val hapticFeedbackEnabled: Boolean = true,
  val soundEffectsEnabled: Boolean = false,
  val autoReconnectEnabled: Boolean = true,
  val keepScreenAwake: Boolean = true,
  val defaultRemoteLayout: DefaultRemoteLayout = DefaultRemoteLayout.STANDARD,
  val languagePreference: LanguagePreference = LanguagePreference.SYSTEM,
)
