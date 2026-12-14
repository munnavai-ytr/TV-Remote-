package com.example.nexremote.core.discovery

import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.EndpointProbeRecord
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DefaultDeviceIdentifier @Inject constructor() : DeviceIdentifier {
  override fun mergeSignals(
    existing: DiscoveredDevice?,
    candidate: DiscoveredDevice,
    endpointProbes: List<EndpointProbeRecord>,
  ): DiscoveredDevice {
    if (existing == null) {
      return candidate.copy(
        testedEndpoints =
          if (endpointProbes.isNotEmpty()) endpointProbes else candidate.testedEndpoints,
      )
    }

    val existingScore = priorityScore(existing)
    val candidateScore = priorityScore(candidate)
    val primary = if (candidateScore > existingScore) candidate else existing
    val secondary = if (candidateScore > existingScore) existing else candidate

    val resolvedName =
      listOf(primary.name, secondary.name)
        .firstOrNull { n ->
          n.isNotBlank() &&
            !n.startsWith("LAN Host (") &&
            !n.startsWith("UPnP Device (") &&
            n != primary.hostAddress
        } ?: primary.name

    val mergedMethods = existing.discoveryMethods + candidate.discoveryMethods
    val mergedProtocols = (existing.detectedProtocols + candidate.detectedProtocols).distinct()
    val mergedEndpoints =
      (endpointProbes + primary.testedEndpoints + secondary.testedEndpoints)
        .sortedByDescending { endpointStatusWeight(it.status) }
        .distinctBy { it.port }
    val mergedServices =
      (primary.advertisedServices + secondary.advertisedServices).distinctBy {
        "${it.serviceType}:${it.port}"
      }

    return primary.copy(
      name = resolvedName,
      manufacturer = primary.manufacturer ?: secondary.manufacturer,
      model = primary.model ?: secondary.model,
      osLabel = primary.osLabel ?: secondary.osLabel,
      macAddress = primary.macAddress ?: secondary.macAddress,
      locationUrl = primary.locationUrl ?: secondary.locationUrl,
      discoveryMethods = mergedMethods,
      detectedProtocols = mergedProtocols,
      advertisedServices = mergedServices,
      testedEndpoints = mergedEndpoints,
      txtAttributes = secondary.txtAttributes + primary.txtAttributes,
      readinessSummary = primary.readinessSummary ?: secondary.readinessSummary,
      connectionMethodsSummary =
        (primary.connectionMethodsSummary + secondary.connectionMethodsSummary).distinct(),
    )
  }

  private fun endpointStatusWeight(status: com.example.nexremote.domain.model.EndpointCheckStatus): Int =
    when (status) {
      com.example.nexremote.domain.model.EndpointCheckStatus.OPEN_TLS_VERIFIED -> 7
      com.example.nexremote.domain.model.EndpointCheckStatus.OPEN_HTTP_VERIFIED -> 6
      com.example.nexremote.domain.model.EndpointCheckStatus.TLS_HANDSHAKE_FAILED -> 5
      com.example.nexremote.domain.model.EndpointCheckStatus.OPEN_TCP_ONLY -> 4
      com.example.nexremote.domain.model.EndpointCheckStatus.CONNECTION_REFUSED -> 3
      com.example.nexremote.domain.model.EndpointCheckStatus.TIMED_OUT -> 2
      com.example.nexremote.domain.model.EndpointCheckStatus.UNREACHABLE -> 1
      com.example.nexremote.domain.model.EndpointCheckStatus.NOT_TESTED -> 0
    }

  private fun priorityScore(device: DiscoveredDevice): Int {
    var score = 0
    if (device.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2) score += 100
    if (device.compatibilityStatus == CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN) score += 95
    if (device.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ADB_WIFI) score += 92
    if (device.compatibilityStatus == CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED) score += 90
    if (device.serviceType.contains("androidtvremote2")) score += 50
    if (device.inferredBrand != DeviceBrand.GENERIC) score += 10
    if (!device.manufacturer.isNullOrBlank()) score += 5
    if (!device.model.isNullOrBlank()) score += 5
    if (!device.name.startsWith("LAN Host (")) score += 4
    return score
  }
}
