package com.example.nexremote.domain.model

sealed interface PairingState {
  data object Idle : PairingState

  data class DeviceFound(val device: TvDevice) : PairingState

  data class PairingRequired(
    val device: TvDevice,
    val methodDescription: String,
    val requiresPinEntry: Boolean,
  ) : PairingState

  data class WaitingForTvApproval(val device: TvDevice, val instructions: String) : PairingState

  data class PinRequired(val device: TvDevice, val prompt: String) : PairingState

  data class Authenticating(val device: TvDevice) : PairingState

  data class Connected(val device: TvDevice) : PairingState

  data class Failed(val device: TvDevice, val reason: String, val recoverable: Boolean = true) :
    PairingState

  data class RetryRequired(val device: TvDevice, val reason: String) : PairingState
}
