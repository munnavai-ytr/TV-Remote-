package com.example.nexremote.core.network

import com.example.nexremote.core.common.DispatcherProvider
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext

data class TcpProbeResult(
  val isReachable: Boolean,
  val latencyMs: Long? = null,
  val errorMessage: String? = null,
)

@Singleton
class TcpReachabilityChecker @Inject constructor(
  private val dispatchers: DispatcherProvider
) {
  suspend fun probe(host: String, port: Int, timeoutMs: Int = 2_500): TcpProbeResult =
    withContext(dispatchers.io) {
      if (port <= 0) {
        return@withContext TcpProbeResult(
          isReachable = false,
          errorMessage = "Port $port is not a TCP network endpoint",
        )
      }
      val startNs = System.nanoTime()
      runCatching {
          Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            TcpProbeResult(isReachable = true, latencyMs = elapsedMs)
          }
        }
        .getOrElse { error ->
          TcpProbeResult(
            isReachable = false,
            errorMessage = error.localizedMessage ?: "Host unreachable at $host:$port",
          )
        }
    }
}
