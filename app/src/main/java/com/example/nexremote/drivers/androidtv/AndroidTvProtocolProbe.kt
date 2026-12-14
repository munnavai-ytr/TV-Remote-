package com.example.nexremote.drivers.androidtv

import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.common.NetworkInputValidator
import com.example.nexremote.core.common.NexRemoteError
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.EndpointProbeRecord
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Verifies whether a target host actually speaks Android TV Remote Protocol v2
 * (TLS pairing on port 6467 and/or TLS control on port 6466).
 * Never assumes compatibility from IP reachability or mDNS Cast presence alone.
 */
sealed interface AndroidTvProbeOutcome {
  data class Compatible(
    val host: String,
    val controlPort: Int,
    val pairingPort: Int,
    val pairingEndpointTlsVerified: Boolean,
    val controlEndpointReachable: Boolean,
    val latencyMs: Long,
  ) : AndroidTvProbeOutcome

  data class InvalidAddress(val host: String, val reason: String) : AndroidTvProbeOutcome

  data class DeviceUnreachable(
    val host: String,
    val error: NexRemoteError,
  ) : AndroidTvProbeOutcome

  data class ConnectionTimeout(
    val host: String,
    val port: Int,
    val error: NexRemoteError.ConnectionTimeout,
  ) : AndroidTvProbeOutcome

  data class RemoteServiceNotAvailable(
    val host: String,
    val error: NexRemoteError.UnsupportedProtocol,
  ) : AndroidTvProbeOutcome

  data class UnsupportedDevice(
    val host: String,
    val detectedAlternateServices: List<String>,
    val error: NexRemoteError.UnsupportedProtocol,
  ) : AndroidTvProbeOutcome
}

data class AndroidTvEndpointDiagnosis(
  val host: String,
  val controlPort: Int,
  val pairingPort: Int,
  val pairingProbe: EndpointProbeRecord,
  val controlProbe: EndpointProbeRecord,
  val alternateProbes: List<EndpointProbeRecord>,
  val outcome: AndroidTvProbeOutcome,
  val exceptionClass: String? = null,
  val exceptionDetail: String? = null,
)

