package com.example.nexremote.core.discovery

import com.example.nexremote.core.common.NetworkInputValidator
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.EndpointProbeRecord
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.drivers.androidtv.AndroidTvProbeOutcome
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.samsung.SamsungProbeOutcome
import com.example.nexremote.drivers.samsung.SamsungTizenDeviceProbe
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DefaultProtocolDetector @Inject constructor(
  private val androidTvProbe: AndroidTvProtocolProbe,
  private val samsungProbe: SamsungTizenDeviceProbe,
) : ProtocolDetector {

  override suspend fun detectProtocols(
    host: String,
    preferredType: DeviceType?,
    controlPortOverride: Int?,
    pairingPortOverride: Int?,
  ): ProtocolDetectionResult {
    val cleanHost = host.trim()
    if (!NetworkInputValidator.isValidHost(cleanHost)) {
      return ProtocolDetectionResult(
        host = host,
        isReachable = false,
        androidTvV2Ready = false,
        samsungTizenReady = false,
        pairingPort6467Reachable = false,
        controlPort6466Reachable = false,
        samsungPort8001Open = false,
        samsungPort8002TlsOpen = false,
        samsungStandbyDetected = false,
        detectedProtocolName = null,
        recommendedProtocol = null,
        recommendedPort = null,
        alternateServices = emptyList(),
        testedEndpoints = emptyList(),
        summary = "Enter a valid local IPv4 address or .local hostname.",
      )
    }

    val checkSamsungFirst = preferredType == DeviceType.SAMSUNG_SMART_TV
    val samsungPortToTest = controlPortOverride?.takeIf { it == 8001 || it == 8002 } ?: 8002

    val initialSamsungOutcome =
      if (checkSamsungFirst) samsungProbe.probeHost(cleanHost, samsungPortToTest)
      else null

    val samsungAlreadyMatched =
      initialSamsungOutcome is SamsungProbeOutcome.Compatible ||
        initialSamsungOutcome is SamsungProbeOutcome.TvInStandby

    val atvDiag =
      if (!checkSamsungFirst || !samsungAlreadyMatched) {
        androidTvProbe.diagnoseEndpoints(
          rawHost = cleanHost,
          controlPortOverride = controlPortOverride,
          pairingPortOverride = pairingPortOverride,
          scanAlternateServices = true,
        )
      } else {
        null
      }

    val atvCompatible = atvDiag?.outcome as? AndroidTvProbeOutcome.Compatible
    val adb5555Open =
      atvDiag?.alternateProbes?.any { it.port == 5555 && isPortOpen(it.status) } == true

    // Smart Connect fallback order:
    // a) Android TV Remote v2 (only if TLS verified)
    // b) ADB_NETWORK on 5555 (if 5555 is open)
    // c) Samsung Tizen (if 8001/8002 respond) — never stop at the first failure
    val shouldRunSamsungFallback =
      !checkSamsungFirst && atvCompatible == null && !adb5555Open

    val samsungOutcome =
      initialSamsungOutcome
        ?: if (shouldRunSamsungFallback) samsungProbe.probeHost(cleanHost, samsungPortToTest)
        else null

    val samsungProbes =
      buildList {
        when (samsungOutcome) {
          is SamsungProbeOutcome.Compatible ->
            add(
              EndpointProbeRecord(
                port = samsungOutcome.port,
                label = "Samsung Tizen REST/WSS (${samsungOutcome.port})",
                status = EndpointCheckStatus.OPEN_HTTP_VERIFIED,
                latencyMs = samsungOutcome.latencyMs,
                detail = "Verified /api/v2/ Tizen TV (${samsungOutcome.info.modelName ?: samsungOutcome.info.name})",
              )
            )
          is SamsungProbeOutcome.TvInStandby ->
            add(
              EndpointProbeRecord(
                port = 8001,
                label = "Samsung Tizen REST (8001)",
                status = EndpointCheckStatus.OPEN_HTTP_VERIFIED,
                detail = "TV responded in standby mode (${samsungOutcome.info.powerState})",
              )
            )
          is SamsungProbeOutcome.UnsupportedModel ->
            add(
              EndpointProbeRecord(
                port = 8001,
                label = "Samsung REST (/api/v2/)",
                status = EndpointCheckStatus.TLS_HANDSHAKE_FAILED,
                detail = samsungOutcome.reason,
              )
            )
          else -> Unit
        }
      }

    val combinedProbes =
      buildList {
        if (atvDiag != null) {
          add(atvDiag.pairingProbe)
          add(atvDiag.controlProbe)
          addAll(atvDiag.alternateProbes)
        }
        addAll(samsungProbes)
      }.distinctBy { it.port }

    val samCompatible = samsungOutcome as? SamsungProbeOutcome.Compatible
    val samStandby = samsungOutcome as? SamsungProbeOutcome.TvInStandby

    val pairingOpen = atvDiag?.pairingProbe?.status == EndpointCheckStatus.OPEN_TLS_VERIFIED
    val controlOpen =
      atvDiag?.controlProbe?.status == EndpointCheckStatus.OPEN_TLS_VERIFIED ||
        atvDiag?.controlProbe?.status == EndpointCheckStatus.OPEN_TCP_ONLY
    val sam8001Open =
      combinedProbes.any {
        it.port == 8001 &&
          (it.status == EndpointCheckStatus.OPEN_TCP_ONLY || it.status == EndpointCheckStatus.OPEN_HTTP_VERIFIED)
      }
    val sam8002Open =
      combinedProbes.any {
        it.port == 8002 &&
          (it.status == EndpointCheckStatus.OPEN_TCP_ONLY ||
            it.status == EndpointCheckStatus.OPEN_TLS_VERIFIED ||
            it.status == EndpointCheckStatus.OPEN_HTTP_VERIFIED)
      }

    val openAlternates =
      combinedProbes
        .filter {
          it.port !in setOf(6466, 6467) &&
            (it.status == EndpointCheckStatus.OPEN_TCP_ONLY ||
              it.status == EndpointCheckStatus.OPEN_HTTP_VERIFIED ||
              it.status == EndpointCheckStatus.OPEN_TLS_VERIFIED)
        }
        .map { it.label }

    val anyReachable =
      atvCompatible != null ||
        adb5555Open ||
        samCompatible != null ||
        samStandby != null ||
        combinedProbes.any {
          it.status != EndpointCheckStatus.TIMED_OUT &&
            it.status != EndpointCheckStatus.UNREACHABLE &&
            it.status != EndpointCheckStatus.NOT_TESTED
        }

    return when {
      // Explicit Samsung request succeeded first
      checkSamsungFirst && samCompatible != null -> {
        samsungCompatibleResult(
          cleanHost = cleanHost,
          samCompatible = samCompatible,
          pairingOpen = pairingOpen,
          controlOpen = controlOpen,
          sam8001Open = sam8001Open,
          sam8002Open = sam8002Open,
          openAlternates = openAlternates,
          combinedProbes = combinedProbes,
        )
      }
      checkSamsungFirst && samStandby != null -> {
        samsungStandbyResult(
          cleanHost = cleanHost,
          samStandby = samStandby,
          pairingOpen = pairingOpen,
          controlOpen = controlOpen,
          sam8002Open = sam8002Open,
          openAlternates = openAlternates,
          combinedProbes = combinedProbes,
        )
      }
      // (a) Android TV Remote v2, only if TLS handshake really works
      atvCompatible != null -> {
        val recommendedProto =
          if (preferredType == DeviceType.ANDROID_TV_BOX) ProtocolType.ANDROID_BOX_BRIDGE
          else if (preferredType == DeviceType.WALTON_TV_WITH_BOX) ProtocolType.WALTON_COMPOSITE
          else ProtocolType.ANDROID_TV_REMOTE_V2
        ProtocolDetectionResult(
          host = cleanHost,
          isReachable = true,
          androidTvV2Ready = true,
          samsungTizenReady = samCompatible != null,
          pairingPort6467Reachable = pairingOpen,
          controlPort6466Reachable = controlOpen,
          samsungPort8001Open = sam8001Open,
          samsungPort8002TlsOpen = sam8002Open,
          samsungStandbyDetected = samStandby != null,
          detectedProtocolName = "Android TV Remote v2",
          recommendedProtocol = recommendedProto,
          recommendedPort = atvCompatible.controlPort,
          alternateServices = openAlternates,
          testedEndpoints = combinedProbes,
          summary =
            "Verified Android TV Remote Protocol v2 at $cleanHost (pairing ${atvCompatible.pairingPort}: ${
              if (atvCompatible.pairingEndpointTlsVerified) "TLS OK" else "closed"
            }, control ${atvCompatible.controlPort}: ${
              if (atvCompatible.controlEndpointReachable) "reachable" else "closed"
            }).",
        )
      }
      // (b) Fallback to ADB_NETWORK on port 5555 whenever Remote v2 is not verified (including TLS failure)
      adb5555Open -> {
        val tlsFailedOnAtv =
          atvDiag?.pairingProbe?.status == EndpointCheckStatus.TLS_HANDSHAKE_FAILED ||
            atvDiag?.controlProbe?.status == EndpointCheckStatus.TLS_HANDSHAKE_FAILED
        ProtocolDetectionResult(
          host = cleanHost,
          isReachable = true,
          androidTvV2Ready = false,
          samsungTizenReady = false,
          pairingPort6467Reachable = pairingOpen,
          controlPort6466Reachable = controlOpen,
          samsungPort8001Open = sam8001Open,
          samsungPort8002TlsOpen = sam8002Open,
          samsungStandbyDetected = false,
          detectedProtocolName = "ADB-over-network",
          recommendedProtocol = ProtocolType.ADB_NETWORK,
          recommendedPort = 5555,
          alternateServices = openAlternates,
          testedEndpoints = combinedProbes,
          summary =
            if (tlsFailedOnAtv) {
              "Android TV Remote v2 TLS failed at $cleanHost, but ADB (port 5555) is open. Ready to connect via ADB Wi-Fi."
            } else {
              "ADB-over-network (port 5555) is open at $cleanHost (Android TV Remote v2 not available)."
            },
        )
      }
      // (c) Fallback to Samsung Tizen if 8001/8002 respond
      samCompatible != null -> {
        samsungCompatibleResult(
          cleanHost = cleanHost,
          samCompatible = samCompatible,
          pairingOpen = pairingOpen,
          controlOpen = controlOpen,
          sam8001Open = sam8001Open,
          sam8002Open = sam8002Open,
          openAlternates = openAlternates,
          combinedProbes = combinedProbes,
        )
      }
      samStandby != null -> {
        samsungStandbyResult(
          cleanHost = cleanHost,
          samStandby = samStandby,
          pairingOpen = pairingOpen,
          controlOpen = controlOpen,
          sam8002Open = sam8002Open,
          openAlternates = openAlternates,
          combinedProbes = combinedProbes,
        )
      }
      else -> {
        val summary =
          when {
            openAlternates.isNotEmpty() ->
              "Host $cleanHost responded on ${openAlternates.joinToString()}, but neither Android TV Remote v2 (6467/6466), ADB (5555), nor Samsung Tizen WebSocket is active."
            atvDiag?.outcome is AndroidTvProbeOutcome.UnsupportedDevice ->
              (atvDiag.outcome as AndroidTvProbeOutcome.UnsupportedDevice).error.userMessage
            atvDiag?.outcome is AndroidTvProbeOutcome.RemoteServiceNotAvailable ->
              (atvDiag.outcome as AndroidTvProbeOutcome.RemoteServiceNotAvailable).error.userMessage
            atvDiag?.outcome is AndroidTvProbeOutcome.ConnectionTimeout ->
              (atvDiag.outcome as AndroidTvProbeOutcome.ConnectionTimeout).error.userMessage
            else ->
              "No supported Smart TV remote protocol responded at $cleanHost."
          }
        ProtocolDetectionResult(
          host = cleanHost,
          isReachable = anyReachable,
          androidTvV2Ready = false,
          samsungTizenReady = false,
          pairingPort6467Reachable = pairingOpen,
          controlPort6466Reachable = controlOpen,
          samsungPort8001Open = sam8001Open,
          samsungPort8002TlsOpen = sam8002Open,
          samsungStandbyDetected = false,
          detectedProtocolName = openAlternates.firstOrNull(),
          recommendedProtocol = null,
          recommendedPort = null,
          alternateServices = openAlternates,
          testedEndpoints = combinedProbes,
          summary = summary,
        )
      }
    }
  }

  private fun isPortOpen(status: EndpointCheckStatus): Boolean =
    status == EndpointCheckStatus.OPEN_TCP_ONLY ||
      status == EndpointCheckStatus.OPEN_TLS_VERIFIED ||
      status == EndpointCheckStatus.OPEN_HTTP_VERIFIED

  private fun samsungCompatibleResult(
    cleanHost: String,
    samCompatible: SamsungProbeOutcome.Compatible,
    pairingOpen: Boolean,
    controlOpen: Boolean,
    sam8001Open: Boolean,
    sam8002Open: Boolean,
    openAlternates: List<String>,
    combinedProbes: List<EndpointProbeRecord>,
  ) =
    ProtocolDetectionResult(
      host = cleanHost,
      isReachable = true,
      androidTvV2Ready = false,
      samsungTizenReady = true,
      pairingPort6467Reachable = pairingOpen,
      controlPort6466Reachable = controlOpen,
      samsungPort8001Open = sam8001Open,
      samsungPort8002TlsOpen = sam8002Open,
      samsungStandbyDetected = false,
      detectedProtocolName = "Samsung Tizen WebSocket",
      recommendedProtocol = ProtocolType.SAMSUNG_TIZEN_WS,
      recommendedPort = samCompatible.port,
      alternateServices = openAlternates,
      testedEndpoints = combinedProbes,
      summary =
        "Verified Samsung Tizen Smart TV (${samCompatible.info.name}) on port ${samCompatible.port}.",
    )

  private fun samsungStandbyResult(
    cleanHost: String,
    samStandby: SamsungProbeOutcome.TvInStandby,
    pairingOpen: Boolean,
    controlOpen: Boolean,
    sam8002Open: Boolean,
    openAlternates: List<String>,
    combinedProbes: List<EndpointProbeRecord>,
  ) =
    ProtocolDetectionResult(
      host = cleanHost,
      isReachable = true,
      androidTvV2Ready = false,
      samsungTizenReady = false,
      pairingPort6467Reachable = pairingOpen,
      controlPort6466Reachable = controlOpen,
      samsungPort8001Open = true,
      samsungPort8002TlsOpen = sam8002Open,
      samsungStandbyDetected = true,
      detectedProtocolName = "Samsung Tizen (Standby)",
      recommendedProtocol = ProtocolType.SAMSUNG_TIZEN_WS,
      recommendedPort = 8002,
      alternateServices = openAlternates,
      testedEndpoints = combinedProbes,
      summary =
        "${samStandby.info.name.ifBlank { "Samsung TV" }} responded in standby mode. Power on the TV before pairing or controlling.",
    )
}
