package com.example.nexremote.core.discovery

import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryScanFilter
import com.example.nexremote.domain.model.DiscoveryScanStage
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.drivers.androidtv.AndroidTvProbeOutcome
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.samsung.SamsungProbeOutcome
import com.example.nexremote.drivers.samsung.SamsungTizenDeviceProbe
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

data class LiveScanProgress(
  val currentStage: DiscoveryScanStage = DiscoveryScanStage.CHECKING_NETWORK,
  val completedStages: Set<DiscoveryScanStage> = emptySet(),
  val activeProtocols: List<String> = emptyList(),
  val startedAtMs: Long = 0L,
)

@Singleton
class CompositeLocalDiscoveryService @Inject constructor(
  private val nsdService: NsdLocalDiscoveryService,
  private val ssdpService: SsdpDiscoveryService,
  private val subnetFallbackProvider: SubnetFallbackDiscoveryProvider,
  private val deviceIdentifier: DeviceIdentifier,
  private val androidTvProbe: AndroidTvProtocolProbe,
  private val samsungProbe: SamsungTizenDeviceProbe,
) : LocalDiscoveryService {
  override val serviceName: String = "mDNS + SSDP + Smart Probe"

  private val _liveProgress = MutableStateFlow(LiveScanProgress())
  val liveProgress: StateFlow<LiveScanProgress> = _liveProgress.asStateFlow()

  override fun discover(timeoutMs: Long): Flow<List<DiscoveredDevice>> =
    discoverWithOptions(
      DiscoveryScanOptions(
        timeoutMs = timeoutMs,
        filter = DiscoveryScanFilter.AUTO_SMART,
        includeSubnetFallback = false,
      )
    )

  fun discoverWithOptions(options: DiscoveryScanOptions): Flow<List<DiscoveredDevice>> = channelFlow {
    val startedAt = System.currentTimeMillis()
    val merged = ConcurrentHashMap<String, DiscoveredDevice>()
    val completedStages = mutableSetOf(
      DiscoveryScanStage.CHECKING_NETWORK,
      DiscoveryScanStage.CHECKING_PERMISSIONS,
    )

    fun updateStage(stage: DiscoveryScanStage, protocols: List<String>) {
      _liveProgress.value =
        LiveScanProgress(
          currentStage = stage,
          completedStages = completedStages.toSet(),
          activeProtocols = protocols,
          startedAtMs = startedAt,
        )
    }

    val activeProtocolNames =
      buildList {
        add("mDNS (_androidtvremote2._tcp, _googlecast._tcp)")
        add("SSDP / UPnP XML")
        if (options.includeSubnetFallback) add("Bounded Local Subnet Probe")
      }

    updateStage(DiscoveryScanStage.SEARCHING_ANDROID_TV_MDNS, activeProtocolNames)

    val nsdJob = launch {
      runCatching {
        nsdService.discover(options.timeoutMs).collect { items ->
          items.forEach { candidate ->
            if (matchesFilter(candidate, options.filter)) {
              merged[candidate.hostAddress] =
                deviceIdentifier.mergeSignals(merged[candidate.hostAddress], candidate)
            }
          }
          send(merged.values.sortedBy { it.name })
        }
      }.onFailure { err ->
        NexRemoteLogger.w("Discovery", "NSD stream warning: ${err.localizedMessage}")
      }
      completedStages.add(DiscoveryScanStage.SEARCHING_ANDROID_TV_MDNS)
      updateStage(DiscoveryScanStage.SEARCHING_SSDP_UPNP, activeProtocolNames)
    }

    val ssdpJob = launch {
      runCatching {
        ssdpService.discover(options.timeoutMs).collect { items ->
          items.forEach { candidate ->
            if (matchesFilter(candidate, options.filter)) {
              merged[candidate.hostAddress] =
                deviceIdentifier.mergeSignals(merged[candidate.hostAddress], candidate)
            }
          }
          send(merged.values.sortedBy { it.name })
        }
      }.onFailure { err ->
        NexRemoteLogger.w("Discovery", "SSDP stream warning: ${err.localizedMessage}")
      }
      completedStages.add(DiscoveryScanStage.SEARCHING_SSDP_UPNP)
    }

    nsdJob.join()
    ssdpJob.join()

    if (options.includeSubnetFallback || (merged.isEmpty() && options.filter != DiscoveryScanFilter.AUTO_SMART)) {
      if (options.includeSubnetFallback) {
        updateStage(DiscoveryScanStage.RUNNING_SUBNET_AND_PROTOCOL_PROBES, activeProtocolNames)
        runCatching {
          subnetFallbackProvider.discover(timeoutMs = 3_800L).collect { fallbackItems ->
            fallbackItems.forEach { candidate ->
              if (matchesFilter(candidate, options.filter)) {
                merged[candidate.hostAddress] =
                  deviceIdentifier.mergeSignals(merged[candidate.hostAddress], candidate)
              }
            }
            send(merged.values.sortedBy { it.name })
          }
        }
      }
    }
    completedStages.add(DiscoveryScanStage.RUNNING_SUBNET_AND_PROTOCOL_PROBES)

    updateStage(DiscoveryScanStage.IDENTIFYING_DEVICES, activeProtocolNames)
    completedStages.add(DiscoveryScanStage.IDENTIFYING_DEVICES)

    updateStage(DiscoveryScanStage.TESTING_CONNECTION_METHODS, activeProtocolNames)
    // Verify real endpoints for discovered devices without blocking excessively
    coroutineScope {
      merged.values.toList().map { device ->
        async {
          val verified = verifyDiscoveredCompatibility(device)
          merged[device.hostAddress] = verified
        }
      }.awaitAll()
    }
    completedStages.add(DiscoveryScanStage.TESTING_CONNECTION_METHODS)

    updateStage(DiscoveryScanStage.PREPARING_RESULTS, activeProtocolNames)
    completedStages.add(DiscoveryScanStage.PREPARING_RESULTS)
    _liveProgress.value =
      LiveScanProgress(
        currentStage = DiscoveryScanStage.PREPARING_RESULTS,
        completedStages = completedStages.toSet(),
        activeProtocols = activeProtocolNames,
        startedAtMs = startedAt,
      )

    send(merged.values.sortedBy { it.name })
  }

  private suspend fun verifyDiscoveredCompatibility(device: DiscoveredDevice): DiscoveredDevice {
    return when (device.inferredBrand) {
      DeviceBrand.SAMSUNG -> {
        when (val sam = samsungProbe.probeHost(device.hostAddress, device.port.takeIf { it > 0 } ?: 8002)) {
          is SamsungProbeOutcome.Compatible ->
            device.copy(
              name = sam.info.name.ifBlank { device.name },
              model = sam.info.modelName ?: device.model,
              osLabel = sam.info.os ?: "Tizen",
              port = sam.port,
              protocolHint = ProtocolType.SAMSUNG_TIZEN_WS,
              compatibilityStatus = CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED,
              detectedProtocols = (device.detectedProtocols + "Samsung Tizen WebSocket (${sam.port})").distinct(),
              readinessSummary = "Samsung Tizen Remote ready; TV screen approval required on first pair.",
              connectionMethodsSummary = listOf("Samsung Tizen WSS (:${sam.port})", "REST Info (/api/v2/)"),
            )
          is SamsungProbeOutcome.TvInStandby ->
            device.copy(
              name = sam.info.name.ifBlank { device.name },
              model = sam.info.modelName ?: device.model,
              compatibilityStatus = CompatibilityStatus.PARTIALLY_COMPATIBLE,
              readinessSummary = "Samsung TV appears in standby. Power it on before pairing.",
              connectionMethodsSummary = listOf("Samsung Tizen (/api/v2/ standby)"),
            )
          is SamsungProbeOutcome.UnsupportedModel ->
            device.copy(
              compatibilityStatus = CompatibilityStatus.UNSUPPORTED,
              readinessSummary = sam.reason,
            )
          else -> device
        }
      }
      else -> {
        val diag = androidTvProbe.diagnoseEndpoints(
          rawHost = device.hostAddress,
          controlPortOverride = null,
          pairingPortOverride = null,
          scanAlternateServices = true,
        )
        val allProbes = (listOf(diag.pairingProbe, diag.controlProbe) + diag.alternateProbes)
          .filter { it.status != EndpointCheckStatus.TIMED_OUT && it.status != EndpointCheckStatus.CONNECTION_REFUSED }
        val recordedProbes =
          (listOf(diag.pairingProbe, diag.controlProbe) + diag.alternateProbes).distinctBy { it.port }

        when (val outcome = diag.outcome) {
          is AndroidTvProbeOutcome.Compatible -> {
            val status =
              if (outcome.pairingEndpointTlsVerified) CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED
              else CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2
            device.copy(
              port = outcome.controlPort,
              protocolHint =
                if (device.inferredDeviceType == DeviceType.ANDROID_TV_BOX) ProtocolType.ANDROID_BOX_BRIDGE
                else ProtocolType.ANDROID_TV_REMOTE_V2,
              compatibilityStatus = status,
              detectedProtocols = (device.detectedProtocols + "Android TV Remote v2 (6467/6466)").distinct(),
              testedEndpoints = recordedProbes,
              readinessSummary = "Android TV Remote v2 verified (pairing 6467, control 6466). Ready to pair.",
              connectionMethodsSummary =
                buildList {
                  if (outcome.pairingEndpointTlsVerified) add("TLS Pairing (:${outcome.pairingPort})")
                  if (outcome.controlEndpointReachable) add("TLS Control (:${outcome.controlPort})")
                },
            )
          }
          is AndroidTvProbeOutcome.UnsupportedDevice -> {
            val isCastOnly = outcome.detectedAlternateServices.any { it.contains("Cast") }
            val hasAdb = outcome.detectedAlternateServices.any { it.contains("ADB") }
            val unknownOnly =
              device.compatibilityStatus == CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN &&
                outcome.detectedAlternateServices.isEmpty()
            device.copy(
              compatibilityStatus =
                if (unknownOnly) CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN
                else CompatibilityStatus.UNSUPPORTED,
              testedEndpoints = recordedProbes,
              detectedProtocols = (device.detectedProtocols + outcome.detectedAlternateServices).distinct(),
              readinessSummary =
                when {
                  isCastOnly && hasAdb ->
                    "Responds on Cast & ADB TCP, but Android TV Remote v2 (6467/6466) is not running."
                  isCastOnly ->
                    "Cast service detected without Android TV Remote v2 (6467/6466)."
                  else -> outcome.error.userMessage
                },
              connectionMethodsSummary = allProbes.map { it.label },
            )
          }
          is AndroidTvProbeOutcome.RemoteServiceNotAvailable ->
            device.copy(
              compatibilityStatus = CompatibilityStatus.UNSUPPORTED,
              testedEndpoints = recordedProbes,
              readinessSummary = outcome.error.userMessage,
            )
          is AndroidTvProbeOutcome.ConnectionTimeout,
          is AndroidTvProbeOutcome.DeviceUnreachable ->
            device.copy(
              compatibilityStatus =
                if (device.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2) {
                  CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION
                } else {
                  device.compatibilityStatus
                },
              testedEndpoints = recordedProbes,
              readinessSummary = "Detected via broadcast; endpoint probe timed out or refused.",
            )
          is AndroidTvProbeOutcome.InvalidAddress -> device
        }
      }
    }
  }

  private fun matchesFilter(device: DiscoveredDevice, filter: DiscoveryScanFilter): Boolean =
    when (filter) {
      DiscoveryScanFilter.AUTO_SMART -> true
      DiscoveryScanFilter.ANDROID_GOOGLE_TV ->
        device.inferredDeviceType == DeviceType.ANDROID_TV ||
          device.inferredDeviceType == DeviceType.GOOGLE_TV ||
          device.inferredBrand == DeviceBrand.ANDROID_TV ||
          device.inferredBrand == DeviceBrand.GOOGLE_TV
      DiscoveryScanFilter.SAMSUNG_TIZEN ->
        device.inferredBrand == DeviceBrand.SAMSUNG ||
          device.inferredDeviceType == DeviceType.SAMSUNG_SMART_TV
      DiscoveryScanFilter.TV_BOX ->
        device.inferredDeviceType == DeviceType.ANDROID_TV_BOX ||
          device.inferredBrand == DeviceBrand.ANDROID_BOX
      DiscoveryScanFilter.OTHER_SMART_TV ->
        device.inferredBrand == DeviceBrand.GENERIC ||
          device.compatibilityStatus == CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN
    }

  override fun stop() {
    nsdService.stop()
    ssdpService.stop()
    subnetFallbackProvider.stop()
  }
}
