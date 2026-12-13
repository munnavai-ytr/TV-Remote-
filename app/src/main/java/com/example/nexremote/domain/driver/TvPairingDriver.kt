package com.example.nexremote.domain.driver

import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import kotlinx.coroutines.flow.StateFlow

interface TvPairingDriver {
  val protocol: ProtocolType
  val pairingState: StateFlow<PairingState>

  suspend fun startPairing(device: TvDevice)

  suspend fun submitPin(pin: String)

  suspend fun confirmTvApproval()

  suspend fun cancelPairing()
}
