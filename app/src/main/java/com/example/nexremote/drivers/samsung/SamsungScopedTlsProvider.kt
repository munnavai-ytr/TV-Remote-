package com.example.nexremote.drivers.samsung

import com.example.nexremote.drivers.androidtv.security.PinnedServerTrustManager
import com.example.nexremote.drivers.androidtv.security.PoloCryptoHelper
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/**
 * Provides narrowly scoped OkHttpClients for Samsung Tizen port 8002 TLS connections.
 * Never mutates the shared global OkHttpClient or installs a global trust-all manager.
 *
 * - During pairing/probing: captures the TV's leaf X.509 certificate SHA-256 fingerprint after
 *   validating structural validity and key strength, and restricts HostnameVerifier strictly
 *   to [targetHost].
 * - During authenticated sessions: pins the TV certificate to [expectedCertSha256] when present.
 */
@Singleton
class SamsungScopedTlsProvider @Inject constructor(
  private val baseClient: OkHttpClient
) {
  data class ScopedClientHandle(
    val client: OkHttpClient,
    val capturedSha256Provider: () -> String?,
  )

  fun createScopedClient(
    targetHost: String,
    expectedCertSha256: String? = null,
    pingIntervalSeconds: Long = 15L,
  ): ScopedClientHandle {
    val pairingTrustManager =
      if (expectedCertSha256.isNullOrBlank()) SamsungPairingTrustManager() else null
    val activeTrustManager: X509TrustManager =
      if (!expectedCertSha256.isNullOrBlank()) {
        PinnedServerTrustManager(expectedCertSha256)
      } else {
        pairingTrustManager!!
      }

    val sslContext =
      SSLContext.getInstance("TLSv1.2").apply {
        init(null, arrayOf<TrustManager>(activeTrustManager), SecureRandom())
      }

    val hostScopedVerifier = HostnameVerifier { hostname, _ ->
      hostname.equals(targetHost, ignoreCase = true)
    }

    val clientBuilder =
      baseClient
        .newBuilder()
        .sslSocketFactory(sslContext.socketFactory, activeTrustManager)
        .hostnameVerifier(hostScopedVerifier)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
    if (pingIntervalSeconds > 0L) {
      clientBuilder.pingInterval(pingIntervalSeconds, TimeUnit.SECONDS)
    }

    return ScopedClientHandle(
      client = clientBuilder.build(),
      capturedSha256Provider = {
        pairingTrustManager?.capturedCert?.let { PoloCryptoHelper.certificateSha256Hex(it) }
          ?: expectedCertSha256
      },
    )
  }
}

/**
 * Narrowly scoped TrustManager used during initial Samsung Tizen 8002 pairing/probing when the TV
 * serves a local LAN self-signed certificate without a public CA chain.
 * Verifies certificate dates and public key strength and records the leaf certificate so its
 * SHA-256 fingerprint can be pinned for future authenticated sessions.
 */
class SamsungPairingTrustManager : X509TrustManager {
  @Volatile var capturedCert: X509Certificate? = null
    private set

  override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

  override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
    val leaf =
      chain?.firstOrNull()
        ?: throw CertificateException("Samsung TV presented an empty TLS certificate chain.")
    leaf.checkValidity()
    when (val key = leaf.publicKey) {
      is RSAPublicKey -> {
        if (key.modulus.bitLength() < 1024) {
          throw CertificateException("Samsung TV RSA certificate key strength is insufficient.")
        }
      }
      is ECPublicKey -> {
        if (key.params.order.bitLength() < 224) {
          throw CertificateException("Samsung TV EC certificate key strength is insufficient.")
        }
      }
      else -> throw CertificateException("Samsung TV certificate uses an unsupported key algorithm.")
    }
    capturedCert = leaf
  }

  override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
