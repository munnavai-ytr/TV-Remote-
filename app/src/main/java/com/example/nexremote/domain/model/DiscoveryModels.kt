package com.example.nexremote.domain.model

import kotlinx.serialization.Serializable

enum class DiscoveryMethod(val label: String) {
  MDNS_NSD("mDNS / NSD"),
  SSDP_UPNP("SSDP / UPnP"),
  SUBNET_PROBE("Subnet Probe"),
  MANUAL_IP("Manual IP"),
}

enum class DiscoveryScanFilter(val label: String) {
  AUTO_SMART("Auto Smart Scan"),
  ANDROID_GOOGLE_TV("Android TV / Google TV"),
  SAMSUNG_TIZEN("Samsung"),
  TV_BOX("TV Box"),
  OTHER_SMART_TV("Other Smart TVs"),
}

enum class DiscoveryScanStage(val order: Int, val label: String) {
  CHECKING_NETWORK(1, "Checking Wi-Fi / LAN"),
  CHECKING_PERMISSIONS(2, "Checking Permissions"),
  SEARCHING_ANDROID_TV_MDNS(3, "Searching Android TV / Google TV (mDNS)"),
  SEARCHING_SSDP_UPNP(4, "Searching Samsung / SSDP / UPnP"),
  RUNNING_SUBNET_AND_PROTOCOL_PROBES(5, "Checking Protocol Endpoints"),
  IDENTIFYING_DEVICES(6, "Identifying Device Models"),
  TESTING_CONNECTION_METHODS(7, "Testing Compatibility"),
  PREPARING_RESULTS(8, "Preparing Results"),
}

@Serializable
enum class EndpointCheckStatus {
  OPEN_TLS_VERIFIED,
  OPEN_HTTP_VERIFIED,
  OPEN_TCP_ONLY,
  TLS_HANDSHAKE_FAILED,
  CONNECTION_REFUSED,
  TIMED_OUT,
  UNREACHABLE,
  NOT_TESTED,
}

@Serializable
data class AdvertisedServiceEndpoint(
  val serviceType: String,
  val serviceName: String,
  val port: Int,
  val txtAttributes: Map<String, String> = emptyMap(),
)

@Serializable
data class EndpointProbeRecord(
  val port: Int,
  val label: String,
  val status: EndpointCheckStatus,
  val latencyMs: Long? = null,
  val detail: String,
)

enum class CapabilitySupportState(val label: String) {
  SUPPORTED("Supported"),
  UNSUPPORTED("Unsupported"),
  UNKNOWN("Unknown"),
  NOT_TESTED("Not Tested"),
}

enum class CompatibilityMatrixCategory(val label: String) {
  DISCOVERY("Discovery"),
  NETWORK_REACHABILITY("Network Reachability"),
  PROTOCOL_DETECTION("Protocol Detection"),
  PAIRING("Pairing"),
  AUTHENTICATION("Authentication"),
  REMOTE_COMMANDS("Remote Commands (D-Pad / Nav)"),
  TEXT_INPUT("Text Input / Keyboard"),
  VOLUME_CONTROL("Volume Control"),
  POWER_CONTROL("Power Control"),
  WAKE_ON_LAN_OR_STANDBY("Wake-on-LAN / Standby Wake"),
  MEDIA_PLAYBACK("Media Playback"),
  SECONDARY_DISPLAY("Secondary Display (CEC / IR)"),
}

data class CompatibilityMatrixEntry(
  val category: CompatibilityMatrixCategory,
  val state: CapabilitySupportState,
  val evidence: String,
)

data class DeviceCompatibilityMatrix(
  val deviceId: String,
  val deviceName: String,
  val hostAddress: String,
  val overallStatusLabel: String,
  val entries: List<CompatibilityMatrixEntry>,
  val supportedProtocols: List<String>,
  val pairingInstructions: String,
  val knownLimitations: List<String>,
  val evaluatedAtEpochMs: Long = System.currentTimeMillis(),
)
