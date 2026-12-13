package com.example.nexremote.drivers.androidtv.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.example.nexremote.core.common.NexRemoteError
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.domain.repository.CredentialRepository
import java.math.BigInteger
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class PairedTvCredentialBundle(
  val deviceId: String,
  val clientKeyAlias: String,
  val serverCertSha256: String,
  val pairedAtEpochMs: Long,
  val serviceName: String = "androidtvremote2",
)

@Singleton
class AndroidTvClientIdentityManager @Inject constructor(
  private val credentialRepository: CredentialRepository
) {
  companion object {
    const val DEFAULT_CLIENT_ALIAS = "nexremote_androidtv_client_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
  }

  private val json = Json { ignoreUnknownKeys = true }

  /**
   * Ensures a hardware/Keystore-backed RSA-2048 private key and self-signed X.509 client
   * certificate exist inside AndroidKeyStore. The private key never leaves Keystore.
   */
  fun getOrCreateClientIdentity(alias: String = DEFAULT_CLIENT_ALIAS): KeyStore.PrivateKeyEntry {
    val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = ks.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
    if (existing != null && existing.certificate is X509Certificate) {
      return existing
    }

    val now = Date()
    val twentyYearsMs = 20L * 365L * 24L * 60L * 60L * 1000L
    val expiry = Date(now.time + twentyYearsMs)
    val serial = BigInteger(64, SecureRandom()).abs().coerceAtLeast(BigInteger.ONE)

    val spec =
      KeyGenParameterSpec.Builder(
          alias,
          KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT,
        )
        .setKeySize(2048)
        .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
        .setCertificateSubject(X500Principal("CN=NEXREMOTE, O=NexRemote"))
        .setCertificateSerialNumber(serial)
        .setCertificateNotBefore(now)
        .setCertificateNotAfter(expiry)
        .build()

    val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE)
    kpg.initialize(spec)
    kpg.generateKeyPair()

    val created = ks.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
    return checkNotNull(created) { "Failed to generate AndroidKeyStore client identity" }
  }

  fun createPairingSslContext(
    alias: String = DEFAULT_CLIENT_ALIAS
  ): Pair<SSLContext, PairingServerTrustManager> {
    val entry = getOrCreateClientIdentity(alias)
    val keyManager = SingleAliasKeyManager(alias, entry)
    val trustManager = PairingServerTrustManager()
    val sslContext =
      SSLContext.getInstance("TLSv1.2").apply {
        init(arrayOf(keyManager), arrayOf<TrustManager>(trustManager), SecureRandom())
      }
    return sslContext to trustManager
  }

  fun createPinnedControlSocketFactory(bundle: PairedTvCredentialBundle): SSLSocketFactory {
    val entry = getOrCreateClientIdentity(bundle.clientKeyAlias)
    val keyManager = SingleAliasKeyManager(bundle.clientKeyAlias, entry)
    val trustManager = PinnedServerTrustManager(bundle.serverCertSha256)
    val sslContext =
      SSLContext.getInstance("TLSv1.2").apply {
        init(arrayOf(keyManager), arrayOf<TrustManager>(trustManager), SecureRandom())
      }
    return sslContext.socketFactory
  }

  suspend fun savePairedCredentials(
    deviceId: String,
    serverCertSha256: String,
    clientAlias: String = DEFAULT_CLIENT_ALIAS,
  ): Result<String> {
    val refId = "cred_$deviceId"
    val bundle =
      PairedTvCredentialBundle(
        deviceId = deviceId,
        clientKeyAlias = clientAlias,
        serverCertSha256 = serverCertSha256,
        pairedAtEpochMs = System.currentTimeMillis(),
      )
    return credentialRepository.storeSecret(refId, json.encodeToString(bundle))
  }

  suspend fun loadPairedCredentials(
    deviceId: String,
    credentialRefId: String?,
  ): Result<PairedTvCredentialBundle> {
    val ref = credentialRefId?.takeIf { it.isNotBlank() }
      ?: return Result.failure(
        IllegalStateException(NexRemoteError.CredentialsMissing(deviceId).userMessage)
      )

    val rawResult = credentialRepository.getSecret(ref)
    val raw = rawResult.getOrElse { err ->
      NexRemoteLogger.e("Identity", NexRemoteError.CredentialsCorrupted(deviceId, err))
      return Result.failure(err)
    }
    if (raw.isNullOrBlank()) {
      return Result.failure(
        IllegalStateException(NexRemoteError.CredentialsMissing(deviceId).userMessage)
      )
    }

    return runCatching { json.decodeFromString<PairedTvCredentialBundle>(raw) }
      .onFailure { err ->
        NexRemoteLogger.e("Identity", NexRemoteError.CredentialsCorrupted(deviceId, err))
      }
  }

  suspend fun revokeCredentials(credentialRefId: String?) {
    if (!credentialRefId.isNullOrBlank()) {
      credentialRepository.deleteSecret(credentialRefId)
    }
  }
}

private class SingleAliasKeyManager(
  private val alias: String,
  private val entry: KeyStore.PrivateKeyEntry,
) : X509ExtendedKeyManager() {
  override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> =
    arrayOf(alias)

  override fun chooseClientAlias(
    keyType: Array<out String>?,
    issuers: Array<out Principal>?,
    socket: Socket?,
  ): String = alias

  override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
    null

  override fun chooseServerAlias(
    keyType: String?,
    issuers: Array<out Principal>?,
    socket: Socket?,
  ): String? = null

  override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
    if (alias == this.alias) {
      entry.certificateChain.filterIsInstance<X509Certificate>().toTypedArray()
    } else {
      null
    }

  override fun getPrivateKey(alias: String?): PrivateKey? =
    if (alias == this.alias) entry.privateKey else null
}

/**
 * Used ONLY during initial interactive PIN pairing (port 6467).
 * Validates certificate structural validity and RSA key presence, and captures the peer's
 * leaf X.509 certificate so Polo SHA-256 verification and post-pairing pinning can occur.
 */
class PairingServerTrustManager : X509TrustManager {
  @Volatile var capturedServerCert: X509Certificate? = null
    private set

  override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

  override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
    val leaf =
      chain?.firstOrNull()
        ?: throw CertificateException("TV presented an empty TLS certificate chain.")
    leaf.checkValidity()
    val rsa =
      leaf.publicKey as? RSAPublicKey
        ?: throw CertificateException("TV certificate must present an RSA public key.")
    if (rsa.modulus.bitLength() < 1024) {
      throw CertificateException("TV certificate RSA key size is insecure.")
    }
    capturedServerCert = leaf
  }

  override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * Enforces strict SHA-256 certificate pinning for authenticated control sessions (port 6466).
 * Rejects any server whose X.509 leaf fingerprint does not match the paired TV certificate.
 */
class PinnedServerTrustManager(private val expectedSha256Hex: String) : X509TrustManager {
  override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

  override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
    val leaf =
      chain?.firstOrNull()
        ?: throw CertificateException("TV presented an empty TLS certificate chain.")
    leaf.checkValidity()
    val actualSha256 = PoloCryptoHelper.certificateSha256Hex(leaf)
    if (!actualSha256.equals(expectedSha256Hex, ignoreCase = true)) {
      throw CertificateException(
        "TV TLS certificate fingerprint mismatch; expected paired device certificate."
      )
    }
  }

  override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
