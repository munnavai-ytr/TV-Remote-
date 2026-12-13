package com.example.nexremote.drivers.androidtv.security

import com.example.nexremote.core.common.NexRemoteError
import java.math.BigInteger
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey

/**
 * Implements the Android TV Remote v2 / Polo cryptographic pairing secret proof:
 * SHA-256(clientModulus || clientExponent || serverModulus || serverExponent || nonceBytes)
 * with leading BigInteger sign byte (0x00) stripped and checksum byte validated.
 */
object PoloCryptoHelper {
  fun stripLeadingZeros(bytes: ByteArray): ByteArray {
    var firstNonZero = 0
    while (firstNonZero < bytes.size - 1 && bytes[firstNonZero] == 0.toByte()) {
      firstNonZero++
    }
    return if (firstNonZero == 0) bytes else bytes.copyOfRange(firstNonZero, bytes.size)
  }

  fun extractRsaComponents(cert: X509Certificate): Pair<ByteArray, ByteArray> {
    val rsa =
      cert.publicKey as? RSAPublicKey
        ?: throw IllegalArgumentException(
          "Certificate public key must be RSA, got ${cert.publicKey.algorithm}"
        )
    return stripLeadingZeros(rsa.modulus.toByteArray()) to
      stripLeadingZeros(rsa.publicExponent.toByteArray())
  }

  fun certificateSha256Hex(cert: X509Certificate): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
    return digest.joinToString("") { "%02x".format(it) }
  }

  fun computeAndVerifyPairingSecret(
    pinHex: String,
    clientCert: X509Certificate,
    serverCert: X509Certificate,
  ): Result<ByteArray> = runCatching {
    val (clientMod, clientExp) = extractRsaComponents(clientCert)
    val (serverMod, serverExp) = extractRsaComponents(serverCert)
    computeAndVerifyPairingSecretFromComponents(
      pinHex = pinHex,
      clientModulus = clientMod,
      clientExponent = clientExp,
      serverModulus = serverMod,
      serverExponent = serverExp,
    ).getOrThrow()
  }

  fun computeAndVerifyPairingSecretFromComponents(
    pinHex: String,
    clientModulus: ByteArray,
    clientExponent: ByteArray,
    serverModulus: ByteArray,
    serverExponent: ByteArray,
  ): Result<ByteArray> {
    val normalized = pinHex.trim().uppercase()
    if (!Regex("^[0-9A-F]{6}$").matches(normalized)) {
      return Result.failure(
        IllegalArgumentException("Pairing PIN must be 6 hexadecimal characters (0-9, A-F).")
      )
    }
    val codeBytes = hexToBytes(normalized)
    val expectedFirstByte = codeBytes[0]
    val nonceBytes = codeBytes.copyOfRange(1, 3)

    val sha = MessageDigest.getInstance("SHA-256")
    sha.update(stripLeadingZeros(clientModulus))
    sha.update(stripLeadingZeros(clientExponent))
    sha.update(stripLeadingZeros(serverModulus))
    sha.update(stripLeadingZeros(serverExponent))
    sha.update(nonceBytes)
    val digest = sha.digest()

    if (digest[0] != expectedFirstByte) {
      return Result.failure(
        IllegalStateException(
          NexRemoteError.InvalidPairingCode(
            "PIN checksum mismatch: expected 0x${"%02X".format(expectedFirstByte)} vs computed 0x${"%02X".format(digest[0])}"
          ).userMessage
        )
      )
    }
    return Result.success(digest)
  }

  fun hexToBytes(hex: String): ByteArray {
    require(hex.length % 2 == 0) { "Hex string must have even length" }
    return ByteArray(hex.length / 2) { i ->
      val hi = Character.digit(hex[i * 2], 16)
      val lo = Character.digit(hex[i * 2 + 1], 16)
      require(hi >= 0 && lo >= 0) { "Invalid hex character in pairing code" }
      ((hi shl 4) or lo).toByte()
    }
  }

  fun bigIntToUnsignedBytes(value: BigInteger): ByteArray = stripLeadingZeros(value.toByteArray())
}
