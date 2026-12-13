package com.example.nexremote.domain.driver

import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.TvDevice
import kotlinx.coroutines.flow.StateFlow

interface TvRemoteDriver {
  val protocol: ProtocolType
  val supportedDeviceTypes: Set<DeviceType>
  val supportedCapabilities: Set<DeviceCapability>
  val isProtocolImplemented: Boolean
  val connectionState: StateFlow<ConnectionState>
  val pairingDriver: TvPairingDriver?
  val imeInputState: StateFlow<ImeInputState>? get() = null

  fun capabilityMatrix(): List<CapabilityStatus>

  suspend fun connect(device: TvDevice): ConnectionState

  suspend fun disconnect()

  suspend fun sendCommand(command: RemoteCommand): CommandResult

  suspend fun sendText(text: String): CommandResult
}
