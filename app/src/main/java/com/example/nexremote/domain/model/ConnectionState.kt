package com.example.nexremote.domain.model

import com.example.nexremote.core.common.NexRemoteError

sealed interface ConnectionState {
  data object Disconnected : ConnectionState

  data class Connecting(val device: TvDevice) : ConnectionState

  data class Connected(
    val device: TvDevice,
    val activeCapabilities: Set<DeviceCapability>,
    val latencyMs: Long? = null,
  ) : ConnectionState

  data class Reconnecting(
    val device: TvDevice,
    val attempt: Int,
    val maxAttempts: Int = 5,
  ) : ConnectionState

  data class PairingRequired(val device: TvDevice, val pairingState: PairingState) :
    ConnectionState

  data class AuthenticationFailed(
    val device: TvDevice,
    val reason: String,
    val credentialsInvalidated: Boolean = true,
  ) : ConnectionState

  data class Unsupported(
    val device: TvDevice,
    val reason: String,
  ) : ConnectionState

  data class Error(
    val device: TvDevice?,
    val message: String,
    val error: NexRemoteError? = null,
    val isProtocolPending: Boolean = false,
  ) : ConnectionState
}
