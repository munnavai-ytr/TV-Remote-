package com.example.nexremote.drivers.samsung

import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DiscoveredDevice
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Verifies real Samsung Tizen Smart TV compatibility via `/api/v2/` before marking a TV ready
 * for WebSocket pairing or remote control.
 */
@Singleton
class SamsungTizenDeviceProbe @Inject constructor(
  private val transport: SamsungNetworkTransport
) {
  suspend fun probeHost(
    rawHost: String,
    requestedPort: Int = SamsungProtocolCodec.DEFAULT_WSS_PORT,
  ): SamsungProbeOutcome = transport.probeDeviceInfo(rawHost, requestedPort)

  suspend fun verifyDiscoveredSamsungDevice(device: DiscoveredDevice): DiscoveredDevice {
    return when (val outcome = probeHost(device.hostAddress, device.port)) {
      is SamsungProbeOutcome.Compatible ->
        device.copy(
          name = outcome.info.name.ifBlank { device.name },
          port = outcome.port,
          compatibilityStatus = CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN,
        )
      is SamsungProbeOutcome.TvInStandby ->
        device.copy(
          name = outcome.info.name.ifBlank { device.name },
          compatibilityStatus = CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION,
        )
      is SamsungProbeOutcome.UnsupportedModel ->
        device.copy(compatibilityStatus = CompatibilityStatus.UNSUPPORTED)
      is SamsungProbeOutcome.ConnectionTimeout,
      is SamsungProbeOutcome.DeviceUnreachable,
      is SamsungProbeOutcome.InvalidAddress -> device
    }
  }
}
