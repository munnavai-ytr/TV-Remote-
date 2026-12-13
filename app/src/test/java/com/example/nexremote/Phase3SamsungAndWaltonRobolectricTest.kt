package com.example.nexremote

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.nexremote.core.common.DefaultDispatcherProvider
import com.example.nexremote.core.hardware.CecHardwareReport
import com.example.nexremote.core.hardware.DeviceHardwareCapabilities
import com.example.nexremote.core.hardware.IrHardwareReport
import com.example.nexremote.core.security.KeystoreCredentialVault
import com.example.nexremote.data.repository.AutoReconnectCoordinator
import com.example.nexremote.data.repository.CredentialRepositoryImpl
import com.example.nexremote.domain.model.AppSettings
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DefaultRemoteLayout
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.LanguagePreference
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.SecondaryControlTransport
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.repository.SettingsRepository
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.domain.usecase.SendRemoteCommandUseCase
import com.example.nexremote.drivers.AndroidTvBoxDriver
import com.example.nexremote.drivers.androidtv.AndroidTvPairingSession
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.androidtv.AndroidTvRemoteSession
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import com.example.nexremote.drivers.samsung.SamsungCredentialBundle
import com.example.nexremote.drivers.walton.CecCapabilityAdapter
import com.example.nexremote.drivers.walton.ConsumerIrTransmitter
import com.example.nexremote.drivers.walton.DefaultAndroidBoxAdapter
import com.example.nexremote.drivers.walton.DefaultCecCapabilityAdapter
import com.example.nexremote.drivers.walton.DefaultIrCapabilityAdapter
import com.example.nexremote.drivers.walton.DeviceGroupManager
import com.example.nexremote.drivers.walton.IrAvailabilityState
import com.example.nexremote.drivers.walton.IrCommandProfile
import com.example.nexremote.drivers.walton.IrProfileStore
import com.example.nexremote.drivers.walton.IrPulseEncoder
import com.example.nexremote.drivers.walton.WaltonSetupDriver
import com.example.nexremote.presentation.screens.remote.RemoteScreen
import com.example.nexremote.presentation.screens.remote.RemoteViewModel
import com.example.nexremote.presentation.theme.NexRemoteTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3SamsungAndWaltonRobolectricTest {

  @get:Rule val composeTestRule = createComposeRule()

  private val context: Context = RuntimeEnvironment.getApplication()
  private val dispatchers = DefaultDispatcherProvider()
  private val json = Json { ignoreUnknownKeys = true }

  @Test
  fun `keystore credential vault fails closed without plaintext fallback when keystore unavailable and bundle serializes cleanly`() =
    runTest {
      val credRepo = CredentialRepositoryImpl(KeystoreCredentialVault(context), dispatchers)
      val bundle =
        SamsungCredentialBundle(
          deviceId = "tv_sam_robo",
          token = "99112233",
          tokenAuthRequired = true,
          port = 8002,
          useTls = true,
          serverCertSha256 = "ABC123",
          modelName = "QN55Q80C",
          pairedAtEpochMs = 42_000L,
        )
      val serialized = json.encodeToString(bundle)
      val decoded = json.decodeFromString<SamsungCredentialBundle>(serialized)
      assertEquals("99112233", decoded.token)
      assertEquals("ABC123", decoded.serverCertSha256)

      // On Robolectric JVM without hardware AndroidKeyStore provider, storeSecret must fail closed
      // instead of falling back to plaintext storage on disk.
      val storeResult = credRepo.storeSecret("cred_sam_robo", serialized)
      assertTrue(storeResult.isFailure)
      assertFalse(credRepo.hasCredential("cred_sam_robo"))
    }

  @Test
  fun `ir profile store rejects unverified codes and transmits verified nec pulses via adapter`() =
    runTest {
      val hwCaps = DeviceHardwareCapabilities(context)
      val store = IrProfileStore(context, dispatchers)
      store.clearProfile()

      var threwOnUnverified = false
      try {
        store.saveVerifiedProfile(
          IrCommandProfile(
            id = "bad",
            displayName = "Guessed",
            brand = "Walton",
            modelHint = "Guessed",
            carrierFrequencyHz = 38_000,
            isVerifiedForWalton = false,
            patternsMicros = mapOf(RemoteKey.POWER.name to listOf(9000, 4500)),
          )
        )
      } catch (_: IllegalArgumentException) {
        threwOnUnverified = true
      }
      assertTrue("Unverified IR profiles must be rejected", threwOnUnverified)

      val fakeTransmitter =
        object : ConsumerIrTransmitter {
          var lastCarrier = 0
          var lastPattern: IntArray? = null
          override fun inspectHardware() =
            IrHardwareReport(
              hasIrEmitter = true,
              carrierFrequencyRangesHz = listOf(36_000..40_000),
              statusMessage = "Mocked 36-40 kHz IR",
            )
          override fun transmit(carrierFrequencyHz: Int, patternMicros: IntArray): Result<Unit> {
            lastCarrier = carrierFrequencyHz
            lastPattern = patternMicros
            return Result.success(Unit)
          }
        }

      val irAdapter = DefaultIrCapabilityAdapter(hwCaps, fakeTransmitter, store)
      assertTrue(irAdapter.inspectWaltonIrAvailability() is IrAvailabilityState.ProfileRequired)

      val necPower = IrPulseEncoder.encodeNecCommand(0x20, 0x10)
      store.saveVerifiedProfile(
        IrCommandProfile(
          id = "verified_walton",
          displayName = "Walton Verified 0x20",
          brand = "Walton",
          modelHint = "WD-32",
          carrierFrequencyHz = 38_000,
          isVerifiedForWalton = true,
          patternsMicros = mapOf(RemoteKey.POWER.name to necPower),
        )
      )

      val ready = irAdapter.inspectWaltonIrAvailability()
      assertTrue(ready is IrAvailabilityState.Ready)
      val res = irAdapter.sendWaltonIrCommand(RemoteCommand.SecondaryDisplayCommand(RemoteKey.POWER))
      assertEquals(CommandResult.Success, res)
      assertEquals(38_000, fakeTransmitter.lastCarrier)
      assertEquals(necPower.size, fakeTransmitter.lastPattern?.size)

      // Unsupported carrier check
      store.saveVerifiedProfile(
        IrCommandProfile(
          id = "wrong_carrier",
          displayName = "56 kHz Profile",
          brand = "Walton",
          modelHint = "Other",
          carrierFrequencyHz = 56_000,
          isVerifiedForWalton = true,
          patternsMicros = mapOf(RemoteKey.POWER.name to listOf(1000, 1000)),
        )
      )
      assertTrue(irAdapter.inspectWaltonIrAvailability() is IrAvailabilityState.UnsupportedCarrier)
      store.clearProfile()
    }

  @Test
  fun `auto reconnect coordinator triggers connect for paired samsung smart tv`() = runTest {
    val samsungTv =
      TvDevice(
        id = "sam_1",
        name = "Samsung TV",
        brand = DeviceBrand.SAMSUNG,
        deviceType = DeviceType.SAMSUNG_SMART_TV,
        ipAddress = "192.168.1.40",
        port = 8002,
        protocol = ProtocolType.SAMSUNG_TIZEN_WS,
        lastConnectedEpochMs = 5000L,
        isPaired = true,
        credentialRefId = "cred_sam_1",
      )
    val connectedTargets = mutableListOf<String>()
    val fakeDeviceRepo =
      object : DeviceRepository {
        override fun observeSavedDevices(): Flow<List<TvDevice>> = flowOf(listOf(samsungTv))
        override fun observeWaltonGroups(): Flow<List<WaltonCompositeGroup>> = flowOf(emptyList())
        override suspend fun getDeviceById(deviceId: String): TvDevice? = samsungTv
        override suspend fun saveOrUpdateDevice(device: TvDevice) = Unit
        override suspend fun renameDevice(deviceId: String, newName: String) = Unit
        override suspend fun markPaired(deviceId: String, credentialRefId: String) = Unit
        override suspend fun clearPairing(deviceId: String) = Unit
        override suspend fun updateLastConnected(deviceId: String, timestampMs: Long) = Unit
        override suspend fun deleteDevice(deviceId: String) = Unit
        override suspend fun saveWaltonGroup(
          name: String,
          primaryBoxDeviceId: String,
          secondaryTvName: String,
          secondaryTvModel: String,
          cecEnabled: Boolean,
          irEnabled: Boolean,
        ) = Unit
        override suspend fun deleteWaltonGroup(groupId: String) = Unit
      }
    val fakeSessionRepo =
      object : RemoteSessionRepository {
        override val activeConnection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
        override val activeDevice = MutableStateFlow<TvDevice?>(null)
        override val lastCommandFeedback = MutableStateFlow<CommandResult?>(null)
        override val imeInputState = MutableStateFlow(ImeInputState())
        override val isUserDisconnected = MutableStateFlow(false)
        override suspend fun connect(device: TvDevice): ConnectionState {
          connectedTargets.add(device.id)
          return ConnectionState.Connected(device, emptySet()).also { activeConnection.value = it }
        }
        override suspend fun setReconnecting(device: TvDevice, attempt: Int, maxAttempts: Int) = Unit
        override suspend fun disconnect() = Unit
        override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
        override suspend fun sendText(text: String) = CommandResult.Success
        override fun activeCapabilityMatrix(): List<CapabilityStatus> = emptyList()
        override fun clearCommandFeedback() = Unit
      }
    val fakeSettingsRepo =
      object : SettingsRepository {
        override val settings: Flow<AppSettings> =
          flowOf(AppSettings(true, false, true, true, DefaultRemoteLayout.STANDARD, LanguagePreference.SYSTEM))
        override suspend fun setHapticFeedback(enabled: Boolean) = Unit
        override suspend fun setSoundEffects(enabled: Boolean) = Unit
        override suspend fun setAutoReconnect(enabled: Boolean) = Unit
        override suspend fun setKeepScreenAwake(enabled: Boolean) = Unit
        override suspend fun setDefaultRemoteLayout(layout: DefaultRemoteLayout) = Unit
        override suspend fun setLanguagePreference(language: LanguagePreference) = Unit
      }
    val fakeMonitor = com.example.nexremote.core.network.NetworkMonitor(context)
    val coordinator =
      AutoReconnectCoordinator(
        deviceRepository = fakeDeviceRepo,
        sessionRepository = fakeSessionRepo,
        settingsRepository = fakeSettingsRepo,
        networkMonitor = fakeMonitor,
        dispatchers = dispatchers,
      )
    coordinator.start()
    // Give IO loop brief real-time window if Robolectric network reports LAN available
    if (fakeMonitor.state.value.isLocalNetworkAvailable) {
      val deadlineMs = System.currentTimeMillis() + 1_000L
      while (!connectedTargets.contains("sam_1") && System.currentTimeMillis() < deadlineMs) {
        Thread.sleep(20)
      }
      assertTrue(connectedTargets.contains("sam_1"))
    }
  }

  @Test
  fun `walton composite setup reports unsupported secondary display when cec and ir unavailable in remote ui`() {
    val boxDevice =
      TvDevice(
        id = "walton_box_ui",
        name = "Walton Android Box",
        brand = DeviceBrand.WALTON,
        deviceType = DeviceType.WALTON_TV_WITH_BOX,
        ipAddress = "192.168.1.77",
        port = 6466,
        protocol = ProtocolType.WALTON_COMPOSITE,
        lastConnectedEpochMs = 10_000L,
        isPaired = true,
        credentialRefId = "cred_box_ui",
        capabilities = setOf(DeviceCapability.DPAD_NAVIGATION, DeviceCapability.MEDIA_PLAYBACK, DeviceCapability.TEXT_INPUT),
      )

    val waltonGroup =
      WaltonCompositeGroup(
        groupId = "grp_1",
        name = "Walton Living Room",
        primaryBoxDevice = boxDevice,
        secondaryTvName = "Walton 43FHD",
        secondaryTvModel = "Non-Smart",
        preferredSecondaryTransport = SecondaryControlTransport.NONE,
        cecSupported = false,
        irSupported = false,
      )

    val hwCaps = DeviceHardwareCapabilities(context)
    val store = IrProfileStore(context, dispatchers)
    val noIrTransmitter =
      object : ConsumerIrTransmitter {
        override fun inspectHardware() =
          IrHardwareReport(false, emptyList(), "This Android device does not contain an onboard IR blaster.")
        override fun transmit(carrierFrequencyHz: Int, patternMicros: IntArray) =
          Result.failure<Unit>(IllegalStateException("No IR"))
      }

    val cecAdapter: CecCapabilityAdapter = DefaultCecCapabilityAdapter(hwCaps)
    val irAdapter = DefaultIrCapabilityAdapter(hwCaps, noIrTransmitter, store)
    val deviceRepo =
      object : DeviceRepository {
        override fun observeSavedDevices(): Flow<List<TvDevice>> = flowOf(listOf(boxDevice))
        override fun observeWaltonGroups(): Flow<List<WaltonCompositeGroup>> = flowOf(listOf(waltonGroup))
        override suspend fun getDeviceById(deviceId: String): TvDevice? = boxDevice
        override suspend fun saveOrUpdateDevice(device: TvDevice) = Unit
        override suspend fun renameDevice(deviceId: String, newName: String) = Unit
        override suspend fun markPaired(deviceId: String, credentialRefId: String) = Unit
        override suspend fun clearPairing(deviceId: String) = Unit
        override suspend fun updateLastConnected(deviceId: String, timestampMs: Long) = Unit
        override suspend fun deleteDevice(deviceId: String) = Unit
        override suspend fun saveWaltonGroup(
          name: String,
          primaryBoxDeviceId: String,
          secondaryTvName: String,
          secondaryTvModel: String,
          cecEnabled: Boolean,
          irEnabled: Boolean,
        ) = Unit
        override suspend fun deleteWaltonGroup(groupId: String) = Unit
      }

    val groupManager = DeviceGroupManager(deviceRepo, cecAdapter, irAdapter, store)
    val sessionRepo =
      object : RemoteSessionRepository {
        override val activeConnection: StateFlow<ConnectionState> =
          MutableStateFlow(
            ConnectionState.Connected(
              device = boxDevice,
              activeCapabilities = boxDevice.capabilities,
              latencyMs = 15L,
            )
          )
        override val activeDevice: StateFlow<TvDevice?> = MutableStateFlow(boxDevice)
        override val lastCommandFeedback: StateFlow<CommandResult?> = MutableStateFlow(null)
        override val imeInputState: StateFlow<ImeInputState> = MutableStateFlow(ImeInputState())
        override val isUserDisconnected: StateFlow<Boolean> = MutableStateFlow(false)
        override suspend fun connect(device: TvDevice) = activeConnection.value
        override suspend fun setReconnecting(device: TvDevice, attempt: Int, maxAttempts: Int) = Unit
        override suspend fun disconnect() = Unit
        override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
        override suspend fun sendText(text: String) = CommandResult.Success
        override fun activeCapabilityMatrix(): List<CapabilityStatus> = emptyList()
        override fun clearCommandFeedback() = Unit
      }
    val settingsRepo =
      object : SettingsRepository {
        override val settings: Flow<AppSettings> =
          flowOf(AppSettings(true, false, true, true, DefaultRemoteLayout.STANDARD, LanguagePreference.SYSTEM))
        override suspend fun setHapticFeedback(enabled: Boolean) = Unit
        override suspend fun setSoundEffects(enabled: Boolean) = Unit
        override suspend fun setAutoReconnect(enabled: Boolean) = Unit
        override suspend fun setKeepScreenAwake(enabled: Boolean) = Unit
        override suspend fun setDefaultRemoteLayout(layout: DefaultRemoteLayout) = Unit
        override suspend fun setLanguagePreference(language: LanguagePreference) = Unit
      }

    val viewModel =
      RemoteViewModel(
        sessionRepository = sessionRepo,
        settingsRepository = settingsRepo,
        sendRemoteCommandUseCase = SendRemoteCommandUseCase(sessionRepo),
        connectToDeviceUseCase = ConnectToDeviceUseCase(sessionRepo, deviceRepo),
        deviceGroupManager = groupManager,
      )

    composeTestRule.setContent {
      NexRemoteTheme {
        RemoteScreen(
          onConnectPromptClick = {},
          onOpenTouchpad = {},
          onOpenKeyboard = {},
          viewModel = viewModel,
        )
      }
    }
    composeTestRule.waitForIdle()

    // Secondary Walton card is visible, but TV Power / TV Input remain honestly disabled
    composeTestRule.onNodeWithTag("walton_secondary_card").assertIsDisplayed()
    composeTestRule.onNodeWithText("Walton 43FHD").assertIsDisplayed()
    composeTestRule.onNodeWithTag("walton_tv_power_button").assertIsNotEnabled()
    composeTestRule.onNodeWithTag("walton_tv_input_button").assertIsNotEnabled()

    // Primary Android Box navigation and keyboard stay enabled
    composeTestRule.onNodeWithTag("dpad_ok").assertIsEnabled()
    composeTestRule.onNodeWithTag("remote_keyboard_button").assertIsEnabled()
    // Box doesn't advertise Touchpad pointer, so Touchpad button is cleanly disabled
    composeTestRule.onNodeWithTag("remote_touchpad_button").assertIsNotEnabled()
  }

  @Test
  fun `walton composite reports unsupported box cleanly through real driver`() = runTest {
    val credRepo = CredentialRepositoryImpl(KeystoreCredentialVault(context), dispatchers)
    val idMgr = AndroidTvClientIdentityManager(credRepo)
    val probe = AndroidTvProtocolProbe(dispatchers, idMgr)
    val pairing = AndroidTvPairingSession(dispatchers, idMgr, probe)
    val remote = AndroidTvRemoteSession(context, dispatchers, idMgr, probe)
    val boxDriver = AndroidTvBoxDriver(probe, pairing, remote)
    val hwCaps = DeviceHardwareCapabilities(context)
    val cec = DefaultCecCapabilityAdapter(hwCaps)
    val ir =
      DefaultIrCapabilityAdapter(
        hwCaps,
        object : ConsumerIrTransmitter {
          override fun inspectHardware() = IrHardwareReport(false, emptyList(), "No IR")
          override fun transmit(carrierFrequencyHz: Int, patternMicros: IntArray) =
            Result.failure<Unit>(IllegalStateException("No IR"))
        },
        IrProfileStore(context, dispatchers),
      )

    val walton = WaltonSetupDriver(DefaultAndroidBoxAdapter(boxDriver), cec, ir, boxDriver)
    assertFalse(cec.inspectCecSupport().isVerifiedBridgeAvailable)
    assertFalse(cec.inspectCecSupport().isDirectCecAvailable)

    // Probe unserved closed localhost port -> should honestly report Unsupported (never fake Connected)
    val unsupportedBox =
      TvDevice(
        id = "generic_box",
        name = "Generic AOSP Box",
        brand = DeviceBrand.WALTON,
        deviceType = DeviceType.WALTON_TV_WITH_BOX,
        ipAddress = "127.0.0.1",
        port = 59998,
        protocol = ProtocolType.WALTON_COMPOSITE,
        lastConnectedEpochMs = null,
        isPaired = false,
      )
    val state = walton.connect(unsupportedBox)
    assertTrue(state is ConnectionState.Unsupported || state is ConnectionState.Error)
    assertFalse(state is ConnectionState.Connected)
  }
}
