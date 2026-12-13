package com.example.nexremote.data.local.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice

@Entity(tableName = "devices")
data class TvDeviceEntity(
  @PrimaryKey val id: String,
  val name: String,
  val brand: String,
  val deviceType: String,
  val ipAddress: String?,
  val port: Int,
  val protocol: String,
  val lastConnected: Long?,
  val isPaired: Boolean,
  val credentialRefId: String?,
  val secondaryDeviceId: String?,
)

@Entity(tableName = "walton_groups")
data class WaltonGroupEntity(
  @PrimaryKey val groupId: String,
  val name: String,
  val primaryBoxDeviceId: String,
  val secondaryTvName: String,
  val secondaryTvModel: String,
  val cecEnabled: Boolean,
  val irEnabled: Boolean,
)

fun TvDeviceEntity.toDomain(
  isConnected: Boolean = false,
  capabilities: Set<com.example.nexremote.domain.model.DeviceCapability> = emptySet(),
): TvDevice =
  TvDevice(
    id = id,
    name = name,
    brand = runCatching { DeviceBrand.valueOf(brand) }.getOrDefault(DeviceBrand.GENERIC),
    deviceType =
      runCatching { DeviceType.valueOf(deviceType) }.getOrDefault(DeviceType.ANDROID_TV),
    ipAddress = ipAddress,
    port = port,
    protocol =
      runCatching { ProtocolType.valueOf(protocol) }.getOrDefault(ProtocolType.UNCONFIGURED),
    lastConnectedEpochMs = lastConnected,
    isPaired = isPaired,
    credentialRefId = credentialRefId,
    secondaryDeviceId = secondaryDeviceId,
    isConnected = isConnected,
    capabilities = capabilities,
  )

fun TvDevice.toEntity(): TvDeviceEntity =
  TvDeviceEntity(
    id = id,
    name = name,
    brand = brand.name,
    deviceType = deviceType.name,
    ipAddress = ipAddress,
    port = port,
    protocol = protocol.name,
    lastConnected = lastConnectedEpochMs,
    isPaired = isPaired,
    credentialRefId = credentialRefId,
    secondaryDeviceId = secondaryDeviceId,
  )
