package com.example.nexremote

import com.example.nexremote.core.common.DefaultDispatcherProvider
import com.example.nexremote.core.discovery.NsdLocalDiscoveryService
import com.example.nexremote.data.repository.ReconnectBackoffPolicy
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.drivers.androidtv.AndroidTvProbeOutcome
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.androidtv.protocol.AndroidTvKeyCodeMapper
import com.example.nexremote.drivers.androidtv.protocol.AndroidTvProtoMessages
import com.example.nexremote.drivers.androidtv.protocol.ProtobufWireCodec
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import com.example.nexremote.drivers.androidtv.security.PinnedServerTrustManager
import com.example.nexremote.drivers.androidtv.security.PoloCryptoHelper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date
import javax.security.auth.x500.X500Principal
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidTvProtocolUnitTest {

  @Test
  fun `protobuf varint framing round trip preserves binary payload`() {
    val payload = AndroidTvProtoMessages.encodePairingRequest("androidtvremote2", "NEXREMOTE")
    val out = ByteArrayOutputStream()
    ProtobufWireCodec.writeVarintDelimitedFrame(out, payload)

    val readBack = ProtobufWireCodec.readVarintDelimitedFrame(ByteArrayInputStream(out.toByteArray()))
    assertArrayEquals(payload, readBack)

    val parsed = AndroidTvProtoMessages.decodePairingMessage(readBack)
    assertEquals(AndroidTvProtoMessages.PROTOCOL_VERSION_2, parsed.protocolVersion)
    assertEquals(AndroidTvProtoMessages.STATUS_OK, parsed.status)
  }

  @Test
  fun `pairing option and configuration hex messages encode expected status and version`() {
    val opt = AndroidTvProtoMessages.decodePairingMessage(AndroidTvProtoMessages.encodePairingOptionHex(6))
    assertEquals(2, opt.protocolVersion)
    assertEquals(200, opt.status)
    assertTrue(opt.hasOptions)

    val cfg =
      AndroidTvProtoMessages.decodePairingMessage(
        AndroidTvProtoMessages.encodePairingConfigurationHex(6)
      )
    assertEquals(2, cfg.protocolVersion)
    assertEquals(200, cfg.status)

    val digest = ByteArray(32) { it.toByte() }
    val secretBytes = AndroidTvProtoMessages.encodePairingSecret(digest)
    val secretFields = ProtobufWireCodec.decodeFields(secretBytes)
    assertTrue(secretFields.any { it.number == 40 })
  }

  @Test
  fun `remote ime batch edit preserves English and Bengali UTF-8 text faithfully`() {
    val bengaliQuery = "বাংলা নাটক Live Search 2026"
    val bytes =
      AndroidTvProtoMessages.encodeRemoteImeBatchEdit(
        imeCounter = 3,
        fieldCounter = 7,
        insertCount = 1,
        start = 0,
        end = 0,
        value = bengaliQuery,
      )
    val topFields = ProtobufWireCodec.decodeFields(bytes)
    val batchField = topFields.first { it.number == 21 }
    val batchInner = ProtobufWireCodec.decodeFields(batchField.bytesValue)
    assertEquals(3L, batchInner.first { it.number == 1 }.varintValue)
    assertEquals(7L, batchInner.first { it.number == 2 }.varintValue)

    val editInfo = ProtobufWireCodec.decodeFields(batchInner.first { it.number == 3 }.bytesValue)
    val editDetails = ProtobufWireCodec.decodeFields(editInfo.first { it.number == 2 }.bytesValue)
    val decodedText = editDetails.first { it.number == 3 }.bytesValue.toString(StandardCharsets.UTF_8)
    assertEquals(bengaliQuery, decodedText)
  }

  @Test
  fun `android tv keycode and press action mapping covers all primary remote actions`() {
    assertEquals(19, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.UP))
    assertEquals(20, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.DOWN))
    assertEquals(21, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.LEFT))
    assertEquals(22, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.RIGHT))
    assertEquals(23, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.OK))
    assertEquals(4, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.BACK))
    assertEquals(3, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.HOME))
    assertEquals(24, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.VOLUME_UP))
    assertEquals(25, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.VOLUME_DOWN))
    assertEquals(164, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.MUTE))
    assertEquals(26, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.POWER))
    assertEquals(67, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.BACKSPACE))
    assertEquals(66, AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.ENTER))

    assertEquals(3, AndroidTvKeyCodeMapper.toRemoteDirection(KeyAction.SHORT))
    assertEquals(1, AndroidTvKeyCodeMapper.toRemoteDirection(KeyAction.START_LONG))
    assertEquals(2, AndroidTvKeyCodeMapper.toRemoteDirection(KeyAction.END_LONG))
  }

  @Test
  fun `polo crypto helper strips BigInteger leading zeros and verifies SHA-256 PIN checksum`() {
    val withSignZero = byteArrayOf(0x00, 0x00, 0xAB.toByte(), 0x12)
    assertArrayEquals(byteArrayOf(0xAB.toByte(), 0x12), PoloCryptoHelper.stripLeadingZeros(withSignZero))
    assertArrayEquals(byteArrayOf(0x00), PoloCryptoHelper.stripLeadingZeros(byteArrayOf(0x00, 0x00)))

    val clientMod = byteArrayOf(0x00, 0xC1.toByte(), 0x22, 0x33)
    val clientExp = byteArrayOf(0x01, 0x00, 0x01)
    val serverMod = byteArrayOf(0x00, 0xD4.toByte(), 0x55, 0x66)
    val serverExp = byteArrayOf(0x01, 0x00, 0x01)
    val nonce = byteArrayOf(0x4A, 0x7F)

    val sha = MessageDigest.getInstance("SHA-256")
    sha.update(PoloCryptoHelper.stripLeadingZeros(clientMod))
    sha.update(PoloCryptoHelper.stripLeadingZeros(clientExp))
    sha.update(PoloCryptoHelper.stripLeadingZeros(serverMod))
    sha.update(PoloCryptoHelper.stripLeadingZeros(serverExp))
    sha.update(nonce)
    val expectedDigest = sha.digest()
    val validPin = "%02X%02X%02X".format(expectedDigest[0], nonce[0], nonce[1])

    val verified =
      PoloCryptoHelper.computeAndVerifyPairingSecretFromComponents(
        pinHex = validPin,
        clientModulus = clientMod,
        clientExponent = clientExp,
        serverModulus = serverMod,
        serverExponent = serverExp,
      )
    assertTrue(verified.isSuccess)
    assertArrayEquals(expectedDigest, verified.getOrThrow())

    // Corrupt checksum byte and ensure rejection
    val wrongFirst = ((expectedDigest[0].toInt() + 1) and 0xFF).toByte()
    val invalidPin = "%02X%02X%02X".format(wrongFirst, nonce[0], nonce[1])
    val failed =
      PoloCryptoHelper.computeAndVerifyPairingSecretFromComponents(
        pinHex = invalidPin,
        clientModulus = clientMod,
        clientExponent = clientExp,
        serverModulus = serverMod,
        serverExponent = serverExp,
      )
    assertTrue(failed.isFailure)
  }

  @Test
  fun `pinned server trust manager accepts matching fingerprint and rejects mismatch`() {
    val certA = createFakeCert(byteArrayOf(1, 2, 3, 4))
    val certB = createFakeCert(byteArrayOf(9, 8, 7, 6))
    val shaA = PoloCryptoHelper.certificateSha256Hex(certA)

    val manager = PinnedServerTrustManager(shaA)
    manager.checkServerTrusted(arrayOf(certA), "RSA")

    var rejected = false
    try {
      manager.checkServerTrusted(arrayOf(certB), "RSA")
    } catch (_: CertificateException) {
      rejected = true
    }
    assertTrue("Mismatched certificate must fail pinning verification", rejected)
  }

  @Test
  fun `nsd classification assigns accurate protocol and compatibility status`() {
    val atv = NsdLocalDiscoveryService.classifyNsdService("Living Room TV", "_androidtvremote2._tcp.")
    assertEquals(DeviceBrand.ANDROID_TV, atv.brand)
    assertEquals(ProtocolType.ANDROID_TV_REMOTE_V2, atv.protocol)
    assertEquals(CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2, atv.compatibility)

    val castOnly = NsdLocalDiscoveryService.classifyNsdService("Guest Cast Display", "_googlecast._tcp.")
    assertEquals(CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION, castOnly.compatibility)

    val shieldBox =
      NsdLocalDiscoveryService.classifyNsdService("NVIDIA SHIELD TV Box", "_androidtvremote2._tcp.")
    assertEquals(DeviceType.ANDROID_TV_BOX, shieldBox.deviceType)
    assertEquals(CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2, shieldBox.compatibility)

    val samsung =
      NsdLocalDiscoveryService.classifyNsdService("[TV] Samsung QLED", "_samsung-remote._tcp.")
    assertEquals(DeviceBrand.SAMSUNG, samsung.brand)
    assertEquals(CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION, samsung.compatibility)
  }

  @Test
  fun `protocol probe classifies invalid address and closed ports honestly`() = runTest {
    val identity = AndroidTvClientIdentityManager(InMemoryCredentialRepository())
    val probe = AndroidTvProtocolProbe(DefaultDispatcherProvider(), identity)

    val invalid = probe.probeHost("999.888.1.1", 6466)
    assertTrue(invalid is AndroidTvProbeOutcome.InvalidAddress)

    // Probe localhost on an unserved high port; never fakes compatibility
    val outcome = probe.probeHost("127.0.0.1", 59999)
    assertFalse(outcome is AndroidTvProbeOutcome.Compatible)
  }

  @Test
  fun `identity manager handles missing and corrupted credentials cleanly`() = runTest {
    val repo = InMemoryCredentialRepository()
    val identity = AndroidTvClientIdentityManager(repo)

    val missing = identity.loadPairedCredentials("dev_1", null)
    assertTrue(missing.isFailure)

    repo.storeSecret("cred_dev_2", "{not valid json!!!")
    val corrupted = identity.loadPairedCredentials("dev_2", "cred_dev_2")
    assertTrue(corrupted.isFailure)

    identity.savePairedCredentials("dev_3", "deadbeef").getOrThrow()
    val valid = identity.loadPairedCredentials("dev_3", "cred_dev_3")
    assertTrue(valid.isSuccess)
    assertEquals("deadbeef", valid.getOrThrow().serverCertSha256)
  }

  @Test
  fun `reconnect backoff policy uses bounded exponential schedule`() {
    assertEquals(0L, ReconnectBackoffPolicy.delayForAttemptMs(1))
    assertEquals(1_500L, ReconnectBackoffPolicy.delayForAttemptMs(2))
    assertEquals(3_000L, ReconnectBackoffPolicy.delayForAttemptMs(3))
    assertEquals(6_000L, ReconnectBackoffPolicy.delayForAttemptMs(4))
    assertEquals(12_000L, ReconnectBackoffPolicy.delayForAttemptMs(5))
    assertEquals(5, ReconnectBackoffPolicy.MAX_ATTEMPTS)
  }

  private class InMemoryCredentialRepository : CredentialRepository {
    private val map = mutableMapOf<String, String>()
    override suspend fun storeSecret(aliasId: String, tokenOrSecret: String): Result<String> {
      map[aliasId] = tokenOrSecret
      return Result.success(aliasId)
    }
    override suspend fun getSecret(credentialRefId: String): Result<String?> =
      Result.success(map[credentialRefId])
    override suspend fun deleteSecret(credentialRefId: String): Result<Unit> {
      map.remove(credentialRefId)
      return Result.success(Unit)
    }
    override suspend fun hasCredential(credentialRefId: String): Boolean = map.containsKey(credentialRefId)
  }

  private fun createFakeCert(seed: ByteArray): X509Certificate {
    val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }
    val pubKey = kpg.generateKeyPair().public as RSAPublicKey
    val now = Date(System.currentTimeMillis() - 60_000)
    val future = Date(System.currentTimeMillis() + 86_400_000L)

    return object : X509Certificate() {
      override fun checkValidity() = Unit
      override fun checkValidity(date: Date?) = Unit
      override fun getVersion(): Int = 3
      override fun getSerialNumber(): BigInteger = BigInteger.ONE
      override fun getIssuerDN(): java.security.Principal = X500Principal("CN=TV")
      override fun getSubjectDN(): java.security.Principal = X500Principal("CN=TV")
      override fun getNotBefore(): Date = now
      override fun getNotAfter(): Date = future
      override fun getTBSCertificate(): ByteArray = seed
      override fun getSignature(): ByteArray = seed
      override fun getSigAlgName(): String = "SHA256withRSA"
      override fun getSigAlgOID(): String = "1.2.840.113549.1.1.11"
      override fun getSigAlgParams(): ByteArray? = null
      override fun getIssuerUniqueID(): BooleanArray? = null
      override fun getSubjectUniqueID(): BooleanArray? = null
      override fun getKeyUsage(): BooleanArray? = null
      override fun getBasicConstraints(): Int = -1
      override fun getEncoded(): ByteArray = seed + pubKey.encoded
      override fun verify(key: PublicKey?) = Unit
      override fun verify(key: PublicKey?, sigProvider: String?) = Unit
      override fun toString(): String = "FakeCert"
      override fun getPublicKey(): PublicKey = pubKey
      override fun hasUnsupportedCriticalExtension(): Boolean = false
      override fun getCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
      override fun getNonCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
      override fun getExtensionValue(oid: String?): ByteArray? = null
    }
  }
}
