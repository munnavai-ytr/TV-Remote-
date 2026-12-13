package com.example.nexremote.drivers

import android.content.Context
import com.example.nexremote.domain.driver.TvPairingDriver
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.TvDevice
import dadb.AdbKeyPair
import dadb.Dadb
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

@Singleton
class AdbNetworkRemoteDriver @Inject constructor(
  @ApplicationContext private val context: Context,
) : TvRemoteDriver {
  override val protocol: ProtocolType = ProtocolType.ADB_NETWORK
  override val supportedDeviceTypes: Set<DeviceType> = setOf(DeviceType.ANDROID_TV_BOX)
  override val supportedCapabilities: Set<DeviceCapability> =
    setOf(
      DeviceCapability.DPAD_NAVIGATION,
      DeviceCapability.VOLUME_CONTROL,
      DeviceCapability.POWER_CONTROL,
      DeviceCapability.TEXT_INPUT,
      DeviceCapability.MEDIA_PLAYBACK,
    )
  override val isProtocolImplemented: Boolean = true

  private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
  override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

  override val pairingDriver: TvPairingDriver? = null

  private val activeDadb = AtomicReference<Dadb?>()

  private fun getOrCreateKeyPair(): AdbKeyPair {
    val dir = context.filesDir
    val privateFile = File(dir, "adbkey")
    val publicFile = File(dir, "adbkey.pub")
    return try {
      if (!privateFile.exists() || !publicFile.exists()) {
        AdbKeyPair.generate(privateFile, publicFile)
      }
      AdbKeyPair.read(privateFile, publicFile)
    } catch (e: Exception) {
      AdbKeyPair.generate(privateFile, publicFile)
      AdbKeyPair.read(privateFile, publicFile)
    }
  }

  override fun capabilityMatrix(): List<CapabilityStatus> =
    DeviceCapability.entries.map { cap ->
      CapabilityStatus(
        capability = cap,
        isSupported = cap in supportedCapabilities,
        note =
          when (cap) {
            in supportedCapabilities -> "Supported via ADB-over-network (port 5555)"
            else -> "Not supported by ADB network driver"
          },
      )
    }

  override suspend fun connect(device: TvDevice): ConnectionState =
    withContext(Dispatchers.IO) {
      val host = device.ipAddress?.trim()
      val port = if (device.port > 0) device.port else 5555
      if (host.isNullOrBlank()) {
        val errState = ConnectionState.Error(device, "Can't reach the box")
        _connectionState.value = errState
        return@withContext errState
      }

      _connectionState.value = ConnectionState.Connecting(device)
      activeDadb.get()?.close()
      activeDadb.set(null)

      try {
        val keyPair = getOrCreateKeyPair()
        // connectTimeoutMs = 5000, socketTimeoutMs = 15000 (wait up to 15s for user authorization prompt)
        val dadb = Dadb.create(host, port, keyPair, 5000, 15000)
        activeDadb.set(dadb)
        val connectedState = ConnectionState.Connected(device, supportedCapabilities)
        _connectionState.value = connectedState
        connectedState
      } catch (e: Exception) {
        val message = when {
          e is ConnectException || e.message?.contains("refused", ignoreCase = true) == true ->
            "Port 5555 is closed - turn on USB debugging on the box"
          e is SocketTimeoutException || e.message?.contains("timeout", ignoreCase = true) == true || e.message?.contains("auth", ignoreCase = true) == true ->
            "Waiting for you to tap Allow on the TV"
          else -> "Can't reach the box"
        }
        val errState = ConnectionState.Error(device, message)
        _connectionState.value = errState
        errState
      }
    }

  override suspend fun disconnect() =
    withContext(Dispatchers.IO) {
      activeDadb.get()?.close()
      activeDadb.set(null)
      _connectionState.value = ConnectionState.Disconnected
    }

  override suspend fun sendCommand(command: RemoteCommand): CommandResult =
    withContext(Dispatchers.IO) {
      val dadb = activeDadb.get() ?: return@withContext CommandResult.NotConnected
      when (command) {
        is RemoteCommand.KeyPress -> {
          val code = keyEventCode(command.key) ?: return@withContext CommandResult.Unsupported(command, "Key not supported")
          val cmd = if (command.action == KeyAction.START_LONG) {
            "input keyevent --longpress $code"
          } else {
            "input keyevent $code"
          }
          try {
            val response = dadb.shell(cmd)
            if (response.exitCode == 0) CommandResult.Success
            else CommandResult.Failed(response.errorOutput.ifBlank { "Exit code ${response.exitCode}" })
          } catch (e: Exception) {
            CommandResult.Failed(e.localizedMessage ?: "ADB command failed", e)
          }
        }
        is RemoteCommand.TextInput -> sendText(command.text)
        is RemoteCommand.ClearText -> CommandResult.Success
        else -> CommandResult.Unsupported(command, "Command not supported by ADB driver")
      }
    }

  override suspend fun sendText(text: String): CommandResult =
    withContext(Dispatchers.IO) {
      val dadb = activeDadb.get() ?: return@withContext CommandResult.NotConnected
      if (text.isEmpty()) return@withContext CommandResult.Success
      val escaped = text.replace(" ", "%s").replace("'", "\\'")
      val cmd = "input text '$escaped'"
      try {
        val response = dadb.shell(cmd)
        if (response.exitCode == 0) CommandResult.Success
        else CommandResult.Failed(response.errorOutput.ifBlank { "Exit code ${response.exitCode}" })
      } catch (e: Exception) {
        CommandResult.Failed(e.localizedMessage ?: "ADB text input failed", e)
      }
    }

  private fun keyEventCode(key: RemoteKey): Int? =
    when (key) {
      RemoteKey.UP -> 19
      RemoteKey.DOWN -> 20
      RemoteKey.LEFT -> 21
      RemoteKey.RIGHT -> 22
      RemoteKey.OK -> 23
      RemoteKey.BACK -> 4
      RemoteKey.HOME -> 3
      RemoteKey.MENU -> 82
      RemoteKey.VOLUME_UP -> 24
      RemoteKey.VOLUME_DOWN -> 25
      RemoteKey.MUTE -> 164
      RemoteKey.POWER -> 26
      RemoteKey.BACKSPACE -> 67
      RemoteKey.ENTER -> 66
      RemoteKey.PLAY -> 126
      RemoteKey.PAUSE -> 127
      RemoteKey.PLAY_PAUSE -> 85
      RemoteKey.STOP -> 86
      RemoteKey.REWIND -> 89
      RemoteKey.FAST_FORWARD -> 90
      RemoteKey.CHANNEL_UP -> 166
      RemoteKey.CHANNEL_DOWN -> 167
      RemoteKey.INPUT_SOURCE -> 178
    }
}
