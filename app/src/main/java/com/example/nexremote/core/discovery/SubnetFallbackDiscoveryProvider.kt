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
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * High-concurrency bounded local-subnet scanner covering the phone's full private /24 subnet
 * (1..254, excluding self) with parallel host & port probing in ~6-8 seconds max.
 * Never scans non-private/internet IPv4 addresses.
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
    channelFlow {
      cancelled.set(false)
      val lan = networkMonitor.state.value
      val phoneIp = lan.localIpv4Address
      if (!lan.isLocalNetworkAvailable || phoneIp.isNullOrBlank()) {
        send(emptyList())
        return@channelFlow
      }

      val candidates = computeBoundedLocalSubnetTargets(phoneIp)
      if (candidates.isEmpty()) {
        send(emptyList())
        return@channelFlow
      }

      val foundByHost = ConcurrentHashMap<String, DiscoveredDevice>()
      val emitMutex = Mutex()
      val hostSemaphore = Semaphore(MAX_CONCURRENT_HOSTS)
      val socketSemaphore = Semaphore(MAX_CONCURRENT_SOCKETS)
      val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(5_000L, 8_000L)

      coroutineScope {
        val jobs =
          candidates.map { targetIp ->
            async {
              if (cancelled.get() || !currentCoroutineContext().isActive || System.currentTimeMillis() >= deadline) {
                return@async
              }
              hostSemaphore.withPermit {
                if (cancelled.get() || !currentCoroutineContext().isActive || System.currentTimeMillis() >= deadline) {
                  return@withPermit
                }
                val device = probeCandidateHost(targetIp, socketSemaphore, deadline)
                if (device != null) {
                  foundByHost[targetIp] = device
                  emitMutex.withLock {
                    send(foundByHost.values.sortedBy { it.name })
                  }
                }
              }
            }
          }
        jobs.awaitAll()
      }

      send(foundByHost.values.sortedBy { it.name })
    }.flowOn(dispatchers.io)

  internal suspend fun scanTargetHosts(
    hosts: List<String>,
    timeoutMs: Long = 7_000L,
  ): List<DiscoveredDevice> {
    if (hosts.isEmpty()) return emptyList()
    cancelled.set(false)
    val foundByHost = ConcurrentHashMap<String, DiscoveredDevice>()
    val hostSemaphore = Semaphore(MAX_CONCURRENT_HOSTS)
    val socketSemaphore = Semaphore(MAX_CONCURRENT_SOCKETS)
    val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(1_500L, 8_000L)

    coroutineScope {
      hosts.map { targetIp ->
        async {
          if (cancelled.get() || !currentCoroutineContext().isActive || System.currentTimeMillis() >= deadline) {
            return@async
          }
          hostSemaphore.withPermit {
            if (cancelled.get() || !currentCoroutineContext().isActive || System.currentTimeMillis() >= deadline) {
              return@withPermit
            }
            val device = probeCandidateHost(targetIp, socketSemaphore, deadline)
            if (device != null) {
              foundByHost[targetIp] = device
            }
          }
        }
      }.awaitAll()
    }
    return foundByHost.values.sortedBy { it.name }
  }

  override fun stop() {
    cancelled.set(true)
  }

  private suspend fun probeCandidateHost(
    host: String,
    socketSemaphore: Semaphore,
    deadlineMs: Long,
  ): DiscoveredDevice? = coroutineScope {
    val openProbes =
      TARGET_PORTS.map { (port, label) ->
        async {
          if (cancelled.get() || System.currentTimeMillis() >= deadlineMs) return@async null
          socketSemaphore.withPermit {
            if (cancelled.get() || System.currentTimeMillis() >= deadlineMs) return@withPermit null
            val startNs = System.nanoTime()
            val isOpen =
              runCatching {
                Socket().use { socket ->
                  socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                  true
                }
              }.getOrDefault(false)
            if (isOpen) {
              val latency = (System.nanoTime() - startNs) / 1_000_000L
              EndpointProbeRecord(
                port = port,
                label = label,
                status = EndpointCheckStatus.OPEN_TCP_ONLY,
                latencyMs = latency,
                detail = "TCP $port responded during /24 subnet scan (${latency}ms)",
              )
            } else {
              null
            }
          }
        }
      }.awaitAll().filterNotNull()

    if (openProbes.isEmpty()) return@coroutineScope null

    NexRemoteLogger.d(
      "SubnetFallback",
      "Discovered responsive LAN host $host on ports: ${openProbes.joinToString { it.port.toString() }}",
    )

    val openPorts = openProbes.map { it.port }.toSet()
    val hasAtvPorts = 6467 in openPorts || 6466 in openPorts
    val hasAdb = 5555 in openPorts
    val hasSamsungPorts = 8002 in openPorts || 8001 in openPorts
    val clearLabels = clearProtocolLabels(openPorts)

    val (brand, deviceType, protocolHint, primaryPort) =
      when {
        hasAtvPorts ->
          Quad(
            DeviceBrand.ANDROID_TV,
            DeviceType.ANDROID_TV,
            ProtocolType.ANDROID_TV_REMOTE_V2,
            if (6467 in openPorts) 6467 else 6466,
          )
        hasAdb ->
          Quad(
            DeviceBrand.ANDROID_BOX,
            DeviceType.ANDROID_TV_BOX,
            ProtocolType.ADB_NETWORK,
            5555,
          )
        hasSamsungPorts ->
          Quad(
            DeviceBrand.SAMSUNG,
            DeviceType.SAMSUNG_SMART_TV,
            ProtocolType.SAMSUNG_TIZEN_WS,
            if (8002 in openPorts) 8002 else 8001,
          )
        else ->
          Quad(
            DeviceBrand.GENERIC,
            DeviceType.ANDROID_TV,
            ProtocolType.UNCONFIGURED,
            openProbes.first().port,
          )
      }

    val status =
      when {
        hasAtvPorts || hasSamsungPorts -> CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION
        hasAdb -> CompatibilityStatus.COMPATIBLE_ADB_WIFI
        else -> CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN
      }

    val readinessSummary =
      when {
        hasAdb && !hasAtvPorts ->
          "ADB port 5555 is open (${clearLabels.joinToString()}). Tap Connect for 1-tap ADB control."
        hasAtvPorts ->
          "Open ports: ${clearLabels.joinToString()}. Verifying Android TV Remote v2 TLS handshake."
        hasSamsungPorts ->
          "Open ports: ${clearLabels.joinToString()}. Verifying Samsung Tizen WebSocket."
        else ->
          "Found on LAN (${clearLabels.joinToString()})."
      }

    DiscoveredDevice(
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
      detectedProtocols = clearLabels,
      testedEndpoints = openProbes,
      readinessSummary = readinessSummary,
    )
  }

  private data class Quad(
    val brand: DeviceBrand,
    val type: DeviceType,
    val protocol: ProtocolType,
    val port: Int,
  )

  companion object {
    const val MAX_CONCURRENT_HOSTS = 128
    const val MAX_CONCURRENT_SOCKETS = 360
    const val CONNECT_TIMEOUT_MS = 350

    val TARGET_PORTS =
      listOf(
        5555 to "ADB TCP (5555)",
        6466 to "Android TV Control (6466)",
        6467 to "Android TV Pairing (6467)",
        8002 to "Samsung Tizen WSS (8002)",
        8001 to "Samsung Tizen HTTP (8001)",
        8008 to "Cast HTTP (8008)",
        8009 to "Cast TLS (8009)",
        8060 to "Roku ECP (8060)",
        3000 to "LG webOS WS (3000)",
      )

    fun clearProtocolLabelForPort(port: Int): String? =
      when (port) {
        6467, 6466 -> "Android TV Remote"
        5555 -> "ADB"
        8002, 8001 -> "Samsung"
        8008, 8009 -> "Cast"
        8060 -> "Roku"
        3000 -> "LG webOS"
        else -> null
      }

    fun clearProtocolLabels(ports: Collection<Int>): List<String> =
      buildList {
        if (6467 in ports || 6466 in ports) add("Android TV Remote")
        if (5555 in ports) add("ADB")
        if (8002 in ports || 8001 in ports) add("Samsung")
        if (8008 in ports || 8009 in ports) add("Cast")
        if (8060 in ports) add("Roku")
        if (3000 in ports) add("LG webOS")
      }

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
