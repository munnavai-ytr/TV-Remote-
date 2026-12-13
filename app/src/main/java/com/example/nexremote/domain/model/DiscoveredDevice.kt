package com.example.nexremote.domain.model

enum class CompatibilityStatus(val label: String) {
  COMPATIBLE_ANDROID_TV_V2("Compatible · Android TV Remote v2"),
  COMPATIBLE_SAMSUNG_TIZEN("Compatible · Samsung Tizen"),
  COMPATIBLE_PAIRING_REQUIRED("Compatible — Pairing Required"),
  PARTIALLY_COMPATIBLE("Partially Compatible"),
  DETECTED_PROTOCOL_UNKNOWN("Detected — Protocol Unknown"),
  NEEDS_PROTOCOL_VERIFICATION("Needs Protocol Verification"),
  PENDING_DRIVER_PHASE("Driver Scheduled in Next Phase"),
  UNSUPPORTED("Unsupported Protocol"),
  DEVICE_UNREACHABLE("Device Unreachable"),
  PERMISSION_REQUIRED("Permission Required"),
}

data class DiscoveredDevice(
  val id: String,
  val name: String,
  val hostAddress: String,
  val port: Int,
  val serviceType: String,
  val inferredBrand: DeviceBrand,
  val inferredDeviceType: DeviceType,
  val protocolHint: ProtocolType,
  val compatibilityStatus: CompatibilityStatus = CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION,
  val txtAttributes: Map<String, String> = emptyMap(),
  val discoveredAtEpochMs: Long = System.currentTimeMillis(),
  val manufacturer: String? = null,
  val model: String? = null,
  val osLabel: String? = null,
  val macAddress: String? = null,
  val discoveryMethods: Set<DiscoveryMethod> = emptySet(),
  val detectedProtocols: List<String> = emptyList(),
  val advertisedServices: List<AdvertisedServiceEndpoint> = emptyList(),
  val locationUrl: String? = null,
  val readinessSummary: String? = null,
  val connectionMethodsSummary: List<String> = emptyList(),
  val testedEndpoints: List<EndpointProbeRecord> = emptyList(),
)
