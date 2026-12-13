package com.example.nexremote.core.discovery

import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryMethod
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.EndpointProbeRecord
import com.example.nexremote.domain.model.ProtocolType
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Controlled, user-initiated bounded local-subnet fallback scanner.
 * Only scans private/link-local LAN IPv4 addresses within the phone's active /24 subnet
 * when router AP isolation / multicast filtering blocks mDNS and SSDP broadcasts.
 */
@Singleton
class SubnetFallbackDiscoveryProvider @Inject constructor(
  private val networkMonitor: NetworkMonitor,
  private val dispatchers: DispatcherProvider,
) : DeviceDiscoveryProvider {
  override val providerId: String = "subnet_fallback"
  override val discoveryMethod: DiscoveryMethod = DiscoveryMethod.SUBNET_PROBE

  private val cancelled = AtomicBoolean(false)

  override fun discover(timeoutMs: Long): Flow<List<DiscoveredDevice>> =
    flow {
      cancelled.set(false)
      val lan = networkMonitor.state.value
      val phoneIp = lan.localIpv4Address
      if (!lan.isLocalNetworkAvailable || phoneIp.isNullOrBlank()) {
        emit(emptyList())
        return@flow
      }

      val candidates = computeBoundedLocalSubnetTargets(phoneIp)
      if (candidates.isEmpty()) {
        emit(emptyList())
        return@flow
      }

      val foundByHost = ConcurrentHashMap<String, DiscoveredDevice>()
      val semaphore = Semaphore(MAX_CONCURRENT_PROBES)
      val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(1_500L, 6_000L)

      coroutineScope {
        val jobs =
          candidates.map { targetIp ->
            async {
              if (cancelled.get() || !currentCoroutineContext().isActive || System.currentTimeMillis() >= deadline) {
                return@async
              }
              semaphore.withPermit {
                if (cancelled.get() || !currentCoroutineContext().isActive || System.currentTimeMillis() >= deadline) {
                  return@withPermit
                }
                val device = probeCandidateHost(targetIp)
                if (device != null) {
                  foundByHost[targetIp] = device
                }
              }
            }
          }
        jobs.awaitAll()
      }

      emit(foundByHost.values.sortedBy { it.name })
    }.flowOn(dispatchers.io)

  override fun stop() {
    cancelled.set(true)
  }

  private fun probeCandidateHost(host: String): DiscoveredDevice? {
    val openProbes = mutableListOf<EndpointProbeRecord>()
    for ((port, label) in TARGET_PORTS) {
      if (cancelled.get()) return null
      val startNs = System.nanoTime()
      val isOpen =
        runCatching {
            Socket().use { socket ->
              socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
              true
            }
          }
          .getOrDefault(false)
      if (isOpen) {
        val latency = (System.nanoTime() - startNs) / 1_000_000L
        openProbes.add(
          EndpointProbeRecord(
            port = port,
            label = label,
            status = EndpointCheckStatus.OPEN_TCP_ONLY,
            latencyMs = latency,
            detail = "TCP $port responded during bounded subnet fallback (${latency}ms)",
          )
        )
      }
    }

    if (openProbes.isEmpty()) return null

    NexRemoteLogger.d(
      "SubnetFallback",
      "Discovered responsive LAN host $host on ports: ${openProbes.joinToString { it.port.toString() }}",
    )

    val hasAtvPorts = openProbes.any { it.port == 6467 || it.port == 6466 }
    val hasSamsungPorts = openProbes.any { it.port == 8002 || it.port == 8001 }
    val hasCastPorts = openProbes.any { it.port == 8008 || it.port == 8009 }
    val hasAdb = openProbes.any { it.port == 5555 }

    val (brand, deviceType, protocolHint, primaryPort) =
      when {
        hasAtvPorts ->
          Quad(DeviceBrand.ANDROID_TV, DeviceType.ANDROID_TV, ProtocolType.ANDROID_TV_REMOTE_V2, 6466)
        hasSamsungPorts ->
          Quad(DeviceBrand.SAMSUNG, DeviceType.SAMSUNG_SMART_TV, ProtocolType.SAMSUNG_TIZEN_WS, 8002)
        hasCastPorts || hasAdb ->
          Quad(DeviceBrand.ANDROID_BOX, DeviceType.ANDROID_TV_BOX, ProtocolType.ANDROID_BOX_BRIDGE, openProbes.first().port)
        else ->
          Quad(DeviceBrand.GENERIC, DeviceType.ANDROID_TV, ProtocolType.UNCONFIGURED, openProbes.first().port)
      }

    val status =
      if (hasAtvPorts || hasSamsungPorts) {
        CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION
      } else {
        CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN
      }

    return DiscoveredDevice(
      id = "subnet_${host}_$primaryPort",
      name = "LAN Host ($host)",
      hostAddress = host,
      port = primaryPort,
      serviceType = "subnet-probe",
      inferredBrand = brand,
      inferredDeviceType = deviceType,
      protocolHint = protocolHint,
      compatibilityStatus = status,
      discoveryMethods = setOf(DiscoveryMethod.SUBNET_PROBE),
      detectedProtocols = openProbes.map { it.label },
      testedEndpoints = openProbes,
      readinessSummary =
        "Found via bounded subnet probe (${openProbes.joinToString { it.label }}). Protocol verification required.",
    )
  }

  private data class Quad(
    val brand: DeviceBrand,
    val type: DeviceType,
    val protocol: ProtocolType,
    val port: Int,
  )

  companion object {
    private const val MAX_CONCURRENT_PROBES = 16
    private const val CONNECT_TIMEOUT_MS = 280

    val TARGET_PORTS =
      listOf(
        6467 to "Android TV Pairing (6467)",
        6466 to "Android TV Control (6466)",
        8002 to "Samsung Tizen WSS (8002)",
        8001 to "Samsung Tizen HTTP (8001)",
        8008 to "Cast HTTP (8008)",
        8009 to "Cast TLS (8009)",
        5555 to "ADB TCP (5555)",
        8060 to "Roku ECP (8060)",
        3000 to "LG webOS WS (3000)",
      )

    fun computeBoundedLocalSubnetTargets(phoneIp: String): List<String> {
      if (!NetworkMonitor.isPrivateOrLinkLocalIpv4(phoneIp)) return emptyList()
      val phoneInt = NetworkMonitor.ipv4ToInt(phoneIp) ?: return emptyList()
      val base24 = phoneInt and -256 // x.x.x.0
      val selfHost = phoneInt and 0xFF
      return buildList(253) {
        for (lastOctet in 1..254) {
          if (lastOctet == selfHost) continue
          add(NetworkMonitor.intToIpv4(base24 or lastOctet))
        }
      }
    }
  }
}
