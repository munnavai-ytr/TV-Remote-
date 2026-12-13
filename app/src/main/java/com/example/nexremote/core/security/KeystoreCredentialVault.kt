package com.example.nexremote.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class CredentialPayload(
  val credentialRefId: String,
  val secretData: String,
  val createdAtEpochMs: Long,
)

@Singleton
class KeystoreCredentialVault @Inject constructor(
  @ApplicationContext private val context: Context
) {
  private val keyStoreAlias = "nexremote_vault_aes_key_v1"
  private val vaultDir = File(context.filesDir, "nexremote_vault").apply { mkdirs() }
  private val json = Json { ignoreUnknownKeys = true }

  fun putSecret(credentialRefId: String, secretData: String): Result<String> = runCatching {
    val payload =
      CredentialPayload(
        credentialRefId = credentialRefId,
        secretData = secretData,
        createdAtEpochMs = System.currentTimeMillis(),
      )
    val plaintext = json.encodeToString(payload).toByteArray(StandardCharsets.UTF_8)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
    val iv = cipher.iv
    val ciphertext = cipher.doFinal(plaintext)

    val combined =
      "${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(ciphertext, Base64.NO_WRAP)}"
    fileForRef(credentialRefId).writeText(combined, StandardCharsets.UTF_8)
    credentialRefId
  }

  fun getSecret(credentialRefId: String): Result<String?> = runCatching {
    val file = fileForRef(credentialRefId)
    if (!file.exists()) return@runCatching null
    val parts = file.readText(StandardCharsets.UTF_8).split(":")
    if (parts.size != 2) return@runCatching null
    val iv = Base64.decode(parts[0], Base64.NO_WRAP)
    val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
    val plaintext = cipher.doFinal(ciphertext)
    val payload = json.decodeFromString<CredentialPayload>(String(plaintext, StandardCharsets.UTF_8))
    payload.secretData
  }

  fun deleteSecret(credentialRefId: String): Result<Unit> = runCatching {
    val file = fileForRef(credentialRefId)
    if (file.exists() && !file.delete()) {
      error("Unable to delete credential reference file")
    }
  }

  fun exists(credentialRefId: String): Boolean = fileForRef(credentialRefId).exists()

  private fun fileForRef(credentialRefId: String): File {
    val safeName = credentialRefId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
    return File(vaultDir, "$safeName.enc")
  }

  private fun getOrCreateSecretKey(): SecretKey {
    val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val existingKey = keyStore.getKey(keyStoreAlias, null) as? SecretKey
    if (existingKey != null) return existingKey

    val keyGenerator =
      KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    val spec =
      KeyGenParameterSpec.Builder(
          keyStoreAlias,
          KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    keyGenerator.init(spec)
    return keyGenerator.generateKey()
  }
}
