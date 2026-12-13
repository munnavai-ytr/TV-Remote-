package com.example.nexremote.drivers.walton

import com.example.nexremote.core.hardware.CecHardwareReport
import com.example.nexremote.core.hardware.DeviceHardwareCapabilities
import com.example.nexremote.core.hardware.IrHardwareReport
import com.example.nexremote.domain.driver.TvPairingDriver
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.SecondaryControlTransport
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.drivers.AndroidTvBoxDriver
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Primary network-controlled target inside a Walton TV + External Android TV Box setup.
 */
interface AndroidBoxAdapter {
  suspend fun connectBox(boxDevice: TvDevice): ConnectionState

  suspend fun disconnectBox()

  suspend fun sendBoxCommand(command: RemoteCommand): CommandResult

  suspend fun sendBoxText(text: String): CommandResult
}

@Singleton
class DefaultAndroidBoxAdapter @Inject constructor(
  private val androidTvBoxDriver: AndroidTvBoxDriver
) : AndroidBoxAdapter {
  override suspend fun connectBox(boxDevice: TvDevice): ConnectionState =
    androidTvBoxDriver.connect(boxDevice)

  override suspend fun disconnectBox() = androidTvBoxDriver.disconnect()

  override suspend fun sendBoxCommand(command: RemoteCommand): CommandResult =
    androidTvBoxDriver.sendCommand(command)

  override suspend fun sendBoxText(text: String): CommandResult =
    androidTvBoxDriver.sendText(text)
}

/**
 * Secondary Walton TV display HDMI-CEC adapter.
 * Standard Android phones cannot access system HDMI-CEC APIs, and Android TV Remote Protocol v2
 * provides no verifiable CEC command confirmation or TV input-switching bridge.
 */
interface CecCapabilityAdapter {
  fun inspectCecSupport(): CecHardwareReport

  suspend fun sendDisplayPowerViaCecBridge(boxDevice: TvDevice?): CommandResult

  suspend fun switchInputViaCecBridge(boxDevice: TvDevice?): CommandResult
}

@Singleton
class DefaultCecCapabilityAdapter @Inject constructor(
  private val hardwareCapabilities: DeviceHardwareCapabilities
) : CecCapabilityAdapter {
  override fun inspectCecSupport(): CecHardwareReport =
    hardwareCapabilities.inspectCecCapability()

  override suspend fun sendDisplayPowerViaCecBridge(boxDevice: TvDevice?): CommandResult {
    return CommandResult.Unsupported(
      command = RemoteCommand.SecondaryDisplayCommand(RemoteKey.POWER),
      reason =
        "Verified HDMI-CEC bridge unavailable: phones lack system HDMI-CEC access and Android TV Remote v2 cannot verify Box-to-Walton TV CEC delivery.",
    )
  }

  override suspend fun switchInputViaCecBridge(boxDevice: TvDevice?): CommandResult {
    return CommandResult.Unsupported(
      command = RemoteCommand.SecondaryDisplayCommand(RemoteKey.INPUT_SOURCE),
      reason =
        "Walton TV HDMI input switching is unavailable via HDMI-CEC. Load a verified IR profile or use the physical Walton remote.",
    )
  }
}

/**
 * Secondary Walton TV display IR hardware adapter backed by ConsumerIrTransmitter and
 * user-selected/verified IR profiles (never silently inventing Walton IR codes).
 */
interface IrCapabilityAdapter {
  fun inspectIrSupport(): IrHardwareReport

  fun inspectWaltonIrAvailabilityCached(): IrAvailabilityState

  suspend fun inspectWaltonIrAvailability(): IrAvailabilityState

  suspend fun sendWaltonIrCommand(command: RemoteCommand): CommandResult
}

