package com.example.nexremote.core.discovery

import com.example.nexremote.domain.model.DiscoveredDevice
import kotlinx.coroutines.flow.Flow

interface LocalDiscoveryService {
  val serviceName: String

  fun discover(timeoutMs: Long): Flow<List<DiscoveredDevice>>

  fun stop()
}
