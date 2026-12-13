package com.example.nexremote.drivers.samsung

import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.common.NetworkInputValidator
import com.example.nexremote.core.common.NexRemoteError
import com.example.nexremote.core.common.NexRemoteLogger
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

data class SamsungWsConnectRequest(
  val host: String,
  val port: Int,
  val useTls: Boolean,
  val token: String? = null,
  val expectedCertSha256: String? = null,
)

interface SamsungWsListener {
  fun onOpened(capturedCertSha256: String?)

  fun onTextMessage(text: String)

  fun onClosed(code: Int, reason: String)

  fun onFailure(throwable: Throwable, httpCode: Int?)
}

interface SamsungWsConnection {
  fun sendText(payload: String): Boolean

  fun close(code: Int = 1000, reason: String = "Client disconnect")

  fun cancel()
}

interface SamsungNetworkTransport {
  suspend fun probeDeviceInfo(host: String, requestedPort: Int): SamsungProbeOutcome

  fun openWebSocket(
    request: SamsungWsConnectRequest,
    listener: SamsungWsListener,
  ): SamsungWsConnection
}

@Singleton
class OkHttpSamsungNetworkTransport @Inject constructor(
  private val baseClient: OkHttpClient,
  private val scopedTlsProvider: SamsungScopedTlsProvider,
  private val dispatchers: DispatcherProvider,
) : SamsungNetworkTransport {

  override suspend fun probeDeviceInfo(host: String, requestedPort: Int): SamsungProbeOutcome =
    withContext(dispatchers.io) {
      val cleanHost = host.trim()
      if (!NetworkInputValidator.isValidHost(cleanHost)) {
        return@withContext SamsungProbeOutcome.InvalidAddress(
          host = host,
          reason = "Enter a valid local IPv4 address or .local hostname.",
        )
      }

      val portsToTry =
        when (requestedPort) {
          SamsungProtocolCodec.DEFAULT_WS_PORT -> listOf(8001 to false, 8002 to true)
          in 1..65535 -> listOf(requestedPort to (requestedPort != 8001), 8001 to false)
          else -> listOf(8002 to true, 8001 to false)
        }.distinct()

      var lastTimeout: SocketTimeoutException? = null
      var lastTimeoutPort = portsToTry.first().first
      var sawRefused = false
      var sawUnknownHost = false
      var nonTizenReason: String? = null

      // Prefer HTTP /api/v2/ on 8001 first if open for metadata inspection, then HTTPS on 8002.
      val orderedCandidates =
        if (requestedPort == SamsungProtocolCodec.DEFAULT_WSS_PORT) {
          listOf(8001 to false, 8002 to true)
        } else {
          portsToTry
        }

      for ((port, useHttps) in orderedCandidates) {
        val startNs = System.nanoTime()
        val outcome = queryApiV2(cleanHost, port, useHttps)
        when (outcome) {
          is ApiV2Result.Success -> {
            val info = SamsungProtocolCodec.parseDeviceInfoJson(outcome.body)
            if (info == null || !info.isTizenSmartTv) {
              nonTizenReason =
                "Device at $cleanHost:$port did not advertise a compatible Samsung Tizen Smart TV receiver."
              continue
            }
            if (info.isInStandby) {
              return@withContext SamsungProbeOutcome.TvInStandby(cleanHost, info)
            }
            val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
            val useTls =
              when {
                requestedPort == SamsungProtocolCodec.DEFAULT_WS_PORT && !info.tokenAuthSupport -> false
                info.tokenAuthSupport -> isTcpOpen(cleanHost, SamsungProtocolCodec.DEFAULT_WSS_PORT)
                else -> false
              }
            val finalPort =
              when {
                useTls -> SamsungProtocolCodec.DEFAULT_WSS_PORT
                requestedPort in 1..65535 && !useTls -> SamsungProtocolCodec.DEFAULT_WS_PORT
                else -> port
              }
            if (useTls && !isTcpOpen(cleanHost, finalPort)) {
              // If 8002 TLS is closed on older Tizen models, fallback to 8001 only if tokenAuth is false
              if (info.tokenAuthSupport) {
                return@withContext SamsungProbeOutcome.UnsupportedModel(
                  host = cleanHost,
                  reason =
                    "Samsung TV (${info.modelName.ifBlank { "Tizen" }}) requires secure port 8002, which is closed or disabled in TV Expert Network settings.",
                )
              }
            }
            return@withContext SamsungProbeOutcome.Compatible(
              host = cleanHost,
              port = finalPort,
              useTls = useTls,
              tokenAuthRequired = info.tokenAuthSupport,
              info = info,
              latencyMs = latencyMs,
            )
          }
          is ApiV2Result.HttpError -> {
            nonTizenReason =
              "Host $cleanHost:$port returned HTTP ${outcome.code} instead of Samsung Tizen /api/v2/ TV info."
          }
          is ApiV2Result.Timeout -> {
            lastTimeout = outcome.cause
            lastTimeoutPort = port
          }
          ApiV2Result.Refused -> sawRefused = true
          ApiV2Result.UnknownHost -> sawUnknownHost = true
          is ApiV2Result.Failure -> Unit
        }
      }

      if (nonTizenReason != null) {
        return@withContext SamsungProbeOutcome.UnsupportedModel(cleanHost, nonTizenReason)
      }

      if (sawUnknownHost) {
        return@withContext SamsungProbeOutcome.DeviceUnreachable(
          cleanHost,
          NexRemoteError.DeviceNotFound(cleanHost),
        )
      }

      val alternateServices = detectAlternateServices(cleanHost)
      if (alternateServices.isNotEmpty()) {
        return@withContext SamsungProbeOutcome.UnsupportedModel(
          host = cleanHost,
          reason =
            "Device at $cleanHost responded on ${alternateServices.joinToString()} and is not a compatible Samsung Tizen Smart TV (API v2).",
          detectedServices = alternateServices,
        )
      }

      if (lastTimeout != null) {
        val err = NexRemoteError.ConnectionTimeout(cleanHost, lastTimeoutPort, lastTimeout)
        return@withContext SamsungProbeOutcome.ConnectionTimeout(cleanHost, lastTimeoutPort, err)
      }

      if (sawRefused) {
        return@withContext SamsungProbeOutcome.UnsupportedModel(
          host = cleanHost,
          reason =
            "Samsung Tizen remote ports (8001/8002) refused connection at $cleanHost. Confirm TV is powered on and External Device Manager allows remote control.",
        )
      }

      SamsungProbeOutcome.DeviceUnreachable(cleanHost, NexRemoteError.DeviceNotFound(cleanHost))
    }

  override fun openWebSocket(
    request: SamsungWsConnectRequest,
    listener: SamsungWsListener,
  ): SamsungWsConnection {
    val wsUrl =
      SamsungProtocolCodec.buildWebSocketUrl(
        host = request.host,
        port = request.port,
        useTls = request.useTls,
        token = request.token,
      )
    val handle =
      if (request.useTls) {
        scopedTlsProvider.createScopedClient(
          targetHost = request.host,
          expectedCertSha256 = request.expectedCertSha256,
          pingIntervalSeconds = 15L,
        )
      } else {
        SamsungScopedTlsProvider.ScopedClientHandle(
          client =
            baseClient
              .newBuilder()
              .pingInterval(15L, java.util.concurrent.TimeUnit.SECONDS)
              .readTimeout(0L, java.util.concurrent.TimeUnit.MILLISECONDS)
              .build(),
          capturedSha256Provider = { null },
        )
      }

    val httpRequest = Request.Builder().url(wsUrl).build()
    val socket =
      handle.client.newWebSocket(
        httpRequest,
        object : WebSocketListener() {
          override fun onOpen(webSocket: WebSocket, response: Response) {
            val capturedSha = handle.capturedSha256Provider()
            listener.onOpened(capturedSha)
          }

          override fun onMessage(webSocket: WebSocket, text: String) {
            listener.onTextMessage(text)
          }

          override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            listener.onClosed(code, reason)
          }

          override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            listener.onFailure(t, response?.code)
          }
        },
      )

    return object : SamsungWsConnection {
      override fun sendText(payload: String): Boolean = socket.send(payload)

      override fun close(code: Int, reason: String) {
        runCatching { socket.close(code, reason) }
      }

      override fun cancel() {
        runCatching { socket.cancel() }
      }
    }
  }

  private fun queryApiV2(host: String, port: Int, useHttps: Boolean): ApiV2Result {
    val scheme = if (useHttps) "https" else "http"
    val url = "$scheme://$host:$port/api/v2/"
    val client =
      if (useHttps) {
        scopedTlsProvider
          .createScopedClient(targetHost = host, expectedCertSha256 = null, pingIntervalSeconds = 0L)
          .client
      } else {
        baseClient
          .newBuilder()
          .connectTimeout(2_500, java.util.concurrent.TimeUnit.MILLISECONDS)
          .readTimeout(2_500, java.util.concurrent.TimeUnit.MILLISECONDS)
          .build()
      }

    return try {
      val req = Request.Builder().url(url).get().build()
      client.newCall(req).execute().use { resp ->
        if (resp.isSuccessful) {
          ApiV2Result.Success(resp.body?.string().orEmpty())
        } else {
          ApiV2Result.HttpError(resp.code)
        }
      }
    } catch (e: SocketTimeoutException) {
      ApiV2Result.Timeout(e)
    } catch (e: ConnectException) {
      ApiV2Result.Refused
    } catch (e: UnknownHostException) {
      ApiV2Result.UnknownHost
    } catch (e: SSLException) {
      NexRemoteLogger.w("SamsungProbe", "TLS probe error on $host:$port", e)
      ApiV2Result.Failure(e)
    } catch (e: Exception) {
      ApiV2Result.Failure(e)
    }
  }

  private fun detectAlternateServices(host: String): List<String> {
    val checks =
      listOf(
        55000 to "Legacy Samsung Orsay (55000)",
        6466 to "Android TV Remote v2 (6466)",
        8008 to "Cast HTTP (8008)",
        8009 to "Cast TLS (8009)",
      )
    return checks.mapNotNull { (port, label) ->
      if (isTcpOpen(host, port, 700)) label else null
    }
  }

  private fun isTcpOpen(host: String, port: Int, timeoutMs: Int = 1_200): Boolean =
    runCatching {
        Socket().use { s ->
          s.connect(InetSocketAddress(host, port), timeoutMs)
          true
        }
      }
      .getOrDefault(false)

  private sealed interface ApiV2Result {
    data class Success(val body: String) : ApiV2Result

    data class HttpError(val code: Int) : ApiV2Result

    data class Timeout(val cause: SocketTimeoutException) : ApiV2Result

    data object Refused : ApiV2Result

    data object UnknownHost : ApiV2Result

    data class Failure(val cause: Throwable) : ApiV2Result
  }
}
