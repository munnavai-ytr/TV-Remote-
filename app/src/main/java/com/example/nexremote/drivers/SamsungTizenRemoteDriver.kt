package com.example.nexremote.drivers

import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.common.NetworkInputValidator
import com.example.nexremote.core.common.NexRemoteError
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.domain.driver.TvPairingDriver
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.drivers.samsung.SamsungCredentialBundle
import com.example.nexremote.drivers.samsung.SamsungKeyCodeMapper
import com.example.nexremote.drivers.samsung.SamsungNetworkTransport
import com.example.nexremote.drivers.samsung.SamsungProbeOutcome
import com.example.nexremote.drivers.samsung.SamsungProtocolCodec
import com.example.nexremote.drivers.samsung.SamsungTizenDeviceProbe
import com.example.nexremote.drivers.samsung.SamsungTvDeviceInfo
import com.example.nexremote.drivers.samsung.SamsungWsConnectRequest
import com.example.nexremote.drivers.samsung.SamsungWsConnection
import com.example.nexremote.drivers.samsung.SamsungWsEvent
import com.example.nexremote.drivers.samsung.SamsungWsListener
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Singleton
class SamsungTizenRemoteDriver @Inject constructor(
  private val transport: SamsungNetworkTransport,
  private val deviceProbe: SamsungTizenDeviceProbe,
  private val credentialRepository: CredentialRepository,
  private val dispatchers: DispatcherProvider,
) : TvRemoteDriver {
  companion object {
    private const val PAIRING_APPROVAL_TIMEOUT_MS = 35_000L
    private const val CONTROL_HANDSHAKE_TIMEOUT_MS = 8_000L
  }

  private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
  private val json = Json { ignoreUnknownKeys = true }
  private val sessionMutex = Mutex()
  private val pairingMutex = Mutex()

  override val protocol: ProtocolType = ProtocolType.SAMSUNG_TIZEN_WS

  override val supportedDeviceTypes: Set<DeviceType> = setOf(DeviceType.SAMSUNG_SMART_TV)

  @Volatile private var lastProbedInfo: SamsungTvDeviceInfo? = null
  @Volatile private var imeUnicodeVerified: Boolean = false

  override val supportedCapabilities: Set<DeviceCapability>
    get() = buildSet {
      add(DeviceCapability.DPAD_NAVIGATION)
      add(DeviceCapability.VOLUME_CONTROL)
      add(DeviceCapability.POWER_CONTROL)
      add(DeviceCapability.MEDIA_PLAYBACK)
      add(DeviceCapability.TEXT_INPUT)
      if (lastProbedInfo?.supportsPointer == true) {
        add(DeviceCapability.TOUCHPAD_POINTER)
      }
      if (imeUnicodeVerified) {
        add(DeviceCapability.UNICODE_TEXT_INPUT)
      }
    }

  override val isProtocolImplemented: Boolean = true

  private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
  override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

  private val _imeInputState = MutableStateFlow(ImeInputState())
  override val imeInputState: StateFlow<ImeInputState> = _imeInputState.asStateFlow()

  private val _pairingState = MutableStateFlow<PairingState>(PairingState.Idle)

  private var activePairingWs: SamsungWsConnection? = null
  private var pairingTimeoutJob: Job? = null

  private var activeControlWs: SamsungWsConnection? = null
  private var currentDevice: TvDevice? = null
  private val intentionalDisconnect = AtomicBoolean(false)

  override val pairingDriver: TvPairingDriver =
    object : TvPairingDriver {
      override val protocol: ProtocolType = ProtocolType.SAMSUNG_TIZEN_WS
      override val pairingState: StateFlow<PairingState> = _pairingState.asStateFlow()

      override suspend fun startPairing(device: TvDevice) {
        withContext(dispatchers.io) {
          pairingMutex.withLock {
            closePairingResourcesLocked()
            _pairingState.value = PairingState.DeviceFound(device)

            val host = device.ipAddress?.trim()
            if (host.isNullOrBlank() || !NetworkInputValidator.isValidHost(host)) {
              _pairingState.value =
                PairingState.Failed(
                  device = device,
                  reason = "Missing or invalid IP address for Samsung Smart TV.",
                  recoverable = true,
                )
              return@withLock
            }

            _pairingState.value = PairingState.Authenticating(device)
            val probe = deviceProbe.probeHost(host, device.port)
            when (probe) {
              is SamsungProbeOutcome.InvalidAddress -> {
                _pairingState.value = PairingState.Failed(device, probe.reason, recoverable = true)
                return@withLock
              }
              is SamsungProbeOutcome.ConnectionTimeout -> {
                _pairingState.value = PairingState.RetryRequired(device, probe.error.userMessage)
                return@withLock
              }
              is SamsungProbeOutcome.DeviceUnreachable -> {
                _pairingState.value = PairingState.RetryRequired(device, probe.error.userMessage)
                return@withLock
              }
              is SamsungProbeOutcome.TvInStandby -> {
                val standbyErr =
                  NexRemoteError.DeviceInStandby(probe.info.name.ifBlank { device.name })
                _pairingState.value = PairingState.RetryRequired(device, standbyErr.userMessage)
                return@withLock
              }
              is SamsungProbeOutcome.UnsupportedModel -> {
                _pairingState.value =
                  PairingState.Failed(device, probe.reason, recoverable = false)
                return@withLock
              }
              is SamsungProbeOutcome.Compatible -> {
                lastProbedInfo = probe.info
                val resolvedDevice =
                  device.copy(
                    name = probe.info.name.ifBlank { device.name },
                    port = probe.port,
                  )
                launchPairingWebSocketLocked(resolvedDevice, probe)
              }
            }
          }
        }
      }

      override suspend fun submitPin(pin: String) {
        val current = (_pairingState.value as? PairingState.PinRequired)?.device ?: return
        _pairingState.value =
          PairingState.Failed(
            device = current,
            reason = "Samsung Tizen uses an on-screen 'Allow' popup on the TV instead of a PIN.",
            recoverable = true,
          )
      }

      override suspend fun confirmTvApproval() {
        val current = _pairingState.value
        if (current is PairingState.WaitingForTvApproval) {
          // Never simulate pairing completion; wait for real ms.channel.connect from TV.
          if (activePairingWs == null) {
            _pairingState.value =
              PairingState.RetryRequired(
                device = current.device,
                reason =
                  "Pairing channel closed before the TV sent ms.channel.connect. Tap Retry Handshake.",
              )
          }
        }
      }

      override suspend fun cancelPairing() {
        withContext(dispatchers.io) {
          pairingMutex.withLock {
            closePairingResourcesLocked()
            _pairingState.value = PairingState.Idle
          }
        }
      }
    }

  private fun launchPairingWebSocketLocked(
    device: TvDevice,
    probe: SamsungProbeOutcome.Compatible,
  ) {
    val host = probe.host
    val schemeLabel = if (probe.useTls) "WSS" else "WS"
    val instructions =
      "Accept the 'Allow NexRemote' prompt on your Samsung TV (${probe.info.modelName.ifBlank { "Tizen" }}) via $schemeLabel port ${probe.port}. Pairing finishes automatically after TV approval."

    _pairingState.value = PairingState.WaitingForTvApproval(device, instructions)

    val pairingCompleted = AtomicBoolean(false)
    var capturedSha256: String? = null

    val ws =
      transport.openWebSocket(
        request =
          SamsungWsConnectRequest(
            host = host,
            port = probe.port,
            useTls = probe.useTls,
            token = null,
            expectedCertSha256 = null,
          ),
        listener =
          object : SamsungWsListener {
            override fun onOpened(capturedCertSha256: String?) {
              capturedSha256 = capturedCertSha256
              NexRemoteLogger.d(
                "SamsungPair",
                "Pairing WebSocket opened to $host:${probe.port} (tls=${probe.useTls})",
              )
            }

            override fun onTextMessage(text: String) {
              when (val event = SamsungProtocolCodec.parseWebSocketEvent(text)) {
                is SamsungWsEvent.ChannelConnect -> {
                  if (probe.tokenAuthRequired && event.token.isNullOrBlank()) {
                    if (pairingCompleted.compareAndSet(false, true)) {
                      closePairingAsync()
                      _pairingState.value =
                        PairingState.Failed(
                          device = device,
                          reason =
                            "Samsung TV connected without returning a pairing token. Check External Device Manager permissions on your TV and retry.",
                          recoverable = true,
                        )
                    }
                    return
                  }

                  if (pairingCompleted.compareAndSet(false, true)) {
                    scope.launch {
                      val refId = "cred_${device.id}"
                      val bundle =
                        SamsungCredentialBundle(
                          deviceId = device.id,
                          token = event.token,
                          tokenAuthRequired = probe.tokenAuthRequired,
                          port = probe.port,
                          useTls = probe.useTls,
                          serverCertSha256 = capturedSha256,
                          modelName = probe.info.modelName,
                          wifiMac = probe.info.wifiMac,
                          pairedAtEpochMs = System.currentTimeMillis(),
                        )
                      val saved =
                        credentialRepository.storeSecret(refId, json.encodeToString(bundle))
                      closePairingAsync()
                      if (saved.isFailure) {
                        _pairingState.value =
                          PairingState.Failed(
                            device = device,
                            reason = "Failed to encrypt Samsung pairing token in Android Keystore.",
                            recoverable = true,
                          )
                      } else {
                        val pairedDevice =
                          device.copy(
                            port = probe.port,
                            isPaired = true,
                            credentialRefId = refId,
                            capabilities = supportedCapabilities,
                          )
                        _pairingState.value = PairingState.Connected(pairedDevice)
                      }
                    }
                  }
                }
                is SamsungWsEvent.Unauthorized -> {
                  if (pairingCompleted.compareAndSet(false, true)) {
                    closePairingAsync()
                    _pairingState.value =
                      PairingState.Failed(
                        device = device,
                        reason =
                          "Pairing was denied on the Samsung TV screen. Select 'Allow' when prompted.",
                        recoverable = true,
                      )
                  }
                }
                is SamsungWsEvent.TimedOut -> {
                  if (pairingCompleted.compareAndSet(false, true)) {
                    closePairingAsync()
                    _pairingState.value =
                      PairingState.RetryRequired(
                        device = device,
                        reason = event.reason,
                      )
                  }
                }
                is SamsungWsEvent.ProtocolError -> {
                  if (pairingCompleted.compareAndSet(false, true)) {
                    closePairingAsync()
                    _pairingState.value =
                      PairingState.Failed(device = device, reason = event.message, recoverable = true)
                  }
                }
                else -> Unit
              }
            }

            override fun onClosed(code: Int, reason: String) {
              if (pairingCompleted.compareAndSet(false, true)) {
                pairingTimeoutJob?.cancel()
                activePairingWs = null
                _pairingState.value =
                  PairingState.RetryRequired(
                    device = device,
                    reason = "Samsung TV closed pairing channel before approval completed.",
                  )
              }
            }

            override fun onFailure(throwable: Throwable, httpCode: Int?) {
              if (pairingCompleted.compareAndSet(false, true)) {
                pairingTimeoutJob?.cancel()
                activePairingWs = null
                val reason =
                  when (throwable) {
                    is SSLHandshakeException,
                    is SSLException ->
                      "TLS handshake failed on Samsung TV port ${probe.port}: ${throwable.localizedMessage ?: "certificate rejected"}."
                    is SocketTimeoutException ->
                      "Connection timed out waiting for Samsung TV at $host:${probe.port}."
                    else ->
                      "Unable to complete pairing with Samsung TV at $host:${probe.port}: ${throwable.localizedMessage ?: "connection error"}."
                  }
                _pairingState.value = PairingState.Failed(device, reason, recoverable = true)
              }
            }
          },
      )

    activePairingWs = ws
    pairingTimeoutJob =
      scope.launch {
        delay(PAIRING_APPROVAL_TIMEOUT_MS)
        if (pairingCompleted.compareAndSet(false, true)) {
          ws.close(1000, "Pairing approval timeout")
          activePairingWs = null
          _pairingState.value =
            PairingState.RetryRequired(
              device = device,
              reason =
                "Timed out waiting for 'Allow' on the Samsung TV screen. Ensure the TV popup is visible and try again.",
            )
        }
      }
  }

  private fun closePairingAsync() {
    pairingTimeoutJob?.cancel()
    pairingTimeoutJob = null
    activePairingWs?.close(1000, "Pairing finished")
    activePairingWs = null
  }

  private fun closePairingResourcesLocked() {
    pairingTimeoutJob?.cancel()
    pairingTimeoutJob = null
    activePairingWs?.cancel()
    activePairingWs = null
  }

  override fun capabilityMatrix(): List<CapabilityStatus> {
    val activeCaps = supportedCapabilities
    return DeviceCapability.entries.map { cap ->
      val supported = cap in activeCaps
      val note =
        when (cap) {
          DeviceCapability.DPAD_NAVIGATION,
          DeviceCapability.VOLUME_CONTROL,
          DeviceCapability.POWER_CONTROL,
          DeviceCapability.MEDIA_PLAYBACK ->
            "Supported via Samsung Tizen ms.remote.control WebSocket"
          DeviceCapability.TEXT_INPUT ->
            "Supported via SendInputString when an input box is open on the TV (ASCII reliable)"
          DeviceCapability.UNICODE_TEXT_INPUT ->
            if (supported) {
              "TV firmware signaled Unicode IME support"
            } else {
              "Unverified on Samsung Tizen firmware; Bengali / non-ASCII input depends on active TV IME"
            }
          DeviceCapability.TOUCHPAD_POINTER ->
            if (supported) {
              "Pointer support advertised by Samsung TV metadata"
            } else {
              "Not advertised by this Samsung TV model; use D-Pad controls"
            }
          else -> "Not supported by Samsung Tizen WebSocket driver"
        }
      CapabilityStatus(capability = cap, isSupported = supported, note = note)
    }
  }

  override suspend fun connect(device: TvDevice): ConnectionState =
    withContext(dispatchers.io) {
      sessionMutex.withLock {
        closeControlInternalLocked(isIntentional = true)
        intentionalDisconnect.set(false)
        imeUnicodeVerified = false
        _imeInputState.value = ImeInputState()
        _connectionState.value = ConnectionState.Connecting(device)

        val host = device.ipAddress?.trim()
        if (host.isNullOrBlank() || !NetworkInputValidator.isValidHost(host)) {
          val err = NexRemoteError.DeviceNotFound(host.orEmpty())
          return@withLock ConnectionState.Error(device, err.userMessage, err).also {
            _connectionState.value = it
          }
        }

        if (!device.isPaired || device.credentialRefId.isNullOrBlank()) {
          return@withLock handleUnpairedConnect(device, host)
        }

        val rawSecretResult = credentialRepository.getSecret(device.credentialRefId)
        val rawSecret =
          rawSecretResult.getOrElse { err ->
            val authErr = NexRemoteError.CredentialsCorrupted(device.id, err)
            NexRemoteLogger.e("SamsungSession", authErr)
            return@withLock ConnectionState.AuthenticationFailed(
              device = device.copy(isPaired = false, credentialRefId = null),
              reason = authErr.userMessage,
              credentialsInvalidated = true,
            ).also { _connectionState.value = it }
          }

        if (rawSecret.isNullOrBlank()) {
          val missingErr = NexRemoteError.CredentialsMissing(device.id)
          return@withLock ConnectionState.AuthenticationFailed(
            device = device.copy(isPaired = false, credentialRefId = null),
            reason = missingErr.userMessage,
            credentialsInvalidated = true,
          ).also { _connectionState.value = it }
        }

        val bundle =
          runCatching { json.decodeFromString<SamsungCredentialBundle>(rawSecret) }.getOrElse { err ->
            val corruptErr = NexRemoteError.CredentialsCorrupted(device.id, err)
            NexRemoteLogger.e("SamsungSession", corruptErr)
            credentialRepository.deleteSecret(device.credentialRefId)
            return@withLock ConnectionState.AuthenticationFailed(
              device = device.copy(isPaired = false, credentialRefId = null),
              reason = corruptErr.userMessage,
              credentialsInvalidated = true,
            ).also { _connectionState.value = it }
          }

        if (bundle.tokenAuthRequired && bundle.token.isNullOrBlank()) {
          credentialRepository.deleteSecret(device.credentialRefId)
          return@withLock ConnectionState.AuthenticationFailed(
            device = device.copy(isPaired = false, credentialRefId = null),
            reason = "Saved Samsung pairing token is missing or invalid. Please pair again.",
            credentialsInvalidated = true,
          ).also { _connectionState.value = it }
        }

        // Probe metadata lightly to surface standby / model mismatch cleanly if reachable
        val probe = deviceProbe.probeHost(host, bundle.port)
        when (probe) {
          is SamsungProbeOutcome.TvInStandby -> {
            val standbyErr = NexRemoteError.DeviceInStandby(probe.info.name.ifBlank { device.name })
            return@withLock ConnectionState.Error(device, standbyErr.userMessage, standbyErr).also {
              _connectionState.value = it
            }
          }
          is SamsungProbeOutcome.UnsupportedModel -> {
            return@withLock ConnectionState.Unsupported(device, probe.reason).also {
              _connectionState.value = it
            }
          }
          is SamsungProbeOutcome.Compatible -> lastProbedInfo = probe.info
          else -> Unit // Proceed to WebSocket attempt in case HTTP /api/v2/ was transiently blocked
        }

        val handshakeResult = CompletableDeferred<ConnectionState>()
        val startNs = System.nanoTime()
        var currentBundle = bundle

        val ws =
          transport.openWebSocket(
            request =
              SamsungWsConnectRequest(
                host = host,
                port = bundle.port,
                useTls = bundle.useTls,
                token = bundle.token,
                expectedCertSha256 = bundle.serverCertSha256,
              ),
            listener =
              object : SamsungWsListener {
                override fun onOpened(capturedCertSha256: String?) {
                  NexRemoteLogger.d(
                    "SamsungSession",
                    "WebSocket opened to ${device.name} ($host:${bundle.port})",
                  )
                }

                override fun onTextMessage(text: String) {
                  when (val event = SamsungProtocolCodec.parseWebSocketEvent(text)) {
                    is SamsungWsEvent.ChannelConnect -> {
                      val refreshedToken = event.token
                      if (!refreshedToken.isNullOrBlank() && refreshedToken != currentBundle.token) {
                        val updated = currentBundle.copy(token = refreshedToken)
                        currentBundle = updated
                        scope.launch {
                          device.credentialRefId?.let { ref ->
                            credentialRepository.storeSecret(ref, json.encodeToString(updated))
                          }
                        }
                      }
                      if (!handshakeResult.isCompleted) {
                        val latencyMs = (System.nanoTime() - startNs) / 1_000_000L
                        val connectedState =
                          ConnectionState.Connected(
                            device = device.copy(isConnected = true, port = bundle.port),
                            activeCapabilities = supportedCapabilities,
                            latencyMs = latencyMs,
                          )
                        currentDevice = device
                        _connectionState.value = connectedState
                        handshakeResult.complete(connectedState)
                      }
                    }
                    is SamsungWsEvent.Unauthorized -> {
                      scope.launch {
                        credentialRepository.deleteSecret(device.credentialRefId)
                      }
                      val authState =
                        ConnectionState.AuthenticationFailed(
                          device = device.copy(isPaired = false, credentialRefId = null),
                          reason =
                            "Samsung TV rejected or revoked the saved pairing token. Please pair again.",
                          credentialsInvalidated = true,
                        )
                      closeControlAsync(isIntentional = true)
                      _connectionState.value = authState
                      if (!handshakeResult.isCompleted) {
                        handshakeResult.complete(authState)
                      }
                    }
                    is SamsungWsEvent.TimedOut -> {
                      if (!handshakeResult.isCompleted) {
                        closeControlAsync(isIntentional = true)
                        val err = NexRemoteError.ConnectionTimeout(host, bundle.port)
                        val errState = ConnectionState.Error(device, event.reason, err)
                        _connectionState.value = errState
                        handshakeResult.complete(errState)
                      }
                    }
                    is SamsungWsEvent.ImeStarted -> {
                      imeUnicodeVerified = event.supportsUnicode
                      _imeInputState.value =
                        _imeInputState.value.copy(
                          isImeSessionReady = true,
                          isFieldFocused = true,
                          fieldLabel = if (event.supportsUnicode) "Samsung Unicode IME" else "Samsung IME",
                        )
                    }
                    SamsungWsEvent.ImeEnded -> {
                      _imeInputState.value = _imeInputState.value.copy(isFieldFocused = false)
                    }
                    is SamsungWsEvent.ClientDisconnected -> {
                      if (!intentionalDisconnect.get()) {
                        closeControlAsync(isIntentional = false)
                        val errState =
                          ConnectionState.Error(
                            device = device,
                            message = event.reason,
                            error = NexRemoteError.RemoteCommandFailed(event.reason),
                          )
                        _connectionState.value = errState
                        if (!handshakeResult.isCompleted) {
                          handshakeResult.complete(errState)
                        }
                      }
                    }
                    is SamsungWsEvent.ProtocolError -> {
                      NexRemoteLogger.w("SamsungSession", "TV channel error: ${event.message}")
                    }
                    is SamsungWsEvent.Ignored -> Unit
                  }
                }

                override fun onClosed(code: Int, reason: String) {
                  if (!intentionalDisconnect.get()) {
                    activeControlWs = null
                    val err = NexRemoteError.RemoteCommandFailed("Samsung TV closed connection ($code)")
                    val errState =
                      ConnectionState.Error(
                        device = device,
                        message = "Disconnected from ${device.name}.",
                        error = err,
                      )
                    _connectionState.value = errState
                    if (!handshakeResult.isCompleted) {
                      handshakeResult.complete(errState)
                    }
                  }
                }

                override fun onFailure(throwable: Throwable, httpCode: Int?) {
                  if (intentionalDisconnect.get()) return
                  activeControlWs = null
                  val nextState = mapFailureToConnectionState(device, host, bundle.port, throwable, httpCode)
                  if (nextState is ConnectionState.AuthenticationFailed &&
                    nextState.credentialsInvalidated
                  ) {
                    scope.launch { credentialRepository.deleteSecret(device.credentialRefId) }
                  }
                  _connectionState.value = nextState
                  if (!handshakeResult.isCompleted) {
                    handshakeResult.complete(nextState)
                  }
                }
              },
          )

        activeControlWs = ws
        val result =
          withTimeoutOrNull(CONTROL_HANDSHAKE_TIMEOUT_MS) { handshakeResult.await() }
            ?: run {
              closeControlInternalLocked(isIntentional = true)
              val timeoutErr = NexRemoteError.ConnectionTimeout(host, bundle.port)
              ConnectionState.Error(
                device = device,
                message = "Timed out waiting for Samsung TV channel confirmation.",
                error = timeoutErr,
              ).also { _connectionState.value = it }
            }
        result
      }
    }

  private suspend fun handleUnpairedConnect(device: TvDevice, host: String): ConnectionState {
    return when (val probe = deviceProbe.probeHost(host, device.port)) {
      is SamsungProbeOutcome.Compatible -> {
        lastProbedInfo = probe.info
        ConnectionState.PairingRequired(
          device = device.copy(port = probe.port),
          pairingState =
            PairingState.PairingRequired(
              device = device.copy(port = probe.port),
              methodDescription =
                "Samsung Tizen TV verified at $host:${probe.port}. Accept the on-screen 'Allow NexRemote' prompt to pair.",
              requiresPinEntry = false,
            ),
        ).also { _connectionState.value = it }
      }
      is SamsungProbeOutcome.TvInStandby -> {
        val err = NexRemoteError.DeviceInStandby(probe.info.name.ifBlank { device.name })
        ConnectionState.Error(device, err.userMessage, err).also { _connectionState.value = it }
      }
      is SamsungProbeOutcome.UnsupportedModel ->
        ConnectionState.Unsupported(device, probe.reason).also { _connectionState.value = it }
      is SamsungProbeOutcome.ConnectionTimeout ->
        ConnectionState.Error(device, probe.error.userMessage, probe.error).also {
          _connectionState.value = it
        }
      is SamsungProbeOutcome.DeviceUnreachable ->
        ConnectionState.Error(device, probe.error.userMessage, probe.error).also {
          _connectionState.value = it
        }
      is SamsungProbeOutcome.InvalidAddress ->
        ConnectionState.Error(device, probe.reason).also { _connectionState.value = it }
    }
  }

  private fun mapFailureToConnectionState(
    device: TvDevice,
    host: String,
    port: Int,
    throwable: Throwable,
    httpCode: Int?,
  ): ConnectionState {
    if (httpCode == 401 || httpCode == 403) {
      return ConnectionState.AuthenticationFailed(
        device = device.copy(isPaired = false, credentialRefId = null),
        reason = "Samsung TV rejected authorization (HTTP $httpCode). Please pair again.",
        credentialsInvalidated = true,
      )
    }
    return when (throwable) {
      is SSLHandshakeException -> {
        val certMismatch =
          throwable.cause is CertificateException ||
            throwable.message?.contains("fingerprint", ignoreCase = true) == true
        if (certMismatch) {
          ConnectionState.AuthenticationFailed(
            device = device.copy(isPaired = false, credentialRefId = null),
            reason =
              "Samsung TV TLS certificate changed or did not match paired fingerprint. Please re-pair.",
            credentialsInvalidated = true,
          )
        } else {
          val err = NexRemoteError.TlsHandshakeFailed(throwable.localizedMessage ?: "TLS error", throwable)
          ConnectionState.Error(device, err.userMessage, err)
        }
      }
      is SSLException -> {
        val err = NexRemoteError.TlsHandshakeFailed(throwable.localizedMessage ?: "TLS error", throwable)
        ConnectionState.Error(device, err.userMessage, err)
      }
      is SocketTimeoutException -> {
        val err = NexRemoteError.ConnectionTimeout(host, port, throwable)
        ConnectionState.Error(device, err.userMessage, err)
      }
      is ConnectException -> {
        val err = NexRemoteError.DeviceNotFound("$host:$port")
        ConnectionState.Error(device, err.userMessage, err)
      }
      else -> {
        val err =
          NexRemoteError.RemoteCommandFailed(
            throwable.localizedMessage ?: "Samsung TV connection error",
            throwable,
          )
        ConnectionState.Error(device, err.userMessage, err)
      }
    }
  }

  override suspend fun disconnect() {
    withContext(dispatchers.io) {
      sessionMutex.withLock {
        closeControlInternalLocked(isIntentional = true)
        imeUnicodeVerified = false
        _imeInputState.value = ImeInputState()
        _connectionState.value = ConnectionState.Disconnected
      }
    }
  }

  override suspend fun sendCommand(command: RemoteCommand): CommandResult =
    withContext(dispatchers.io) {
      if (_connectionState.value !is ConnectionState.Connected) {
        return@withContext CommandResult.NotConnected
      }

      when (command) {
        is RemoteCommand.KeyPress -> {
          val samsungKey =
            SamsungKeyCodeMapper.toSamsungKeyCode(command.key)
              ?: return@withContext CommandResult.Unsupported(
                command = command,
                reason =
                  "${command.key.displayName} is not supported as a standalone Samsung Tizen remote key.",
              )
          val cmdAction = SamsungKeyCodeMapper.toCmdAction(command.action)
          sendWsPayload(SamsungProtocolCodec.encodeRemoteKeyCommand(samsungKey, cmdAction))
        }
        is RemoteCommand.TextInput -> sendText(command.text)
        RemoteCommand.ClearText ->
          CommandResult.Unsupported(
            command = command,
            reason = "Samsung Tizen remote protocol does not support clearing arbitrary TV text fields.",
          )
        is RemoteCommand.SecondaryDisplayCommand ->
          CommandResult.Unsupported(
            command = command,
            reason = "Secondary display commands apply only to composite Walton + Android Box setups.",
          )
        is RemoteCommand.TouchpadSwipe,
        RemoteCommand.TouchpadTap,
        is RemoteCommand.Scroll ->
          CommandResult.Unsupported(
            command = command,
            reason =
              "${command.requiredCapability.label} is not supported on standard Samsung Tizen WebSocket controls; use D-Pad.",
          )
      }
    }

  override suspend fun sendText(text: String): CommandResult =
    withContext(dispatchers.io) {
      if (_connectionState.value !is ConnectionState.Connected) {
        return@withContext CommandResult.NotConnected
      }
      if (text.isEmpty()) return@withContext CommandResult.Success

      val isAscii = SamsungProtocolCodec.isAsciiPrintableOrWhitespace(text)
      if (!isAscii && !imeUnicodeVerified) {
        return@withContext CommandResult.Unsupported(
          command = RemoteCommand.TextInput(text),
          reason =
            "Unicode / Bengali text input is unverified on this Samsung Tizen TV model. Use ASCII text or the TV on-screen keyboard.",
        )
      }

      sendWsPayload(SamsungProtocolCodec.encodeInputStringCommand(text))
    }

  private fun sendWsPayload(payload: String): CommandResult {
    val ws = activeControlWs ?: return CommandResult.NotConnected
    val sent = runCatching { ws.sendText(payload) }.getOrDefault(false)
    return if (sent) {
      CommandResult.Success
    } else {
      CommandResult.Failed("Failed to queue command over Samsung Tizen WebSocket.")
    }
  }

  private fun closeControlAsync(isIntentional: Boolean) {
    intentionalDisconnect.set(isIntentional)
    activeControlWs?.close(1000, "Session ended")
    activeControlWs = null
    currentDevice = null
  }

  private fun closeControlInternalLocked(isIntentional: Boolean) {
    intentionalDisconnect.set(isIntentional)
    activeControlWs?.close(1000, "Client disconnect")
    activeControlWs = null
    currentDevice = null
  }
}
