package com.example.nexremote.domain.repository

interface CredentialRepository {
  suspend fun storeSecret(aliasId: String, tokenOrSecret: String): Result<String>

  suspend fun getSecret(credentialRefId: String): Result<String?>

  suspend fun deleteSecret(credentialRefId: String): Result<Unit>

  suspend fun hasCredential(credentialRefId: String): Boolean
}
