package com.example.nexremote.domain.repository

import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import kotlinx.coroutines.flow.Flow

interface DeviceRepository {
  fun observeSavedDevices(): Flow<List<TvDevice>>

  fun observeWaltonGroups(): Flow<List<WaltonCompositeGroup>>

  suspend fun getDeviceById(deviceId: String): TvDevice?

  suspend fun saveOrUpdateDevice(device: TvDevice)

  suspend fun renameDevice(deviceId: String, newName: String)

  suspend fun markPaired(deviceId: String, credentialRefId: String)

  suspend fun clearPairing(deviceId: String)

  suspend fun updateLastConnected(deviceId: String, timestampMs: Long)

  suspend fun deleteDevice(deviceId: String)

  suspend fun saveWaltonGroup(
    name: String,
    primaryBoxDeviceId: String,
    secondaryTvName: String,
    secondaryTvModel: String,
    cecEnabled: Boolean,
    irEnabled: Boolean,
  )

  suspend fun deleteWaltonGroup(groupId: String)
}
