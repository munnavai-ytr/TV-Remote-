package com.example.nexremote.drivers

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
import com.example.nexremote.drivers.androidtv.AndroidTvPairingSession
import com.example.nexremote.drivers.androidtv.AndroidTvProbeOutcome
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.androidtv.AndroidTvRemoteSession
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Driver for standalone Android TV Boxes.
 * Verifies whether the Box actually runs Android TV Remote Service v2 (TLS 6466/6467).
 * Boxes without Android TV Remote v2 (such as generic AOSP/Kodi-only boxes) are honestly reported
 * as Unsupported rather than assuming compatibility.
 */
@Singleton
class AndroidTvBoxDriver @Inject constructor(
  private val protocolProbe: AndroidTvProtocolProbe,
  private val pairingSession: AndroidTvPairingSession,
  private val remoteSession: AndroidTvRemoteSession,
) : TvRemoteDriver {
  override val protocol: ProtocolType = ProtocolType.ANDROID_BOX_BRIDGE

  override val supportedDeviceTypes: Set<DeviceType> = setOf(DeviceType.ANDROID_TV_BOX)

  override val supportedCapabilities: Set<DeviceCapability> =
    remoteSession.supportedCapabilities

  override val isProtocolImplemented: Boolean = true

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val observerStarted = AtomicBoolean(false)
  private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
  override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

  override val imeInputState: StateFlow<ImeInputState> = remoteSession.imeInputState

  @Volatile private var activeUsesRemoteV2: Boolean = false

  private fun ensureSessionObserverStarted() {
    if (!observerStarted.compareAndSet(false, true)) return
    scope.launch {
      remoteSession.connectionState.collect { liveState ->
        if (activeUsesRemoteV2) {
          _connectionState.value = liveState
          if (liveState is ConnectionState.Disconnected ||
            liveState is ConnectionState.AuthenticationFailed ||
            liveState is ConnectionState.Unsupported
          ) {
            activeUsesRemoteV2 = false
          }
        }
      }
    }
  }

  override val pairingDriver: TvPairingDriver =
    object : TvPairingDriver {
      override val protocol: ProtocolType = ProtocolType.ANDROID_BOX_BRIDGE
      override val pairingState: StateFlow<PairingState> = pairingSession.pairingState

      override suspend fun startPairing(device: TvDevice) {
        pairingSession.startPairing(device)
      }

      override suspend fun submitPin(pin: String) = pairingSession.submitPin(pin)

      override suspend fun confirmTvApproval() = Unit

      override suspend fun cancelPairing() = pairingSession.cancelPairing()
    }

  override fun capabilityMatrix(): List<CapabilityStatus> =
    DeviceCapability.entries.map { cap ->
      CapabilityStatus(
        capability = cap,
        isSupported = cap in supportedCapabilities,
        note =
          if (cap in supportedCapabilities) {
            "Supported when Box runs Android TV Remote Service v2 (TLS 6466/6467)"
          } else {
            "Not supported on Android TV Box Remote v2"
          },
      )
    }

  override suspend fun connect(device: TvDevice): ConnectionState {
    val host = device.ipAddress?.trim()
    if (host.isNullOrBlank()) {
      activeUsesRemoteV2 = false
      return ConnectionState.Error(device, "Android TV Box IP address is missing.").also {
        _connectionState.value = it
      }
    }

    _connectionState.value = ConnectionState.Connecting(device)

    // Paired Android TV Box delegates directly to pinned Android TV Remote v2 control session
    if (device.isPaired && !device.credentialRefId.isNullOrBlank()) {
      ensureSessionObserverStarted()
      activeUsesRemoteV2 = true
      val state = remoteSession.connect(device)
      activeUsesRemoteV2 = state is ConnectionState.Connected
      _connectionState.value = state
      return state
    }

    // Unpaired Box: strictly verify protocol availability before claiming compatibility
    return when (val probe = protocolProbe.probeHost(host, device.port)) {
      is AndroidTvProbeOutcome.Compatible -> {
        ensureSessionObserverStarted()
        activeUsesRemoteV2 = true
        val state = remoteSession.connect(device)
        activeUsesRemoteV2 = state is ConnectionState.Connected
        _connectionState.value = state
        state
      }
      is AndroidTvProbeOutcome.UnsupportedDevice -> {
        activeUsesRemoteV2 = false
        ConnectionState.Unsupported(
          device = device,
          reason =
            "${device.name} does not support Android TV Remote Protocol v2 (${probe.detectedAlternateServices.joinToString()}).",
        ).also { _connectionState.value = it }
      }
      is AndroidTvProbeOutcome.RemoteServiceNotAvailable -> {
        activeUsesRemoteV2 = false
        ConnectionState.Unsupported(device = device, reason = probe.error.userMessage).also {
          _connectionState.value = it
        }
      }
      is AndroidTvProbeOutcome.ConnectionTimeout -> {
        activeUsesRemoteV2 = false
        ConnectionState.Error(device, probe.error.userMessage, probe.error).also {
          _connectionState.value = it
        }
      }
      is AndroidTvProbeOutcome.DeviceUnreachable -> {
        activeUsesRemoteV2 = false
        ConnectionState.Error(device, probe.error.userMessage, probe.error).also {
          _connectionState.value = it
        }
      }
      is AndroidTvProbeOutcome.InvalidAddress -> {
        activeUsesRemoteV2 = false
        ConnectionState.Error(device, probe.reason).also { _connectionState.value = it }
      }
    }
  }

  override suspend fun disconnect() {
    val hadRemoteV2 = activeUsesRemoteV2
    activeUsesRemoteV2 = false
    if (hadRemoteV2) {
      remoteSession.disconnect()
    }
    _connectionState.value = ConnectionState.Disconnected
  }

  override suspend fun sendCommand(command: RemoteCommand): CommandResult {
    if (!activeUsesRemoteV2) {
      return CommandResult.NotConnected
    }
    return remoteSession.sendCommand(command)
  }

  override suspend fun sendText(text: String): CommandResult {
    if (!activeUsesRemoteV2) {
      return CommandResult.NotConnected
    }
    return remoteSession.sendText(text)
  }
}
