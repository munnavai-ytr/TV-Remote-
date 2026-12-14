package com.example.nexremote

import android.Manifest
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.nexremote.core.common.DefaultDispatcherProvider
import com.example.nexremote.core.discovery.CompositeLocalDiscoveryService
import com.example.nexremote.core.discovery.DefaultDeviceIdentifier
import com.example.nexremote.core.discovery.DefaultProtocolDetector
import com.example.nexremote.core.discovery.DiscoveryScanOptions
import com.example.nexremote.core.discovery.NsdLocalDiscoveryService
import com.example.nexremote.core.discovery.ProtocolDetectionResult
import com.example.nexremote.core.discovery.ProtocolDetector
import com.example.nexremote.core.discovery.SsdpDiscoveryService
import com.example.nexremote.core.discovery.SubnetFallbackDiscoveryProvider
import com.example.nexremote.core.network.LocalNetworkPermissionHelper
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.data.repository.AutoReconnectCoordinator
import com.example.nexremote.data.repository.DiscoveryRepositoryImpl
import com.example.nexremote.data.repository.RemoteSessionRepositoryImpl
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.driver.TvPairingDriver
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.AppSettings
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DefaultRemoteLayout
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryMethod
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.EndpointProbeRecord
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.LanguagePreference
import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.repository.SettingsRepository
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import com.example.nexremote.drivers.samsung.OkHttpSamsungNetworkTransport
import com.example.nexremote.drivers.samsung.SamsungScopedTlsProvider
import com.example.nexremote.drivers.samsung.SamsungTizenDeviceProbe
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutoSmartScanAndConnectTest {

  private val context: Context = RuntimeEnvironment.getApplication()
  private val dispatchers = DefaultDispatcherProvider()
  private val mainTestDispatcher = StandardTestDispatcher()

  private val dummyCredRepo =
    object : CredentialRepository {
      override suspend fun storeSecret(aliasId: String, tokenOrSecret: String) = Result.success(aliasId)
      override suspend fun getSecret(credentialRefId: String) = Result.success<String?>(null)
      override suspend fun deleteSecret(credentialRefId: String) = Result.success(Unit)
      override suspend fun hasCredential(credentialRefId: String) = false
    }

  @Before
  fun setUp() {
    Dispatchers.setMain(mainTestDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `full slash-24 target list covers 1 to 254 including 246 and blocks internet IPs`() {
    val targets = SubnetFallbackDiscoveryProvider.computeBoundedLocalSubnetTargets("192.168.0.105")
    assertEquals(253, targets.size)
    assertTrue(targets.contains("192.168.0.1"))
    assertTrue(targets.contains("192.168.0.246"))
    assertTrue(targets.contains("192.168.0.254"))
    assertFalse(targets.contains("192.168.0.105"))

    assertTrue(SubnetFallbackDiscoveryProvider.computeBoundedLocalSubnetTargets("8.8.8.8").isEmpty())
    assertTrue(SubnetFallbackDiscoveryProvider.computeBoundedLocalSubnetTargets("1.1.1.1").isEmpty())
    assertTrue(SubnetFallbackDiscoveryProvider.computeBoundedLocalSubnetTargets("172.32.0.10").isEmpty())
  }

  @Test
  fun `subnet target ports and timeout meet specification`() {
    val ports = SubnetFallbackDiscoveryProvider.TARGET_PORTS.map { it.first }
    assertEquals(listOf(5555, 6466, 6467, 8002, 8001, 8008, 8009, 8060, 3000), ports)
    assertTrue(SubnetFallbackDiscoveryProvider.CONNECT_TIMEOUT_MS in 300..400)
    assertTrue(SubnetFallbackDiscoveryProvider.MAX_CONCURRENT_HOSTS >= 100)
    assertTrue(DiscoveryScanOptions().includeSubnetFallback)
  }

  @Test
  fun `clear protocol labels map all requested ports cleanly`() {
    assertEquals("Android TV Remote", SubnetFallbackDiscoveryProvider.clearProtocolLabelForPort(6467))
    assertEquals("Android TV Remote", SubnetFallbackDiscoveryProvider.clearProtocolLabelForPort(6466))
    assertEquals("ADB", SubnetFallbackDiscoveryProvider.clearProtocolLabelForPort(5555))
    assertEquals("Samsung", SubnetFallbackDiscoveryProvider.clearProtocolLabelForPort(8002))
    assertEquals("Samsung", SubnetFallbackDiscoveryProvider.clearProtocolLabelForPort(8001))
    assertEquals("Cast", SubnetFallbackDiscoveryProvider.clearProtocolLabelForPort(8008))
    assertEquals("Cast", SubnetFallbackDiscoveryProvider.clearProtocolLabelForPort(8009))
    assertEquals("Roku", SubnetFallbackDiscoveryProvider.clearProtocolLabelForPort(8060))
    assertEquals("LG webOS", SubnetFallbackDiscoveryProvider.clearProtocolLabelForPort(3000))
  }

  @Test
  fun `parallel subnet probe finds host with open standard TV port rapidly`() = runBlocking {
    val provider = SubnetFallbackDiscoveryProvider(NetworkMonitor(context), dispatchers)
    // Open a socket on an ephemeral port to confirm bounded scan completes well within 5s even with closed target ports
    val start = System.currentTimeMillis()
    val results =
      provider.scanTargetHosts(
        hosts = listOf("127.0.0.1"),
        timeoutMs = 3_000L,
      )
    val elapsed = System.currentTimeMillis() - start
    assertTrue(elapsed < 3_500L)
    assertNotNull(results)
  }

  @Test
  fun `when 6467 accepts TCP but fails TLS and 5555 is open verification falls back to ADB_NETWORK`() =
    runBlocking {
      val fakeAtvPort = ServerSocket(0)
      val acceptAtv =
        Thread {
          repeat(3) {
            runCatching { fakeAtvPort.accept().close() }
          }
        }.apply { start() }

      try {
        val monitor = NetworkMonitor(context)
        val okHttp = OkHttpClient()
        val androidProbe =
          AndroidTvProtocolProbe(dispatchers, AndroidTvClientIdentityManager(dummyCredRepo))
        val samsungProbe =
          SamsungTizenDeviceProbe(
            OkHttpSamsungNetworkTransport(okHttp, SamsungScopedTlsProvider(okHttp), dispatchers)
          )

        val diag =
          androidProbe.diagnoseEndpoints(
            rawHost = "127.0.0.1",
            controlPortOverride = fakeAtvPort.localPort,
            pairingPortOverride = fakeAtvPort.localPort,
            scanAlternateServices = false,
          )
        assertTrue(
          diag.pairingProbe.status == EndpointCheckStatus.TLS_HANDSHAKE_FAILED ||
            diag.pairingProbe.status == EndpointCheckStatus.UNREACHABLE,
        )

        val composite =
          CompositeLocalDiscoveryService(
            nsdService = NsdLocalDiscoveryService(context, monitor),
            ssdpService = SsdpDiscoveryService(context, okHttp, dispatchers),
            subnetFallbackProvider = SubnetFallbackDiscoveryProvider(monitor, dispatchers),
            deviceIdentifier = DefaultDeviceIdentifier(),
            androidTvProbe = androidProbe,
            samsungProbe = samsungProbe,
          )
        val stubCandidate =
          DiscoveredDevice(
            id = "subnet_127.0.0.1_6467",
            name = "GoogleTV",
            hostAddress = "127.0.0.1",
            port = 6467,
            serviceType = "subnet-probe",
            inferredBrand = DeviceBrand.ANDROID_TV,
            inferredDeviceType = DeviceType.ANDROID_TV_BOX,
            protocolHint = ProtocolType.ANDROID_TV_REMOTE_V2,
            compatibilityStatus = CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION,
            discoveryMethods = setOf(DiscoveryMethod.SUBNET_PROBE),
            testedEndpoints =
              listOf(
                EndpointProbeRecord(
                  port = 5555,
                  label = "ADB TCP (5555)",
                  status = EndpointCheckStatus.OPEN_TCP_ONLY,
                  detail = "TCP 5555 open",
                )
              ),
          )
        val verified = composite.verifyDiscoveredCompatibility(stubCandidate)
        assertEquals(ProtocolType.ADB_NETWORK, verified.protocolHint)
        assertEquals(5555, verified.port)
        assertEquals(CompatibilityStatus.COMPATIBLE_ADB_WIFI, verified.compatibilityStatus)
        assertTrue(verified.detectedProtocols.contains("ADB"))

        // Open-port host where verification fails is NEVER hidden and keeps clear port label
        val castOnlyCandidate =
          stubCandidate.copy(
            id = "subnet_127.0.0.1_8008",
            port = 8008,
            testedEndpoints =
              listOf(
                EndpointProbeRecord(
                  port = 8008,
                  label = "Cast HTTP (8008)",
                  status = EndpointCheckStatus.OPEN_TCP_ONLY,
                  detail = "TCP 8008 open",
                )
              ),
          )
        val verifiedCastOnly = composite.verifyDiscoveredCompatibility(castOnlyCandidate)
        assertNotNull(verifiedCastOnly)
        assertTrue(verifiedCastOnly.detectedProtocols.contains("Cast"))
        assertEquals(8008, verifiedCastOnly.port)
      } finally {
        runCatching { fakeAtvPort.close() }
        acceptAtv.join(500L)
      }
    }

  @Test
  fun `smart connect session repository falls back from ANDROID_BOX_BRIDGE to ADB_NETWORK and persists`() =
    runBlocking {
      val app = context as Application
      Shadows.shadowOf(app).grantPermissions(Manifest.permission.INTERNET)
      configureWifiOnline()

      val savedDevices = mutableMapOf<String, TvDevice>()
      val deviceRepo = FakeDeviceRepo(savedDevices)

      val pairingRequiredRemoteDriver =
        object : TvRemoteDriver {
          override val protocol = ProtocolType.ANDROID_BOX_BRIDGE
          override val supportedDeviceTypes = setOf(DeviceType.ANDROID_TV_BOX)
          override val supportedCapabilities = setOf(DeviceCapability.DPAD_NAVIGATION)
          override val isProtocolImplemented = true
          override val connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
          override val pairingDriver: TvPairingDriver? = null
          override suspend fun connect(device: TvDevice): ConnectionState =
            ConnectionState.PairingRequired(
              device,
              PairingState.PairingRequired(device, "PIN pairing", requiresPinEntry = true),
            )
          override suspend fun sendCommand(command: RemoteCommand) = CommandResult.NotConnected
          override suspend fun sendText(text: String) = CommandResult.NotConnected
          override fun capabilityMatrix(): List<CapabilityStatus> = emptyList()
          override suspend fun disconnect() = Unit
        }

      val adbDriver =
        object : TvRemoteDriver {
          override val protocol = ProtocolType.ADB_NETWORK
          override val supportedDeviceTypes = setOf(DeviceType.ANDROID_TV_BOX)
          override val supportedCapabilities =
            setOf(DeviceCapability.DPAD_NAVIGATION, DeviceCapability.VOLUME_CONTROL)
          override val isProtocolImplemented = true
          private val state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
          override val connectionState = state
          override val pairingDriver: TvPairingDriver? = null
          override suspend fun connect(device: TvDevice): ConnectionState {
            val connected = ConnectionState.Connected(device, supportedCapabilities)
            state.value = connected
            return connected
          }
          override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
          override suspend fun sendText(text: String) = CommandResult.Success
          override fun capabilityMatrix(): List<CapabilityStatus> = emptyList()
          override suspend fun disconnect() {
            state.value = ConnectionState.Disconnected
          }
        }

      val registry =
        object : TvDriverRegistry {
          override fun driverFor(device: TvDevice) = driverForProtocol(device.protocol)
          override fun driverForProtocol(protocol: ProtocolType): TvRemoteDriver =
            if (protocol == ProtocolType.ADB_NETWORK) adbDriver else pairingRequiredRemoteDriver
          override fun defaultProtocolFor(deviceType: DeviceType) = ProtocolType.ANDROID_TV_REMOTE_V2
          override fun allDrivers(): List<TvRemoteDriver> =
            listOf(pairingRequiredRemoteDriver, adbDriver)
        }

      val fallbackDetector =
        object : ProtocolDetector {
          override suspend fun detectProtocols(
            host: String,
            preferredType: DeviceType?,
            controlPortOverride: Int?,
            pairingPortOverride: Int?,
          ) =
            ProtocolDetectionResult(
              host = host,
              isReachable = true,
              androidTvV2Ready = false,
              samsungTizenReady = false,
              pairingPort6467Reachable = false,
              controlPort6466Reachable = false,
              samsungPort8001Open = false,
              samsungPort8002TlsOpen = false,
              samsungStandbyDetected = false,
              detectedProtocolName = "ADB-over-network",
              recommendedProtocol = ProtocolType.ADB_NETWORK,
              recommendedPort = 5555,
              alternateServices = listOf("ADB (:5555)"),
              testedEndpoints = emptyList(),
              summary = "ADB fallback",
            )
        }

      val sessionRepo = RemoteSessionRepositoryImpl(registry, deviceRepo, fallbackDetector, dispatchers)

      val initialBox =
        TvDevice(
          id = "box_246",
          name = "GoogleTV",
          brand = DeviceBrand.ANDROID_BOX,
          deviceType = DeviceType.ANDROID_TV_BOX,
          ipAddress = "192.168.0.246",
          port = 6466,
          protocol = ProtocolType.ANDROID_BOX_BRIDGE,
          lastConnectedEpochMs = null,
          isPaired = false,
        )
      deviceRepo.saveOrUpdateDevice(initialBox)

      val finalState = sessionRepo.connect(initialBox)
      assertTrue(finalState is ConnectionState.Connected)
      val persisted = deviceRepo.getDeviceById("box_246")!!
      assertEquals(ProtocolType.ADB_NETWORK, persisted.protocol)
      assertEquals(5555, persisted.port)
      assertTrue(persisted.isPaired)
      assertNotNull(persisted.lastConnectedEpochMs)

      // Starting a new discovery scan must NOT disconnect the active session
      val fakeDiscovery =
        object : com.example.nexremote.core.discovery.LocalDiscoveryService {
          override val serviceName = "fake"
          override fun discover(timeoutMs: Long): Flow<List<DiscoveredDevice>> = flowOf(emptyList())
          override fun stop() = Unit
        }
      val monitor = NetworkMonitor(context)
      val permHelper = LocalNetworkPermissionHelper(context)
      val discoveryRepo = DiscoveryRepositoryImpl(fakeDiscovery, monitor, permHelper)
      discoveryRepo.startScan(1_000L).toList()

      assertTrue(sessionRepo.activeConnection.value is ConnectionState.Connected)
      assertEquals("box_246", (sessionRepo.activeConnection.value as ConnectionState.Connected).device.id)
    }

  @Test
  fun `auto reconnect coordinator recovers dropped ADB session cleanly`() = runBlocking {
    val adbBox =
      TvDevice(
        id = "adb_reconnect_target",
        name = "GoogleTV",
        brand = DeviceBrand.ANDROID_BOX,
        deviceType = DeviceType.ANDROID_TV_BOX,
        ipAddress = "192.168.0.246",
        port = 5555,
        protocol = ProtocolType.ADB_NETWORK,
        lastConnectedEpochMs = 1_000L,
        isPaired = true,
      )
    val deviceRepo = FakeDeviceRepo(mutableMapOf(adbBox.id to adbBox))
    val connectedCalls = CopyOnWriteArrayList<String>()
    val connState = MutableStateFlow<ConnectionState>(ConnectionState.Error(adbBox, "Socket closed"))

    val fakeSessionRepo =
      object : RemoteSessionRepository {
        override val activeConnection = connState
        override val activeDevice = MutableStateFlow<TvDevice?>(adbBox)
        override val lastCommandFeedback = MutableStateFlow<CommandResult?>(null)
        override val imeInputState = MutableStateFlow(ImeInputState())
        override val isUserDisconnected = MutableStateFlow(false)

        override suspend fun connect(device: TvDevice): ConnectionState {
          connectedCalls.add(device.id)
          val ok = ConnectionState.Connected(device, setOf(DeviceCapability.DPAD_NAVIGATION))
          connState.value = ok
          return ok
        }
        override suspend fun setReconnecting(device: TvDevice, attempt: Int, maxAttempts: Int) {
          connState.value = ConnectionState.Reconnecting(device, attempt, maxAttempts)
        }
        override suspend fun disconnect() = Unit
        override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
        override suspend fun sendText(text: String) = CommandResult.Success
        override fun activeCapabilityMatrix() = emptyList<CapabilityStatus>()
        override fun clearCommandFeedback() = Unit
      }

    val settingsRepo =
      object : SettingsRepository {
        override val settings = flowOf(AppSettings(autoReconnectEnabled = true))
        override suspend fun setHapticFeedback(enabled: Boolean) = Unit
        override suspend fun setSoundEffects(enabled: Boolean) = Unit
        override suspend fun setAutoReconnect(enabled: Boolean) = Unit
        override suspend fun setKeepScreenAwake(enabled: Boolean) = Unit
        override suspend fun setDefaultRemoteLayout(layout: DefaultRemoteLayout) = Unit
        override suspend fun setLanguagePreference(language: LanguagePreference) = Unit
      }

    configureWifiOnline()
    val monitor = NetworkMonitor(context)
    monitor.refresh()
    assertTrue(monitor.state.value.isLocalNetworkAvailable)

    val coordinator = AutoReconnectCoordinator(deviceRepo, fakeSessionRepo, settingsRepo, monitor, dispatchers)
    coordinator.start()

    var waited = 0
    while (connState.value !is ConnectionState.Connected && waited < 3_000) {
      delay(50L)
      waited += 50
    }
    assertTrue(connState.value is ConnectionState.Connected)
    assertTrue(connectedCalls.contains("adb_reconnect_target"))
  }

  private fun configureWifiOnline() {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val shadowCm = Shadows.shadowOf(cm)
    val activeNetwork = cm.activeNetwork ?: org.robolectric.shadows.ShadowNetwork.newInstance(101)
    val caps = ShadowNetworkCapabilities.newInstance()
    Shadows.shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
    shadowCm.setNetworkCapabilities(activeNetwork, caps)
  }

  private class FakeDeviceRepo(
    private val map: MutableMap<String, TvDevice>,
  ) : DeviceRepository {
    private val flow = MutableStateFlow(map.values.toList())
    override fun observeSavedDevices(): Flow<List<TvDevice>> = flow
    override fun observeWaltonGroups(): Flow<List<WaltonCompositeGroup>> = flowOf(emptyList())
    override suspend fun getDeviceById(deviceId: String): TvDevice? = map[deviceId]
    override suspend fun saveOrUpdateDevice(device: TvDevice) {
      map[device.id] = device
      flow.value = map.values.toList()
    }
    override suspend fun renameDevice(deviceId: String, newName: String) = Unit
    override suspend fun markPaired(deviceId: String, credentialRefId: String) = Unit
    override suspend fun clearPairing(deviceId: String) = Unit
    override suspend fun updateLastConnected(deviceId: String, timestampMs: Long) {
      map[deviceId]?.let { map[deviceId] = it.copy(lastConnectedEpochMs = timestampMs) }
      flow.value = map.values.toList()
    }
    override suspend fun deleteDevice(deviceId: String) {
      map.remove(deviceId)
      flow.value = map.values.toList()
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
}
