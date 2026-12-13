package com.example.nexremote.domain.model

enum class DeviceCapability(val label: String) {
  DPAD_NAVIGATION("D-Pad Navigation"),
  VOLUME_CONTROL("Volume & Mute"),
  POWER_CONTROL("Power Toggle"),
  TEXT_INPUT("Mobile Keyboard"),
  UNICODE_TEXT_INPUT("Unicode / Bengali Text"),
  TOUCHPAD_POINTER("Touchpad Gestures"),
  SCROLL_GESTURE("Scroll Control"),
  MEDIA_PLAYBACK("Media Playback"),
  HDMI_CEC_SECONDARY("HDMI-CEC Secondary Display"),
  IR_SECONDARY("IR Secondary Display"),
}

data class CapabilityStatus(
  val capability: DeviceCapability,
  val isSupported: Boolean,
  val note: String? = null,
)
