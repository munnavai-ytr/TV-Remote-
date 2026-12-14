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
import java.io.EOFException
import java.io.File
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class AdbVerificationOutcome(
  val isSuccess: Boolean,
  val tcpReachable: Boolean,
  val tcpLatencyMs: Long? = null,
  val handshakeLatencyMs: Long? = null,
  val friendlyMessage: String,
  val rawException: String? = null,
  val exceptionClass: String? = null,
  val isPortClosed: Boolean = false,
  val isAuthTimeout: Boolean = false,
)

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
  private val connectionMutex = Mutex()
  @Volatile private var lastDevice: TvDevice? = null
  @Volatile private var lastHost: String? = null
  @Volatile private var lastPort: Int = DEFAULT_ADB_PORT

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
      connectionMutex.withLock {
        val host = device.ipAddress?.trim()
        val port = if (device.port > 0) device.port else DEFAULT_ADB_PORT
        lastDevice = device
        lastHost = host
        lastPort = port

        if (host.isNullOrBlank()) {
          val errState = ConnectionState.Error(device, ERR_CANNOT_REACH)
          _connectionState.value = errState
          return@withLock errState
        }

        _connectionState.value = ConnectionState.Connecting(device)
        closeActiveDadb()

        // Step (a): Fast TCP reachability probe with 3s timeout
        val tcpError = probeTcp(host, port, TCP_CONNECT_TIMEOUT_MS)
        if (tcpError != null) {
          val errState = ConnectionState.Error(device, mapTcpFailureMessage(tcpError, port))
          _connectionState.value = errState
          return@withLock errState
        }

        // Step (b): Open Dadb connection with persisted RSA keypair & verify via real `echo ok`
        var candidate: Dadb? = null
        try {
          val keyPair = getOrCreateKeyPair(context)
          candidate =
            Dadb.create(host, port, keyPair, TCP_CONNECT_TIMEOUT_MS, ADB_AUTH_TIMEOUT_MS)
          val response = candidate.shell("echo ok")
          if (response.exitCode == 0) {
            activeDadb.set(candidate)
            candidate = null
            val connectedState = ConnectionState.Connected(device, supportedCapabilities)
            _connectionState.value = connectedState
            connectedState
          } else {
            val errMsg =
              "ADB shell verification failed: ${response.errorOutput.ifBlank { "exit code ${response.exitCode}" }}"
            val errState = ConnectionState.Error(device, errMsg)
            _connectionState.value = errState
            errState
          }
        } catch (e: Exception) {
          val errState = ConnectionState.Error(device, mapHandshakeFailureMessage(e, port))
          _connectionState.value = errState
          errState
        } finally {
          candidate?.let { runCatching { it.close() } }
        }
      }
    }

  private fun closeActiveDadb() {
    val current = activeDadb.getAndSet(null)
    current?.let { runCatching { it.close() } }
  }

  private suspend fun getOpenOrRecreateDadb(): Dadb? {
    activeDadb.get()?.let { return it }
    return recreateDadb()
  }

  private suspend fun recreateDadb(): Dadb? =
    connectionMutex.withLock {
      activeDadb.get()?.let { return@withLock it }

      val host = lastHost ?: return@withLock null
      val port = lastPort
      if (probeTcp(host, port, TCP_CONNECT_TIMEOUT_MS) != null) {
        return@withLock null
      }

      var candidate: Dadb? = null
      return@withLock try {
        val keyPair = getOrCreateKeyPair(context)
        candidate =
          Dadb.create(host, port, keyPair, TCP_CONNECT_TIMEOUT_MS, ADB_AUTH_TIMEOUT_MS)
        val res = candidate.shell("echo ok")
        if (res.exitCode == 0) {
          activeDadb.set(candidate)
          lastDevice?.let { dev ->
            _connectionState.value = ConnectionState.Connected(dev, supportedCapabilities)
          }
          val open = candidate
          candidate = null
          open
        } else {
          null
        }
      } catch (e: Exception) {
        null
      } finally {
        candidate?.let { runCatching { it.close() } }
      }
    }

  override suspend fun disconnect() =
    withContext(Dispatchers.IO) {
      connectionMutex.withLock {
        closeActiveDadb()
        _connectionState.value = ConnectionState.Disconnected
      }
    }

  override suspend fun sendCommand(command: RemoteCommand): CommandResult =
    withContext(Dispatchers.IO) {
      when (command) {
        is RemoteCommand.KeyPress -> {
          val code =
            keyEventCode(command.key)
              ?: return@withContext CommandResult.Unsupported(command, "Key not supported")
          val cmd =
            if (command.action == KeyAction.START_LONG) {
              "input keyevent --longpress $code"
            } else {
              "input keyevent $code"
            }
          executeShellWithReconnect(cmd, "ADB command failed")
        }
        is RemoteCommand.TextInput -> sendText(command.text)
        is RemoteCommand.ClearText -> CommandResult.Success
        else -> CommandResult.Unsupported(command, "Command not supported by ADB driver")
      }
    }

  override suspend fun sendText(text: String): CommandResult =
    withContext(Dispatchers.IO) {
      if (text.isEmpty()) return@withContext CommandResult.Success
      val escaped = text.replace(" ", "%s").replace("'", "\\'")
      executeShellWithReconnect("input text '$escaped'", "ADB text input failed")
    }

  private suspend fun executeShellWithReconnect(cmd: String, fallbackError: String): CommandResult {
    val dadb = getOpenOrRecreateDadb() ?: return CommandResult.NotConnected
    return try {
      val response = dadb.shell(cmd)
      if (response.exitCode == 0) {
        CommandResult.Success
      } else {
        CommandResult.Failed(response.errorOutput.ifBlank { "Exit code ${response.exitCode}" })
      }
    } catch (e: Exception) {
      // Connection likely dropped; close broken socket and recreate once.
      closeActiveDadb()
      val retryDadb = recreateDadb()
      if (retryDadb != null) {
        try {
          val response = retryDadb.shell(cmd)
          if (response.exitCode == 0) {
            return CommandResult.Success
          }
          return CommandResult.Failed(response.errorOutput.ifBlank { "Exit code ${response.exitCode}" })
        } catch (retryErr: Exception) {
          closeActiveDadb()
          lastDevice?.let { dev ->
            _connectionState.value = ConnectionState.Error(dev, mapHandshakeFailureMessage(retryErr, lastPort))
          }
          return CommandResult.Failed(retryErr.localizedMessage ?: fallbackError, retryErr)
        }
      }
      lastDevice?.let { dev ->
        _connectionState.value = ConnectionState.Error(dev, mapHandshakeFailureMessage(e, lastPort))
      }
      CommandResult.Failed(e.localizedMessage ?: fallbackError, e)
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

  companion object {
    const val DEFAULT_ADB_PORT = 5555
    private const val TCP_CONNECT_TIMEOUT_MS = 3_000
    private const val ADB_AUTH_TIMEOUT_MS = 20_000

    private const val ERR_PORT_CLOSED_5555 =
      "Port 5555 is closed on the box. Network ADB is not enabled."
    private const val ERR_CANNOT_REACH =
      "Can't reach the box. Check it is on the same Wi-Fi."
    private const val ERR_WAIT_AUTH =
      "Tap Allow (Always allow) on the TV with the box remote, then press Retry."

    private val keyLock = Any()

    fun getOrCreateKeyPair(context: Context): AdbKeyPair =
      synchronized(keyLock) {
        val dir = context.filesDir
        val privateFile = File(dir, "adbkey")
        val publicFile = File(dir, "adbkey.pub")
        if (!privateFile.exists() || !publicFile.exists()) {
          AdbKeyPair.generate(privateFile, publicFile)
          return@synchronized AdbKeyPair.read(privateFile, publicFile)
        }
        return@synchronized try {
          AdbKeyPair.read(privateFile, publicFile)
        } catch (e: Exception) {
          AdbKeyPair.generate(privateFile, publicFile)
          AdbKeyPair.read(privateFile, publicFile)
        }
      }

    private fun probeTcp(host: String, port: Int, timeoutMs: Int): Exception? =
      try {
        Socket().use { socket ->
          socket.connect(InetSocketAddress(host, port), timeoutMs)
        }
        null
      } catch (e: Exception) {
        e
      }

    private fun isConnectionRefused(e: Throwable): Boolean =
      e is ConnectException || e.message?.contains("refused", ignoreCase = true) == true

    private fun mapTcpFailureMessage(e: Throwable, port: Int): String =
      if (isConnectionRefused(e)) {
        if (port == DEFAULT_ADB_PORT) ERR_PORT_CLOSED_5555
        else "Port $port is closed on the box. Network ADB is not enabled."
      } else {
        ERR_CANNOT_REACH
      }

    private fun isAuthOrTimeoutAfterTcp(e: Throwable): Boolean {
      val msg = e.message.orEmpty()
      return e is SocketTimeoutException ||
        e is InterruptedIOException ||
        e is EOFException ||
        e is SocketException ||
        msg.contains("timeout", ignoreCase = true) ||
        msg.contains("timed out", ignoreCase = true) ||
        msg.contains("auth", ignoreCase = true) ||
        msg.contains("unauthorized", ignoreCase = true) ||
        msg.contains("closed", ignoreCase = true) ||
        msg.contains("reset", ignoreCase = true) ||
        msg.contains("eof", ignoreCase = true)
    }

    private fun mapHandshakeFailureMessage(e: Throwable, port: Int): String =
      when {
        isConnectionRefused(e) ->
          if (port == DEFAULT_ADB_PORT) ERR_PORT_CLOSED_5555
          else "Port $port is closed on the box. Network ADB is not enabled."
        isAuthOrTimeoutAfterTcp(e) -> ERR_WAIT_AUTH
        else -> ERR_CANNOT_REACH
      }

    private fun formatRawException(e: Throwable): String =
      "${e::class.java.simpleName}: ${e.message?.takeIf { it.isNotBlank() } ?: "No details"}"

    suspend fun verifyAdb(
      context: Context,
      host: String,
      port: Int = DEFAULT_ADB_PORT,
    ): AdbVerificationOutcome =
      withContext(Dispatchers.IO) {
        val cleanHost = host.trim()
        val effectivePort = if (port > 0) port else DEFAULT_ADB_PORT
        if (cleanHost.isBlank()) {
          return@withContext AdbVerificationOutcome(
            isSuccess = false,
            tcpReachable = false,
            friendlyMessage = ERR_CANNOT_REACH,
            rawException = "IllegalArgumentException: Host address is blank",
            exceptionClass = "IllegalArgumentException",
          )
        }

        // Step (a): Open TCP to ip:5555 with 3s timeout
        val tcpStart = System.currentTimeMillis()
        val tcpError = probeTcp(cleanHost, effectivePort, TCP_CONNECT_TIMEOUT_MS)
        val tcpLatency = System.currentTimeMillis() - tcpStart
        if (tcpError != null) {
          val portClosed = isConnectionRefused(tcpError)
          return@withContext AdbVerificationOutcome(
            isSuccess = false,
            tcpReachable = false,
            tcpLatencyMs = tcpLatency,
            friendlyMessage = mapTcpFailureMessage(tcpError, effectivePort),
            rawException = formatRawException(tcpError),
            exceptionClass = tcpError::class.java.simpleName,
            isPortClosed = portClosed,
          )
        }

        // Step (b): Real ADB connection with saved RSA key and `echo ok`, waiting up to 20s for Allow prompt
        val handshakeStart = System.currentTimeMillis()
        var dadb: Dadb? = null
        try {
          val keyPair = getOrCreateKeyPair(context)
          dadb =
            Dadb.create(
              cleanHost,
              effectivePort,
              keyPair,
              TCP_CONNECT_TIMEOUT_MS,
              ADB_AUTH_TIMEOUT_MS,
            )
          val response = dadb.shell("echo ok")
          val handshakeLatency = System.currentTimeMillis() - handshakeStart
          if (response.exitCode == 0) {
            AdbVerificationOutcome(
              isSuccess = true,
              tcpReachable = true,
              tcpLatencyMs = tcpLatency,
              handshakeLatencyMs = handshakeLatency,
              friendlyMessage = "ADB Wi-Fi verified on port $effectivePort.",
            )
          } else {
            val detail = response.errorOutput.ifBlank { "Exit code ${response.exitCode}" }
            AdbVerificationOutcome(
              isSuccess = false,
              tcpReachable = true,
              tcpLatencyMs = tcpLatency,
              handshakeLatencyMs = handshakeLatency,
              friendlyMessage = ERR_WAIT_AUTH,
              rawException = "AdbShellException: $detail",
              exceptionClass = "AdbShellException",
              isAuthTimeout = true,
            )
          }
        } catch (e: Exception) {
          val handshakeLatency = System.currentTimeMillis() - handshakeStart
          val portClosed = isConnectionRefused(e)
          val authIssue = !portClosed && isAuthOrTimeoutAfterTcp(e)
          AdbVerificationOutcome(
            isSuccess = false,
            tcpReachable = true,
            tcpLatencyMs = tcpLatency,
            handshakeLatencyMs = handshakeLatency,
            friendlyMessage = mapHandshakeFailureMessage(e, effectivePort),
            rawException = formatRawException(e),
            exceptionClass = e::class.java.simpleName,
            isPortClosed = portClosed,
            isAuthTimeout = authIssue,
          )
        } finally {
          dadb?.let { runCatching { it.close() } }
        }
      }
  }
}
