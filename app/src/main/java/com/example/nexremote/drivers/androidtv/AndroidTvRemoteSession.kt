package com.example.nexremote.drivers.androidtv

import android.content.Context
import android.os.Build
import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.common.NetworkInputValidator
import com.example.nexremote.core.common.NexRemoteError
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.drivers.androidtv.protocol.AndroidTvKeyCodeMapper
import com.example.nexremote.drivers.androidtv.protocol.AndroidTvProtoMessages
import com.example.nexremote.drivers.androidtv.protocol.AndroidTvProtoMessages.ParsedRemoteMessage
import com.example.nexremote.drivers.androidtv.protocol.ProtobufWireCodec
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Manages the active TLSv1.2 Android TV Remote Protocol v2 control session (port 6466),
 * strict pinned server certificate validation, ping/pong keepalive, key injection,
 * English & Bengali Unicode IME text input, and real disconnect detection.
 */
@Singleton
class AndroidTvRemoteSession @Inject constructor(
  @ApplicationContext private val context: Context,
  private val dispatchers: DispatcherProvider,
  private val identityManager: AndroidTvClientIdentityManager,
  private val protocolProbe: AndroidTvProtocolProbe,
) {
  companion object {
    const val CONTROL_PORT = 6466
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val HANDSHAKE_TIMEOUT_MS = 7_000
    private const val READER_TIMEOUT_MS = 0 // persistent blocking read on IO thread
  }

  private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
  private val connectionMutex = Mutex()
  private val writeMutex = Mutex()

  private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
  val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

  private val _imeInputState = MutableStateFlow(ImeInputState())
  val imeInputState: StateFlow<ImeInputState> = _imeInputState.asStateFlow()

  val supportedCapabilities: Set<DeviceCapability> =
    setOf(
      DeviceCapability.DPAD_NAVIGATION,
      DeviceCapability.VOLUME_CONTROL,
      DeviceCapability.POWER_CONTROL,
      DeviceCapability.TEXT_INPUT,
      DeviceCapability.UNICODE_TEXT_INPUT,
      DeviceCapability.MEDIA_PLAYBACK,
    )

  private var activeSocket: SSLSocket? = null
  private var activeInput: BufferedInputStream? = null
  private var activeOutput: BufferedOutputStream? = null
  private var readerJob: Job? = null
  private var currentDevice: TvDevice? = null
  private val intentionalDisconnect = AtomicBoolean(false)

  suspend fun connect(device: TvDevice): ConnectionState =
    withContext(dispatchers.io) {
      connectionMutex.withLock {
        closeSessionInternal(isIntentional = true)
        intentionalDisconnect.set(false)
        _connectionState.value = ConnectionState.Connecting(device)
        _imeInputState.value = ImeInputState()

        val host = device.ipAddress?.trim()
        if (host.isNullOrBlank() || !NetworkInputValidator.isValidHost(host)) {
          val err = NexRemoteError.DeviceNotFound(host.orEmpty())
          return@withLock ConnectionState.Error(device, err.userMessage, err).also {
            _connectionState.value = it
          }
        }

        val controlPort =
          device.port.takeIf { it in 1..65535 && it != AndroidTvPairingSession.PAIRING_PORT }
            ?: CONTROL_PORT

        if (!device.isPaired || device.credentialRefId.isNullOrBlank()) {
          return@withLock handleUnpairedConnect(device, host, controlPort)
        }

        val credsResult =
          identityManager.loadPairedCredentials(device.id, device.credentialRefId)
        val bundle =
          credsResult.getOrElse { err ->
            val failureState =
              ConnectionState.AuthenticationFailed(
                device = device,
                reason = err.message ?: NexRemoteError.CredentialsMissing(device.id).userMessage,
                credentialsInvalidated = true,
              )
            _connectionState.value = failureState
            return@withLock failureState
          }

        val connectStartNs = System.nanoTime()
        try {
          val sslFactory = identityManager.createPinnedControlSocketFactory(bundle)
          val rawSocket = Socket()
          rawSocket.connect(InetSocketAddress(host, controlPort), CONNECT_TIMEOUT_MS)

          val sslSocket =
            sslFactory.createSocket(rawSocket, host, controlPort, true) as SSLSocket
          sslSocket.enabledProtocols = arrayOf("TLSv1.2")
          sslSocket.soTimeout = HANDSHAKE_TIMEOUT_MS
          sslSocket.startHandshake()

          val input = BufferedInputStream(sslSocket.inputStream)
          val output = BufferedOutputStream(sslSocket.outputStream)

          performControlHandshake(input, output)

          sslSocket.soTimeout = READER_TIMEOUT_MS
          activeSocket = sslSocket
          activeInput = input
          activeOutput = output
          currentDevice = device

          val latencyMs = (System.nanoTime() - connectStartNs) / 1_000_000L

          startReaderLoop(device, input, output)

          val connected =
            ConnectionState.Connected(
              device = device.copy(isConnected = true),
              activeCapabilities = supportedCapabilities,
              latencyMs = latencyMs,
            )
          _connectionState.value = connected
          NexRemoteLogger.d("RemoteSession", "Connected to ${device.name} ($host:$controlPort)")
          connected
        } catch (e: SSLHandshakeException) {
          closeSessionInternal(isIntentional = true)
          handleAuthRejection(device, e)
        } catch (e: SSLException) {
          closeSessionInternal(isIntentional = true)
          if (e.cause is CertificateException ||
            e.message?.contains("certificate", ignoreCase = true) == true ||
            e.message?.contains("alert", ignoreCase = true) == true
          ) {
            handleAuthRejection(device, e)
          } else {
            val err = NexRemoteError.TlsHandshakeFailed(e.localizedMessage ?: "TLS failure", e)
            NexRemoteLogger.e("RemoteSession", err)
            ConnectionState.Error(device, err.userMessage, err).also {
              _connectionState.value = it
            }
          }
        } catch (e: SocketTimeoutException) {
          closeSessionInternal(isIntentional = true)
          val err = NexRemoteError.ConnectionTimeout(host, controlPort, e)
          NexRemoteLogger.e("RemoteSession", err)
          ConnectionState.Error(device, err.userMessage, err).also {
            _connectionState.value = it
          }
        } catch (e: ConnectException) {
          closeSessionInternal(isIntentional = true)
          val err = NexRemoteError.DeviceNotFound("$host:$controlPort")
          NexRemoteLogger.e("RemoteSession", err)
          ConnectionState.Error(device, err.userMessage, err).also {
            _connectionState.value = it
          }
        } catch (e: Exception) {
          closeSessionInternal(isIntentional = true)
          val err = NexRemoteError.RemoteCommandFailed(e.localizedMessage ?: "Connect error", e)
          NexRemoteLogger.e("RemoteSession", err)
          ConnectionState.Error(device, e.localizedMessage ?: err.userMessage, err).also {
            _connectionState.value = it
          }
        }
      }
    }

  private suspend fun handleUnpairedConnect(
    device: TvDevice,
    host: String,
    controlPort: Int,
  ): ConnectionState {
    return when (val probe = protocolProbe.probeHost(host, controlPort)) {
      is AndroidTvProbeOutcome.Compatible ->
        ConnectionState.PairingRequired(
          device = device,
          pairingState =
            PairingState.PairingRequired(
              device = device,
              methodDescription =
                "Android TV Remote v2 verified at $host. Complete 6-character PIN pairing first.",
              requiresPinEntry = true,
            ),
        ).also { _connectionState.value = it }
      is AndroidTvProbeOutcome.UnsupportedDevice ->
        ConnectionState.Unsupported(device, probe.error.userMessage).also {
          _connectionState.value = it
        }
      is AndroidTvProbeOutcome.RemoteServiceNotAvailable ->
        ConnectionState.Unsupported(device, probe.error.userMessage).also {
          _connectionState.value = it
        }
      is AndroidTvProbeOutcome.ConnectionTimeout ->
        ConnectionState.Error(device, probe.error.userMessage, probe.error).also {
          _connectionState.value = it
        }
      is AndroidTvProbeOutcome.DeviceUnreachable ->
        ConnectionState.Error(device, probe.error.userMessage, probe.error).also {
          _connectionState.value = it
        }
      is AndroidTvProbeOutcome.InvalidAddress ->
        ConnectionState.Error(device, probe.reason).also { _connectionState.value = it }
    }
  }

  private suspend fun handleAuthRejection(device: TvDevice, cause: Throwable): ConnectionState {
    val err =
      NexRemoteError.AuthenticationFailed(
        detail = cause.localizedMessage ?: "TLS authentication rejected by TV",
        cause = cause,
      )
    NexRemoteLogger.e("RemoteSession", err)
    identityManager.revokeCredentials(device.credentialRefId)
    val state =
      ConnectionState.AuthenticationFailed(
        device = device.copy(isPaired = false, credentialRefId = null),
        reason = err.userMessage,
        credentialsInvalidated = true,
      )
    _connectionState.value = state
    return state
  }

  private fun performControlHandshake(input: BufferedInputStream, output: BufferedOutputStream) {
    var configured = false
    var setActiveDone = false
    var started = false

    val deadline = System.currentTimeMillis() + HANDSHAKE_TIMEOUT_MS
    while (!started && System.currentTimeMillis() < deadline) {
      val frame = ProtobufWireCodec.readVarintDelimitedFrame(input)
      when (val msg = AndroidTvProtoMessages.decodeRemoteMessage(frame)) {
        is ParsedRemoteMessage.Configure -> {
          if (!configured) {
            ProtobufWireCodec.writeVarintDelimitedFrame(
              output,
              AndroidTvProtoMessages.encodeRemoteConfigure(
                model = Build.MODEL.ifBlank { "Android" },
                vendor = Build.MANUFACTURER.ifBlank { "Android" },
                packageName = context.packageName,
              ),
            )
            configured = true
          }
        }
        is ParsedRemoteMessage.SetActive -> {
          if (!setActiveDone) {
            ProtobufWireCodec.writeVarintDelimitedFrame(
              output,
              AndroidTvProtoMessages.encodeRemoteSetActive(),
            )
            setActiveDone = true
          }
        }
        is ParsedRemoteMessage.Start -> {
          if (msg.started) {
            started = true
          }
        }
        is ParsedRemoteMessage.PingRequest -> {
          ProtobufWireCodec.writeVarintDelimitedFrame(
            output,
            AndroidTvProtoMessages.encodeRemotePingResponse(msg.val1),
          )
        }
        is ParsedRemoteMessage.ImeKeyInject -> applyImeKeyInject(msg.imeInfo)
        is ParsedRemoteMessage.ImeShowRequest -> applyImeShowRequest(msg.fieldStatus)
        is ParsedRemoteMessage.Error -> {
          throw IOException("TV returned remote handshake error (${msg.value}): ${msg.message}")
        }
        is ParsedRemoteMessage.Unknown -> Unit
      }
    }

    if (!started) {
      throw SocketTimeoutException("TV did not complete RemoteStart control handshake.")
    }
  }

  private fun startReaderLoop(
    device: TvDevice,
    input: BufferedInputStream,
    output: BufferedOutputStream,
  ) {
    readerJob =
      scope.launch {
        try {
          while (isActive) {
            val frame = ProtobufWireCodec.readVarintDelimitedFrame(input)
            when (val msg = AndroidTvProtoMessages.decodeRemoteMessage(frame)) {
              is ParsedRemoteMessage.PingRequest -> {
                writeMutex.withLock {
                  ProtobufWireCodec.writeVarintDelimitedFrame(
                    output,
                    AndroidTvProtoMessages.encodeRemotePingResponse(msg.val1),
                  )
                }
              }
              is ParsedRemoteMessage.ImeKeyInject -> applyImeKeyInject(msg.imeInfo)
              is ParsedRemoteMessage.ImeShowRequest -> applyImeShowRequest(msg.fieldStatus)
              is ParsedRemoteMessage.Start -> {
                if (!msg.started) {
                  NexRemoteLogger.d("RemoteSession", "TV paused active remote input stream")
                }
              }
              is ParsedRemoteMessage.Error -> {
                val err = NexRemoteError.RemoteCommandFailed("TV error ${msg.value}: ${msg.message}")
                NexRemoteLogger.e("RemoteSession", err)
              }
              else -> Unit
            }
          }
        } catch (e: Exception) {
          if (!intentionalDisconnect.get()) {
            NexRemoteLogger.w("RemoteSession", "Control socket closed unexpectedly", e)
            closeSessionInternal(isIntentional = false)
            val err =
              NexRemoteError.RemoteCommandFailed(
                detail = if (e is EOFException) "TV closed the control connection." else e.localizedMessage.orEmpty(),
                cause = e,
              )
            _connectionState.value =
              ConnectionState.Error(
                device = device,
                message = "Disconnected from ${device.name}: ${err.userMessage}",
                error = err,
              )
          }
        }
      }
  }

  private fun applyImeKeyInject(info: AndroidTvProtoMessages.ParsedImeInfo) {
    val prev = _imeInputState.value
    val status = info.fieldStatus
    _imeInputState.value =
      prev.copy(
        isImeSessionReady = true,
        isFieldFocused = status != null || prev.isFieldFocused,
        imeCounter = info.imeCounter,
        fieldCounter = status?.counterField ?: prev.fieldCounter,
        currentText = status?.value ?: prev.currentText,
        selectionStart = status?.start ?: prev.selectionStart,
        selectionEnd = status?.end ?: prev.selectionEnd,
        activeAppPackage = info.appPackage ?: prev.activeAppPackage,
        fieldLabel = status?.label ?: prev.fieldLabel,
      )
  }

  private fun applyImeShowRequest(status: AndroidTvProtoMessages.ParsedImeFieldStatus) {
    val prev = _imeInputState.value
    _imeInputState.value =
      prev.copy(
        isImeSessionReady = true,
        isFieldFocused = true,
        fieldCounter = status.counterField,
        currentText = status.value,
        selectionStart = status.start,
        selectionEnd = status.end,
        fieldLabel = status.label ?: prev.fieldLabel,
      )
  }

  suspend fun disconnect() {
    withContext(dispatchers.io) {
      connectionMutex.withLock {
        closeSessionInternal(isIntentional = true)
        _imeInputState.value = ImeInputState()
        _connectionState.value = ConnectionState.Disconnected
      }
    }
  }

  suspend fun sendCommand(command: RemoteCommand): CommandResult =
    withContext(dispatchers.io) {
      if (_connectionState.value !is ConnectionState.Connected) {
        return@withContext CommandResult.NotConnected
      }
      if (command.requiredCapability !in supportedCapabilities) {
        return@withContext CommandResult.Unsupported(
          command = command,
          reason = "${command.requiredCapability.label} is not supported by Android TV Remote v2.",
        )
      }

      when (command) {
        is RemoteCommand.KeyPress -> {
          val keyCode =
            AndroidTvKeyCodeMapper.toAndroidKeyCode(command.key)
              ?: return@withContext CommandResult.Unsupported(
                command = command,
                reason = "${command.key.displayName} has no Android TV key mapping.",
              )
          val direction = AndroidTvKeyCodeMapper.toRemoteDirection(command.action)
          sendRemoteFrame(AndroidTvProtoMessages.encodeRemoteKeyInject(keyCode, direction))
        }
        is RemoteCommand.TextInput -> sendText(command.text)
        RemoteCommand.ClearText -> clearFocusedTextField()
        is RemoteCommand.TouchpadSwipe,
        RemoteCommand.TouchpadTap,
        is RemoteCommand.Scroll,
        is RemoteCommand.SecondaryDisplayCommand ->
          CommandResult.Unsupported(
            command = command,
            reason = "${command.requiredCapability.label} is unavailable on Android TV Remote v2; use D-Pad.",
          )
      }
    }

  suspend fun sendText(text: String): CommandResult =
    withContext(dispatchers.io) {
      if (_connectionState.value !is ConnectionState.Connected) {
        return@withContext CommandResult.NotConnected
      }
      if (text.isEmpty()) return@withContext CommandResult.Success

      val ime = _imeInputState.value
      if (!ime.isImeSessionReady) {
        val err =
          NexRemoteError.TextInputUnsupported(
            "Android TV IME channel is not ready yet. Reopen a text box on the TV."
          )
        return@withContext CommandResult.Failed(err.userMessage)
      }

      val nextFieldCounter = ime.fieldCounter + 1
      val insertAt = ime.selectionEnd.coerceIn(0, ime.currentText.length)
      val start = ime.selectionStart.coerceIn(0, insertAt)
      val payload =
        AndroidTvProtoMessages.encodeRemoteImeBatchEdit(
          imeCounter = ime.imeCounter,
          fieldCounter = nextFieldCounter,
          insertCount = 1,
          start = start,
          end = insertAt,
          value = text,
        )

      val result = sendRemoteFrame(payload)
      if (result == CommandResult.Success) {
        val updatedText =
          buildString {
            append(ime.currentText.substring(0, start))
            append(text)
            append(ime.currentText.substring(insertAt))
          }
        val newCursor = start + text.length
        _imeInputState.value =
          ime.copy(
            fieldCounter = nextFieldCounter,
            currentText = updatedText,
            selectionStart = newCursor,
            selectionEnd = newCursor,
          )
      }
      result
    }

  private suspend fun clearFocusedTextField(): CommandResult {
    val ime = _imeInputState.value
    if (!ime.isImeSessionReady) {
      return CommandResult.Failed(
        "Focus a text field on your TV screen before clearing text."
      )
    }
    if (ime.currentText.isEmpty()) {
      return sendRemoteFrame(
        AndroidTvProtoMessages.encodeRemoteKeyInject(
          AndroidTvKeyCodeMapper.toAndroidKeyCode(RemoteKey.BACKSPACE) ?: 67,
          AndroidTvProtoMessages.DIRECTION_SHORT,
        )
      )
    }
    val nextFieldCounter = ime.fieldCounter + 1
    val payload =
      AndroidTvProtoMessages.encodeRemoteImeBatchEdit(
        imeCounter = ime.imeCounter,
        fieldCounter = nextFieldCounter,
        insertCount = 0,
        start = 0,
        end = ime.currentText.length,
        value = "",
      )
    val result = sendRemoteFrame(payload)
    if (result == CommandResult.Success) {
      _imeInputState.value =
        ime.copy(
          fieldCounter = nextFieldCounter,
          currentText = "",
          selectionStart = 0,
          selectionEnd = 0,
        )
    }
    return result
  }

  private suspend fun sendRemoteFrame(payload: ByteArray): CommandResult {
    val output = activeOutput ?: return CommandResult.NotConnected
    val socket = activeSocket
    if (socket == null || socket.isClosed) {
      return CommandResult.NotConnected
    }
    return try {
      writeMutex.withLock {
        ProtobufWireCodec.writeVarintDelimitedFrame(output, payload)
      }
      CommandResult.Success
    } catch (e: Exception) {
      val err = NexRemoteError.RemoteCommandFailed(e.localizedMessage ?: "Write failed", e)
      NexRemoteLogger.e("RemoteSession", err)
      CommandResult.Failed(err.userMessage, e)
    }
  }

  private fun closeSessionInternal(isIntentional: Boolean) {
    intentionalDisconnect.set(isIntentional)
    readerJob?.cancel()
    readerJob = null
    runCatching { activeInput?.close() }
    runCatching { activeOutput?.close() }
    runCatching { activeSocket?.close() }
    activeInput = null
    activeOutput = null
    activeSocket = null
    currentDevice = null
  }
}
