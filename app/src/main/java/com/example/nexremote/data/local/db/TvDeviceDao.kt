package com.example.nexremote.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TvDeviceDao {
  @Query("SELECT * FROM devices ORDER BY COALESCE(lastConnected, 0) DESC, name ASC")
  fun observeAllDevices(): Flow<List<TvDeviceEntity>>

  @Query("SELECT * FROM devices WHERE id = :deviceId LIMIT 1")
  suspend fun getDeviceById(deviceId: String): TvDeviceEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertDevice(entity: TvDeviceEntity)

  @Query("UPDATE devices SET name = :newName WHERE id = :deviceId")
  suspend fun renameDevice(deviceId: String, newName: String)

  @Query("UPDATE devices SET isPaired = 1, credentialRefId = :credentialRefId WHERE id = :deviceId")
  suspend fun markPaired(deviceId: String, credentialRefId: String)

  @Query("UPDATE devices SET isPaired = 0, credentialRefId = NULL WHERE id = :deviceId")
  suspend fun clearPairing(deviceId: String)

  @Query("UPDATE devices SET lastConnected = :timestampMs WHERE id = :deviceId")
  suspend fun updateLastConnected(deviceId: String, timestampMs: Long)

  @Query("DELETE FROM devices WHERE id = :deviceId")
  suspend fun deleteDeviceById(deviceId: String)
}

@Dao
interface WaltonGroupDao {
  @Query("SELECT * FROM walton_groups ORDER BY name ASC")
  fun observeAllGroups(): Flow<List<WaltonGroupEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertGroup(entity: WaltonGroupEntity)

  @Query("DELETE FROM walton_groups WHERE groupId = :groupId")
  suspend fun deleteGroupById(groupId: String)
}
