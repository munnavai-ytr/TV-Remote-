package com.example.nexremote.domain.repository

import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryScanFilter
import com.example.nexremote.domain.model.DiscoveryScanStage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

sealed interface DiscoveryStatus {
  data object Idle : DiscoveryStatus

  data class Scanning(
    val activeProtocols: List<String>,
    val currentStage: DiscoveryScanStage = DiscoveryScanStage.SEARCHING_ANDROID_TV_MDNS,
    val completedStages: Set<DiscoveryScanStage> = emptySet(),
    val elapsedMs: Long = 0L,
    val filter: DiscoveryScanFilter = DiscoveryScanFilter.AUTO_SMART,
    val subnetFallbackEnabled: Boolean = false,
  ) : DiscoveryStatus

  data class Completed(
    val count: Int,
    val durationMs: Long = 0L,
    val completedStages: Set<DiscoveryScanStage> = emptySet(),
  ) : DiscoveryStatus

  data class Error(
    val message: String,
    val isNetworkUnavailable: Boolean = false,
    val isPermissionDenied: Boolean = false,
  ) : DiscoveryStatus
}

interface DiscoveryRepository {
  val discoveredDevices: StateFlow<List<DiscoveredDevice>>
  val discoveryStatus: StateFlow<DiscoveryStatus>

  suspend fun startScan(timeoutMs: Long = 8_000L): Flow<List<DiscoveredDevice>>

  suspend fun startScan(
    timeoutMs: Long = 8_000L,
    filter: DiscoveryScanFilter = DiscoveryScanFilter.AUTO_SMART,
    includeSubnetFallback: Boolean = false,
  ): Flow<List<DiscoveredDevice>> = startScan(timeoutMs)

  fun stopScan()

  fun clearResults()
}
