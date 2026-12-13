package com.example.nexremote.domain.model

sealed interface CommandResult {
  data object Success : CommandResult

  data class Unsupported(val command: RemoteCommand, val reason: String) : CommandResult

  data object NotConnected : CommandResult

  data class DriverPending(val protocol: ProtocolType, val reason: String) : CommandResult

  data class Failed(val reason: String, val throwable: Throwable? = null) : CommandResult
}
