package com.example.nexremote.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.Inet4Address
import java.net.NetworkInterface
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LanConnectivityState(
  val isLocalNetworkAvailable: Boolean,
  val isWifiConnected: Boolean,
  val isEthernetConnected: Boolean,
  val transportLabel: String,
  val localIpv4Address: String? = null,
  val subnetPrefixLength: Int? = null,
  val subnetCidr: String? = null,
  val hasVpnActive: Boolean = false,
)

enum class SubnetMatchStatus {
  SAME_SUBNET,
  DIFFERENT_SUBNET,
  UNKNOWN,
}

data class SubnetMatchResult(
  val status: SubnetMatchStatus,
  val phoneIp: String?,
  val phoneSubnetCidr: String?,
  val targetIp: String?,
  val detail: String,
)

@Singleton
class NetworkMonitor @Inject constructor(@ApplicationContext context: Context) {
  private val connectivityManager =
    context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

  private val _state = MutableStateFlow(readCurrentState())
  val state: StateFlow<LanConnectivityState> = _state.asStateFlow()

  private val callback =
    object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) {
        _state.value = readCurrentState()
      }

      override fun onLost(network: Network) {
        _state.value = readCurrentState()
      }

      override fun onCapabilitiesChanged(
        network: Network,
        networkCapabilities: NetworkCapabilities,
      ) {
        _state.value = readCurrentState()
      }

      override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
        _state.value = readCurrentState()
      }
    }

  init {
    runCatching {
      val request =
        NetworkRequest.Builder()
          .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
          .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
          .build()
      connectivityManager?.registerNetworkCallback(request, callback)
    }
  }

  fun refresh() {
    _state.value = readCurrentState()
  }

  fun computeSubnetMatch(targetHost: String): SubnetMatchResult {
    val current = readCurrentState().also { _state.value = it }
    return evaluateSubnetMatch(current.localIpv4Address, current.subnetPrefixLength, targetHost)
  }

  private fun readCurrentState(): LanConnectivityState {
    val cm = connectivityManager
    val networks =
      runCatching {
        val active = cm?.activeNetwork
        @Suppress("DEPRECATION")
        val all = cm?.allNetworks?.toList().orEmpty()
        buildList {
          if (active != null) add(active)
          all.forEach { if (it != active) add(it) }
        }
      }.getOrDefault(emptyList())

    var hasWifi = false
    var hasEthernet = false
    var hasVpn = false
    var lanNetwork: Network? = null

    for (network in networks) {
      if (isNetworkExplicitlyDisconnected(cm, network)) continue
      val caps = runCatching { cm?.getNetworkCapabilities(network) }.getOrNull() ?: continue
      if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
        hasVpn = true
      }
      val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
      val isEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
      if (isWifi) hasWifi = true
      if (isEth) hasEthernet = true
      if ((isWifi || isEth) && lanNetwork == null) {
        lanNetwork = network
      }
    }

    var localIp: String? = null
    var prefixLength: Int? = null

    if (lanNetwork != null && cm != null) {
      val linkProps = runCatching { cm.getLinkProperties(lanNetwork) }.getOrNull()
      val v4Link =
        linkProps?.linkAddresses?.firstOrNull { addr ->
          addr.address is Inet4Address && !addr.address.isLoopbackAddress
        }
      if (v4Link != null) {
        localIp = v4Link.address.hostAddress
        prefixLength = v4Link.prefixLength
      }
    }

    if (localIp == null && (hasWifi || hasEthernet || cm == null)) {
      val ifaceInfo = findLocalLanInterfaceIpv4()
      if (ifaceInfo != null) {
        localIp = ifaceInfo.first
        prefixLength = ifaceInfo.second
        if (!hasWifi && !hasEthernet) {
          val ifaceName = ifaceInfo.third.lowercase()
          if (ifaceName.startsWith("wlan") || ifaceName.startsWith("ap")) hasWifi = true
          else if (ifaceName.startsWith("eth")) hasEthernet = true
        }
      }
    }

    val available = hasWifi || hasEthernet
    val cidr =
      if (localIp != null && prefixLength != null) {
        computeNetworkCidr(localIp, prefixLength)
      } else {
        null
      }

    val label =
      when {
        hasWifi && hasVpn -> "Wi-Fi LAN (VPN active)"
        hasWifi -> "Wi-Fi LAN"
        hasEthernet -> "Ethernet LAN"
        else -> "No Local Network"
      }

    return LanConnectivityState(
      isLocalNetworkAvailable = available,
      isWifiConnected = hasWifi,
      isEthernetConnected = hasEthernet,
      transportLabel = label,
      localIpv4Address = localIp,
      subnetPrefixLength = prefixLength,
      subnetCidr = cidr,
      hasVpnActive = hasVpn,
    )
  }

  @Suppress("DEPRECATION")
  private fun isNetworkExplicitlyDisconnected(
    cm: ConnectivityManager?,
    network: Network,
  ): Boolean {
    val netInfo = runCatching { cm?.getNetworkInfo(network) }.getOrNull()
    return netInfo != null && !netInfo.isConnected
  }

  private fun findLocalLanInterfaceIpv4(): Triple<String, Int, String>? =
    runCatching {
      val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
      val candidates = mutableListOf<Triple<String, Int, String>>()
      while (interfaces.hasMoreElements()) {
        val iface = interfaces.nextElement()
        if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
        val name = iface.name.orEmpty()
        if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet")) continue
        for (ifaceAddr in iface.interfaceAddresses) {
          val addr = ifaceAddr.address
          if (addr is Inet4Address && !addr.isLoopbackAddress && isPrivateOrLinkLocalIpv4(addr.hostAddress.orEmpty())) {
            val host = addr.hostAddress ?: continue
            val prefix = ifaceAddr.networkPrefixLength.toInt().takeIf { it in 8..30 } ?: 24
            candidates.add(Triple(host, prefix, name))
          }
        }
      }
      candidates.firstOrNull { it.third.startsWith("wlan", ignoreCase = true) }
        ?: candidates.firstOrNull { it.third.startsWith("eth", ignoreCase = true) }
        ?: candidates.firstOrNull()
    }.getOrNull()

  companion object {
    fun isPrivateOrLinkLocalIpv4(ip: String): Boolean {
      val v = ipv4ToInt(ip) ?: return false
      val b0 = (v ushr 24) and 0xFF
      val b1 = (v ushr 16) and 0xFF
      return b0 == 10 ||
        (b0 == 172 && b1 in 16..31) ||
        (b0 == 192 && b1 == 168) ||
        (b0 == 169 && b1 == 254)
    }

    fun ipv4ToInt(ip: String): Int? {
      val parts = ip.trim().split('.')
      if (parts.size != 4) return null
      var result = 0
      for (part in parts) {
        val num = part.toIntOrNull() ?: return null
        if (num !in 0..255) return null
        result = (result shl 8) or num
      }
      return result
    }

    fun intToIpv4(value: Int): String =
      "${(value ushr 24) and 0xFF}.${(value ushr 16) and 0xFF}.${(value ushr 8) and 0xFF}.${value and 0xFF}"

    fun computeNetworkCidr(ip: String, prefixLength: Int): String? {
      val ipInt = ipv4ToInt(ip) ?: return null
      val clamped = prefixLength.coerceIn(8, 30)
      val mask = (-1L shl (32 - clamped)).toInt()
      return "${intToIpv4(ipInt and mask)}/$clamped"
    }

    fun evaluateSubnetMatch(
      phoneIp: String?,
      prefixLen: Int?,
      targetHost: String,
    ): SubnetMatchResult {
      val trimmedTarget = targetHost.trim()
      if (phoneIp.isNullOrBlank()) {
        return SubnetMatchResult(
          status = SubnetMatchStatus.UNKNOWN,
          phoneIp = null,
          phoneSubnetCidr = null,
          targetIp = trimmedTarget,
          detail = "Phone local IPv4 address could not be determined.",
        )
      }

      val effectivePrefix = (prefixLen ?: 24).coerceIn(8, 30)
      val phoneCidr = computeNetworkCidr(phoneIp, effectivePrefix)
      val targetInt = ipv4ToInt(trimmedTarget)
      val phoneInt = ipv4ToInt(phoneIp)
      if (targetInt == null || phoneInt == null) {
        return SubnetMatchResult(
          status = SubnetMatchStatus.UNKNOWN,
          phoneIp = phoneIp,
          phoneSubnetCidr = phoneCidr,
          targetIp = trimmedTarget,
          detail = "Target '$trimmedTarget' is a hostname rather than an IPv4 address; subnet comparison skipped.",
        )
      }

      val mask = (-1L shl (32 - effectivePrefix)).toInt()
      val sameSubnet = (phoneInt and mask) == (targetInt and mask)
      val detail =
        if (sameSubnet) {
          "Phone ($phoneIp/$effectivePrefix) and target ($trimmedTarget) are on the same local subnet."
        } else {
          "Cross-subnet mismatch: phone is on ${phoneCidr ?: "$phoneIp/$effectivePrefix"}, whereas target is $trimmedTarget."
        }

      return SubnetMatchResult(
        status = if (sameSubnet) SubnetMatchStatus.SAME_SUBNET else SubnetMatchStatus.DIFFERENT_SUBNET,
        phoneIp = phoneIp,
        phoneSubnetCidr = phoneCidr,
        targetIp = trimmedTarget,
        detail = detail,
      )
    }
  }
}
