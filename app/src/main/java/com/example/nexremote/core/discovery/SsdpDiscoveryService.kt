package com.example.nexremote.core.discovery

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Xml
import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryMethod
import com.example.nexremote.domain.model.ProtocolType
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser

data class UpnpDeviceDescriptor(
  val friendlyName: String? = null,
  val manufacturer: String? = null,
  val modelName: String? = null,
  val modelNumber: String? = null,
  val deviceType: String? = null,
  val serialNumber: String? = null,
  val services: List<String> = emptyList(),
)

@Singleton
class SsdpDiscoveryService @Inject constructor(
  @ApplicationContext private val context: Context,
  private val okHttpClient: OkHttpClient,
  private val dispatchers: DispatcherProvider,
) : LocalDiscoveryService, DeviceDiscoveryProvider {
  override val serviceName: String = "SSDP / UPnP"
  override val providerId: String = "ssdp_upnp"
  override val discoveryMethod: DiscoveryMethod = DiscoveryMethod.SSDP_UPNP

  private val wifiManager =
    context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

  @Volatile private var activeSocket: DatagramSocket? = null
  @Volatile private var multicastLock: WifiManager.MulticastLock? = null

  override fun discover(timeoutMs: Long): Flow<List<DiscoveredDevice>> =
    flow {
      val discovered = ConcurrentHashMap<String, DiscoveredDevice>()
      val ssdpAddress = InetAddress.getByName("239.255.255.250")
      val searchTargets =
        listOf(
          "urn:samsung.com:device:RemoteControlReceiver:1",
          "urn:dial-multiscreen-org:service:dial:1",
          "urn:schemas-upnp-org:device:MediaRenderer:1",
          "upnp:rootdevice",
          "ssdp:all",
        )

      acquireMulticastLock()
      try {
        DatagramSocket().use { socket ->
          activeSocket = socket
          socket.soTimeout = 700
          searchTargets.forEach { st ->
            val payload = buildMSearchPayload(st).toByteArray()
            runCatching { socket.send(DatagramPacket(payload, payload.size, ssdpAddress, 1900)) }
          }

          val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(1_500L, 4_500L)
          val buffer = ByteArray(4096)
          val seenLocations = mutableSetOf<String>()

          while (System.currentTimeMillis() < deadline) {
            try {
              val packet = DatagramPacket(buffer, buffer.size)
              socket.receive(packet)
              val response = String(packet.data, 0, packet.length)
              val host = packet.address.hostAddress ?: continue
              if (!NetworkMonitor.isPrivateOrLinkLocalIpv4(host) && host != "127.0.0.1") {
                continue
              }
              val headers = parseSsdpHeaders(response)
              val locationUrl = headers["location"]
              val xmlDescriptor =
                if (!locationUrl.isNullOrBlank() && seenLocations.add(locationUrl)) {
                  fetchUpnpDescriptorSafely(locationUrl)
                } else {
                  null
                }
              parseSsdpResponse(host, response, xmlDescriptor)?.let { candidate ->
                val existing = discovered[host]
                if (existing == null || shouldReplace(existing, candidate)) {
                  discovered[host] = mergeHostDevices(existing, candidate)
                  emit(discovered.values.sortedBy { it.name })
                }
              }
            } catch (_: SocketTimeoutException) {
              // Continue listening until total SSDP deadline rather than exiting on first timeout
              continue
            } catch (_: Exception) {
              break
            }
          }
        }
      } catch (e: Exception) {
        NexRemoteLogger.w("SSDP", "SSDP discovery terminated: ${e.localizedMessage}")
      } finally {
        activeSocket = null
        releaseMulticastLock()
      }

      if (discovered.isEmpty()) {
        emit(emptyList())
      }
    }.flowOn(dispatchers.io)

  private fun fetchUpnpDescriptorSafely(locationUrl: String): UpnpDeviceDescriptor? {
    val uri = runCatching { URI(locationUrl) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "http") return null
    val uriHost = uri.host ?: return null
    if (!NetworkMonitor.isPrivateOrLinkLocalIpv4(uriHost) && uriHost != "127.0.0.1") {
      return null
    }
    return runCatching {
        val shortClient =
          okHttpClient.newBuilder()
            .connectTimeout(1_500, TimeUnit.MILLISECONDS)
            .readTimeout(1_800, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .build()
        val request = Request.Builder().url(locationUrl).get().build()
        shortClient.newCall(request).execute().use { response ->
          if (!response.isSuccessful) return@use null
          val rawXml = response.body?.string()?.take(65_536) ?: return@use null
          parseUpnpDeviceXml(rawXml)
        }
      }
      .getOrNull()
  }

  private fun shouldReplace(existing: DiscoveredDevice, candidate: DiscoveredDevice): Boolean {
    if (existing.compatibilityStatus == CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN) return false
    if (candidate.inferredBrand == DeviceBrand.SAMSUNG && existing.inferredBrand != DeviceBrand.SAMSUNG) {
      return true
    }
    return existing.manufacturer.isNullOrBlank() && !candidate.manufacturer.isNullOrBlank()
  }

  private fun mergeHostDevices(existing: DiscoveredDevice?, candidate: DiscoveredDevice): DiscoveredDevice {
    if (existing == null) return candidate
    val combinedProtocols = (existing.detectedProtocols + candidate.detectedProtocols).distinct()
    val preferred = if (shouldReplace(existing, candidate)) candidate else existing
    return preferred.copy(
      manufacturer = preferred.manufacturer ?: existing.manufacturer ?: candidate.manufacturer,
      model = preferred.model ?: existing.model ?: candidate.model,
      locationUrl = preferred.locationUrl ?: existing.locationUrl ?: candidate.locationUrl,
      detectedProtocols = combinedProtocols,
      discoveryMethods = existing.discoveryMethods + candidate.discoveryMethods,
      txtAttributes = existing.txtAttributes + candidate.txtAttributes,
    )
  }

  override fun stop() {
    runCatching { activeSocket?.close() }
    activeSocket = null
    releaseMulticastLock()
  }

  private fun acquireMulticastLock() {
    runCatching {
      val wm = wifiManager ?: return
      if (multicastLock == null) {
        multicastLock =
          wm.createMulticastLock("NexRemoteSsdpLock").apply {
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
    fun buildMSearchPayload(st: String): String =
      buildString {
        append("M-SEARCH * HTTP/1.1\r\n")
        append("HOST: 239.255.255.250:1900\r\n")
        append("MAN: \"ssdp:discover\"\r\n")
        append("MX: 2\r\n")
        append("ST: $st\r\n\r\n")
      }

    fun parseSsdpHeaders(raw: String): Map<String, String> =
      raw
        .lineSequence()
        .mapNotNull { line ->
          val idx = line.indexOf(':')
          if (idx <= 0) null
          else line.substring(0, idx).trim().lowercase() to line.substring(idx + 1).trim()
        }
        .toMap()

    fun parseUpnpDeviceXml(xml: String): UpnpDeviceDescriptor? {
      if (xml.isBlank()) return null
      return runCatching {
          val parser = Xml.newPullParser()
          parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
          parser.setInput(StringReader(xml))

          var friendlyName: String? = null
          var manufacturer: String? = null
          var modelName: String? = null
          var modelNumber: String? = null
          var deviceType: String? = null
          var serialNumber: String? = null
          val services = mutableListOf<String>()

          var currentTag: String? = null
          var eventType = parser.eventType
          while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
              XmlPullParser.START_TAG -> currentTag = parser.name?.lowercase()
              XmlPullParser.TEXT -> {
                val value = parser.text?.trim().orEmpty()
                if (value.isNotEmpty()) {
                  when (currentTag) {
                    "friendlyname" -> if (friendlyName == null) friendlyName = value
                    "manufacturer" -> if (manufacturer == null) manufacturer = value
                    "modelname" -> if (modelName == null) modelName = value
                    "modelnumber" -> if (modelNumber == null) modelNumber = value
                    "devicetype" -> if (deviceType == null) deviceType = value
                    "serialnumber" -> if (serialNumber == null) serialNumber = value
                    "servicetype" -> services.add(value)
                  }
                }
              }
              XmlPullParser.END_TAG -> currentTag = null
            }
            eventType = parser.next()
          }

          UpnpDeviceDescriptor(
            friendlyName = friendlyName,
            manufacturer = manufacturer,
            modelName = modelName,
            modelNumber = modelNumber,
            deviceType = deviceType,
            serialNumber = serialNumber,
            services = services.distinct(),
          )
        }
        .getOrNull()
    }

    fun parseSsdpResponse(
      host: String,
      raw: String,
      descriptor: UpnpDeviceDescriptor? = null,
    ): DiscoveredDevice? {
      val headers = parseSsdpHeaders(raw)
      val st = headers["st"].orEmpty()
      val serverHeader = headers["server"].orEmpty()
      val locationUrl = headers["location"]
      val usn = headers["usn"].orEmpty()

      val combinedText =
        listOfNotNull(
            raw,
            descriptor?.friendlyName,
            descriptor?.manufacturer,
            descriptor?.modelName,
            descriptor?.modelNumber,
            descriptor?.deviceType,
            descriptor?.services?.joinToString(" "),
          )
          .joinToString(" ")
          .lowercase()

      val isMediaOrTv =
        combinedText.contains("samsung") ||
          combinedText.contains("tizen") ||
          combinedText.contains("android") ||
          combinedText.contains("google") ||
          combinedText.contains("dial") ||
          combinedText.contains("mediarenderer") ||
          combinedText.contains("tv") ||
          combinedText.contains("bravia") ||
          combinedText.contains("webos") ||
          combinedText.contains("lg") ||
          combinedText.contains("roku") ||
          combinedText.contains("hisense") ||
          combinedText.contains("tcl") ||
          combinedText.contains("xiaomi") ||
          combinedText.contains("mi box") ||
          combinedText.contains("shield")

      // Ignore obvious non-TV router/gateway SSDP noise (e.g. InternetGatewayDevice)
      if (!isMediaOrTv && combinedText.contains("internetgatewaydevice")) {
        return null
      }
      if (!isMediaOrTv && descriptor == null && !st.contains("dial") && !st.contains("MediaRenderer")) {
        return null
      }

      val isSamsung = combinedText.contains("samsung") || combinedText.contains("tizen")
      val isGoogleTv = combinedText.contains("google tv") || combinedText.contains("chromecast")
      val isBox =
        combinedText.contains("tv box") ||
          combinedText.contains("mi box") ||
          combinedText.contains("shield") ||
          combinedText.contains("set-top") ||
          combinedText.contains("amlogic") ||
          combinedText.contains("rockchip") ||
          combinedText.contains("allwinner")
      val isAndroidTv =
        isGoogleTv || isBox || combinedText.contains("android") || combinedText.contains("google")

      val brand =
        when {
          isSamsung -> DeviceBrand.SAMSUNG
          isGoogleTv -> DeviceBrand.GOOGLE_TV
          isBox -> DeviceBrand.ANDROID_BOX
          isAndroidTv -> DeviceBrand.ANDROID_TV
          else -> DeviceBrand.GENERIC
        }

      val deviceType =
        when {
          isSamsung -> DeviceType.SAMSUNG_SMART_TV
          isGoogleTv -> DeviceType.GOOGLE_TV
          isBox -> DeviceType.ANDROID_TV_BOX
          else -> DeviceType.ANDROID_TV
        }

      val protocolHint =
        when {
          isSamsung -> ProtocolType.SAMSUNG_TIZEN_WS
          isBox -> ProtocolType.ANDROID_BOX_BRIDGE
          isAndroidTv -> ProtocolType.ANDROID_TV_REMOTE_V2
          else -> ProtocolType.UNCONFIGURED
        }

      val status =
        if (protocolHint == ProtocolType.UNCONFIGURED) {
          CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN
        } else {
          CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION
        }

      val port = if (isSamsung) 8002 else if (isAndroidTv) 6466 else 0
      val displayName =
        descriptor?.friendlyName?.takeIf { it.isNotBlank() }
          ?: descriptor?.modelName?.takeIf { it.isNotBlank() }
          ?: serverHeader.takeIf { it.isNotBlank() }
          ?: "UPnP Device ($host)"

      val detectedProtocols =
        buildList {
          if (st.isNotBlank()) add("SSDP ($st)")
          if (combinedText.contains("dial")) add("DIAL / MultiScreen")
          if (isSamsung) add("Samsung Remote Hint")
        }

      val attrs =
        buildMap {
          if (serverHeader.isNotBlank()) put("server", serverHeader)
          if (st.isNotBlank()) put("st", st)
          if (usn.isNotBlank()) put("usn", usn)
          descriptor?.deviceType?.let { put("upnpDeviceType", it) }
        }

      return DiscoveredDevice(
        id = "ssdp_${host}_${port}",
        name = displayName,
        hostAddress = host,
        port = port,
        serviceType = st.ifBlank { "ssdp:upnp" },
        inferredBrand = brand,
        inferredDeviceType = deviceType,
        protocolHint = protocolHint,
        compatibilityStatus = status,
        txtAttributes = attrs,
        manufacturer = descriptor?.manufacturer,
        model = descriptor?.modelName ?: descriptor?.modelNumber,
        discoveryMethods = setOf(DiscoveryMethod.SSDP_UPNP),
        detectedProtocols = detectedProtocols,
        locationUrl = locationUrl,
        readinessSummary =
          if (status == CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN) {
            "Detected via UPnP/SSDP; remote protocol unknown until probed"
          } else {
            "Detected via SSDP; verifying protocol endpoints..."
          },
      )
    }
  }
}