@Singleton
class DefaultIrCapabilityAdapter @Inject constructor(
  private val hardwareCapabilities: DeviceHardwareCapabilities,
  private val irTransmitter: ConsumerIrTransmitter,
  private val irProfileStore: IrProfileStore,
) : IrCapabilityAdapter {
  override fun inspectIrSupport(): IrHardwareReport = irTransmitter.inspectHardware()

  override fun inspectWaltonIrAvailabilityCached(): IrAvailabilityState =
    evaluateAvailability(irProfileStore.currentProfileCached())

  override suspend fun inspectWaltonIrAvailability(): IrAvailabilityState =
    evaluateAvailability(irProfileStore.getActiveProfile())

  private fun evaluateAvailability(profile: IrCommandProfile?): IrAvailabilityState {
    val report = irTransmitter.inspectHardware()
    if (!report.hasIrEmitter) {
      return IrAvailabilityState.NoIrHardware(
        hardwareReport = report,
        summary = "Phone has no built-in IR blaster. Use the physical Walton remote for TV power, volume, and input.",
      )
    }

    if (profile == null || !profile.isVerifiedForWalton || profile.patternsMicros.isEmpty()) {
      return IrAvailabilityState.ProfileRequired(
        hardwareReport = report,
        summary =
          "IR hardware present, but no verified Walton TV IR profile is loaded. Unverified IR codes are never sent automatically.",
      )
    }

    if (!IrPulseEncoder.isCarrierSupported(profile.carrierFrequencyHz, report.carrierFrequencyRangesHz)) {
      return IrAvailabilityState.UnsupportedCarrier(
        hardwareReport = report,
        profile = profile,
        summary =
          "Active IR profile requires ${profile.carrierFrequencyHz} Hz, which this phone's IR emitter does not support.",
      )
    }

    return IrAvailabilityState.Ready(
      hardwareReport = report,
      profile = profile,
      summary =
        "IR Ready (${profile.displayName} · ${profile.carrierFrequencyHz / 1000} kHz · keys: ${profile.supportedKeys().joinToString { it.displayName }})",
    )
  }

  override suspend fun sendWaltonIrCommand(command: RemoteCommand): CommandResult {
    val availability = inspectWaltonIrAvailability()
    val targetKey =
      when (command) {
        is RemoteCommand.SecondaryDisplayCommand -> command.key
        is RemoteCommand.KeyPress -> command.key
        else ->
          return CommandResult.Unsupported(
            command = command,
            reason = "IR secondary display only supports discrete key commands.",
          )
      }

    return when (availability) {
      is IrAvailabilityState.NoIrHardware ->
        CommandResult.Unsupported(command, availability.summary)
      is IrAvailabilityState.ProfileRequired ->
        CommandResult.Unsupported(command, availability.summary)
      is IrAvailabilityState.UnsupportedCarrier ->
        CommandResult.Unsupported(command, availability.summary)
      is IrAvailabilityState.Ready -> {
        val pattern =
          availability.profile.patternFor(targetKey)
            ?: return CommandResult.Unsupported(
              command = command,
              reason =
                "${targetKey.displayName} is not configured in the verified IR profile '${availability.profile.displayName}'.",
            )
        irTransmitter.transmit(availability.profile.carrierFrequencyHz, pattern).fold(
          onSuccess = { CommandResult.Success },
          onFailure = { err ->
            CommandResult.Failed(
              reason = err.localizedMessage ?: "IR transmission failed.",
              throwable = err,
            )
          },
        )
      }
    }
  }
}

@Singleton
class DeviceGroupManager @Inject constructor(
  private val deviceRepository: DeviceRepository,
  private val cecAdapter: CecCapabilityAdapter,
  private val irAdapter: IrCapabilityAdapter,
  private val irProfileStore: IrProfileStore,
) {
  fun observeGroups(): Flow<List<WaltonCompositeGroup>> = deviceRepository.observeWaltonGroups()

  fun observeActiveIrProfile(): Flow<IrCommandProfile?> = irProfileStore.activeProfileFlow

  fun inspectSecondaryCapabilities(): Pair<CecHardwareReport, IrHardwareReport> =
    cecAdapter.inspectCecSupport() to irAdapter.inspectIrSupport()

  suspend fun inspectIrAvailability(): IrAvailabilityState = irAdapter.inspectWaltonIrAvailability()

  suspend fun saveVerifiedIrProfile(profile: IrCommandProfile) {
    irProfileStore.saveVerifiedProfile(profile)
  }

  suspend fun clearVerifiedIrProfile() {
    irProfileStore.clearProfile()
  }

  suspend fun createOrUpdateWaltonGroup(
    groupName: String,
    primaryBoxDeviceId: String,
    secondaryTvName: String,
    secondaryTvModel: String,
    preferIrIfAvailable: Boolean,
  ) {
    val irState = irAdapter.inspectWaltonIrAvailability()
    val cecReport = cecAdapter.inspectCecSupport()
    val irReady = irState is IrAvailabilityState.Ready
    val cecReady = cecReport.isDirectCecAvailable || cecReport.isVerifiedBridgeAvailable
    deviceRepository.saveWaltonGroup(
      name = groupName.trim().ifBlank { "Walton Living Room Setup" },
      primaryBoxDeviceId = primaryBoxDeviceId,
      secondaryTvName = secondaryTvName.trim().ifBlank { "Walton Television" },
      secondaryTvModel = secondaryTvModel.trim().ifBlank { "Standard / Non-Smart Display" },
      cecEnabled = cecReady,
      irEnabled = preferIrIfAvailable && irReady,
    )
  }

  suspend fun removeGroup(groupId: String) = deviceRepository.deleteWaltonGroup(groupId)

  suspend fun recommendedTransport(): SecondaryControlTransport {
    val irReady = irAdapter.inspectWaltonIrAvailability() is IrAvailabilityState.Ready
    val cecReport = cecAdapter.inspectCecSupport()
    val cecReady = cecReport.isDirectCecAvailable || cecReport.isVerifiedBridgeAvailable
    return when {
      irReady -> SecondaryControlTransport.IR_BLASTER
      cecReady -> SecondaryControlTransport.HDMI_CEC
      else -> SecondaryControlTransport.NONE
    }
  }
}