@Singleton
class AndroidTvProtocolProbe @Inject constructor(
  private val dispatchers: DispatcherProvider,
  private val identityManager: AndroidTvClientIdentityManager,
) {
  companion object {
    const val DEFAULT_CONTROL_PORT = 6466
    const val DEFAULT_PAIRING_PORT = 6467
    private const val CONNECT_TIMEOUT_MS = 1_400
    private const val TLS_HANDSHAKE_TIMEOUT_MS = 2_000
    private const val ALT_PORT_TIMEOUT_MS = 380
  }

  suspend fun probeHost(
    rawHost: String,
    requestedPort: Int = DEFAULT_CONTROL_PORT,
  ): AndroidTvProbeOutcome =
    diagnoseEndpoints(
        rawHost = rawHost,
        controlPortOverride = requestedPort.takeIf { it in 1..65535 && it != DEFAULT_PAIRING_PORT },
        pairingPortOverride = if (requestedPort == DEFAULT_PAIRING_PORT) DEFAULT_PAIRING_PORT else null,
        scanAlternateServices = true,
      )
      .outcome

  suspend fun diagnoseEndpoints(
    rawHost: String,
    controlPortOverride: Int? = null,
    pairingPortOverride: Int? = null,
    scanAlternateServices: Boolean = true,
  ): AndroidTvEndpointDiagnosis =
    withContext(dispatchers.io) {
      val host = rawHost.trim()
      val controlPort = controlPortOverride?.takeIf { it in 1..65535 } ?: DEFAULT_CONTROL_PORT
      val pairingPort = pairingPortOverride?.takeIf { it in 1..65535 } ?: DEFAULT_PAIRING_PORT

      if (!NetworkInputValidator.isValidHost(host)) {
        val reason = "Enter a valid local IPv4 address or .local hostname."
        val skippedPairing =
          EndpointProbeRecord(pairingPort, "Android TV Pairing ($pairingPort)", EndpointCheckStatus.NOT_TESTED, detail = reason)
        val skippedControl =
          EndpointProbeRecord(controlPort, "Android TV Control ($controlPort)", EndpointCheckStatus.NOT_TESTED, detail = reason)
        return@withContext AndroidTvEndpointDiagnosis(
          host = rawHost,
          controlPort = controlPort,
          pairingPort = pairingPort,
          pairingProbe = skippedPairing,
          controlProbe = skippedControl,
          alternateProbes = emptyList(),
          outcome = AndroidTvProbeOutcome.InvalidAddress(rawHost, reason),
          exceptionDetail = reason,
        )
      }

      val altProbesDeferred =
        if (scanAlternateServices) async { probeAlternateTvServices(host) } else null

      val pairingResult = probeTlsEndpoint(host, pairingPort, "Android TV Pairing ($pairingPort)")
      val controlResult =
        if (pairingResult.record.status == EndpointCheckStatus.OPEN_TLS_VERIFIED) {
          // On unpaired Android TV v2 devices, 6466 often rejects TLS until paired, so verify TCP reachability cleanly
          probeControlAfterPairingSuccess(host, controlPort)
        } else {
          probeTlsEndpoint(host, controlPort, "Android TV Control ($controlPort)")
        }

      if (pairingResult.record.status == EndpointCheckStatus.OPEN_TLS_VERIFIED) {
        val latency = pairingResult.record.latencyMs ?: 0L
        val controlOpen =
          controlResult.record.status == EndpointCheckStatus.OPEN_TLS_VERIFIED ||
            controlResult.record.status == EndpointCheckStatus.OPEN_TCP_ONLY
        NexRemoteLogger.d(
          "Probe",
          "Verified Android TV Remote v2 TLS pairing endpoint at $host:$pairingPort (control=$controlOpen)",
        )
        val altProbes = altProbesDeferred?.await().orEmpty()
        return@withContext AndroidTvEndpointDiagnosis(
          host = host,
          controlPort = controlPort,
          pairingPort = pairingPort,
          pairingProbe = pairingResult.record,
          controlProbe = controlResult.record,
          alternateProbes = altProbes,
          outcome =
            AndroidTvProbeOutcome.Compatible(
              host = host,
              controlPort = controlPort,
              pairingPort = pairingPort,
              pairingEndpointTlsVerified = true,
              controlEndpointReachable = controlOpen,
              latencyMs = latency,
            ),
        )
      }

      if (controlResult.record.status == EndpointCheckStatus.OPEN_TLS_VERIFIED) {
        val latency = controlResult.record.latencyMs ?: 0L
        NexRemoteLogger.d(
          "Probe",
          "Verified Android TV Remote v2 TLS control endpoint at $host:$controlPort (pairing=$pairingPort closed)",
        )
        val altProbes = altProbesDeferred?.await().orEmpty()
        return@withContext AndroidTvEndpointDiagnosis(
          host = host,
          controlPort = controlPort,
          pairingPort = pairingPort,
          pairingProbe = pairingResult.record,
          controlProbe = controlResult.record,
          alternateProbes = altProbes,
          outcome =
            AndroidTvProbeOutcome.Compatible(
              host = host,
              controlPort = controlPort,
              pairingPort = pairingPort,
              pairingEndpointTlsVerified = false,
              controlEndpointReachable = true,
              latencyMs = latency,
            ),
        )
      }

      val altProbes = altProbesDeferred?.await().orEmpty()
      val openAlternateLabels =
        altProbes
          .filter {
            it.status == EndpointCheckStatus.OPEN_TCP_ONLY ||
              it.status == EndpointCheckStatus.OPEN_TLS_VERIFIED ||
              it.status == EndpointCheckStatus.OPEN_HTTP_VERIFIED
          }
          .map { it.label }

      val pairingStatus = pairingResult.record.status
      val controlStatus = controlResult.record.status

      val firstErrorClass = pairingResult.exceptionClass ?: controlResult.exceptionClass
      val firstErrorDetail = pairingResult.record.detail

      if (pairingStatus == EndpointCheckStatus.TLS_HANDSHAKE_FAILED ||
        controlStatus == EndpointCheckStatus.TLS_HANDSHAKE_FAILED
      ) {
        val detail =
          "Device at $host accepted TCP on ${
            if (pairingStatus == EndpointCheckStatus.TLS_HANDSHAKE_FAILED) pairingPort else controlPort
          } but TLS handshake failed (${controlResult.record.detail})."
        val err =
          NexRemoteError.UnsupportedProtocol(
            detail = detail,
            userFacingMessage =
              "Port responded on $host, but the Android TV Remote v2 TLS handshake failed. If already paired elsewhere or running custom firmware, re-pairing or protocol verification is required.",
          )
        return@withContext AndroidTvEndpointDiagnosis(
          host = host,
          controlPort = controlPort,
          pairingPort = pairingPort,
          pairingProbe = pairingResult.record,
          controlProbe = controlResult.record,
          alternateProbes = altProbes,
          outcome =
            AndroidTvProbeOutcome.UnsupportedDevice(
              host = host,
              detectedAlternateServices = (openAlternateLabels + "TCP:$controlPort").distinct(),
              error = err,
            ),
          exceptionClass = firstErrorClass,
          exceptionDetail = detail,
        )
      }

      if (openAlternateLabels.isNotEmpty()) {
        val detail =
          "Device at $host is reachable on ${openAlternateLabels.joinToString()}, but Android TV Remote v2 ports $pairingPort/$controlPort are unavailable (pairing=${pairingStatus.name}, control=${controlStatus.name})."
        val err =
          NexRemoteError.UnsupportedProtocol(
            detail = detail,
            userFacingMessage =
              "Device at $host responded on ${openAlternateLabels.joinToString()}, but Android TV Remote v2 ports ($pairingPort/$controlPort) are closed.",
          )
        NexRemoteLogger.e("Probe", err)
        return@withContext AndroidTvEndpointDiagnosis(
          host = host,
          controlPort = controlPort,
          pairingPort = pairingPort,
          pairingProbe = pairingResult.record,
          controlProbe = controlResult.record,
          alternateProbes = altProbes,
          outcome = AndroidTvProbeOutcome.UnsupportedDevice(host, openAlternateLabels, err),
          exceptionClass = firstErrorClass,
          exceptionDetail = detail,
        )
      }

      if (pairingStatus == EndpointCheckStatus.TIMED_OUT && controlStatus == EndpointCheckStatus.TIMED_OUT) {
        val err = NexRemoteError.ConnectionTimeout(host, pairingPort, pairingResult.cause)
        NexRemoteLogger.e("Probe", err)
        return@withContext AndroidTvEndpointDiagnosis(
          host = host,
          controlPort = controlPort,
          pairingPort = pairingPort,
          pairingProbe = pairingResult.record,
          controlProbe = controlResult.record,
          alternateProbes = altProbes,
          outcome = AndroidTvProbeOutcome.ConnectionTimeout(host, pairingPort, err),
          exceptionClass = firstErrorClass,
          exceptionDetail = firstErrorDetail,
        )
      }

      if (pairingStatus == EndpointCheckStatus.CONNECTION_REFUSED ||
        controlStatus == EndpointCheckStatus.CONNECTION_REFUSED
      ) {
        val detail =
          "Host $host actively refused Android TV Remote v2 ports $pairingPort and $controlPort."
        val err =
          NexRemoteError.UnsupportedProtocol(
            detail = detail,
            userFacingMessage =
              "Device at $host refused ports $pairingPort/$controlPort. Android TV Remote Service v2 is not active on this device.",
          )
        return@withContext AndroidTvEndpointDiagnosis(
          host = host,
          controlPort = controlPort,
          pairingPort = pairingPort,
          pairingProbe = pairingResult.record,
          controlProbe = controlResult.record,
          alternateProbes = altProbes,
          outcome = AndroidTvProbeOutcome.RemoteServiceNotAvailable(host, err),
          exceptionClass = firstErrorClass,
          exceptionDetail = detail,
        )
      }

      val unreachableErr = NexRemoteError.DeviceNotFound(host)
      return@withContext AndroidTvEndpointDiagnosis(
        host = host,
        controlPort = controlPort,
        pairingPort = pairingPort,
        pairingProbe = pairingResult.record,
        controlProbe = controlResult.record,
        alternateProbes = altProbes,
        outcome = AndroidTvProbeOutcome.DeviceUnreachable(host, unreachableErr),
        exceptionClass = firstErrorClass,
        exceptionDetail = firstErrorDetail,
      )
    }

  suspend fun probeAlternateTvServices(host: String): List<EndpointProbeRecord> = coroutineScope {
    val targets =
      listOf(
        5555 to "ADB TCP (5555)",
        8002 to "Samsung Tizen WSS (8002)",
        8001 to "Samsung Tizen HTTP (8001)",
        8008 to "Cast HTTP / DIAL (8008)",
        8009 to "Cast TLS (8009)",
        8060 to "Roku ECP (8060)",
        3000 to "LG webOS WS (3000)",
      )
    targets.map { (port, label) -> async { probeSimpleTcp(host, port, label, ALT_PORT_TIMEOUT_MS) } }.awaitAll()
  }

  private fun probeControlAfterPairingSuccess(host: String, controlPort: Int): InternalProbeResult {
    val startNs = System.nanoTime()
    return try {
      Socket().use { socket ->
        socket.connect(InetSocketAddress(host, controlPort), CONNECT_TIMEOUT_MS)
        val latency = (System.nanoTime() - startNs) / 1_000_000L
        InternalProbeResult(
          record =
            EndpointProbeRecord(
              port = controlPort,
              label = "Android TV Control ($controlPort)",
              status = EndpointCheckStatus.OPEN_TCP_ONLY,
              latencyMs = latency,
              detail = "TCP open on $controlPort (client cert from pairing required for TLS control)",
            )
        )
      }
    } catch (e: SocketTimeoutException) {
      InternalProbeResult(
        EndpointProbeRecord(
          controlPort,
          "Android TV Control ($controlPort)",
          EndpointCheckStatus.TIMED_OUT,
          detail = "TCP connect timed out on port $controlPort",
        ),
        e::class.java.simpleName,
        e,
      )
    } catch (e: ConnectException) {
      InternalProbeResult(
        EndpointProbeRecord(
          controlPort,
          "Android TV Control ($controlPort)",
          EndpointCheckStatus.CONNECTION_REFUSED,
          detail = "Connection refused on port $controlPort",
        ),
        e::class.java.simpleName,
        e,
      )
    } catch (e: Exception) {
      InternalProbeResult(
        EndpointProbeRecord(
          controlPort,
          "Android TV Control ($controlPort)",
          EndpointCheckStatus.UNREACHABLE,
          detail = e.localizedMessage ?: "Control port unreachable",
        ),
        e::class.java.simpleName,
        e,
      )
    }
  }

  private fun probeSimpleTcp(
    host: String,
    port: Int,
    label: String,
    timeoutMs: Int,
  ): EndpointProbeRecord {
    val startNs = System.nanoTime()
    return try {
      Socket().use { socket ->
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        val latency = (System.nanoTime() - startNs) / 1_000_000L
        EndpointProbeRecord(
          port = port,
          label = label,
          status = EndpointCheckStatus.OPEN_TCP_ONLY,
          latencyMs = latency,
          detail = "TCP port $port open (${latency}ms)",
        )
      }
    } catch (_: SocketTimeoutException) {
      EndpointProbeRecord(port, label, EndpointCheckStatus.TIMED_OUT, detail = "Timed out")
    } catch (_: ConnectException) {
      EndpointProbeRecord(port, label, EndpointCheckStatus.CONNECTION_REFUSED, detail = "Refused")
    } catch (e: Exception) {
      EndpointProbeRecord(
        port,
        label,
        EndpointCheckStatus.UNREACHABLE,
        detail = e.localizedMessage ?: "Unreachable",
      )
    }
  }

  private fun probeTlsEndpoint(host: String, port: Int, label: String): InternalProbeResult {
    val startNs = System.nanoTime()
    var tcpConnected = false
    return try {
      Socket().use { rawSocket ->
        rawSocket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        tcpConnected = true
        val (sslContext, trustManager) =
          runCatching { identityManager.createPairingSslContext() }.getOrElse {
            val tm = com.example.nexremote.drivers.androidtv.security.PairingServerTrustManager()
            val ctx =
              javax.net.ssl.SSLContext.getInstance("TLSv1.2").apply {
                init(null, arrayOf<javax.net.ssl.TrustManager>(tm), java.security.SecureRandom())
              }
            ctx to tm
          }
        val sslSocket =
          sslContext.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket
        sslSocket.use { tls ->
          tls.soTimeout = TLS_HANDSHAKE_TIMEOUT_MS
          tls.enabledProtocols = arrayOf("TLSv1.2")
          tls.startHandshake()
          val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
          val certPresent = trustManager.capturedServerCert != null
          if (!certPresent) {
            return InternalProbeResult(
              record =
                EndpointProbeRecord(
                  port = port,
                  label = label,
                  status = EndpointCheckStatus.TLS_HANDSHAKE_FAILED,
                  latencyMs = latencyMs,
                  detail = "TV did not present an RSA certificate on port $port",
                ),
              exceptionClass = "SSLPeerUnverifiedException",
            )
          }
          InternalProbeResult(
            record =
              EndpointProbeRecord(
                port = port,
                label = label,
                status = EndpointCheckStatus.OPEN_TLS_VERIFIED,
                latencyMs = latencyMs,
                detail = "TLSv1.2 handshake verified with RSA certificate (${latencyMs}ms)",
              )
          )
        }
      }
    } catch (e: SocketTimeoutException) {
      InternalProbeResult(
        EndpointProbeRecord(port, label, EndpointCheckStatus.TIMED_OUT, detail = "Timed out (${e.localizedMessage})"),
        e::class.java.simpleName,
        e,
      )
    } catch (e: ConnectException) {
      InternalProbeResult(
        EndpointProbeRecord(port, label, EndpointCheckStatus.CONNECTION_REFUSED, detail = "Connection refused"),
        e::class.java.simpleName,
        e,
      )
    } catch (e: UnknownHostException) {
      InternalProbeResult(
        EndpointProbeRecord(port, label, EndpointCheckStatus.UNREACHABLE, detail = "Unknown host: $host"),
        e::class.java.simpleName,
        e,
      )
    } catch (e: SSLException) {
      InternalProbeResult(
        EndpointProbeRecord(
          port,
          label,
          EndpointCheckStatus.TLS_HANDSHAKE_FAILED,
          detail = e.localizedMessage ?: "TLS handshake rejected",
        ),
        e::class.java.simpleName,
        e,
      )
    } catch (e: Exception) {
      val status =
        if (tcpConnected) EndpointCheckStatus.TLS_HANDSHAKE_FAILED
        else EndpointCheckStatus.UNREACHABLE
      InternalProbeResult(
        EndpointProbeRecord(
          port,
          label,
          status,
          detail = e.localizedMessage ?: if (tcpConnected) "TLS handshake closed by peer" else "Unreachable",
        ),
        e::class.java.simpleName,
        e,
      )
    }
  }

  private data class InternalProbeResult(
    val record: EndpointProbeRecord,
    val exceptionClass: String? = null,
    val cause: Throwable? = null,
  )
}
