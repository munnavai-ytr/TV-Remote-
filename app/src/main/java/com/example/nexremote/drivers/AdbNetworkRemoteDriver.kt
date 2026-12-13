package com.example.nexremote.drivers

import android.content.Context
import com.example.nexremote.domain.driver.TvPairingDriver
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.TvDevice
import dadb.AdbKeyPair
import dadb.Dadb
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Result of a real ADB check (TCP reachability + ADB handshake + test command). */
sealed interface AdbVerifyResult {
  data class Success(val host: String, val port: Int) : AdbVerifyResult

  data class Failed(val userMessage: String, val technical: String) : AdbVerifyResult
}

/**
 * Controls a generic Android TV box through ADB-over-network (port 5555).
 * No pairing is needed: the box shows an "Allow USB debugging?" prompt once
 * (tick "Always allow") and this app's RSA key is remembered afterwards.
 */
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
  @Volatile private var activeDevice: TvDevice? = null
  @Volatile private var cachedKeyPair: AdbKeyPair? = null
  private val connectLock = Mutex()

  private fun getOrCreateKeyPair(): AdbKeyPair {
    cachedKeyPair?.let { return it }
    synchronized(this) {
      cachedKeyPair?.let { return it }
      val privateFile = File(context.filesDir, "adbkey")
      val publicFile = File(context.filesDir, "adbkey.pub")
      if (!privateFile.exists() || !publicFile.exists()) {
        AdbKeyPair.generate(privateFile, publicFile)
      }
      val pair =
        try {
          AdbKeyPair.read(privateFile, publicFile)
        } catch (e: Exception) {
          privateFile.delete()
          publicFile.delete()
          AdbKeyPair.generate(privateFile, publicFile)
          AdbKeyPair.read(privateFile, publicFile)
        }
      cachedKeyPair = pair
      return pair
    }
  }

  override fun capabilityMatrix(): List<CapabilityStatus> =
    DeviceCapability.entries.map { cap ->
      CapabilityStatus(
        capability = cap,
        isSupported = cap in supportedCapabilities,
        note =
          if (cap in supportedCapabilities) "Supported via ADB-over-network (port 5555)"
          else "Not supported by ADB network driver",
      )
    }

  // ---------------------------------------------------------------------------
  // Verification (used by the Manual IP dialog)
  // ---------------------------------------------------------------------------

  suspend fun verify(host: String, port: Int = DEFAULT_PORT): AdbVerifyResult =
    withContext(Dispatchers.IO) {
      checkTcp(host, port)?.let { return@withContext it }
      try {
        openAndProbe(host, port).close()
        AdbVerifyResult.Success(host, port)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        classify(e)
      }
    }

  /** Plain TCP check. Returns null when the port accepts connections. */
  private fun checkTcp(host: String, port: Int): AdbVerifyResult.Failed? =
    try {
      Socket().use { it.connect(InetSocketAddress(host, port), TCP_TIMEOUT_MS) }
      null
    } catch (e: ConnectException) {
      val refused = (e.message ?: "").contains("refused", ignoreCase = true)
      AdbVerifyResult.Failed(if (refused) MSG_PORT_CLOSED else MSG_UNREACHABLE, describe(e))
    } catch (e: Exception) {
      AdbVerifyResult.Failed(MSG_UNREACHABLE, describe(e))
    }

  /** Opens a real ADB session and runs `echo ok`. Throws on any failure. */
  private fun openAndProbe(host: String, port: Int): Dadb {
    val dadb = Dadb.create(host, port, getOrCreateKeyPair(), TCP_TIMEOUT_MS, AUTH_TIMEOUT_MS)
    try {
      val response = dadb.shell("echo ok")
      if (response.exitCode != 0 || !response.output.contains("ok")) {
        throw IOException(
          "ADB test command failed (exit ${response.exitCode}): ${response.errorOutput.ifBlank { response.output }}"
        )
      }
      return dadb
    } catch (t: Throwable) {
      runCatching { dadb.close() }
      throw t
    }
  }

  private fun classify(e: Throwable): AdbVerifyResult.Failed {
    val msg = (e.message ?: "").lowercase()
    val user =
      when {
        e is ConnectException && msg.contains("refused") -> MSG_PORT_CLOSED
        e is NoRouteToHostException || e is UnknownHostException -> MSG_UNREACHABLE
        e is SocketTimeoutException || msg.contains("timed out") || msg.contains("timeout") ->
          MSG_WAIT_ALLOW
        msg.contains("auth") || msg.contains("unauthorized") -> MSG_WAIT_ALLOW
        else -> MSG_GENERIC
      }
    return AdbVerifyResult.Failed(user, describe(e))
  }

  private fun describe(e: Throwable): String =
    "${e::class.java.simpleName}: ${e.message ?: "no message"}"

  // ---------------------------------------------------------------------------
  // Connection
  // ---------------------------------------------------------------------------

  override suspend fun connect(device: TvDevice): ConnectionState =
    connectLock.withLock {
      withContext(Dispatchers.IO) {
        val host = device.ipAddress?.trim()
        val port = if (device.port > 0) device.port else DEFAULT_PORT
        if (host.isNullOrBlank()) {
          return@withContext failState(device, "The box IP address is missing.")
        }

        closeActive()
        _connectionState.value = ConnectionState.Connecting(device)

        checkTcp(host, port)?.let { return@withContext failState(device, it) }

        try {
          val dadb = openAndProbe(host, port)
          activeDadb.set(dadb)
          activeDevice = device
          val connected = ConnectionState.Connected(device, supportedCapabilities)
          _connectionState.value = connected
          connected
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          failState(device, classify(e))
        }
      }
    }

  private fun failState(device: TvDevice, failure: AdbVerifyResult.Failed): ConnectionState =
    failState(device, "${failure.userMessage} (${failure.technical})")

  private fun failState(device: TvDevice, message: String): ConnectionState {
    val state = ConnectionState.Error(device, message)
    _connectionState.value = state
    return state
  }

  private fun closeActive() {
    activeDadb.getAndSet(null)?.let { runCatching { it.close() } }
  }

  override suspend fun disconnect() =
    withContext(Dispatchers.IO) {
      closeActive()
      activeDevice = null
      _connectionState.value = ConnectionState.Disconnected
    }

  // ---------------------------------------------------------------------------
  // Commands
  // ---------------------------------------------------------------------------

  override suspend fun sendCommand(command: RemoteCommand): CommandResult =
    withContext(Dispatchers.IO) {
      when (command) {
        is RemoteCommand.KeyPress -> {
          // Long press is sent once on START_LONG; the release must not send a second key press.
          if (command.action == KeyAction.END_LONG) return@withContext CommandResult.Success
          val code =
            keyEventCode(command.key)
              ?: return@withContext CommandResult.Unsupported(command, "Key not supported")
          if (command.action == KeyAction.START_LONG) {
            val long = runShell("input keyevent --longpress $code")
            // Older boxes may not know --longpress: fall back to a normal press.
            if (long is CommandResult.Failed) runShell("input keyevent $code") else long
          } else {
            runShell("input keyevent $code")
          }
        }
        is RemoteCommand.TextInput -> typeText(command.text)
        is RemoteCommand.ClearText -> CommandResult.Success
        else -> CommandResult.Unsupported(command, "Command not supported by ADB driver")
      }
    }

  override suspend fun sendText(text: String): CommandResult =
    withContext(Dispatchers.IO) { typeText(text) }

  private suspend fun typeText(text: String): CommandResult {
    if (text.isEmpty()) return CommandResult.Success
    if (text.any { it.code > 126 }) {
      return CommandResult.Failed(
        "Only English letters, numbers and symbols can be typed over ADB (no Bengali)."
      )
    }
    val sb = StringBuilder("'")
    for (ch in text) {
      when {
        ch == ' ' -> sb.append("%s")
        ch == '\'' -> sb.append("'\\''")
        ch.code < 32 -> Unit
        else -> sb.append(ch)
      }
    }
    sb.append("'")
    return runShell("input text $sb")
  }

  /** Runs a shell command. If the session dropped, reconnects once and retries. */
  private suspend fun runShell(cmd: String): CommandResult {
    val used = activeDadb.get()
    val first = execOnce(cmd)
    if (first !is CommandResult.Failed || first.throwable == null) return first
    val device = activeDevice ?: return first
    // Another command may already have reconnected; only reconnect if nobody did.
    if (activeDadb.get() === used) {
      if (connect(device) !is ConnectionState.Connected) return first
    }
    return execOnce(cmd)
  }

  private fun execOnce(cmd: String): CommandResult {
    val dadb = activeDadb.get() ?: return CommandResult.NotConnected
    return try {
      val response = dadb.shell(cmd)
      if (response.exitCode == 0) {
        CommandResult.Success
      } else {
        CommandResult.Failed(
          response.errorOutput.ifBlank { response.output.ifBlank { "Exit code ${response.exitCode}" } }
        )
      }
    } catch (e: Exception) {
      CommandResult.Failed(describe(e), e)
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

  private companion object {
    const val DEFAULT_PORT = 5555
    const val TCP_TIMEOUT_MS = 3_000
    const val AUTH_TIMEOUT_MS = 20_000
    const val MSG_PORT_CLOSED = "Port 5555 is closed on the box. Network ADB is not enabled."
    const val MSG_UNREACHABLE = "Can't reach the box. Check it is on the same Wi-Fi and the IP is correct."
    const val MSG_WAIT_ALLOW =
      "Tap Allow (tick Always allow) on the TV with the box remote, then press Retry."
    const val MSG_GENERIC = "ADB connection failed. See the technical line below."
  }
}
