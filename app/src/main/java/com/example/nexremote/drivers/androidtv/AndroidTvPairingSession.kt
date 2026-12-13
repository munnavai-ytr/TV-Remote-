package com.example.nexremote.drivers.androidtv

import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.common.NetworkInputValidator
import com.example.nexremote.core.common.NexRemoteError
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.drivers.androidtv.protocol.AndroidTvProtoMessages
import com.example.nexremote.drivers.androidtv.protocol.ProtobufWireCodec
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import com.example.nexremote.drivers.androidtv.security.PoloCryptoHelper
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Executes the real Android TV Remote Protocol v2 pairing handshake on TLS port 6467
 * using Protobuf wire messages and Polo SHA-256 secret verification.
 */
@Singleton
class AndroidTvPairingSession @Inject constructor(
  private val dispatchers: DispatcherProvider,
  private val identityManager: AndroidTvClientIdentityManager,
  private val protocolProbe: AndroidTvProtocolProbe,
) {
  companion object {
    const val PAIRING_PORT = 6467
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val HANDSHAKE_READ_TIMEOUT_MS = 8_000
    private const val PIN_WAIT_READ_TIMEOUT_MS = 90_000
  }

  private val sessionMutex = Mutex()

  private val _pairingState = MutableStateFlow<PairingState>(PairingState.Idle)
  val pairingState: StateFlow<PairingState> = _pairingState.asStateFlow()

  private var activeSocket: SSLSocket? = null
  private var activeInput: BufferedInputStream? = null
  private var activeOutput: BufferedOutputStream? = null
  private var activeClientCert: X509Certificate? = null
  private var activeServerCert: X509Certificate? = null
  private var activeDevice: TvDevice? = null

  suspend fun startPairing(device: TvDevice) {
    withContext(dispatchers.io) {
      sessionMutex.withLock {
        closeSocketQuietly()
        _pairingState.value = PairingState.DeviceFound(device)

        val host = device.ipAddress?.trim()
        if (host.isNullOrBlank() || !NetworkInputValidator.isValidHost(host)) {
          val err = NexRemoteError.DeviceNotFound(host.orEmpty())
          NexRemoteLogger.e("Pairing", err)
          _pairingState.value = PairingState.Failed(device, err.userMessage, recoverable = true)
          return@withLock
        }

        // Verify actual Android TV Remote v2 support before opening full pairing flow
        when (val probe = protocolProbe.probeHost(host, device.port)) {
          is AndroidTvProbeOutcome.InvalidAddress -> {
            _pairingState.value = PairingState.Failed(device, probe.reason, recoverable = false)
            return@withLock
          }
          is AndroidTvProbeOutcome.UnsupportedDevice -> {
            _pairingState.value =
              PairingState.Failed(device, probe.error.userMessage, recoverable = false)
            return@withLock
          }
          is AndroidTvProbeOutcome.RemoteServiceNotAvailable -> {
            _pairingState.value =
              PairingState.RetryRequired(device, probe.error.userMessage)
            return@withLock
          }
          is AndroidTvProbeOutcome.ConnectionTimeout -> {
            _pairingState.value =
              PairingState.RetryRequired(device, probe.error.userMessage)
            return@withLock
          }
          is AndroidTvProbeOutcome.DeviceUnreachable -> {
            _pairingState.value =
              PairingState.RetryRequired(device, probe.error.userMessage)
            return@withLock
          }
          is AndroidTvProbeOutcome.Compatible -> Unit
        }

        try {
          val (sslContext, trustManager) = identityManager.createPairingSslContext()
          val rawSocket = Socket()
          rawSocket.connect(InetSocketAddress(host, PAIRING_PORT), CONNECT_TIMEOUT_MS)

          val sslSocket =
            sslContext.socketFactory.createSocket(rawSocket, host, PAIRING_PORT, true) as SSLSocket
          sslSocket.enabledProtocols = arrayOf("TLSv1.2")
          sslSocket.soTimeout = HANDSHAKE_READ_TIMEOUT_MS
          sslSocket.startHandshake()

          val serverCert =
            trustManager.capturedServerCert
              ?: throw SSLException("TV did not provide a valid RSA X.509 certificate.")
          val clientEntry = identityManager.getOrCreateClientIdentity()
          val clientCert = clientEntry.certificate as X509Certificate

          val input = BufferedInputStream(sslSocket.inputStream)
          val output = BufferedOutputStream(sslSocket.outputStream)

          // 1. PairingRequest -> PairingRequestAck
          sendFrame(output, AndroidTvProtoMessages.encodePairingRequest(clientName = "NEXREMOTE"))
          val reqAck = readPairingFrame(input)
          if (reqAck.status != AndroidTvProtoMessages.STATUS_OK || !reqAck.hasRequestAck) {
            throw IllegalStateException("TV rejected pairing request (status=${reqAck.status}).")
          }

          // 2. PairingOption -> PairingOption (TV options)
          sendFrame(output, AndroidTvProtoMessages.encodePairingOptionHex(symbolLength = 6))
          val tvOptions = readPairingFrame(input)
          if (tvOptions.status != AndroidTvProtoMessages.STATUS_OK || !tvOptions.hasOptions) {
            throw IllegalStateException("TV rejected pairing options (status=${tvOptions.status}).")
          }

          // 3. PairingConfiguration -> PairingConfigurationAck (TV displays 6-char hex PIN)
          sendFrame(output, AndroidTvProtoMessages.encodePairingConfigurationHex(symbolLength = 6))
          val configAck = readPairingFrame(input)
          if (configAck.status != AndroidTvProtoMessages.STATUS_OK || !configAck.hasConfigurationAck) {
            throw IllegalStateException(
              "TV rejected pairing configuration (status=${configAck.status})."
            )
          }

          sslSocket.soTimeout = PIN_WAIT_READ_TIMEOUT_MS
          activeSocket = sslSocket
          activeInput = input
          activeOutput = output
          activeClientCert = clientCert
          activeServerCert = serverCert
          activeDevice = device

          NexRemoteLogger.d("Pairing", "Pairing configuration acknowledged by $host; awaiting PIN.")
          _pairingState.value =
            PairingState.PinRequired(
              device = device,
              prompt = "Enter the 6-character pairing code shown on ${device.name}.",
            )
        } catch (e: SocketTimeoutException) {
          closeSocketQuietly()
          val err = NexRemoteError.ConnectionTimeout(host, PAIRING_PORT, e)
          NexRemoteLogger.e("Pairing", err)
          _pairingState.value = PairingState.RetryRequired(device, err.userMessage)
        } catch (e: SSLException) {
          closeSocketQuietly()
          val err = NexRemoteError.TlsHandshakeFailed("Pairing TLS failure: ${e.message}", e)
          NexRemoteLogger.e("Pairing", err)
          _pairingState.value = PairingState.Failed(device, err.userMessage, recoverable = true)
        } catch (e: Exception) {
          closeSocketQuietly()
          val err = NexRemoteError.PairingRejected(e.localizedMessage ?: "Pairing failed")
          NexRemoteLogger.e("Pairing", err)
          _pairingState.value =
            PairingState.Failed(device, e.localizedMessage ?: err.userMessage, recoverable = true)
        }
      }
    }
  }

  suspend fun submitPin(pin: String) {
    withContext(dispatchers.io) {
      sessionMutex.withLock {
        val device = activeDevice ?: (_pairingState.value as? PairingState.PinRequired)?.device ?: return@withLock
        val socket = activeSocket
        val input = activeInput
        val output = activeOutput
        val clientCert = activeClientCert
        val serverCert = activeServerCert

        if (socket == null ||
          socket.isClosed ||
          input == null ||
          output == null ||
          clientCert == null ||
          serverCert == null
        ) {
          _pairingState.value =
            PairingState.RetryRequired(
              device = device,
              reason = "Pairing session expired before PIN submission. Tap Retry to get a new code.",
            )
          closeSocketQuietly()
          return@withLock
        }

        val secretResult =
          PoloCryptoHelper.computeAndVerifyPairingSecret(
            pinHex = pin,
            clientCert = clientCert,
            serverCert = serverCert,
          )
        val secretDigest =
          secretResult.getOrElse { err ->
            NexRemoteLogger.w("Pairing", "PIN verification failed locally: ${err.message}")
            _pairingState.value =
              PairingState.PinRequired(
                device = device,
                prompt = err.message ?: NexRemoteError.InvalidPairingCode().userMessage,
              )
            return@withLock
          }

        _pairingState.value = PairingState.Authenticating(device)

        try {
          sendFrame(output, AndroidTvProtoMessages.encodePairingSecret(secretDigest))
          val secretAck = readPairingFrame(input)
          if (secretAck.status == AndroidTvProtoMessages.STATUS_OK && secretAck.hasSecretAck) {
            val serverFingerprint = PoloCryptoHelper.certificateSha256Hex(serverCert)
            val refId =
              identityManager
                .savePairedCredentials(
                  deviceId = device.id,
                  serverCertSha256 = serverFingerprint,
                )
                .getOrThrow()

            val pairedDevice =
              device.copy(
                isPaired = true,
                credentialRefId = refId,
              )

            closeSocketQuietly()
            NexRemoteLogger.d("Pairing", "Successfully paired device id=${device.id}")
            _pairingState.value = PairingState.Connected(pairedDevice)
          } else if (secretAck.status == AndroidTvProtoMessages.STATUS_BAD_SECRET) {
            closeSocketQuietly()
            val err = NexRemoteError.InvalidPairingCode("TV returned STATUS_BAD_SECRET (402)")
            NexRemoteLogger.e("Pairing", err)
            _pairingState.value = PairingState.RetryRequired(device, err.userMessage)
          } else {
            closeSocketQuietly()
            val err = NexRemoteError.PairingRejected("TV returned status=${secretAck.status}")
            NexRemoteLogger.e("Pairing", err)
            _pairingState.value = PairingState.Failed(device, err.userMessage, recoverable = true)
          }
        } catch (e: SocketTimeoutException) {
          closeSocketQuietly()
          val err = NexRemoteError.ConnectionTimeout(device.ipAddress.orEmpty(), PAIRING_PORT, e)
          NexRemoteLogger.e("Pairing", err)
          _pairingState.value = PairingState.RetryRequired(device, err.userMessage)
        } catch (e: Exception) {
          closeSocketQuietly()
          val err = NexRemoteError.PairingRejected(e.localizedMessage ?: "Pairing secret rejected", )
          NexRemoteLogger.e("Pairing", err)
          _pairingState.value = PairingState.RetryRequired(device, err.userMessage)
        }
      }
    }
  }

  suspend fun cancelPairing() {
    withContext(dispatchers.io) {
      sessionMutex.withLock {
        closeSocketQuietly()
        _pairingState.value = PairingState.Idle
      }
    }
  }

  private fun sendFrame(output: BufferedOutputStream, payload: ByteArray) {
    ProtobufWireCodec.writeVarintDelimitedFrame(output, payload)
  }

  private fun readPairingFrame(input: BufferedInputStream): AndroidTvProtoMessages.ParsedPairingMessage {
    val frame = ProtobufWireCodec.readVarintDelimitedFrame(input)
    return AndroidTvProtoMessages.decodePairingMessage(frame)
  }

  private fun closeSocketQuietly() {
    runCatching { activeInput?.close() }
    runCatching { activeOutput?.close() }
    runCatching { activeSocket?.close() }
    activeInput = null
    activeOutput = null
    activeSocket = null
    activeClientCert = null
    activeServerCert = null
    activeDevice = null
  }
}
