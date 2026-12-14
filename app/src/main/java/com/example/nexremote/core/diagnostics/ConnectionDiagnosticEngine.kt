package com.example.nexremote.core.diagnostics

import android.content.Context
import android.os.Build
import com.example.nexremote.core.common.NetworkInputValidator
import com.example.nexremote.core.discovery.ConnectionCapabilityProvider
import com.example.nexremote.core.discovery.ProtocolDetectionResult
import com.example.nexremote.core.discovery.ProtocolDetector
import com.example.nexremote.core.network.LocalNetworkAccessStatus
import com.example.nexremote.core.network.LocalNetworkPermissionHelper
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.core.network.SubnetMatchStatus
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.EndpointProbeRecord
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.drivers.AdbNetworkRemoteDriver
import com.example.nexremote.drivers.AdbVerificationOutcome
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ConnectionDiagnosticEngine @Inject constructor(
  @ApplicationContext private val context: Context,
  private val networkMonitor: NetworkMonitor,
  private val permissionHelper: LocalNetworkPermissionHelper,
  private val protocolDetector: ProtocolDetector,
  private val capabilityProvider: ConnectionCapabilityProvider,
) : ConnectionDiagnosticProvider {

  override suspend fun runDiagnostics(request: DiagnosticRequest): DiagnosticRunBundle {
    val startMs = System.currentTimeMillis()
    val timestampIso = currentIsoTimestamp()
    val cleanHost = request.targetHost.trim()
    val appVersion = readAppVersion()

    networkMonitor.refresh()
    val lanState = networkMonitor.state.value
    val permissionStatus = permissionHelper.checkLocalNetworkAccess()
    val subnetMatch = networkMonitor.computeSubnetMatch(cleanHost)

    val permissionGranted = permissionStatus is LocalNetworkAccessStatus.Granted
    val permissionText =
      when (permissionStatus) {
        LocalNetworkAccessStatus.Granted -> "Granted"
        is LocalNetworkAccessStatus.RequiresRuntimeGrant ->
          "Runtime grant required (${permissionStatus.permissionName})"
        is LocalNetworkAccessStatus.Denied ->
          "Denied (${permissionStatus.permissionName})"
        is LocalNetworkAccessStatus.MissingManifestPermission ->
          "Missing manifest permission (${permissionStatus.permissionName})"
      }

    val validHost = NetworkInputValidator.isValidHost(cleanHost)

    // Only execute network probes if Wi-Fi/LAN is present, permissions are granted, and host format is valid
    val shouldRunNetworkProbes = lanState.isLocalNetworkAvailable && permissionGranted && validHost

    if (request.expectedProtocol == ProtocolType.ADB_NETWORK || request.controlPortOverride == AdbNetworkRemoteDriver.DEFAULT_ADB_PORT) {
      return runAdbDiagnostics(
        request = request,
        cleanHost = cleanHost,
        startMs = startMs,
        timestampIso = timestampIso,
        appVersion = appVersion,
        lanState = lanState,
        permissionGranted = permissionGranted,
        permissionText = permissionText,
        subnetMatch = subnetMatch,
        validHost = validHost,
        shouldRunNetworkProbes = shouldRunNetworkProbes,
      )
    }

    val detection =
      if (shouldRunNetworkProbes) {
        protocolDetector.detectProtocols(
          host = cleanHost,
          preferredType = request.preferredDeviceType,
          controlPortOverride = request.controlPortOverride,
          pairingPortOverride = request.pairingPortOverride,
        )
      } else {
        null
      }

    // When Auto Detect (expectedProtocol == null) falls back to ADB (port 5555 open), run real ADB verification
    if (request.expectedProtocol == null &&
      detection?.recommendedProtocol == ProtocolType.ADB_NETWORK
    ) {
      return runAdbDiagnostics(
        request = request,
        cleanHost = cleanHost,
        startMs = startMs,
        timestampIso = timestampIso,
        appVersion = appVersion,
        lanState = lanState,
        permissionGranted = permissionGranted,
        permissionText = permissionText,
        subnetMatch = subnetMatch,
        validHost = validHost,
        shouldRunNetworkProbes = shouldRunNetworkProbes,
        priorEndpoints = detection.testedEndpoints,
      )
    }

    val probeElapsedMs = System.currentTimeMillis() - startMs

    val isCompatible =
      detection?.androidTvV2Ready == true || detection?.samsungTizenReady == true

    val tlsFailedOpenPort =
      detection?.testedEndpoints?.firstOrNull {
        it.status == EndpointCheckStatus.TLS_HANDSHAKE_FAILED
      }
    val hasAlternateServices = detection?.alternateServices?.isNotEmpty() == true
    val hasRefusedRemotePort =
      detection?.testedEndpoints?.any {
        (it.port == (request.pairingPortOverride ?: 6467) || it.port == (request.controlPortOverride ?: 6466)) &&
          it.status == EndpointCheckStatus.CONNECTION_REFUSED
      } == true

    val failureCase =
      when {
        !permissionGranted -> DiagnosticFailureCase.CASE_A_PERMISSION_DENIED
        !lanState.isLocalNetworkAvailable -> DiagnosticFailureCase.CASE_B_NO_WIFI_OR_LAN
        isCompatible -> DiagnosticFailureCase.COMPATIBLE_READY
        detection?.samsungStandbyDetected == true -> DiagnosticFailureCase.CASE_H_DEVICE_IN_STANDBY
        tlsFailedOpenPort != null ->
          DiagnosticFailureCase.CASE_E_PROTOCOL_MISMATCH_OR_TLS_REJECTED
        hasAlternateServices || hasRefusedRemotePort ->
          DiagnosticFailureCase.CASE_D_NO_ATV_V2_SERVICE
        subnetMatch.status == SubnetMatchStatus.DIFFERENT_SUBNET ->
          DiagnosticFailureCase.CASE_F_CROSS_SUBNET
        !validHost || detection?.isReachable == false ->
          if (!request.mdnsObserved && !request.ssdpObserved && hasDiscoveryEvidenceGap(request)) {
            DiagnosticFailureCase.CASE_G_MULTICAST_BLOCKED
          } else {
            DiagnosticFailureCase.CASE_C_UNREACHABLE_OFFLINE
          }
        else -> DiagnosticFailureCase.CASE_C_UNREACHABLE_OFFLINE
      }

    val networkTests =
      buildList {
        add(
          DiagnosticTestItem(
            group = "Network",
            name = "Local Network Permission",
            status = if (permissionGranted) DiagnosticStepStatus.PASS else DiagnosticStepStatus.FAIL,
            detail = permissionText,
            timestampIso = timestampIso,
          )
        )
        add(
          DiagnosticTestItem(
            group = "Network",
            name = "Wi-Fi / LAN Interface",
            status =
              if (lanState.isLocalNetworkAvailable) DiagnosticStepStatus.PASS
              else DiagnosticStepStatus.FAIL,
            detail =
              "${lanState.transportLabel} · Phone IP: ${lanState.localIpv4Address ?: "Unknown"} · Subnet: ${lanState.subnetCidr ?: "Unknown"}",
            timestampIso = timestampIso,
          )
        )
        add(
          DiagnosticTestItem(
            group = "Network",
            name = "Subnet Comparison",
            status =
              when (subnetMatch.status) {
                SubnetMatchStatus.SAME_SUBNET -> DiagnosticStepStatus.PASS
                SubnetMatchStatus.DIFFERENT_SUBNET -> DiagnosticStepStatus.FAIL
                SubnetMatchStatus.UNKNOWN -> DiagnosticStepStatus.UNKNOWN
              },
            detail = subnetMatch.detail,
            timestampIso = timestampIso,
          )
        )
        add(
          DiagnosticTestItem(
            group = "Network",
            name = "mDNS / SSDP Discovery Observation",
            status =
              when {
                request.mdnsObserved || request.ssdpObserved -> DiagnosticStepStatus.PASS
                !lanState.isLocalNetworkAvailable || !permissionGranted ->
                  DiagnosticStepStatus.NOT_RUN
                else -> DiagnosticStepStatus.UNKNOWN
              },
            detail =
              when {
                request.mdnsObserved && request.ssdpObserved -> "Device seen on both mDNS and SSDP"
                request.mdnsObserved -> "Device observed via mDNS / NSD"
                request.ssdpObserved -> "Device observed via SSDP / UPnP"
                else -> "Target not observed in mDNS or SSDP cache (may be blocked by router multicast filtering or absent)"
              },
            timestampIso = timestampIso,
          )
        )
      }

    val protocolTests =
      if (detection == null) {
        listOf(
          DiagnosticTestItem(
            group = "Protocol",
            name = "Endpoint & Handshake Probes",
            status = DiagnosticStepStatus.NOT_RUN,
            detail =
              if (!validHost) "Invalid target host '$cleanHost'"
              else "Skipped because local network or permission check failed",
            timestampIso = timestampIso,
          )
        )
      } else {
        detection.testedEndpoints.map { probe ->
          val stepStatus =
            when (probe.status) {
              EndpointCheckStatus.OPEN_TLS_VERIFIED,
              EndpointCheckStatus.OPEN_HTTP_VERIFIED,
              EndpointCheckStatus.OPEN_TCP_ONLY -> DiagnosticStepStatus.PASS
              EndpointCheckStatus.NOT_TESTED -> DiagnosticStepStatus.NOT_RUN
              EndpointCheckStatus.CONNECTION_REFUSED,
              EndpointCheckStatus.TIMED_OUT,
              EndpointCheckStatus.TLS_HANDSHAKE_FAILED,
              EndpointCheckStatus.UNREACHABLE -> DiagnosticStepStatus.FAIL
            }
          DiagnosticTestItem(
            group = "Protocol",
            name = probe.label,
            status = stepStatus,
            detail = probe.detail,
            responseTimeMs = probe.latencyMs,
            errorCode = probe.status.name,
            timestampIso = timestampIso,
          )
        }
      }

    val traceSteps = buildTraceSteps(
      lanAvailable = lanState.isLocalNetworkAvailable,
      permissionGranted = permissionGranted,
      permissionDetail = permissionText,
      subnetDetail = subnetMatch.detail,
      subnetStatus = subnetMatch.status,
      validHost = validHost,
      cleanHost = cleanHost,
      detection = detection,
      mdnsObserved = request.mdnsObserved,
      ssdpObserved = request.ssdpObserved,
    )

    val (plainSummary, suggestedActions) =
      buildPlainAdvice(
        failureCase = failureCase,
        host = cleanHost,
        phoneIp = lanState.localIpv4Address,
        phoneCidr = lanState.subnetCidr,
        detection = detection,
        permissionText = permissionText,
      )

    val deviceInfo =
      DiagnosticDeviceInfo(
        deviceName = request.targetName?.takeIf { it.isNotBlank() } ?: "Target ($cleanHost)",
        manufacturer = request.knownManufacturer ?: "Unknown",
        model = request.knownModel ?: "Unknown",
        osLabel = request.knownOsLabel ?: "Unknown",
        ipAddress = cleanHost.ifBlank { "Not Entered" },
        controlPort = request.controlPortOverride ?: detection?.recommendedPort ?: 6466,
        pairingPort = request.pairingPortOverride ?: 6467,
        protocolExpected =
          request.preferredDeviceType?.displayName ?: "Auto Detect (Android TV v2 / Samsung Tizen)",
        protocolDetected =
          detection?.detectedProtocolName ?: "None verified",
        discoveryMethods =
          request.discoveryMethodsUsed.ifEmpty { setOf("Manual Diagnostic Probe") }.toList(),
        macAddress = request.knownMacAddress ?: "Unavailable (Android privacy restricted)",
      )

    val primaryErrorEndpoint =
      tlsFailedOpenPort ?: detection?.testedEndpoints?.firstOrNull {
        it.status != EndpointCheckStatus.OPEN_TLS_VERIFIED &&
          it.status != EndpointCheckStatus.OPEN_HTTP_VERIFIED &&
          it.status != EndpointCheckStatus.OPEN_TCP_ONLY
      }

    val safeError =
      SafeErrorDetails(
        exceptionClass =
          when (failureCase) {
            DiagnosticFailureCase.COMPATIBLE_READY -> null
            DiagnosticFailureCase.CASE_E_PROTOCOL_MISMATCH_OR_TLS_REJECTED -> "SSLException"
            DiagnosticFailureCase.CASE_C_UNREACHABLE_OFFLINE -> "SocketTimeoutException"
            DiagnosticFailureCase.CASE_D_NO_ATV_V2_SERVICE -> "ConnectException"
            DiagnosticFailureCase.CASE_A_PERMISSION_DENIED -> "SecurityException"
            else -> null
          },
        safeMessage = detection?.summary ?: plainSummary,
        protocolStage =
          when {
            !permissionGranted -> "Permission Check"
            !lanState.isLocalNetworkAvailable -> "Wi-Fi / LAN Verification"
            isCompatible -> "Protocol Verification Complete (${probeElapsedMs}ms)"
            else -> "Protocol / Endpoint Verification (${probeElapsedMs}ms)"
          },
        endpointPort = primaryErrorEndpoint?.port,
        appVersion = appVersion,
        androidApiLevel = Build.VERSION.SDK_INT,
      )

    val report =
      ConnectionDiagnosticReport(
        reportId = "diag_${UUID.randomUUID().toString().take(8)}",
        generatedAtIso = timestampIso,
        failureCase = failureCase,
        isCompatible = isCompatible,
        plainSummary = plainSummary,
        suggestedActions = suggestedActions,
        phoneWifiConnected = lanState.isLocalNetworkAvailable,
        phoneIp = lanState.localIpv4Address,
        phoneSubnetCidr = lanState.subnetCidr,
        permissionStatus = permissionText,
        deviceInfo = deviceInfo,
        networkTests = networkTests,
        protocolTests = protocolTests,
        endpointProbes = detection?.testedEndpoints.orEmpty(),
        traceSteps = traceSteps,
        errorDetails = safeError,
      )

    val matrix =
      capabilityProvider.buildCompatibilityMatrix(
        discovered = null,
        detection = detection,
        isPaired = false,
      )

    return DiagnosticRunBundle(report = report, compatibilityMatrix = matrix)
  }

  private fun hasDiscoveryEvidenceGap(request: DiagnosticRequest): Boolean =
    request.discoveryMethodsUsed.any { it.contains("mDNS", ignoreCase = true) || it.contains("Scan", ignoreCase = true) }

  private fun buildTraceSteps(
    lanAvailable: Boolean,
    permissionGranted: Boolean,
    permissionDetail: String,
    subnetDetail: String,
    subnetStatus: SubnetMatchStatus,
    validHost: Boolean,
    cleanHost: String,
    detection: com.example.nexremote.core.discovery.ProtocolDetectionResult?,
    mdnsObserved: Boolean,
    ssdpObserved: Boolean,
  ): List<DiagnosticTraceStep> {
    val pairingProbe = detection?.testedEndpoints?.firstOrNull { it.port == 6467 }
    val controlProbe = detection?.testedEndpoints?.firstOrNull { it.port == 6466 }
    val samsungProbe = detection?.testedEndpoints?.firstOrNull { it.port == 8002 || it.port == 8001 }

    return listOf(
      DiagnosticTraceStep(
        order = 1,
        stepName = "Wi-Fi / LAN Active",
        status = if (lanAvailable) DiagnosticStepStatus.PASS else DiagnosticStepStatus.FAIL,
        detail = if (lanAvailable) "Local Wi-Fi or Ethernet interface is up" else "No active Wi-Fi or LAN connection",
      ),
      DiagnosticTraceStep(
        order = 2,
        stepName = "Local Network Permission",
        status = if (permissionGranted) DiagnosticStepStatus.PASS else DiagnosticStepStatus.FAIL,
        detail = permissionDetail,
      ),
      DiagnosticTraceStep(
        order = 3,
        stepName = "IP / Subnet Validation",
        status =
          when {
            !validHost -> DiagnosticStepStatus.FAIL
            subnetStatus == SubnetMatchStatus.SAME_SUBNET -> DiagnosticStepStatus.PASS
            subnetStatus == SubnetMatchStatus.DIFFERENT_SUBNET -> DiagnosticStepStatus.FAIL
            else -> DiagnosticStepStatus.UNKNOWN
          },
        detail = if (!validHost) "Invalid host format '$cleanHost'" else subnetDetail,
      ),
      DiagnosticTraceStep(
        order = 4,
        stepName = "mDNS / SSDP Observation",
        status =
          when {
            mdnsObserved || ssdpObserved -> DiagnosticStepStatus.PASS
            detection == null -> DiagnosticStepStatus.NOT_RUN
            else -> DiagnosticStepStatus.UNKNOWN
          },
        detail =
          when {
            mdnsObserved -> "Observed in mDNS discovery"
            ssdpObserved -> "Observed in SSDP discovery"
            else -> "Not observed in passive broadcast cache"
          },
      ),
      DiagnosticTraceStep(
        order = 5,
        stepName = "Android TV Pairing Port (6467 TLS)",
        status = mapEndpointStepStatus(pairingProbe?.status),
        detail = pairingProbe?.detail ?: "Not run",
        latencyMs = pairingProbe?.latencyMs,
      ),
      DiagnosticTraceStep(
        order = 6,
        stepName = "Android TV Control Port (6466 TLS/TCP)",
        status = mapEndpointStepStatus(controlProbe?.status),
        detail = controlProbe?.detail ?: "Not run",
        latencyMs = controlProbe?.latencyMs,
      ),
      DiagnosticTraceStep(
        order = 7,
        stepName = "Samsung Tizen / Alternate TV Check",
        status =
          when {
            samsungProbe != null && samsungProbe.status == EndpointCheckStatus.OPEN_HTTP_VERIFIED ->
              DiagnosticStepStatus.PASS
            detection?.alternateServices?.isNotEmpty() == true -> DiagnosticStepStatus.PASS
            detection == null -> DiagnosticStepStatus.NOT_RUN
            else -> DiagnosticStepStatus.FAIL
          },
        detail =
          when {
            samsungProbe != null -> samsungProbe.detail
            detection?.alternateServices?.isNotEmpty() == true ->
              "Detected: ${detection.alternateServices.joinToString()}"
            detection == null -> "Not run"
            else -> "No Samsung Tizen or alternate TV service responded"
          },
        latencyMs = samsungProbe?.latencyMs,
      ),
    )
  }

  private fun mapEndpointStepStatus(status: EndpointCheckStatus?): DiagnosticStepStatus =
    when (status) {
      EndpointCheckStatus.OPEN_TLS_VERIFIED,
      EndpointCheckStatus.OPEN_HTTP_VERIFIED,
      EndpointCheckStatus.OPEN_TCP_ONLY -> DiagnosticStepStatus.PASS
      EndpointCheckStatus.CONNECTION_REFUSED,
      EndpointCheckStatus.TIMED_OUT,
      EndpointCheckStatus.TLS_HANDSHAKE_FAILED,
      EndpointCheckStatus.UNREACHABLE -> DiagnosticStepStatus.FAIL
      EndpointCheckStatus.NOT_TESTED,
      null -> DiagnosticStepStatus.NOT_RUN
    }

  private fun buildPlainAdvice(
    failureCase: DiagnosticFailureCase,
    host: String,
    phoneIp: String?,
    phoneCidr: String?,
    detection: com.example.nexremote.core.discovery.ProtocolDetectionResult?,
    permissionText: String,
  ): Pair<String, List<String>> =
    when (failureCase) {
      DiagnosticFailureCase.COMPATIBLE_READY ->
        (detection?.summary ?: "Compatible TV protocol verified at $host.") to
          listOf("Proceed to Pair / Connect and follow the TV screen prompt.")

      DiagnosticFailureCase.CASE_A_PERMISSION_DENIED ->
        "Local network access permission is required ($permissionText)." to
          listOf(
            "Grant Local Network / Nearby Devices permission in the prompt or Android App Settings.",
            "Tap Re-run Diagnostics after granting permission.",
          )

      DiagnosticFailureCase.CASE_B_NO_WIFI_OR_LAN ->
        "Your phone is not connected to a local Wi-Fi or Ethernet network." to
          listOf(
            "Connect your phone to the same Wi-Fi router as your TV or TV Box.",
            "Temporarily disable VPN or Private DNS if it blocks local LAN routing.",
          )

      DiagnosticFailureCase.CASE_F_CROSS_SUBNET ->
        "Your phone (${phoneCidr ?: phoneIp ?: "unknown"}) is on a different subnet than $host, and the target did not respond." to
          listOf(
            "Check both the phone's Wi-Fi network and the TV's Settings -> Network / About -> Status IP address.",
            "Avoid guest Wi-Fi networks that isolate clients across VLANs.",
          )

      DiagnosticFailureCase.CASE_H_DEVICE_IN_STANDBY ->
        "The TV at $host appears to be in standby mode." to
          listOf(
            "Wake or power on the TV using its physical remote first.",
            "Re-run diagnostics or verification once the TV screen is awake.",
          )

      DiagnosticFailureCase.CASE_E_PROTOCOL_MISMATCH_OR_TLS_REJECTED ->
        "A port responded on $host, but the secure protocol handshake failed." to
          listOf(
            "Confirm Android TV Remote Service or Samsung Remote access is enabled on the TV.",
            "Clear old remote pairings in TV settings and try pairing again.",
          )

      DiagnosticFailureCase.CASE_D_NO_ATV_V2_SERVICE -> {
        val alternates = detection?.alternateServices.orEmpty()
        val hasAdb = alternates.any { it.contains("ADB", ignoreCase = true) }
        val summary =
          if (alternates.isNotEmpty()) {
            "The device at $host is reachable (${alternates.joinToString()}), but Android TV Remote Service v2 (ports 6467/6466) is not running."
          } else {
            "The device at $host actively refused remote control connections on Android TV Remote v2 ports (6467/6466)."
          }
        val tips =
          buildList {
            add("Check if 'Android TV Remote Service' is installed and enabled on your TV or TV Box.")
            if (hasAdb) {
              add("ADB TCP (port 5555) was detected on this box, which many AOSP boxes expose instead of Google TV Remote Service v2. NEXREMOTE never auto-bypasses ADB authorization.")
            }
            add("Verify the device IP on the TV's Settings -> About -> Status screen.")
          }
        summary to tips
      }

      DiagnosticFailureCase.CASE_G_MULTICAST_BLOCKED ->
        "Broadcast discovery (mDNS/SSDP) may be blocked by your Wi-Fi router or AP isolation, and $host did not answer direct probes." to
          listOf(
            "Try Manual IP using the exact IP shown on your TV's Network / Status screen.",
            "Enable multicast/mDNS forwarding or disable AP/Client Isolation on your Wi-Fi router.",
          )

      DiagnosticFailureCase.CASE_C_UNREACHABLE_OFFLINE ->
        "No response from $host on the local network. The device may be powered off, asleep, or using a different IP address." to
          listOf(
            "Verify the exact IP address shown on your TV or TV Box Settings -> About -> Status screen.",
            "Confirm the TV is powered on and connected to the same Wi-Fi router.",
            "If you used an older saved IP, update it to the TV's current IP address.",
          )

      DiagnosticFailureCase.CASE_ADB_PORT_CLOSED ->
        "Port 5555 is closed on $host. Network ADB is not enabled." to
          listOf(
            "Enable USB / Network Debugging in Developer Options on the TV Box.",
            "Confirm the box listens on TCP port 5555, then re-run diagnostics.",
          )

      DiagnosticFailureCase.CASE_ADB_AUTH_REQUIRED ->
        "TCP port 5555 is open on $host, but ADB authorization did not complete." to
          listOf(
            "Tap Allow (Always allow from this computer) on the TV with the box remote.",
            "Re-run diagnostics after approving the prompt.",
          )
    }

  private suspend fun runAdbDiagnostics(
    request: DiagnosticRequest,
    cleanHost: String,
    startMs: Long,
    timestampIso: String,
    appVersion: String,
    lanState: com.example.nexremote.core.network.LanConnectivityState,
    permissionGranted: Boolean,
    permissionText: String,
    subnetMatch: com.example.nexremote.core.network.SubnetMatchResult,
    validHost: Boolean,
    shouldRunNetworkProbes: Boolean,
    priorEndpoints: List<EndpointProbeRecord> = emptyList(),
  ): DiagnosticRunBundle {
    val adbPort = request.controlPortOverride?.takeIf { it > 0 } ?: AdbNetworkRemoteDriver.DEFAULT_ADB_PORT
    val adbOutcome: AdbVerificationOutcome? =
      if (shouldRunNetworkProbes) {
        AdbNetworkRemoteDriver.verifyAdb(context, cleanHost, adbPort)
      } else {
        null
      }
    val probeElapsedMs = System.currentTimeMillis() - startMs

    val isCompatible = adbOutcome?.isSuccess == true
    val failureCase =
      when {
        !permissionGranted -> DiagnosticFailureCase.CASE_A_PERMISSION_DENIED
        !lanState.isLocalNetworkAvailable -> DiagnosticFailureCase.CASE_B_NO_WIFI_OR_LAN
        isCompatible -> DiagnosticFailureCase.COMPATIBLE_READY
        adbOutcome?.isPortClosed == true -> DiagnosticFailureCase.CASE_ADB_PORT_CLOSED
        adbOutcome?.isAuthTimeout == true -> DiagnosticFailureCase.CASE_ADB_AUTH_REQUIRED
        subnetMatch.status == SubnetMatchStatus.DIFFERENT_SUBNET ->
          DiagnosticFailureCase.CASE_F_CROSS_SUBNET
        else -> DiagnosticFailureCase.CASE_C_UNREACHABLE_OFFLINE
      }

    val networkTests =
      listOf(
        DiagnosticTestItem(
          group = "Network",
          name = "Local Network Permission",
          status = if (permissionGranted) DiagnosticStepStatus.PASS else DiagnosticStepStatus.FAIL,
          detail = permissionText,
          timestampIso = timestampIso,
        ),
        DiagnosticTestItem(
          group = "Network",
          name = "Wi-Fi / LAN Interface",
          status =
            if (lanState.isLocalNetworkAvailable) DiagnosticStepStatus.PASS
            else DiagnosticStepStatus.FAIL,
          detail =
            "${lanState.transportLabel} · Phone IP: ${lanState.localIpv4Address ?: "Unknown"} · Subnet: ${lanState.subnetCidr ?: "Unknown"}",
          timestampIso = timestampIso,
        ),
        DiagnosticTestItem(
          group = "Network",
          name = "Subnet Comparison",
          status =
            when (subnetMatch.status) {
              SubnetMatchStatus.SAME_SUBNET -> DiagnosticStepStatus.PASS
              SubnetMatchStatus.DIFFERENT_SUBNET -> DiagnosticStepStatus.FAIL
              SubnetMatchStatus.UNKNOWN -> DiagnosticStepStatus.UNKNOWN
            },
          detail = subnetMatch.detail,
          timestampIso = timestampIso,
        ),
      )

    val tcpProbeStatus =
      when {
        adbOutcome == null -> EndpointCheckStatus.NOT_TESTED
        adbOutcome.tcpReachable -> EndpointCheckStatus.OPEN_TCP_ONLY
        adbOutcome.isPortClosed -> EndpointCheckStatus.CONNECTION_REFUSED
        else -> EndpointCheckStatus.TIMED_OUT
      }
    val tcpProbe =
      EndpointProbeRecord(
        port = adbPort,
        label = "ADB TCP Port ($adbPort)",
        status = tcpProbeStatus,
        latencyMs = adbOutcome?.tcpLatencyMs,
        detail =
          when {
            adbOutcome == null ->
              if (!validHost) "Invalid target host '$cleanHost'"
              else "Skipped because local network or permission check failed"
            adbOutcome.tcpReachable -> "TCP connection to $cleanHost:$adbPort succeeded"
            else ->
              listOfNotNull(adbOutcome.friendlyMessage, adbOutcome.rawException).joinToString(" · ")
          },
      )

    val handshakeProbeStatus =
      when {
        adbOutcome == null || !adbOutcome.tcpReachable -> EndpointCheckStatus.NOT_TESTED
        adbOutcome.isSuccess -> EndpointCheckStatus.OPEN_TCP_ONLY
        adbOutcome.isAuthTimeout -> EndpointCheckStatus.TIMED_OUT
        else -> EndpointCheckStatus.UNREACHABLE
      }
    val handshakeProbe =
      EndpointProbeRecord(
        port = adbPort,
        label = "ADB RSA Handshake & echo ok ($adbPort)",
        status = handshakeProbeStatus,
        latencyMs = adbOutcome?.handshakeLatencyMs,
        detail =
          when {
            adbOutcome == null -> "Not run"
            !adbOutcome.tcpReachable -> "Skipped because TCP port $adbPort is not reachable"
            adbOutcome.isSuccess -> "ADB RSA handshake and shell 'echo ok' succeeded"
            else ->
              listOfNotNull(adbOutcome.friendlyMessage, adbOutcome.rawException).joinToString(" · ")
          },
      )

    val endpointProbes =
      (listOf(tcpProbe, handshakeProbe) + priorEndpoints.filter { it.port != adbPort })
    val protocolTests =
      if (adbOutcome == null) {
        listOf(
          DiagnosticTestItem(
            group = "Protocol",
            name = "ADB Port $adbPort & Handshake",
            status = DiagnosticStepStatus.NOT_RUN,
            detail = tcpProbe.detail,
            timestampIso = timestampIso,
          )
        )
      } else {
        listOf(
          DiagnosticTestItem(
            group = "Protocol",
            name = "ADB TCP Port ($adbPort)",
            status =
              if (adbOutcome.tcpReachable) DiagnosticStepStatus.PASS
              else DiagnosticStepStatus.FAIL,
            detail = tcpProbe.detail,
            responseTimeMs = adbOutcome.tcpLatencyMs,
            errorCode = if (adbOutcome.tcpReachable) null else adbOutcome.exceptionClass,
            timestampIso = timestampIso,
          ),
          DiagnosticTestItem(
            group = "Protocol",
            name = "ADB RSA Handshake & Shell (echo ok)",
            status =
              when {
                !adbOutcome.tcpReachable -> DiagnosticStepStatus.NOT_RUN
                adbOutcome.isSuccess -> DiagnosticStepStatus.PASS
                else -> DiagnosticStepStatus.FAIL
              },
            detail = handshakeProbe.detail,
            responseTimeMs = adbOutcome.handshakeLatencyMs,
            errorCode = if (adbOutcome.isSuccess) null else adbOutcome.exceptionClass,
            timestampIso = timestampIso,
          ),
        )
      }

    val traceSteps =
      listOf(
        DiagnosticTraceStep(
          order = 1,
          stepName = "Wi-Fi / LAN Active",
          status =
            if (lanState.isLocalNetworkAvailable) DiagnosticStepStatus.PASS
            else DiagnosticStepStatus.FAIL,
          detail =
            if (lanState.isLocalNetworkAvailable) "Local Wi-Fi or Ethernet interface is up"
            else "No active Wi-Fi or LAN connection",
        ),
        DiagnosticTraceStep(
          order = 2,
          stepName = "Local Network Permission",
          status = if (permissionGranted) DiagnosticStepStatus.PASS else DiagnosticStepStatus.FAIL,
          detail = permissionText,
        ),
        DiagnosticTraceStep(
          order = 3,
          stepName = "IP / Subnet Validation",
          status =
            when {
              !validHost -> DiagnosticStepStatus.FAIL
              subnetMatch.status == SubnetMatchStatus.SAME_SUBNET -> DiagnosticStepStatus.PASS
              subnetMatch.status == SubnetMatchStatus.DIFFERENT_SUBNET -> DiagnosticStepStatus.FAIL
              else -> DiagnosticStepStatus.UNKNOWN
            },
          detail = if (!validHost) "Invalid host format '$cleanHost'" else subnetMatch.detail,
        ),
        DiagnosticTraceStep(
          order = 4,
          stepName = "ADB TCP Port ($adbPort) Reachability",
          status =
            when {
              adbOutcome == null -> DiagnosticStepStatus.NOT_RUN
              adbOutcome.tcpReachable -> DiagnosticStepStatus.PASS
              else -> DiagnosticStepStatus.FAIL
            },
          detail = tcpProbe.detail,
          latencyMs = adbOutcome?.tcpLatencyMs,
        ),
        DiagnosticTraceStep(
          order = 5,
          stepName = "ADB RSA Key Handshake & echo ok",
          status =
            when {
              adbOutcome == null || !adbOutcome.tcpReachable -> DiagnosticStepStatus.NOT_RUN
              adbOutcome.isSuccess -> DiagnosticStepStatus.PASS
              else -> DiagnosticStepStatus.FAIL
            },
          detail = handshakeProbe.detail,
          latencyMs = adbOutcome?.handshakeLatencyMs,
        ),
      )

    val (plainSummary, suggestedActions) =
      if (isCompatible) {
        "ADB-over-network verified on $cleanHost:$adbPort (RSA handshake and shell 'echo ok' succeeded)." to
          listOf("Device is ready for direct connection without PIN pairing.")
      } else {
        buildPlainAdvice(
          failureCase = failureCase,
          host = cleanHost,
          phoneIp = lanState.localIpv4Address,
          phoneCidr = lanState.subnetCidr,
          detection = null,
          permissionText = permissionText,
        )
      }

    val deviceInfo =
      DiagnosticDeviceInfo(
        deviceName = request.targetName?.takeIf { it.isNotBlank() } ?: "Android TV Box ($cleanHost)",
        manufacturer = request.knownManufacturer ?: "Unknown",
        model = request.knownModel ?: "Unknown",
        osLabel = request.knownOsLabel ?: "Unknown",
        ipAddress = cleanHost.ifBlank { "Not Entered" },
        controlPort = adbPort,
        pairingPort = null,
        protocolExpected = ProtocolType.ADB_NETWORK.displayName,
        protocolDetected =
          when {
            adbOutcome?.isSuccess == true -> "ADB-over-network ($adbPort)"
            adbOutcome?.tcpReachable == true -> "ADB TCP ($adbPort) — Auth pending/failed"
            else -> "None verified"
          },
        discoveryMethods =
          request.discoveryMethodsUsed.ifEmpty { setOf("Manual ADB Target") }.toList(),
        macAddress = request.knownMacAddress ?: "Unavailable (Android privacy restricted)",
      )

    val safeError =
      SafeErrorDetails(
        exceptionClass =
          when {
            isCompatible -> null
            !permissionGranted -> "SecurityException"
            else -> adbOutcome?.exceptionClass
          },
        safeMessage =
          when {
            isCompatible -> "ADB TCP and RSA shell 'echo ok' verified"
            adbOutcome != null ->
              listOfNotNull(adbOutcome.friendlyMessage, adbOutcome.rawException).joinToString(" | ")
            else -> plainSummary
          },
        protocolStage =
          when {
            !permissionGranted -> "Permission Check"
            !lanState.isLocalNetworkAvailable -> "Wi-Fi / LAN Verification"
            isCompatible -> "ADB Handshake Complete (${probeElapsedMs}ms)"
            else -> "ADB Port $adbPort / Handshake (${probeElapsedMs}ms)"
          },
        endpointPort = if (isCompatible) null else adbPort,
        appVersion = appVersion,
        androidApiLevel = Build.VERSION.SDK_INT,
      )

    val report =
      ConnectionDiagnosticReport(
        reportId = "diag_${UUID.randomUUID().toString().take(8)}",
        generatedAtIso = timestampIso,
        failureCase = failureCase,
        isCompatible = isCompatible,
        plainSummary = plainSummary,
        suggestedActions = suggestedActions,
        phoneWifiConnected = lanState.isLocalNetworkAvailable,
        phoneIp = lanState.localIpv4Address,
        phoneSubnetCidr = lanState.subnetCidr,
        permissionStatus = permissionText,
        deviceInfo = deviceInfo,
        networkTests = networkTests,
        protocolTests = protocolTests,
        endpointProbes = endpointProbes,
        traceSteps = traceSteps,
        errorDetails = safeError,
      )

    val adbDetection =
      ProtocolDetectionResult(
        host = cleanHost,
        isReachable = adbOutcome?.tcpReachable == true,
        androidTvV2Ready = false,
        samsungTizenReady = false,
        pairingPort6467Reachable = false,
        controlPort6466Reachable = false,
        samsungPort8001Open = false,
        samsungPort8002TlsOpen = false,
        samsungStandbyDetected = false,
        detectedProtocolName = if (isCompatible) "ADB-over-network" else null,
        recommendedProtocol = ProtocolType.ADB_NETWORK,
        recommendedPort = adbPort,
        alternateServices = emptyList(),
        testedEndpoints = endpointProbes,
        summary = plainSummary,
      )

    val matrix =
      capabilityProvider.buildCompatibilityMatrix(
        discovered = null,
        detection = adbDetection,
        isPaired = isCompatible,
      )

    return DiagnosticRunBundle(report = report, compatibilityMatrix = matrix)
  }

  private fun readAppVersion(): String =
    runCatching {
      @Suppress("DEPRECATION")
      val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
      val verName = pInfo.versionName ?: "1.0"
      val verCode =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pInfo.longVersionCode
        else @Suppress("DEPRECATION") pInfo.versionCode.toLong()
      "$verName ($verCode)"
    }.getOrDefault("1.0")

  private fun currentIsoTimestamp(): String {
    val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
    fmt.timeZone = TimeZone.getTimeZone("UTC")
    return fmt.format(Date())
  }
}