/**
 * Composite driver for Walton Television + External Android TV Box.
 * Routes navigation/media/text/volume/power for the Box to AndroidTvBoxDriver (primary),
 * and routes secondary display TV commands strictly to verified IR profiles or a verified CEC
 * bridge — never faking Box or Walton display support when unavailable.
 */
@Singleton
class WaltonSetupDriver @Inject constructor(
  private val boxAdapter: AndroidBoxAdapter,
  private val cecAdapter: CecCapabilityAdapter,
  private val irAdapter: IrCapabilityAdapter,
  private val androidTvBoxDriver: AndroidTvBoxDriver,
) : TvRemoteDriver {
  override val protocol: ProtocolType = ProtocolType.WALTON_COMPOSITE

  override val supportedDeviceTypes: Set<DeviceType> = setOf(DeviceType.WALTON_TV_WITH_BOX)

  override val supportedCapabilities: Set<DeviceCapability>
    get() = buildSet {
      val boxUnsupported = androidTvBoxDriver.connectionState.value is ConnectionState.Unsupported
      if (!boxUnsupported) {
        addAll(androidTvBoxDriver.supportedCapabilities)
      }
      val cec = cecAdapter.inspectCecSupport()
      if (cec.isDirectCecAvailable || cec.isVerifiedBridgeAvailable) {
        add(DeviceCapability.HDMI_CEC_SECONDARY)
      }
      val irState = irAdapter.inspectWaltonIrAvailabilityCached()
      if (irState is IrAvailabilityState.Ready) {
        add(DeviceCapability.IR_SECONDARY)
      }
    }

  override val isProtocolImplemented: Boolean = true

  override val connectionState: StateFlow<ConnectionState> = androidTvBoxDriver.connectionState

  override val imeInputState: StateFlow<ImeInputState> = androidTvBoxDriver.imeInputState

  override val pairingDriver: TvPairingDriver = androidTvBoxDriver.pairingDriver

  private var currentDevice: TvDevice? = null

  override fun capabilityMatrix(): List<CapabilityStatus> {
    val cecReport = cecAdapter.inspectCecSupport()
    val cecSupported = cecReport.isDirectCecAvailable || cecReport.isVerifiedBridgeAvailable
    val irState = irAdapter.inspectWaltonIrAvailabilityCached()
    val irSupported = irState is IrAvailabilityState.Ready
    val boxUnsupported = androidTvBoxDriver.connectionState.value is ConnectionState.Unsupported

    return DeviceCapability.entries.map { cap ->
      when (cap) {
        DeviceCapability.HDMI_CEC_SECONDARY ->
          CapabilityStatus(cap, cecSupported, cecReport.statusMessage)
        DeviceCapability.IR_SECONDARY ->
          CapabilityStatus(cap, irSupported, irState.summary)
        else -> {
          val boxCap = !boxUnsupported && cap in androidTvBoxDriver.supportedCapabilities
          CapabilityStatus(
            capability = cap,
            isSupported = boxCap,
            note =
              when {
                boxUnsupported ->
                  "External Android TV Box does not support Android TV Remote Protocol v2"
                cap in androidTvBoxDriver.supportedCapabilities ->
                  "Routed to primary External Android TV Box (Android TV Remote v2)"
                else -> "Not supported on Walton + Android Box composite"
              },
          )
        }
      }
    }
  }

  override suspend fun connect(device: TvDevice): ConnectionState {
    currentDevice = device
    return boxAdapter.connectBox(device)
  }

  override suspend fun disconnect() {
    currentDevice = null
    boxAdapter.disconnectBox()
  }

  override suspend fun sendCommand(command: RemoteCommand): CommandResult {
    return when (command) {
      is RemoteCommand.SecondaryDisplayCommand -> sendSecondaryDisplayCommand(command)
      is RemoteCommand.KeyPress ->
        when (command.key) {
          RemoteKey.INPUT_SOURCE ->
            sendSecondaryDisplayCommand(
              RemoteCommand.SecondaryDisplayCommand(RemoteKey.INPUT_SOURCE, command.action)
            )
          else -> boxAdapter.sendBoxCommand(command)
        }
      else -> boxAdapter.sendBoxCommand(command)
    }
  }

  private suspend fun sendSecondaryDisplayCommand(
    command: RemoteCommand.SecondaryDisplayCommand
  ): CommandResult {
    val irState = irAdapter.inspectWaltonIrAvailability()
    if (irState is IrAvailabilityState.Ready) {
      return irAdapter.sendWaltonIrCommand(command)
    }
    return when (command.key) {
      RemoteKey.POWER -> cecAdapter.sendDisplayPowerViaCecBridge(currentDevice)
      RemoteKey.INPUT_SOURCE -> cecAdapter.switchInputViaCecBridge(currentDevice)
      else ->
        CommandResult.Unsupported(
          command = command,
          reason =
            (irState as? IrAvailabilityState.NoIrHardware)?.summary
              ?: irState.summary,
        )
    }
  }

  override suspend fun sendText(text: String): CommandResult = boxAdapter.sendBoxText(text)
}
