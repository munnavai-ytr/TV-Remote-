package com.example.nexremote.domain.model

enum class ProtocolType(val displayName: String, val defaultPort: Int) {
  ANDROID_TV_REMOTE_V2("Android TV Remote v2", 6466),
  SAMSUNG_TIZEN_WS("Samsung Tizen WebSocket", 8002),
  ANDROID_BOX_BRIDGE("Android Box Network Bridge", 6466),
  ADB_NETWORK("ADB Wi-Fi", 5555),
  WALTON_COMPOSITE("Walton Composite (Box + Display)", 6466),
  HDMI_CEC_BRIDGE("HDMI-CEC Bridge", 0),
  IR_BLASTER("Infrared (IR) Blaster", 0),
  UNCONFIGURED("Unconfigured", 0),
}
