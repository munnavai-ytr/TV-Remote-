package com.example.nexremote.domain.model

data class TvDevice(
  val id: String,
  val name: String,
  val brand: DeviceBrand,
  val deviceType: DeviceType,
  val ipAddress: String?,
  val port: Int,
  val protocol: ProtocolType,
  val lastConnectedEpochMs: Long?,
  val isPaired: Boolean,
  val credentialRefId: String? = null,
  val secondaryDeviceId: String? = null,
  val isConnected: Boolean = false,
  val capabilities: Set<DeviceCapability> = emptySet(),
)
