package com.example.nexremote.core.discovery

import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.model.CapabilitySupportState
import com.example.nexremote.domain.model.CompatibilityMatrixCategory
import com.example.nexremote.domain.model.CompatibilityMatrixEntry
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceCompatibilityMatrix
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.drivers.walton.CecCapabilityAdapter
import com.example.nexremote.drivers.walton.IrAvailabilityState
import com.example.nexremote.drivers.walton.IrCapabilityAdapter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DefaultConnectionCapabilityProvider @Inject constructor(
  private val driverRegistry: TvDriverRegistry,
  private val cecAdapter: CecCapabilityAdapter,
  private val irAdapter: IrCapabilityAdapter,
) : ConnectionCapabilityProvider {

  override fun buildCompatibilityMatrix(
    device: TvDevice?,
    discovered: DiscoveredDevice?,
    detection: ProtocolDetectionResult?,
    isPaired: Boolean,
  ): DeviceCompatibilityMatrix {
    val host = device?.ipAddress ?: discovered?.hostAddress ?: "Unknown"
    val name = device?.name ?: discovered?.name ?: "Target Device ($host)"
    val protocol =
      detection?.recommendedProtocol
        ?: device?.protocol
        ?: discovered?.protocolHint
        ?: ProtocolType.UNCONFIGURED
    val brand = device?.brand ?: discovered?.inferredBrand ?: DeviceBrand.GENERIC
    val type = device?.deviceType ?: discovered?.inferredDeviceType ?: DeviceType.ANDROID_TV

    val driver = driverRegistry.driverForProtocol(protocol)
    val supportedCaps =
      if (protocol == ProtocolType.UNCONFIGURED) emptySet() else driver.supportedCapabilities

    val hasLiveDetection = detection != null
    val atvReady =
      detection?.androidTvV2Ready == true ||
        discovered?.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2 ||
        (discovered?.compatibilityStatus == CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED &&
          protocol in setOf(ProtocolType.ANDROID_TV_REMOTE_V2, ProtocolType.ANDROID_BOX_BRIDGE, ProtocolType.WALTON_COMPOSITE))
    val samsungReady =
      detection?.samsungTizenReady == true ||
        discovered?.compatibilityStatus == CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN ||
        (discovered?.compatibilityStatus == CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED &&
          protocol == ProtocolType.SAMSUNG_TIZEN_WS)
    val adbReady =
      protocol == ProtocolType.ADB_NETWORK &&
        (detection?.detectedProtocolName == "ADB-over-network" ||
          discovered?.compatibilityStatus == CompatibilityStatus.COMPATIBLE_ADB_WIFI ||
          (!hasLiveDetection && isPaired))

    val protocolVerified = atvReady || samsungReady || adbReady
    val discoveryEvidence =
      discovered?.discoveryMethods?.takeIf { it.isNotEmpty() }?.joinToString { it.label }

    val discoveryState =
      when {
        discoveryEvidence != null -> CapabilitySupportState.SUPPORTED
        else -> CapabilitySupportState.NOT_TESTED
      }

    val reachabilityState =
      when {
        detection != null ->
          if (detection.isReachable) CapabilitySupportState.SUPPORTED
          else CapabilitySupportState.UNSUPPORTED
        discovered?.testedEndpoints?.isNotEmpty() == true ->
          if (discovered.testedEndpoints.any {
              it.status == EndpointCheckStatus.OPEN_TCP_ONLY ||
                it.status == EndpointCheckStatus.OPEN_TLS_VERIFIED ||
                it.status == EndpointCheckStatus.OPEN_HTTP_VERIFIED
            }
          ) {
            CapabilitySupportState.SUPPORTED
          } else {
            CapabilitySupportState.UNSUPPORTED
          }
        else -> CapabilitySupportState.NOT_TESTED
      }

    val protocolDetectionState =
      when {
        protocolVerified -> CapabilitySupportState.SUPPORTED
        hasLiveDetection && !detection!!.isReachable -> CapabilitySupportState.UNSUPPORTED
        hasLiveDetection && !atvReady && !samsungReady -> CapabilitySupportState.UNSUPPORTED
        discovered?.compatibilityStatus == CompatibilityStatus.UNSUPPORTED ->
          CapabilitySupportState.UNSUPPORTED
        discovered?.compatibilityStatus == CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN ->
          CapabilitySupportState.UNKNOWN
        else -> CapabilitySupportState.NOT_TESTED
      }

    val pairingState =
      when {
        adbReady -> CapabilitySupportState.SUPPORTED
        atvReady && detection?.pairingPort6467Reachable == true -> CapabilitySupportState.SUPPORTED
        atvReady && detection?.pairingPort6467Reachable == false -> CapabilitySupportState.UNSUPPORTED
        samsungReady -> CapabilitySupportState.SUPPORTED
        detection?.samsungStandbyDetected == true -> CapabilitySupportState.UNSUPPORTED
        hasLiveDetection && !protocolVerified -> CapabilitySupportState.UNSUPPORTED
        else -> CapabilitySupportState.NOT_TESTED
      }

    val authState =
      when {
        adbReady -> CapabilitySupportState.SUPPORTED
        isPaired -> CapabilitySupportState.SUPPORTED
        protocolVerified -> CapabilitySupportState.SUPPORTED
        hasLiveDetection && !protocolVerified -> CapabilitySupportState.UNSUPPORTED
        else -> CapabilitySupportState.NOT_TESTED
      }

    fun remoteFeatureState(cap: DeviceCapability): CapabilitySupportState =
      when {
        !hasLiveDetection && discovered != null && !protocolVerified ->
          CapabilitySupportState.UNKNOWN
        hasLiveDetection && !protocolVerified -> CapabilitySupportState.UNSUPPORTED
        !protocolVerified && device == null -> CapabilitySupportState.UNKNOWN
        cap in supportedCaps -> CapabilitySupportState.SUPPORTED
        else -> CapabilitySupportState.UNSUPPORTED
      }

    val cecReport = cecAdapter.inspectCecSupport()
    val irState = irAdapter.inspectWaltonIrAvailabilityCached()
    val secondaryState =
      when {
        type != DeviceType.WALTON_TV_WITH_BOX && brand != DeviceBrand.WALTON ->
          CapabilitySupportState.NOT_TESTED
        cecReport.isVerifiedBridgeAvailable || irState is IrAvailabilityState.Ready ->
          CapabilitySupportState.SUPPORTED
        else -> CapabilitySupportState.UNSUPPORTED
      }

    val entries =
      listOf(
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.DISCOVERY,
          state = discoveryState,
          evidence = discoveryEvidence ?: "Entered manually or not scanned yet",
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.NETWORK_REACHABILITY,
          state = reachabilityState,
          evidence =
            when (reachabilityState) {
              CapabilitySupportState.SUPPORTED -> "Target host $host responded on the local network"
              CapabilitySupportState.UNSUPPORTED -> "Target host $host did not respond to TCP probes"
              else -> "Run protocol check to verify reachability"
            },
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.PROTOCOL_DETECTION,
          state = protocolDetectionState,
          evidence =
            detection?.detectedProtocolName
              ?: discovered?.detectedProtocols?.firstOrNull()
              ?: if (protocolDetectionState == CapabilitySupportState.UNKNOWN) {
                "Device detected on LAN, but remote-control protocol could not be confirmed"
              } else {
                "Protocol verification pending"
              },
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.PAIRING,
          state = pairingState,
          evidence =
            when {
              adbReady ->
                "No PIN pairing required — uses persistent RSA USB debugging authorization on port ${detection?.recommendedPort ?: 5555}"
              atvReady && detection?.pairingPort6467Reachable == true ->
                "Port 6467 TLS pairing endpoint verified (6-char hex PIN on TV screen)"
              samsungReady ->
                "On-screen TV Allow prompt supported over WebSocket (/api/v2/)"
              detection?.samsungStandbyDetected == true ->
                "TV is in standby; wake TV first"
              protocol == ProtocolType.ADB_NETWORK ->
                "No PIN pairing required — verify TCP port 5555 and Allow USB debugging on TV"
              pairingState == CapabilitySupportState.UNSUPPORTED ->
                "No verified pairing service available"
              else -> "Requires protocol verification"
            },
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.AUTHENTICATION,
          state = authState,
          evidence =
            when {
              adbReady -> "Persistent RSA keypair stored in app-private storage (adbkey)"
              isPaired -> "Keystore-encrypted pairing credentials stored"
              protocolVerified -> "Certificate / token authentication ready upon pairing"
              authState == CapabilitySupportState.UNSUPPORTED ->
                "Unavailable without a supported pairing protocol"
              else -> "Not tested before pairing"
            },
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.REMOTE_COMMANDS,
          state = remoteFeatureState(DeviceCapability.DPAD_NAVIGATION),
          evidence =
            if (protocolVerified) "Supported via ${protocol.displayName} after pairing"
            else "Requires verified remote protocol",
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.TEXT_INPUT,
          state = remoteFeatureState(DeviceCapability.TEXT_INPUT),
          evidence =
            when {
              !protocolVerified -> "Requires verified remote protocol"
              protocol == ProtocolType.SAMSUNG_TIZEN_WS ->
                "ASCII verified; Unicode requires TV ms.remote.imeStart signal"
              DeviceCapability.UNICODE_TEXT_INPUT in supportedCaps ->
                "UTF-8 IME batch edit (English & Bengali) supported when TV IME opens"
              else -> "Supported via IME batch edit"
            },
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.VOLUME_CONTROL,
          state = remoteFeatureState(DeviceCapability.VOLUME_CONTROL),
          evidence =
            if (protocolVerified) "Hardware/OS volume keys supported by ${protocol.displayName}"
            else "Unknown until protocol is verified",
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.POWER_CONTROL,
          state = remoteFeatureState(DeviceCapability.POWER_CONTROL),
          evidence =
            if (protocolVerified) "Sleep/power key supported; full cold boot requires Wake-on-LAN or IR"
            else "Unknown until protocol is verified",
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.WAKE_ON_LAN_OR_STANDBY,
          state =
            when {
              detection?.samsungStandbyDetected == true -> CapabilitySupportState.UNSUPPORTED
              !discovered?.macAddress.isNullOrBlank() -> CapabilitySupportState.UNKNOWN
              else -> CapabilitySupportState.NOT_TESTED
            },
          evidence =
            if (!discovered?.macAddress.isNullOrBlank()) {
              "MAC known; Wake-on-LAN magic packet not active in this session"
            } else {
              "Target MAC address unavailable or standby wake not verified"
            },
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.MEDIA_PLAYBACK,
          state = remoteFeatureState(DeviceCapability.MEDIA_PLAYBACK),
          evidence =
            if (protocolVerified) "Play/Pause/Seek keys supported"
            else "Requires verified remote protocol",
        ),
        CompatibilityMatrixEntry(
          category = CompatibilityMatrixCategory.SECONDARY_DISPLAY,
          state = secondaryState,
          evidence =
            when (secondaryState) {
              CapabilitySupportState.SUPPORTED -> "Verified IR profile or CEC bridge ready for Walton TV"
              CapabilitySupportState.UNSUPPORTED ->
                "Direct HDMI-CEC unavailable; phone IR blaster ${if (irState is IrAvailabilityState.NoIrHardware) "absent" else "unconfigured"}"
              else -> "Applicable only to composite TV + External Box setups"
            },
        ),
      )

    val supportedProtocols =
      buildList {
        if (adbReady) add("ADB-over-network (${detection?.recommendedPort ?: 5555})")
        if (atvReady) add("Android TV Remote Protocol v2 (6467 / 6466)")
        if (samsungReady) add("Samsung Tizen WebSocket (${detection?.recommendedPort ?: 8002})")
        detection?.alternateServices?.forEach { add("Detected non-remote: $it") }
      }

    val pairingInstructions =
      when {
        adbReady ->
          "No PIN pairing required. Tap Connect to open the Remote directly."
        protocol == ProtocolType.ADB_NETWORK ->
          "Ensure Network ADB is enabled on port 5555 and tap Allow USB debugging on the TV if prompted."
        atvReady ->
          "Tap Pair / Connect, read the 6-character hex PIN shown on your TV or Box screen, and enter it inside NEXREMOTE."
        samsungReady ->
          "Tap Pair / Connect and select Allow on the Samsung TV screen popup when prompted."
        detection?.samsungStandbyDetected == true ->
          "Turn the TV on with its physical remote first, then re-run verification."
        protocolDetectionState == CapabilitySupportState.UNSUPPORTED ->
          "This device does not currently expose Android TV Remote v2 (6467/6466) or Samsung Tizen WebSocket. Inspect Developer Diagnostics for open services and exact reasons."
        else ->
          "Run Compatibility Check to verify pairing ports before connecting."
      }

    val limitations =
      buildList {
        if (detection?.alternateServices?.any { it.contains("ADB") } == true) {
          add("ADB TCP (5555) was detected; NEXREMOTE does not auto-pair ADB without explicit user authorization.")
        }
        if (type == DeviceType.WALTON_TV_WITH_BOX && secondaryState == CapabilitySupportState.UNSUPPORTED) {
          add("Secondary Walton TV power/input requires phone IR hardware with a verified NEC/Pronto profile or CEC bridge.")
        }
        if (discovered?.macAddress == null) {
          add("Hardware MAC address is restricted by modern Android privacy policies.")
        }
      }

    val overallLabel =
      when {
        adbReady -> "ADB Wi-Fi Ready"
        isPaired && protocolVerified -> "Paired & Ready"
        protocolVerified -> "Compatible — Pairing Required"
        detection?.samsungStandbyDetected == true -> "Partially Compatible (Standby)"
        protocolDetectionState == CapabilitySupportState.UNSUPPORTED -> "Unsupported / Service Missing"
        else -> discovered?.compatibilityStatus?.label ?: "Needs Protocol Verification"
      }

    return DeviceCompatibilityMatrix(
      deviceId = device?.id ?: discovered?.id ?: "probe_$host",
      deviceName = name,
      hostAddress = host,
      overallStatusLabel = overallLabel,
      entries = entries,
      supportedProtocols = supportedProtocols,
      pairingInstructions = pairingInstructions,
      knownLimitations = limitations,
    )
  }
}
