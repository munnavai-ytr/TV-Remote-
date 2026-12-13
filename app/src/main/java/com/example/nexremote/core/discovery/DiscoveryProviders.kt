package com.example.nexremote.core.discovery

import com.example.nexremote.domain.model.DeviceCompatibilityMatrix
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryMethod
import com.example.nexremote.domain.model.DiscoveryScanFilter
import com.example.nexremote.domain.model.EndpointProbeRecord
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import kotlinx.coroutines.flow.Flow

interface DeviceDiscoveryProvider {
  val providerId: String
  val discoveryMethod: DiscoveryMethod

  fun discover(timeoutMs: Long): Flow<List<DiscoveredDevice>>

  fun stop()
}

interface DeviceIdentifier {
  fun mergeSignals(
    existing: DiscoveredDevice?,
    candidate: DiscoveredDevice,
    endpointProbes: List<EndpointProbeRecord> = emptyList(),
  ): DiscoveredDevice
}

data class ProtocolDetectionResult(
  val host: String,
  val isReachable: Boolean,
  val androidTvV2Ready: Boolean,
  val samsungTizenReady: Boolean,
  val pairingPort6467Reachable: Boolean,
  val controlPort6466Reachable: Boolean,
  val samsungPort8001Open: Boolean,
  val samsungPort8002TlsOpen: Boolean,
  val samsungStandbyDetected: Boolean,
  val detectedProtocolName: String?,
  val recommendedProtocol: ProtocolType?,
  val recommendedPort: Int?,
  val alternateServices: List<String>,
  val testedEndpoints: List<EndpointProbeRecord>,
  val summary: String,
)

interface ProtocolDetector {
  suspend fun detectProtocols(
    host: String,
    preferredType: DeviceType? = null,
    controlPortOverride: Int? = null,
    pairingPortOverride: Int? = null,
  ): ProtocolDetectionResult
}

interface ConnectionCapabilityProvider {
  fun buildCompatibilityMatrix(
    device: TvDevice? = null,
    discovered: DiscoveredDevice? = null,
    detection: ProtocolDetectionResult? = null,
    isPaired: Boolean = device?.isPaired == true,
  ): DeviceCompatibilityMatrix
}

data class DiscoveryScanOptions(
  val timeoutMs: Long = 8_000L,
  val filter: DiscoveryScanFilter = DiscoveryScanFilter.AUTO_SMART,
  val includeSubnetFallback: Boolean = false,
)
