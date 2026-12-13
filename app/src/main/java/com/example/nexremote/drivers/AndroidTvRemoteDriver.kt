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
import com.example.nexremote.drivers.androidtv.AndroidTvRemoteSession
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

@Singleton
class GoogleTvCompatibilityAdapter @Inject constructor() {
  val supportedCapabilities: Set<DeviceCapability> =
    setOf(
      DeviceCapability.DPAD_NAVIGATION,
      DeviceCapability.VOLUME_CONTROL,
      DeviceCapability.POWER_CONTROL,
      DeviceCapability.TEXT_INPUT,
      DeviceCapability.UNICODE_TEXT_INPUT,
      DeviceCapability.MEDIA_PLAYBACK,
    )

  fun compatibilityNotes(): String =
    "Google TV uses Android TV Remote Protocol v2 (TLS port 6467 pairing, 6466 control) with 6-character PIN."
}

@Singleton
class AndroidTvRemoteDriver @Inject constructor(
  private val pairingSession: AndroidTvPairingSession,
  private val remoteSession: AndroidTvRemoteSession,
  private val googleTvAdapter: GoogleTvCompatibilityAdapter,
) : TvRemoteDriver {
  override val protocol: ProtocolType = ProtocolType.ANDROID_TV_REMOTE_V2

  override val supportedDeviceTypes: Set<DeviceType> =
    setOf(DeviceType.ANDROID_TV, DeviceType.GOOGLE_TV)

  override val supportedCapabilities: Set<DeviceCapability> =
    googleTvAdapter.supportedCapabilities

  override val isProtocolImplemented: Boolean = true

  override val connectionState: StateFlow<ConnectionState> = remoteSession.connectionState

  override val imeInputState: StateFlow<ImeInputState> = remoteSession.imeInputState

  override val pairingDriver: TvPairingDriver =
    object : TvPairingDriver {
      override val protocol: ProtocolType = ProtocolType.ANDROID_TV_REMOTE_V2
      override val pairingState: StateFlow<PairingState> = pairingSession.pairingState

      override suspend fun startPairing(device: TvDevice) = pairingSession.startPairing(device)

      override suspend fun submitPin(pin: String) = pairingSession.submitPin(pin)

      override suspend fun confirmTvApproval() {
        // Android TV Remote v2 requires entering the 6-character hex code displayed on the TV.
      }

      override suspend fun cancelPairing() = pairingSession.cancelPairing()
    }

  override fun capabilityMatrix(): List<CapabilityStatus> =
    DeviceCapability.entries.map { cap ->
      CapabilityStatus(
        capability = cap,
        isSupported = cap in supportedCapabilities,
        note =
          when {
            cap in supportedCapabilities -> "Supported via Android TV Remote Protocol v2 (TLS + Protobuf)"
            cap == DeviceCapability.TOUCHPAD_POINTER -> "Use D-Pad directional controls on Android TV"
            else -> "Not supported by Android TV Remote v2"
          },
      )
    }

  override suspend fun connect(device: TvDevice): ConnectionState = remoteSession.connect(device)

  override suspend fun disconnect() = remoteSession.disconnect()

  override suspend fun sendCommand(command: RemoteCommand): CommandResult =
    remoteSession.sendCommand(command)

  override suspend fun sendText(text: String): CommandResult = remoteSession.sendText(text)
}
