package com.example.nexremote

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import com.example.nexremote.core.common.DefaultDispatcherProvider
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticProvider
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticReport
import com.example.nexremote.core.diagnostics.DiagnosticDeviceInfo
import com.example.nexremote.core.diagnostics.DiagnosticFailureCase
import com.example.nexremote.core.diagnostics.DiagnosticRequest
import com.example.nexremote.core.diagnostics.DiagnosticRunBundle
import com.example.nexremote.core.diagnostics.LatestDiagnosticStore
import com.example.nexremote.core.diagnostics.SafeErrorDetails
import com.example.nexremote.core.hardware.CecHardwareReport
import com.example.nexremote.core.hardware.DeviceHardwareCapabilities
import com.example.nexremote.core.hardware.IrHardwareReport
import com.example.nexremote.core.network.LocalNetworkPermissionHelper
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.domain.model.DeviceCompatibilityMatrix
import com.example.nexremote.data.local.db.NexRemoteDatabase
import com.example.nexremote.data.repository.DeviceRepositoryImpl
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.driver.TvPairingDriver
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.AppSettings
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DefaultRemoteLayout
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.LanguagePreference
import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.repository.DiscoveryRepository
import com.example.nexremote.domain.repository.DiscoveryStatus
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.repository.SettingsRepository
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.domain.usecase.DiscoverDevicesUseCase
import com.example.nexremote.domain.usecase.ManageSavedDevicesUseCase
import com.example.nexremote.domain.usecase.SendRemoteCommandUseCase
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import com.example.nexremote.drivers.samsung.OkHttpSamsungNetworkTransport
import com.example.nexremote.drivers.samsung.SamsungScopedTlsProvider
import com.example.nexremote.drivers.samsung.SamsungTizenDeviceProbe
import com.example.nexremote.drivers.walton.CecCapabilityAdapter
import com.example.nexremote.drivers.walton.ConsumerIrTransmitter
import com.example.nexremote.drivers.walton.DefaultIrCapabilityAdapter
import com.example.nexremote.drivers.walton.DeviceGroupManager
import com.example.nexremote.drivers.walton.IrAvailabilityState
import com.example.nexremote.drivers.walton.IrCommandProfile
import com.example.nexremote.drivers.walton.IrProfileStore
import com.example.nexremote.drivers.walton.IrPulseEncoder
import com.example.nexremote.presentation.screens.devices.DevicesViewModel
import com.example.nexremote.presentation.screens.home.HomeViewModel
import com.example.nexremote.presentation.screens.pairing.PairingViewModel
import com.example.nexremote.presentation.screens.remote.RemoteViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase4IntegrationQaTest {

  private val context: Context = RuntimeEnvironment.getApplication()
  private val dispatchers = DefaultDispatcherProvider()
  private val mainTestDispatcher = StandardTestDispatcher()

  @Before
  fun setUpMainDispatcher() {
    Dispatchers.setMain(mainTestDispatcher)
  }

  @After
  fun tearDownMainDispatcher() {
    Dispatchers.resetMain()
  }

  @Test
  fun `pairing viewmodel ignores stale singleton connected state from a previously paired tv`() =
    runTest {
      val previousTv =
        TvDevice(
          id = "tv_prev",
          name = "Previous Living Room TV",
          brand = DeviceBrand.ANDROID_TV,
          deviceType = DeviceType.ANDROID_TV,
          ipAddress = "192.168.1.10",
          port = 6466,
          protocol = ProtocolType.ANDROID_TV_REMOTE_V2,
          lastConnectedEpochMs = 1000L,
          isPaired = true,
          credentialRefId = "cred_prev",
        )

      val fakePairingState =
        MutableStateFlow<PairingState>(PairingState.Connected(previousTv))
      var cancelCount = 0
      val startedIds = mutableListOf<String>()
      val connectedIds = mutableListOf<String>()

      val fakeDriver =
        object : TvRemoteDriver {
          override val protocol = ProtocolType.ANDROID_TV_REMOTE_V2
          override val supportedDeviceTypes = setOf(DeviceType.ANDROID_TV)
          override val supportedCapabilities = setOf(DeviceCapability.DPAD_NAVIGATION)
          override val isProtocolImplemented = true
          override val connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
          override val imeInputState = MutableStateFlow(ImeInputState())
          override val pairingDriver =
            object : TvPairingDriver {
              override val protocol = ProtocolType.ANDROID_TV_REMOTE_V2
              override val pairingState: StateFlow<PairingState> = fakePairingState
              override suspend fun startPairing(device: TvDevice) {
                startedIds.add(device.id)
                fakePairingState.value =
                  PairingState.PinRequired(device, "Enter PIN shown on ${device.name}")
              }
              override suspend fun submitPin(pin: String) = Unit
              override suspend fun confirmTvApproval() = Unit
              override suspend fun cancelPairing() {
                cancelCount++
                fakePairingState.value = PairingState.Idle
              }
            }
          override fun capabilityMatrix(): List<CapabilityStatus> = emptyList()
          override suspend fun connect(device: TvDevice) = ConnectionState.Connected(device, supportedCapabilities)
          override suspend fun disconnect() = Unit
          override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
          override suspend fun sendText(text: String) = CommandResult.Success
        }

      val registry =
        object : TvDriverRegistry {
          override fun driverFor(device: TvDevice) = fakeDriver
          override fun driverForProtocol(protocol: ProtocolType) = fakeDriver
          override fun defaultProtocolFor(deviceType: DeviceType) = ProtocolType.ANDROID_TV_REMOTE_V2
          override fun allDrivers() = listOf(fakeDriver)
        }

      val fakeDeviceRepo = FakeDeviceRepo()
      val fakeSessionRepo =
        FakeSessionRepo(
          onConnect = { dev ->
            connectedIds.add(dev.id)
            ConnectionState.Connected(dev, dev.capabilities)
          }
        )

      val savedStateHandle =
        SavedStateHandle(
          mapOf(
            "deviceId" to "tv_new",
            "name" to "Bedroom Google TV",
            "hostAddress" to "192.168.1.25",
            "port" to 6466,
            "brand" to DeviceBrand.GOOGLE_TV.name,
            "deviceType" to DeviceType.GOOGLE_TV.name,
            "protocol" to ProtocolType.ANDROID_TV_REMOTE_V2.name,
          )
        )

      val vm =
        PairingViewModel(
          savedStateHandle = savedStateHandle,
          driverRegistry = registry,
          deviceRepository = fakeDeviceRepo,
          connectToDeviceUseCase = ConnectToDeviceUseCase(fakeSessionRepo, fakeDeviceRepo),
          dispatchers = dispatchers,
        )
      mainTestDispatcher.scheduler.advanceUntilIdle()

      // Must remain at DeviceFound for tv_new and NOT leak Connected(tv_prev)
      assertTrue(vm.pairingState.value is PairingState.DeviceFound)
      assertEquals("tv_new", (vm.pairingState.value as PairingState.DeviceFound).device.id)
      assertTrue(connectedIds.isEmpty())

      vm.startPairing()
      mainTestDispatcher.scheduler.advanceUntilIdle()

      assertEquals(1, cancelCount)
      assertEquals(listOf("tv_new"), startedIds)
      assertTrue(vm.pairingState.value is PairingState.PinRequired)
      assertEquals("tv_new", (vm.pairingState.value as PairingState.PinRequired).device.id)
    }

  @Test
  fun `forgetting active connected device disconnects session cleanly in home and devices viewmodels`() =
    runTest {
      val activeTv =
        TvDevice(
          id = "active_tv",
          name = "Active TV",
          brand = DeviceBrand.ANDROID_TV,
          deviceType = DeviceType.ANDROID_TV,
          ipAddress = "192.168.1.44",
          port = 6466,
          protocol = ProtocolType.ANDROID_TV_REMOTE_V2,
          lastConnectedEpochMs = 5000L,
          isPaired = true,
          credentialRefId = "cred_active",
        )
      val fakeDeviceRepo = FakeDeviceRepo(mutableListOf(activeTv))
      val fakeSessionRepo = FakeSessionRepo(initialDevice = activeTv)
      val fakeDriver = FakeSimpleDriver()
      val registry =
        object : TvDriverRegistry {
          override fun driverFor(device: TvDevice) = fakeDriver
          override fun driverForProtocol(protocol: ProtocolType) = fakeDriver
          override fun defaultProtocolFor(deviceType: DeviceType) = ProtocolType.ANDROID_TV_REMOTE_V2
          override fun allDrivers() = listOf(fakeDriver)
        }
      val fakeDiscoveryRepo =
        object : DiscoveryRepository {
          override val discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
          override val discoveryStatus = MutableStateFlow<DiscoveryStatus>(DiscoveryStatus.Idle)
          override suspend fun startScan(timeoutMs: Long) = discoveredDevices
          override fun stopScan() = Unit
          override fun clearResults() = Unit
        }
      val fakeCredRepo =
        object : CredentialRepository {
          override suspend fun storeSecret(aliasId: String, tokenOrSecret: String) = Result.success(aliasId)
          override suspend fun getSecret(credentialRefId: String): Result<String?> = Result.success(null)
          override suspend fun deleteSecret(credentialRefId: String) = Result.success(Unit)
          override suspend fun hasCredential(credentialRefId: String) = false
        }
      val androidProbe =
        AndroidTvProtocolProbe(dispatchers, AndroidTvClientIdentityManager(fakeCredRepo))
      val baseHttp = OkHttpClient()
      val samsungProbe =
        SamsungTizenDeviceProbe(
          OkHttpSamsungNetworkTransport(baseHttp, SamsungScopedTlsProvider(baseHttp), dispatchers)
        )

      val fakeDiagProvider =
        object : ConnectionDiagnosticProvider {
          override suspend fun runDiagnostics(request: DiagnosticRequest) =
            DiagnosticRunBundle(
              report =
                ConnectionDiagnosticReport(
                  reportId = "qa_diag",
                  generatedAtIso = "2026-01-01T00:00:00Z",
                  failureCase = DiagnosticFailureCase.COMPATIBLE_READY,
                  isCompatible = true,
                  plainSummary = "Ready",
                  suggestedActions = emptyList(),
                  phoneWifiConnected = true,
                  phoneIp = "192.168.1.5",
                  phoneSubnetCidr = "192.168.1.0/24",
                  permissionStatus = "Granted",
                  deviceInfo =
                    DiagnosticDeviceInfo(
                      deviceName = request.targetName ?: request.targetHost,
                      manufacturer = "Android",
                      model = "TV",
                      osLabel = "Android TV",
                      ipAddress = request.targetHost,
                      controlPort = 6466,
                      pairingPort = 6467,
                      protocolExpected = "Android TV Remote v2",
                      protocolDetected = "Android TV Remote v2",
                      discoveryMethods = listOf("Manual IP"),
                    ),
                  networkTests = emptyList(),
                  protocolTests = emptyList(),
                  endpointProbes = emptyList(),
                  traceSteps = emptyList(),
                  errorDetails =
                    SafeErrorDetails(
                      safeMessage = "OK",
                      protocolStage = "None",
                      appVersion = "1.0",
                      androidApiLevel = 35,
                    ),
                ),
              compatibilityMatrix =
                DeviceCompatibilityMatrix(
                  deviceId = "qa_diag",
                  deviceName = request.targetName ?: request.targetHost,
                  hostAddress = request.targetHost,
                  overallStatusLabel = "Compatible",
                  entries = emptyList(),
                  supportedProtocols = listOf("Android TV Remote v2"),
                  pairingInstructions = "Enter PIN",
                  knownLimitations = emptyList(),
                ),
            )
        }
      val diagStore = LatestDiagnosticStore()
      val networkMonitor = NetworkMonitor(context)

      val homeVm =
        HomeViewModel(
          context = context,
          networkMonitor = networkMonitor,
          discoveryRepository = fakeDiscoveryRepo,
          sessionRepository = fakeSessionRepo,
          discoverDevicesUseCase = DiscoverDevicesUseCase(fakeDiscoveryRepo),
          connectToDeviceUseCase = ConnectToDeviceUseCase(fakeSessionRepo, fakeDeviceRepo),
          manageSavedDevicesUseCase = ManageSavedDevicesUseCase(fakeDeviceRepo),
          driverRegistry = registry,
          permissionHelper = LocalNetworkPermissionHelper(context),
          protocolProbe = androidProbe,
          samsungProbe = samsungProbe,
          diagnosticProvider = fakeDiagProvider,
          diagnosticStore = diagStore,
        )

      homeVm.forgetDevice("active_tv")
      mainTestDispatcher.scheduler.advanceUntilIdle()
      assertEquals(1, fakeSessionRepo.disconnectCount)
      assertTrue(fakeDeviceRepo.deletedIds.contains("active_tv"))

      // Verify DevicesViewModel also disconnects active device on forget
      val fakeSessionRepo2 = FakeSessionRepo(initialDevice = activeTv)
      val hwCaps = DeviceHardwareCapabilities(context)
      val store = IrProfileStore(context, dispatchers)
      val irAdapter =
        DefaultIrCapabilityAdapter(
          hwCaps,
          object : ConsumerIrTransmitter {
            override fun inspectHardware() = IrHardwareReport(false, emptyList(), "No IR")
            override fun transmit(carrierFrequencyHz: Int, patternMicros: IntArray) =
              Result.failure<Unit>(IllegalStateException("No IR"))
          },
          store,
        )
      val cecAdapter =
        object : CecCapabilityAdapter {
          override fun inspectCecSupport() = CecHardwareReport(false, false, "No CEC")
          override suspend fun sendDisplayPowerViaCecBridge(boxDevice: TvDevice?) =
            CommandResult.NotConnected
          override suspend fun switchInputViaCecBridge(boxDevice: TvDevice?) =
            CommandResult.NotConnected
        }
      val devicesVm =
        DevicesViewModel(
          context = context,
          networkMonitor = networkMonitor,
          manageSavedDevicesUseCase = ManageSavedDevicesUseCase(fakeDeviceRepo),
          connectToDeviceUseCase = ConnectToDeviceUseCase(fakeSessionRepo2, fakeDeviceRepo),
          sessionRepository = fakeSessionRepo2,
          driverRegistry = registry,
          deviceGroupManager = DeviceGroupManager(fakeDeviceRepo, cecAdapter, irAdapter, store),
          protocolProbe = androidProbe,
          samsungProbe = samsungProbe,
          diagnosticProvider = fakeDiagProvider,
          diagnosticStore = diagStore,
        )

      devicesVm.forgetDevice("active_tv")
      mainTestDispatcher.scheduler.advanceUntilIdle()
      assertEquals(1, fakeSessionRepo2.disconnectCount)
    }

  @Test
  fun `remote viewmodel updates ir readiness reactively when verified ir profile changes`() =
    runTest {
      val hwCaps = DeviceHardwareCapabilities(context)
      val store = IrProfileStore(context, dispatchers)
      store.clearProfile()

      val emitter =
        object : ConsumerIrTransmitter {
          override fun inspectHardware() =
            IrHardwareReport(
              hasIrEmitter = true,
              carrierFrequencyRangesHz = listOf(36_000..40_000),
              statusMessage = "38 kHz IR emitter ready",
            )
          override fun transmit(carrierFrequencyHz: Int, patternMicros: IntArray) = Result.success(Unit)
        }
      val irAdapter = DefaultIrCapabilityAdapter(hwCaps, emitter, store)
      val cecAdapter =
        object : CecCapabilityAdapter {
          override fun inspectCecSupport() = CecHardwareReport(false, false, "No CEC")
          override suspend fun sendDisplayPowerViaCecBridge(boxDevice: TvDevice?) =
            CommandResult.NotConnected
          override suspend fun switchInputViaCecBridge(boxDevice: TvDevice?) =
            CommandResult.NotConnected
        }
      val fakeDeviceRepo = FakeDeviceRepo()
      val groupManager = DeviceGroupManager(fakeDeviceRepo, cecAdapter, irAdapter, store)
      val sessionRepo = FakeSessionRepo()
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

      val remoteVm =
        RemoteViewModel(
          sessionRepository = sessionRepo,
          settingsRepository = settingsRepo,
          sendRemoteCommandUseCase = SendRemoteCommandUseCase(sessionRepo),
          connectToDeviceUseCase = ConnectToDeviceUseCase(sessionRepo, fakeDeviceRepo),
          deviceGroupManager = groupManager,
        )
      mainTestDispatcher.scheduler.advanceUntilIdle()

      // Save a verified Walton profile AFTER RemoteViewModel creation -> irAvailability updates automatically
      store.saveVerifiedProfile(
        IrCommandProfile(
          id = "walton_nec_qa",
          displayName = "Walton NEC Verified",
          brand = "Walton",
          modelHint = "W32",
          carrierFrequencyHz = 38_000,
          isVerifiedForWalton = true,
          patternsMicros = mapOf(RemoteKey.POWER.name to IrPulseEncoder.encodeNecCommand(0x04, 0x08)),
        )
      )
      // Allow IO DataStore write & flow emission to propagate
      var becameReady = false
      repeat(10) {
        mainTestDispatcher.scheduler.advanceUntilIdle()
        if (remoteVm.uiState.first().irAvailability is IrAvailabilityState.Ready) {
          becameReady = true
          return@repeat
        }
        delay(25)
      }
      assertTrue("RemoteViewModel should reactively emit IrAvailabilityState.Ready", becameReady)
      store.clearProfile()
    }

  @Test
  fun `room database persists devices and deleting walton group preserves primary android box`() =
    runTest {
      val db =
        Room.inMemoryDatabaseBuilder(context, NexRemoteDatabase::class.java)
          .allowMainThreadQueries()
          .build()
      try {
        val fakeCredRepo =
          object : CredentialRepository {
            val deletedAliases = mutableListOf<String>()
            override suspend fun storeSecret(aliasId: String, tokenOrSecret: String) = Result.success(aliasId)
            override suspend fun getSecret(credentialRefId: String): Result<String?> = Result.success(null)
            override suspend fun deleteSecret(credentialRefId: String): Result<Unit> {
              deletedAliases.add(credentialRefId)
              return Result.success(Unit)
            }
            override suspend fun hasCredential(credentialRefId: String) = false
          }
        val fakeDriver = FakeSimpleDriver()
        val registry =
          object : TvDriverRegistry {
            override fun driverFor(device: TvDevice) = fakeDriver
            override fun driverForProtocol(protocol: ProtocolType) = fakeDriver
            override fun defaultProtocolFor(deviceType: DeviceType) = ProtocolType.ANDROID_BOX_BRIDGE
            override fun allDrivers() = listOf(fakeDriver)
          }

        val repo =
          DeviceRepositoryImpl(
            tvDeviceDao = db.tvDeviceDao(),
            waltonGroupDao = db.waltonGroupDao(),
            driverRegistry = registry,
            credentialRepository = fakeCredRepo,
          )

        val box =
          TvDevice(
            id = "box_qa_1",
            name = "Walton Android Box",
            brand = DeviceBrand.WALTON,
            deviceType = DeviceType.WALTON_TV_WITH_BOX,
            ipAddress = "192.168.1.90",
            port = 6466,
            protocol = ProtocolType.WALTON_COMPOSITE,
            lastConnectedEpochMs = null,
            isPaired = false,
          )
        repo.saveOrUpdateDevice(box)
        repo.markPaired(box.id, "cred_box_qa_1")
        repo.saveWaltonGroup(
          name = "Living Room Walton",
          primaryBoxDeviceId = box.id,
          secondaryTvName = "Walton 43",
          secondaryTvModel = "FHD",
          cecEnabled = false,
          irEnabled = false,
        )

        val groups = repo.observeWaltonGroups().first()
        assertEquals(1, groups.size)
        assertEquals("box_qa_1", groups.first().primaryBoxDevice.id)

        // Removing the Walton composite group must NOT delete the primary Android TV Box
        repo.deleteWaltonGroup(groups.first().groupId)
        assertTrue(repo.observeWaltonGroups().first().isEmpty())
        val survivingBox = repo.getDeviceById("box_qa_1")
        assertNotNull(survivingBox)
        assertTrue(survivingBox!!.isPaired)
        assertEquals("cred_box_qa_1", survivingBox.credentialRefId)

        // Forgetting the Box removes both Room entity and Keystore alias
        repo.deleteDevice("box_qa_1")
        assertEquals(null, repo.getDeviceById("box_qa_1"))
        assertTrue(fakeCredRepo.deletedAliases.contains("cred_box_qa_1"))
      } finally {
        db.close()
      }
    }

  private class FakeSimpleDriver : TvRemoteDriver {
    override val protocol = ProtocolType.ANDROID_TV_REMOTE_V2
    override val supportedDeviceTypes = setOf(DeviceType.ANDROID_TV)
    override val supportedCapabilities = setOf(DeviceCapability.DPAD_NAVIGATION)
    override val isProtocolImplemented = true
    override val connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val imeInputState = MutableStateFlow(ImeInputState())
    override val pairingDriver: TvPairingDriver? = null
    override fun capabilityMatrix(): List<CapabilityStatus> = emptyList()
    override suspend fun connect(device: TvDevice) = ConnectionState.Connected(device, supportedCapabilities)
    override suspend fun disconnect() = Unit
    override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
    override suspend fun sendText(text: String) = CommandResult.Success
  }

  private class FakeDeviceRepo(
    initial: MutableList<TvDevice> = mutableListOf()
  ) : DeviceRepository {
    private val flow = MutableStateFlow(initial.toList())
    val deletedIds = mutableListOf<String>()

    override fun observeSavedDevices(): Flow<List<TvDevice>> = flow
    override fun observeWaltonGroups(): Flow<List<WaltonCompositeGroup>> = flowOf(emptyList())
    override suspend fun getDeviceById(deviceId: String): TvDevice? =
      flow.value.firstOrNull { it.id == deviceId }
    override suspend fun saveOrUpdateDevice(device: TvDevice) {
      flow.value = flow.value.filterNot { it.id == device.id } + device
    }
    override suspend fun renameDevice(deviceId: String, newName: String) = Unit
    override suspend fun markPaired(deviceId: String, credentialRefId: String) = Unit
    override suspend fun clearPairing(deviceId: String) = Unit
    override suspend fun updateLastConnected(deviceId: String, timestampMs: Long) = Unit
    override suspend fun deleteDevice(deviceId: String) {
      deletedIds.add(deviceId)
      flow.value = flow.value.filterNot { it.id == deviceId }
    }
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

  private class FakeSessionRepo(
    initialDevice: TvDevice? = null,
    private val onConnect: (TvDevice) -> ConnectionState = { dev ->
      ConnectionState.Connected(dev, dev.capabilities)
    },
  ) : RemoteSessionRepository {
    override val activeDevice = MutableStateFlow(initialDevice)
    override val activeConnection =
      MutableStateFlow<ConnectionState>(
        if (initialDevice != null) ConnectionState.Connected(initialDevice, emptySet())
        else ConnectionState.Disconnected
      )
    override val lastCommandFeedback = MutableStateFlow<CommandResult?>(null)
    override val imeInputState = MutableStateFlow(ImeInputState())
    override val isUserDisconnected = MutableStateFlow(false)
    var disconnectCount = 0

    override suspend fun connect(device: TvDevice): ConnectionState {
      activeDevice.value = device
      return onConnect(device).also { activeConnection.value = it }
    }
    override suspend fun setReconnecting(device: TvDevice, attempt: Int, maxAttempts: Int) = Unit
    override suspend fun disconnect() {
      disconnectCount++
      activeDevice.value = null
      activeConnection.value = ConnectionState.Disconnected
    }
    override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
    override suspend fun sendText(text: String) = CommandResult.Success
    override fun activeCapabilityMatrix(): List<CapabilityStatus> = emptyList()
    override fun clearCommandFeedback() = Unit
  }
}
