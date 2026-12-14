package com.example.nexremote.core.discovery

import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryScanFilter
import com.example.nexremote.domain.model.DiscoveryScanStage
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.EndpointProbeRecord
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
  override val serviceName: String = "mDNS + SSDP + Full Subnet Smart Probe"

  private val _liveProgress = MutableStateFlow(LiveScanProgress())
  val liveProgress: StateFlow<LiveScanProgress> = _liveProgress.asStateFlow()

  override fun discover(timeoutMs: Long): Flow<List<DiscoveredDevice>> =
    discoverWithOptions(
      DiscoveryScanOptions(
        timeoutMs = timeoutMs,
        filter = DiscoveryScanFilter.AUTO_SMART,
        includeSubnetFallback = true,
      )
    )

  fun discoverWithOptions(options: DiscoveryScanOptions): Flow<List<DiscoveredDevice>> = channelFlow {
    val startedAt = System.currentTimeMillis()
    val merged = ConcurrentHashMap<String, DiscoveredDevice>()
    val completedStages =
      mutableSetOf(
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
        if (options.includeSubnetFallback) add("Full /24 Subnet Scan")
      }

    fun mergeCandidate(candidate: DiscoveredDevice) {
      merged.compute(candidate.hostAddress) { _, existing ->
        deviceIdentifier.mergeSignals(existing, candidate)
      }
    }

    fun currentFilteredSnapshot(): List<DiscoveredDevice> =
      merged.values
        .filter { matchesFilter(it, options.filter) }
        .sortedBy { it.name }

    updateStage(DiscoveryScanStage.SEARCHING_ANDROID_TV_MDNS, activeProtocolNames)

    val nsdBudget = options.timeoutMs.coerceAtMost(5_500L)
    val ssdpBudget = options.timeoutMs.coerceAtMost(4_500L)
    val subnetBudget = options.timeoutMs.coerceIn(5_000L, 7_500L)

    // Always run mDNS + SSDP + full /24 subnet scan together concurrently when enabled
    val nsdJob = launch {
      runCatching {
        nsdService.discover(nsdBudget).collect { items ->
          items.forEach { mergeCandidate(it) }
          send(currentFilteredSnapshot())
        }
      }.onFailure { err ->
        NexRemoteLogger.w("Discovery", "NSD stream warning: ${err.localizedMessage}")
      }
      completedStages.add(DiscoveryScanStage.SEARCHING_ANDROID_TV_MDNS)
      updateStage(DiscoveryScanStage.SEARCHING_SSDP_UPNP, activeProtocolNames)
    }

    val ssdpJob = launch {
      runCatching {
        ssdpService.discover(ssdpBudget).collect { items ->
          items.forEach { mergeCandidate(it) }
          send(currentFilteredSnapshot())
        }
      }.onFailure { err ->
        NexRemoteLogger.w("Discovery", "SSDP stream warning: ${err.localizedMessage}")
      }
      completedStages.add(DiscoveryScanStage.SEARCHING_SSDP_UPNP)
    }

    val subnetJob =
      if (options.includeSubnetFallback) {
        launch {
          runCatching {
            subnetFallbackProvider.discover(timeoutMs = subnetBudget).collect { fallbackItems ->
              fallbackItems.forEach { mergeCandidate(it) }
              send(currentFilteredSnapshot())
            }
          }.onFailure { err ->
            NexRemoteLogger.w("Discovery", "Subnet scan warning: ${err.localizedMessage}")
          }
          completedStages.add(DiscoveryScanStage.RUNNING_SUBNET_AND_PROTOCOL_PROBES)
        }
      } else {
        null
      }

    nsdJob.join()
    ssdpJob.join()
    subnetJob?.join()
    completedStages.add(DiscoveryScanStage.RUNNING_SUBNET_AND_PROTOCOL_PROBES)

    updateStage(DiscoveryScanStage.IDENTIFYING_DEVICES, activeProtocolNames)
    completedStages.add(DiscoveryScanStage.IDENTIFYING_DEVICES)

    updateStage(DiscoveryScanStage.TESTING_CONNECTION_METHODS, activeProtocolNames)
    // Verify real endpoints & apply smart protocol fallback (Remote v2 TLS -> ADB 5555 -> Samsung -> keep open hosts)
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

    send(currentFilteredSnapshot())
  }

  internal suspend fun verifyDiscoveredCompatibility(device: DiscoveredDevice): DiscoveredDevice {
    val hasPriorNonSamsungHints =
      device.testedEndpoints.any {
        it.port in setOf(6466, 6467, 5555) && isPortAliveStatus(it.status)
      }

    // If explicitly Samsung-identified with no Android/ADB ports observed, try Samsung first
    if (device.inferredBrand == DeviceBrand.SAMSUNG && !hasPriorNonSamsungHints) {
      when (val sam = samsungProbe.probeHost(device.hostAddress, device.port.takeIf { it == 8001 || it == 8002 } ?: 8002)) {
        is SamsungProbeOutcome.Compatible -> {
          val portLabels = buildClearLabels(device.testedEndpoints + EndpointProbeRecord(sam.port, "Samsung", EndpointCheckStatus.OPEN_HTTP_VERIFIED, detail = "Samsung"))
          return device.copy(
            name = sam.info.name.ifBlank { device.name },
            model = sam.info.modelName ?: device.model,
            osLabel = sam.info.os ?: "Tizen",
            port = sam.port,
            protocolHint = ProtocolType.SAMSUNG_TIZEN_WS,
            compatibilityStatus = CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED,
            detectedProtocols = (listOf("Samsung") + portLabels).distinct(),
            readinessSummary = "Samsung Tizen Remote ready; TV screen approval required on first pair.",
            connectionMethodsSummary = listOf("Samsung Tizen WSS (:${sam.port})", "REST Info (/api/v2/)"),
          )
        }
        is SamsungProbeOutcome.TvInStandby ->
          return device.copy(
            name = sam.info.name.ifBlank { device.name },
            model = sam.info.modelName ?: device.model,
            protocolHint = ProtocolType.SAMSUNG_TIZEN_WS,
            port = 8002,
            compatibilityStatus = CompatibilityStatus.PARTIALLY_COMPATIBLE,
            detectedProtocols = (listOf("Samsung") + device.detectedProtocols).distinct(),
            readinessSummary = "Samsung TV appears in standby. Power it on before pairing.",
            connectionMethodsSummary = listOf("Samsung Tizen (/api/v2/ standby)"),
          )
        else -> {
          // Never stop at first failure — fall through to full probe (Remote v2 / ADB 5555 / Samsung)
        }
      }
    }

    val diag =
      androidTvProbe.diagnoseEndpoints(
        rawHost = device.hostAddress,
        controlPortOverride = null,
        pairingPortOverride = null,
        scanAlternateServices = true,
      )

    val mergedProbes = mergeEndpointRecords(device.testedEndpoints, listOf(diag.pairingProbe, diag.controlProbe) + diag.alternateProbes)
    val openProbes = mergedProbes.filter { isPortOpenStatus(it.status) }
    val allAliveProbes = mergedProbes.filter { isPortAliveStatus(it.status) }
    val openPortSet = allAliveProbes.map { it.port }.toSet()
    val adbOpen = mergedProbes.any { it.port == 5555 && isPortOpenStatus(it.status) }
    val samsungOpen = mergedProbes.any { (it.port == 8001 || it.port == 8002) && isPortOpenStatus(it.status) }
    val clearLabels = SubnetFallbackDiscoveryProvider.clearProtocolLabels(openPortSet)

    // Order (a): Android TV Remote v2, only if the TLS handshake really works
    val outcome = diag.outcome
    if (outcome is AndroidTvProbeOutcome.Compatible) {
      val status =
        if (outcome.pairingEndpointTlsVerified) CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED
        else CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2
      val protocolHint =
        if (device.inferredDeviceType == DeviceType.ANDROID_TV_BOX) ProtocolType.ANDROID_BOX_BRIDGE
        else ProtocolType.ANDROID_TV_REMOTE_V2
      return device.copy(
        port = outcome.controlPort,
        protocolHint = protocolHint,
        compatibilityStatus = status,
        detectedProtocols = (listOf("Android TV Remote") + clearLabels).distinct(),
        testedEndpoints = mergedProbes,
        readinessSummary = "Android TV Remote v2 verified (pairing ${outcome.pairingPort}, control ${outcome.controlPort}). Ready to pair.",
        connectionMethodsSummary =
          buildList {
            if (outcome.pairingEndpointTlsVerified) add("TLS Pairing (:${outcome.pairingPort})")
            if (outcome.controlEndpointReachable) add("TLS Control (:${outcome.controlPort})")
            if (adbOpen) add("ADB (:5555)")
          },
      )
    }

    // Order (b): ADB_NETWORK on port 5555 when Remote v2 is not verified (closed OR TLS failed)
    if (adbOpen) {
      val tlsFailedOnAtv =
        diag.pairingProbe.status == EndpointCheckStatus.TLS_HANDSHAKE_FAILED ||
          diag.controlProbe.status == EndpointCheckStatus.TLS_HANDSHAKE_FAILED
      val resolvedBrand =
        if (device.inferredBrand == DeviceBrand.GENERIC) DeviceBrand.ANDROID_BOX
        else device.inferredBrand
      return device.copy(
        port = 5555,
        inferredBrand = resolvedBrand,
        inferredDeviceType = DeviceType.ANDROID_TV_BOX,
        protocolHint = ProtocolType.ADB_NETWORK,
        compatibilityStatus = CompatibilityStatus.COMPATIBLE_ADB_WIFI,
        detectedProtocols = (listOf("ADB") + clearLabels).distinct(),
        testedEndpoints = mergedProbes,
        readinessSummary =
          if (tlsFailedOnAtv) {
            "Android TV Remote v2 TLS failed; fell back to ADB-over-network (port 5555). Tap Connect for 1-tap control."
          } else {
            "ADB-over-network (port 5555) is open. Tap Connect for 1-tap control without PIN pairing."
          },
        connectionMethodsSummary =
          (listOf("ADB-over-network (:5555)") + openProbes.filter { it.port != 5555 }.map { it.label }).distinct(),
      )
    }

    // Order (c): Samsung Tizen if 8001/8002 respond
    if (samsungOpen) {
      val samPort = if (8002 in openPortSet) 8002 else 8001
      when (val sam = samsungProbe.probeHost(device.hostAddress, samPort)) {
        is SamsungProbeOutcome.Compatible -> {
          return device.copy(
            name = sam.info.name.ifBlank { device.name },
            model = sam.info.modelName ?: device.model,
            osLabel = sam.info.os ?: "Tizen",
            inferredBrand = DeviceBrand.SAMSUNG,
            inferredDeviceType = DeviceType.SAMSUNG_SMART_TV,
            port = sam.port,
            protocolHint = ProtocolType.SAMSUNG_TIZEN_WS,
            compatibilityStatus = CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED,
            detectedProtocols = (listOf("Samsung") + clearLabels).distinct(),
            testedEndpoints = mergedProbes,
            readinessSummary = "Samsung Tizen Remote ready; TV screen approval required on first pair.",
            connectionMethodsSummary = listOf("Samsung Tizen WSS (:${sam.port})", "REST Info (/api/v2/)"),
          )
        }
        is SamsungProbeOutcome.TvInStandby -> {
          return device.copy(
            name = sam.info.name.ifBlank { device.name },
            model = sam.info.modelName ?: device.model,
            inferredBrand = DeviceBrand.SAMSUNG,
            inferredDeviceType = DeviceType.SAMSUNG_SMART_TV,
            port = 8002,
            protocolHint = ProtocolType.SAMSUNG_TIZEN_WS,
            compatibilityStatus = CompatibilityStatus.PARTIALLY_COMPATIBLE,
            detectedProtocols = (listOf("Samsung") + clearLabels).distinct(),
            testedEndpoints = mergedProbes,
            readinessSummary = "Samsung TV appears in standby. Power it on before pairing.",
            connectionMethodsSummary = listOf("Samsung Tizen (/api/v2/ standby)"),
          )
        }
        is SamsungProbeOutcome.UnsupportedModel -> {
          return device.copy(
            inferredBrand = DeviceBrand.SAMSUNG,
            inferredDeviceType = DeviceType.SAMSUNG_SMART_TV,
            port = samPort,
            protocolHint = ProtocolType.SAMSUNG_TIZEN_WS,
            compatibilityStatus = CompatibilityStatus.UNSUPPORTED,
            detectedProtocols = (listOf("Samsung") + clearLabels).distinct(),
            testedEndpoints = mergedProbes,
            readinessSummary = sam.reason,
            connectionMethodsSummary = openProbes.map { it.label },
          )
        }
        else -> Unit
      }
    }

    // Fallback: Keep ANY host that has open ports visible in the list, even if verification failed!
    val finalProtocols = clearLabels.ifEmpty { device.detectedProtocols }.distinct()
    return when (outcome) {
      is AndroidTvProbeOutcome.UnsupportedDevice -> {
        val isCastOnly = openPortSet.any { it == 8008 || it == 8009 }
        val tlsFailed =
          diag.pairingProbe.status == EndpointCheckStatus.TLS_HANDSHAKE_FAILED ||
            diag.controlProbe.status == EndpointCheckStatus.TLS_HANDSHAKE_FAILED
        device.copy(
          compatibilityStatus =
            if (device.compatibilityStatus == CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN && openProbes.isNotEmpty() && !tlsFailed) {
              CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN
            } else {
              CompatibilityStatus.UNSUPPORTED
            },
          protocolHint =
            if (device.protocolHint == ProtocolType.ANDROID_BOX_BRIDGE && !adbOpen) ProtocolType.UNCONFIGURED
            else device.protocolHint,
          testedEndpoints = mergedProbes,
          detectedProtocols = finalProtocols,
          readinessSummary =
            when {
              tlsFailed ->
                "Open port responded, but Android TV Remote v2 TLS handshake failed and ADB (5555) is closed."
              isCastOnly ->
                "Cast service (${finalProtocols.joinToString()}) detected without Android TV Remote v2 or ADB (5555)."
              else -> outcome.error.userMessage
            },
          connectionMethodsSummary = openProbes.map { it.label },
        )
      }
      is AndroidTvProbeOutcome.RemoteServiceNotAvailable ->
        device.copy(
          compatibilityStatus =
            if (openProbes.isNotEmpty()) CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN
            else CompatibilityStatus.UNSUPPORTED,
          protocolHint =
            if (device.protocolHint == ProtocolType.ANDROID_BOX_BRIDGE && !adbOpen) ProtocolType.UNCONFIGURED
            else device.protocolHint,
          testedEndpoints = mergedProbes,
          detectedProtocols = finalProtocols,
          readinessSummary = outcome.error.userMessage,
          connectionMethodsSummary = openProbes.map { it.label },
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
          testedEndpoints = mergedProbes,
          detectedProtocols = finalProtocols,
          readinessSummary =
            if (openProbes.isNotEmpty()) {
              "Detected on LAN (${finalProtocols.joinToString()}); remote protocol could not be verified."
            } else {
              "Detected via broadcast; endpoint probe timed out or refused."
            },
          connectionMethodsSummary = openProbes.map { it.label },
        )
      is AndroidTvProbeOutcome.InvalidAddress -> device
    }
  }

  private fun mergeEndpointRecords(
    prior: List<EndpointProbeRecord>,
    latest: List<EndpointProbeRecord>,
  ): List<EndpointProbeRecord> {
    val byPort = linkedMapOf<Int, EndpointProbeRecord>()
    (prior + latest).forEach { candidate ->
      val current = byPort[candidate.port]
      if (current == null || endpointPriority(candidate.status) >= endpointPriority(current.status)) {
        byPort[candidate.port] = candidate
      }
    }
    return byPort.values.toList()
  }

  private fun endpointPriority(status: EndpointCheckStatus): Int =
    when (status) {
      EndpointCheckStatus.OPEN_TLS_VERIFIED -> 7
      EndpointCheckStatus.OPEN_HTTP_VERIFIED -> 6
      EndpointCheckStatus.TLS_HANDSHAKE_FAILED -> 5
      EndpointCheckStatus.OPEN_TCP_ONLY -> 4
      EndpointCheckStatus.CONNECTION_REFUSED -> 3
      EndpointCheckStatus.TIMED_OUT -> 2
      EndpointCheckStatus.UNREACHABLE -> 1
      EndpointCheckStatus.NOT_TESTED -> 0
    }

  private fun isPortOpenStatus(status: EndpointCheckStatus): Boolean =
    status == EndpointCheckStatus.OPEN_TCP_ONLY ||
      status == EndpointCheckStatus.OPEN_TLS_VERIFIED ||
      status == EndpointCheckStatus.OPEN_HTTP_VERIFIED

  private fun isPortAliveStatus(status: EndpointCheckStatus): Boolean =
    isPortOpenStatus(status) || status == EndpointCheckStatus.TLS_HANDSHAKE_FAILED

  private fun buildClearLabels(probes: List<EndpointProbeRecord>): List<String> =
    SubnetFallbackDiscoveryProvider.clearProtocolLabels(
      probes.filter { isPortAliveStatus(it.status) }.map { it.port }
    )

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
          device.inferredDeviceType == DeviceType.SAMSUNG_SMART_TV ||
          device.testedEndpoints.any { it.port in setOf(8001, 8002) && isPortAliveStatus(it.status) }
      DiscoveryScanFilter.TV_BOX ->
        device.inferredDeviceType == DeviceType.ANDROID_TV_BOX ||
          device.inferredBrand == DeviceBrand.ANDROID_BOX ||
          device.protocolHint == ProtocolType.ADB_NETWORK ||
          device.testedEndpoints.any { it.port == 5555 && isPortAliveStatus(it.status) }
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
