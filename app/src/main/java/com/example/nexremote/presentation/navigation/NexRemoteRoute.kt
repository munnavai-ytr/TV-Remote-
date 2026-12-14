package com.example.nexremote.presentation.navigation

import kotlinx.serialization.Serializable

sealed interface NexRemoteRoute {
  @Serializable data object Home : NexRemoteRoute

  @Serializable data object Remote : NexRemoteRoute

  @Serializable data object Devices : NexRemoteRoute

  @Serializable data object Settings : NexRemoteRoute

  @Serializable data object Discovery : NexRemoteRoute

  @Serializable
  data class DeviceDetail(
    val deviceId: String,
    val hostAddress: String? = null,
  ) : NexRemoteRoute

  @Serializable
  data class Diagnostics(
    val hostAddress: String? = null,
    val deviceName: String? = null,
    val deviceId: String? = null,
    val protocol: String? = null,
  ) : NexRemoteRoute

  @Serializable
  data class Pairing(
    val deviceId: String,
    val name: String,
    val hostAddress: String,
    val port: Int,
    val brand: String,
    val deviceType: String,
    val protocol: String,
  ) : NexRemoteRoute

  @Serializable data object Touchpad : NexRemoteRoute

  @Serializable data object Keyboard : NexRemoteRoute
}
