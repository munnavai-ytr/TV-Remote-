package com.example.nexremote.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
  entities = [TvDeviceEntity::class, WaltonGroupEntity::class],
  version = 1,
  exportSchema = false,
)
abstract class NexRemoteDatabase : RoomDatabase() {
  abstract fun tvDeviceDao(): TvDeviceDao

  abstract fun waltonGroupDao(): WaltonGroupDao
}
