package com.example.nexremote.core.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.domain.model.AdvertisedServiceEndpoint
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryMethod
import com.example.nexremote.domain.model.ProtocolType
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class NsdLocalDiscoveryService @Inject constructor(
  @ApplicationContext private val context: Context,
  private val networkMonitor: NetworkMonitor,
) : LocalDiscoveryService, DeviceDiscoveryProvider {
  override val serviceName: String = "mDNS / NSD"
  override val providerId: String = "mdns_nsd"
  override val discoveryMethod: DiscoveryMethod = DiscoveryMethod.MDNS_NSD

  private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
  private val wifiManager =
    context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

  private val activeListeners = mutableListOf<NsdManager.DiscoveryListener>()
  private val activeServiceCallbacks = mutableListOf<Any>()
  @Volatile private var multicastLock: WifiManager.MulticastLock? = null

  private val targetServiceTypes =
    listOf(
      "_androidtvremote2._tcp.",
      "_androidtvremote._tcp.",
      "_googlecast._tcp.",
      "_samsung-remote._tcp.",
    )

  override fun discover(timeoutMs: Long): Flow<List<DiscoveredDevice>> = callbackFlow {
    val manager = nsdManager
    if (manager == null) {
      close(IllegalStateException("Android NsdManager service is unavailable on this device."))
      return@callbackFlow
    }

    val foundByHost = ConcurrentHashMap<String, DiscoveredDevice>()
    val resolveQueue = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    val startFailures = AtomicInteger(0)
    acquireMulticastLock()

    // Serialize legacy resolveService calls so NsdManager doesn't reject concurrent resolutions
    val resolverJob = launch {
      for (info in resolveQueue) {
        val resolved = resolveServiceInfo(manager, info)
        if (resolved != null) {
          val key = resolved.hostAddress
          val existing = foundByHost[key]
          val merged = mergeNsdDevice(existing, resolved)
          foundByHost[key] = merged
          trySend(foundByHost.values.sortedBy { it.name })
        }
      }
    }

    val wifiWatcherJob = launch {
      networkMonitor.state.collect { lan ->
        if (!lan.isLocalNetworkAvailable) {
          NexRemoteLogger.w("NSD", "Local Wi-Fi/LAN lost during active discovery; closing scan.")
          close(IllegalStateException("Wi-Fi connection lost during TV scan."))
        }
      }
    }

    targetServiceTypes.forEach { serviceType ->
      val listener =
        object : NsdManager.DiscoveryListener {
          override fun onStartDiscoveryFailed(regType: String?, errorCode: Int) {
            NexRemoteLogger.w("NSD", "Discovery start failed for $regType (code=$errorCode)")
            if (startFailures.incrementAndGet() >= targetServiceTypes.size) {
              close(IllegalStateException("Android NSD discovery failed to start (code=$errorCode)."))
            }
          }

          override fun onStopDiscoveryFailed(regType: String?, errorCode: Int) {
            NexRemoteLogger.w("NSD", "Discovery stop failed for $regType (code=$errorCode)")
          }

          override fun onDiscoveryStarted(regType: String?) {
            NexRemoteLogger.d("NSD", "mDNS discovery started for $regType")
          }

          override fun onDiscoveryStopped(regType: String?) {
            NexRemoteLogger.d("NSD", "mDNS discovery stopped for $regType")
          }

          override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            resolveQueue.trySend(serviceInfo)
          }

          override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            val lostName = serviceInfo.serviceName
            val removed =
              foundByHost.entries.removeIf { entry ->
                entry.value.name.equals(lostName, ignoreCase = true)
              }
            if (removed) {
              NexRemoteLogger.d("NSD", "Service disappeared from LAN: $lostName")
              trySend(foundByHost.values.sortedBy { it.name })
            }
          }
        }

      runCatching {
          manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
          synchronized(activeListeners) { activeListeners.add(listener) }
        }
        .onFailure { err ->
          NexRemoteLogger.w("NSD", "Failed registering discovery for $serviceType", err)
          if (startFailures.incrementAndGet() >= targetServiceTypes.size) {
            close(err)
          }
        }
    }

    trySend(emptyList())

    val timeoutJob = launch {
      delay(timeoutMs)
      close()
    }

    awaitClose {
      timeoutJob.cancel()
      wifiWatcherJob.cancel()
      resolveQueue.close()
      resolverJob.cancel()
      stop()
    }
  }

  private fun mergeNsdDevice(
    existing: DiscoveredDevice?,
    candidate: DiscoveredDevice,
  ): DiscoveredDevice {
    if (existing == null) return candidate

    val preferCandidate =
      when {
        existing.serviceType.contains("androidtvremote2") &&
          !candidate.serviceType.contains("androidtvremote2") -> false
        candidate.serviceType.contains("androidtvremote2") -> true
        existing.inferredBrand == DeviceBrand.SAMSUNG -> false
        candidate.inferredBrand == DeviceBrand.SAMSUNG -> true
        else -> false
      }

    val primary = if (preferCandidate) candidate else existing
    val secondary = if (preferCandidate) existing else candidate

    val combinedServices = (primary.advertisedServices + secondary.advertisedServices).distinctBy {
      "${it.serviceType}:${it.port}"
    }
    val combinedProtocols = (primary.detectedProtocols + secondary.detectedProtocols).distinct()
    return primary.copy(
      name =
        primary.txtAttributes["fn"]?.takeIf { it.isNotBlank() }
          ?: secondary.txtAttributes["fn"]?.takeIf { it.isNotBlank() }
          ?: primary.name,
      manufacturer = primary.manufacturer ?: secondary.manufacturer,
      model = primary.model ?: secondary.model ?: secondary.txtAttributes["md"],
      txtAttributes = secondary.txtAttributes + primary.txtAttributes,
      discoveryMethods = existing.discoveryMethods + candidate.discoveryMethods,
      advertisedServices = combinedServices,
      detectedProtocols = combinedProtocols,
    )
  }

  private suspend fun resolveServiceInfo(
    manager: NsdManager,
    serviceInfo: NsdServiceInfo,
  ): DiscoveredDevice? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      return resolveServiceApi34(manager, serviceInfo)
    }
    return resolveServiceLegacy(manager, serviceInfo)
  }

  @Suppress("NewApi")
  private suspend fun resolveServiceApi34(
    manager: NsdManager,
    serviceInfo: NsdServiceInfo,
  ): DiscoveredDevice? {
    val deferred = CompletableDeferred<DiscoveredDevice?>()
    val executor = Executors.newSingleThreadExecutor()
    val callback =
      object : NsdManager.ServiceInfoCallback {
        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
          deferred.complete(null)
        }

        override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
          val preferredAddress =
            updatedInfo.hostAddresses.firstOrNull { addr ->
              addr is Inet4Address && !addr.isLoopbackAddress
            }
              ?: updatedInfo.hostAddresses.firstOrNull { addr ->
                !addr.isLoopbackAddress && !addr.isLinkLocalAddress
              }
          val host = preferredAddress?.hostAddress?.substringBefore('%') ?: return
          deferred.complete(buildDiscoveredDevice(updatedInfo, host))
          runCatching { manager.unregisterServiceInfoCallback(this) }
        }

        override fun onServiceLost() {
          deferred.complete(null)
        }

        override fun onServiceInfoCallbackUnregistered() = Unit
      }

    synchronized(activeServiceCallbacks) { activeServiceCallbacks.add(callback) }
    val registered =
      runCatching {
          manager.registerServiceInfoCallback(serviceInfo, executor, callback)
          true
        }
        .getOrDefault(false)

    if (!registered) {
      executor.shutdown()
      return resolveServiceLegacy(manager, serviceInfo)
    }

    return try {
      withTimeoutOrNull(2_500L) { deferred.await() }
    } finally {
      runCatching { manager.unregisterServiceInfoCallback(callback) }
      synchronized(activeServiceCallbacks) { activeServiceCallbacks.remove(callback) }
      executor.shutdown()
    }
  }

  @Suppress("DEPRECATION")
  private suspend fun resolveServiceLegacy(
    manager: NsdManager,
    serviceInfo: NsdServiceInfo,
  ): DiscoveredDevice? {
    val deferred = CompletableDeferred<DiscoveredDevice?>()
    runCatching {
        manager.resolveService(
          serviceInfo,
          object : NsdManager.ResolveListener {
            override fun onResolveFailed(failedInfo: NsdServiceInfo?, errorCode: Int) {
              deferred.complete(null)
            }

            override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
              val addr = resolvedInfo.host
              val host = addr?.hostAddress?.substringBefore('%')
              if (host.isNullOrBlank() || (addr != null && addr.isLinkLocalAddress)) {
                deferred.complete(null)
              } else {
                deferred.complete(buildDiscoveredDevice(resolvedInfo, host))
              }
            }
          },
        )
      }
      .onFailure { deferred.complete(null) }
    return withTimeoutOrNull(2_500L) { deferred.await() }
  }

  private fun buildDiscoveredDevice(resolvedInfo: NsdServiceInfo, host: String): DiscoveredDevice {
    val type = resolvedInfo.serviceType ?: ""
    val txtMap =
      resolvedInfo.attributes.mapValues { entry ->
        entry.value?.decodeToString() ?: ""
      }
    val advertisedPort = resolvedInfo.port.takeIf { it in 1..65535 }
    val port =
      when {
        type.contains("androidtvremote2") -> advertisedPort ?: 6466
        type.contains("androidtvremote") -> advertisedPort ?: 6466
        type.contains("googlecast") -> advertisedPort ?: 8009
        type.contains("samsung") -> advertisedPort ?: 8002
        else -> advertisedPort ?: 6466
      }
    val friendlyName = txtMap["fn"]?.takeIf { it.isNotBlank() } ?: resolvedInfo.serviceName.ifBlank { host }
    val classification = classifyNsdService(friendlyName, type, txtMap)
    val modelName = txtMap["md"]?.takeIf { it.isNotBlank() }
    val manufacturerName =
      txtMap["mf"]?.takeIf { it.isNotBlank() }
        ?: when (classification.brand) {
          DeviceBrand.SAMSUNG -> "Samsung"
          DeviceBrand.GOOGLE_TV -> "Google"
          else -> null
        }

    val protocolLabel =
      when {
        type.contains("androidtvremote2") -> "Android TV Remote v2 (mDNS)"
        type.contains("androidtvremote") -> "Android TV Legacy Remote (mDNS)"
        type.contains("googlecast") -> "Google Cast (mDNS :$port)"
        type.contains("samsung") -> "Samsung Remote (mDNS :$port)"
        else -> "mDNS ($type)"
      }

    return DiscoveredDevice(
      id = "nsd_${host}_$port",
      name = friendlyName,
      hostAddress = host,
      port = port,
      serviceType = type,
      inferredBrand = classification.brand,
      inferredDeviceType = classification.deviceType,
      protocolHint = classification.protocol,
      compatibilityStatus = classification.compatibility,
      txtAttributes = txtMap,
      manufacturer = manufacturerName,
      model = modelName,
      discoveryMethods = setOf(DiscoveryMethod.MDNS_NSD),
      detectedProtocols = listOf(protocolLabel),
      advertisedServices =
        listOf(
          AdvertisedServiceEndpoint(
            serviceType = type,
            serviceName = resolvedInfo.serviceName.ifBlank { friendlyName },
            port = port,
            txtAttributes = txtMap,
          )
        ),
    )
  }

  override fun stop() {
    val manager = nsdManager
    synchronized(activeListeners) {
      if (manager != null) {
        activeListeners.forEach { listener ->
          runCatching { manager.stopServiceDiscovery(listener) }
        }
      }
      activeListeners.clear()
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && manager != null) {
      synchronized(activeServiceCallbacks) {
        activeServiceCallbacks.forEach { cb ->
          (cb as? NsdManager.ServiceInfoCallback)?.let {
            runCatching { manager.unregisterServiceInfoCallback(it) }
          }
        }
        activeServiceCallbacks.clear()
      }
    }
    releaseMulticastLock()
  }

  private fun acquireMulticastLock() {
    runCatching {
      val wm = wifiManager ?: return
      if (multicastLock == null) {
        multicastLock =
          wm.createMulticastLock("NexRemoteNsdLock").apply {
            setReferenceCounted(false)
          }
      }
      if (multicastLock?.isHeld == false) {
        multicastLock?.acquire()
      }
    }
  }

  private fun releaseMulticastLock() {
    runCatching {
      if (multicastLock?.isHeld == true) {
        multicastLock?.release()
      }
    }
  }

  companion object {
    data class NsdClassification(
      val brand: DeviceBrand,
      val deviceType: DeviceType,
      val protocol: ProtocolType,
      val compatibility: CompatibilityStatus,
    )

    fun classifyNsdService(
      name: String,
      serviceType: String,
      txt: Map<String, String> = emptyMap(),
    ): NsdClassification {
      val lowerName = name.lowercase()
      val lowerType = serviceType.lowercase()
      val model = txt["md"]?.lowercase().orEmpty()

      if (lowerType.contains("samsung") || lowerName.contains("samsung")) {
        return NsdClassification(
          brand = DeviceBrand.SAMSUNG,
          deviceType = DeviceType.SAMSUNG_SMART_TV,
          protocol = ProtocolType.SAMSUNG_TIZEN_WS,
          compatibility = CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION,
        )
      }

      val isAndroidTvRemoteV2 = lowerType.contains("androidtvremote2")
      val isGoogleTv =
        lowerName.contains("google tv") || model.contains("chromecast") || model.contains("google tv")
      val isBox =
        lowerName.contains("box") ||
          lowerName.contains("mi box") ||
          lowerName.contains("shield") ||
          lowerName.contains("tv box") ||
          model.contains("box")

      val compatibility =
        if (isAndroidTvRemoteV2) {
          CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2
        } else {
          CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION
        }

      return when {
        isGoogleTv ->
          NsdClassification(
            brand = DeviceBrand.GOOGLE_TV,
            deviceType = DeviceType.GOOGLE_TV,
            protocol = ProtocolType.ANDROID_TV_REMOTE_V2,
            compatibility = compatibility,
          )
        isBox ->
          NsdClassification(
            brand = DeviceBrand.ANDROID_BOX,
            deviceType = DeviceType.ANDROID_TV_BOX,
            protocol =
              if (isAndroidTvRemoteV2) ProtocolType.ANDROID_TV_REMOTE_V2
              else ProtocolType.ANDROID_BOX_BRIDGE,
            compatibility = compatibility,
          )
        else ->
          NsdClassification(
            brand = DeviceBrand.ANDROID_TV,
            deviceType = DeviceType.ANDROID_TV,
            protocol = ProtocolType.ANDROID_TV_REMOTE_V2,
            compatibility = compatibility,
          )
      }
    }
  }
}
