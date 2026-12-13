package com.example.nexremote.domain.model

enum class DeviceType(val displayName: String, val shortLabel: String) {
  ANDROID_TV("Android TV", "Android TV"),
  GOOGLE_TV("Google TV", "Google TV"),
  ANDROID_TV_BOX("Android TV Box", "TV Box"),
  SAMSUNG_SMART_TV("Samsung Smart TV", "Tizen TV"),
  WALTON_TV_WITH_BOX("Walton TV + Android Box", "Walton Combo"),
}
