package com.example.nexremote.domain.repository

import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.TvDevice
import kotlinx.coroutines.flow.StateFlow

interface RemoteSessionRepository {
  val activeConnection: StateFlow<ConnectionState>
  val activeDevice: StateFlow<TvDevice?>
  val lastCommandFeedback: StateFlow<CommandResult?>
  val imeInputState: StateFlow<ImeInputState>
  val isUserDisconnected: StateFlow<Boolean>

  suspend fun connect(device: TvDevice): ConnectionState

  suspend fun setReconnecting(device: TvDevice, attempt: Int, maxAttempts: Int)

  suspend fun disconnect()

  suspend fun sendCommand(command: RemoteCommand): CommandResult

  suspend fun sendText(text: String): CommandResult

  fun activeCapabilityMatrix(): List<CapabilityStatus>

  fun clearCommandFeedback()
}
