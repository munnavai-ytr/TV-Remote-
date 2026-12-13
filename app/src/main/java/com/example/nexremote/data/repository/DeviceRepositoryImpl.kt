package com.example.nexremote.data.repository

import com.example.nexremote.data.local.db.TvDeviceDao
import com.example.nexremote.data.local.db.WaltonGroupDao
import com.example.nexremote.data.local.db.WaltonGroupEntity
import com.example.nexremote.data.local.db.toDomain
import com.example.nexremote.data.local.db.toEntity
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.model.SecondaryControlTransport
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.domain.repository.DeviceRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

@Singleton
class DeviceRepositoryImpl @Inject constructor(
  private val tvDeviceDao: TvDeviceDao,
  private val waltonGroupDao: WaltonGroupDao,
  private val driverRegistry: TvDriverRegistry,
  private val credentialRepository: CredentialRepository,
) : DeviceRepository {
  override fun observeSavedDevices(): Flow<List<TvDevice>> =
    tvDeviceDao.observeAllDevices().map { entities ->
      entities.map { entity ->
        val domain = entity.toDomain()
        val driver = driverRegistry.driverFor(domain)
        domain.copy(capabilities = driver.supportedCapabilities)
      }
    }

  override fun observeWaltonGroups(): Flow<List<WaltonCompositeGroup>> =
    combine(waltonGroupDao.observeAllGroups(), observeSavedDevices()) { groups, devices ->
      groups.mapNotNull { group ->
        val box = devices.firstOrNull { it.id == group.primaryBoxDeviceId } ?: return@mapNotNull null
        val transport =
          when {
            group.irEnabled -> SecondaryControlTransport.IR_BLASTER
            group.cecEnabled -> SecondaryControlTransport.HDMI_CEC
            else -> SecondaryControlTransport.NONE
          }
        WaltonCompositeGroup(
          groupId = group.groupId,
          name = group.name,
          primaryBoxDevice = box,
          secondaryTvName = group.secondaryTvName,
          secondaryTvModel = group.secondaryTvModel,
          preferredSecondaryTransport = transport,
          cecSupported = group.cecEnabled,
          irSupported = group.irEnabled,
        )
      }
    }

  override suspend fun getDeviceById(deviceId: String): TvDevice? {
    val entity = tvDeviceDao.getDeviceById(deviceId) ?: return null
    val domain = entity.toDomain()
    return domain.copy(capabilities = driverRegistry.driverFor(domain).supportedCapabilities)
  }

  override suspend fun saveOrUpdateDevice(device: TvDevice) {
    tvDeviceDao.upsertDevice(device.toEntity())
  }

  override suspend fun renameDevice(deviceId: String, newName: String) {
    val clean = newName.trim()
    if (clean.isNotEmpty()) {
      tvDeviceDao.renameDevice(deviceId, clean)
    }
  }

  override suspend fun markPaired(deviceId: String, credentialRefId: String) {
    tvDeviceDao.markPaired(deviceId, credentialRefId)
  }

  override suspend fun clearPairing(deviceId: String) {
    tvDeviceDao.clearPairing(deviceId)
  }

  override suspend fun updateLastConnected(deviceId: String, timestampMs: Long) {
    tvDeviceDao.updateLastConnected(deviceId, timestampMs)
  }

  override suspend fun deleteDevice(deviceId: String) {
    val existing = tvDeviceDao.getDeviceById(deviceId)
    existing?.credentialRefId?.let { refId -> credentialRepository.deleteSecret(refId) }
    tvDeviceDao.deleteDeviceById(deviceId)
  }

  override suspend fun saveWaltonGroup(
    name: String,
    primaryBoxDeviceId: String,
    secondaryTvName: String,
    secondaryTvModel: String,
    cecEnabled: Boolean,
    irEnabled: Boolean,
  ) {
    val entity =
      WaltonGroupEntity(
        groupId = "walton_${UUID.randomUUID()}",
        name = name,
        primaryBoxDeviceId = primaryBoxDeviceId,
        secondaryTvName = secondaryTvName,
        secondaryTvModel = secondaryTvModel,
        cecEnabled = cecEnabled,
        irEnabled = irEnabled,
      )
    waltonGroupDao.upsertGroup(entity)
  }

  override suspend fun deleteWaltonGroup(groupId: String) {
    waltonGroupDao.deleteGroupById(groupId)
  }
}
