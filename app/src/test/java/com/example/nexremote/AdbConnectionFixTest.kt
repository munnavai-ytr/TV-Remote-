package com.example.nexremote

import android.Manifest
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import com.example.nexremote.core.common.DefaultDispatcherProvider
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticEngine
import com.example.nexremote.core.diagnostics.DiagnosticFailureCase
import com.example.nexremote.core.diagnostics.DiagnosticRequest
import com.example.nexremote.core.discovery.DefaultConnectionCapabilityProvider
import com.example.nexremote.core.discovery.ProtocolDetectionResult
import com.example.nexremote.core.discovery.ProtocolDetector
import com.example.nexremote.core.hardware.CecHardwareReport
import com.example.nexremote.core.hardware.IrHardwareReport
import com.example.nexremote.core.network.LocalNetworkPermissionHelper
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.driver.TvPairingDriver
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.CapabilityStatus
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.drivers.AdbNetworkRemoteDriver
import com.example.nexremote.drivers.walton.CecCapabilityAdapter
import com.example.nexremote.drivers.walton.IrAvailabilityState
import com.example.nexremote.drivers.walton.IrCapabilityAdapter
import com.example.nexremote.presentation.components.DeviceCard
import com.example.nexremote.presentation.components.ManualIpDialog
import com.example.nexremote.presentation.components.ManualVerificationOutcome
import com.example.nexremote.presentation.screens.pairing.PairingViewModel
import com.example.nexremote.presentation.theme.NexRemoteTheme
import java.io.File
import java.net.ServerSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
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
class AdbConnectionFixTest {

  @get:Rule val composeRule = createComposeRule()

  private val context: Context = RuntimeEnvironment.getApplication()
  private val dispatchers = DefaultDispatcherProvider()
  private val mainTestDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(mainTestDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `adb rsa keypair is generated once and reused identically across launches`() {
    File(context.filesDir, "adbkey").delete()
    File(context.filesDir, "adbkey.pub").delete()

    val first = AdbNetworkRemoteDriver.getOrCreateKeyPair(context)
    val privBytesFirst = File(context.filesDir, "adbkey").readBytes()
    val pubBytesFirst = File(context.filesDir, "adbkey.pub").readBytes()

    val second = AdbNetworkRemoteDriver.getOrCreateKeyPair(context)
    val privBytesSecond = File(context.filesDir, "adbkey").readBytes()
    val pubBytesSecond = File(context.filesDir, "adbkey.pub").readBytes()

    assertNotNull(first)
    assertNotNull(second)
    assertArrayEquals(privBytesFirst, privBytesSecond)
    assertArrayEquals(pubBytesFirst, pubBytesSecond)
  }

  @Test
  fun `verifyAdb reports friendly closed-port error and raw exception when port is refused`() =
    runBlocking {
      val closedPort = ServerSocket(0).use { it.localPort }
      val outcome = AdbNetworkRemoteDriver.verifyAdb(context, "127.0.0.1", closedPort)
      assertFalse(outcome.isSuccess)
      assertFalse(outcome.tcpReachable)
      assertTrue(outcome.isPortClosed)
      assertTrue(outcome.friendlyMessage.contains("closed on the box"))
      assertNotNull(outcome.rawException)
      assertTrue(outcome.rawException!!.contains("Exception"))
    }

  @Test
  fun `verifyAdb reports wait-for-allow message when tcp succeeds but adb handshake closes or rejects`() =
    runBlocking {
      ServerSocket(0).use { server ->
        val acceptThread =
          Thread {
            runCatching {
              server.accept().use { socket ->
                // Immediately drop connection after TCP accept without ADB CNXN
              }
            }
          }.apply { start() }

        val outcome = AdbNetworkRemoteDriver.verifyAdb(context, "127.0.0.1", server.localPort)
        acceptThread.join(1_000L)

        assertFalse(outcome.isSuccess)
        assertTrue(outcome.tcpReachable)
        assertTrue(outcome.isAuthTimeout)
        assertEquals(
          "Tap Allow (Always allow) on the TV with the box remote, then press Retry.",
          outcome.friendlyMessage,
        )
        assertNotNull(outcome.rawException)
      }
    }

  @Test
  fun `device card for ADB_NETWORK shows Connect action and never Pair`() {
    val adbDevice =
      TvDevice(
        id = "adb_box_1",
        name = "Android TV Box (ADB)",
        brand = DeviceBrand.ANDROID_BOX,
        deviceType = DeviceType.ANDROID_TV_BOX,
        ipAddress = "192.168.0.246",
        port = 5555,
        protocol = ProtocolType.ADB_NETWORK,
        lastConnectedEpochMs = null,
        isPaired = true,
      )

    composeRule.setContent {
      NexRemoteTheme {
        DeviceCard(
          device = adbDevice,
          isConnected = false,
          onPrimaryAction = {},
          onPairClick = {},
        )
      }
    }

    composeRule.onNodeWithTag("device_connect_button_adb_box_1").assertIsDisplayed()
    composeRule.onNodeWithText("Connect").assertIsDisplayed()
    composeRule.onNodeWithTag("device_pair_button_adb_box_1").assertDoesNotExist()
  }

  @Test
  fun `pairing viewmodel connects ADB_NETWORK directly without No pairing driver registered error`() =
    runTest {
      val fakeDriver =
        object : TvRemoteDriver {
          override val protocol = ProtocolType.ADB_NETWORK
          override val supportedDeviceTypes = setOf(DeviceType.ANDROID_TV_BOX)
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
      val registry =
        object : TvDriverRegistry {
          override fun driverFor(device: TvDevice) = fakeDriver
          override fun driverForProtocol(protocol: ProtocolType) = fakeDriver
          override fun defaultProtocolFor(deviceType: DeviceType) = ProtocolType.ADB_NETWORK
          override fun allDrivers() = listOf(fakeDriver)
        }
      val savedDevices = MutableStateFlow<List<TvDevice>>(emptyList())
      val repo =
        object : DeviceRepository {
          override fun observeSavedDevices(): Flow<List<TvDevice>> = savedDevices
          override fun observeWaltonGroups(): Flow<List<WaltonCompositeGroup>> = flowOf(emptyList())
          override suspend fun getDeviceById(deviceId: String) = savedDevices.value.firstOrNull { it.id == deviceId }
          override suspend fun saveOrUpdateDevice(device: TvDevice) {
            savedDevices.value = savedDevices.value.filterNot { it.id == device.id } + device
          }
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
      val sessionRepo =
        object : RemoteSessionRepository {
          override val activeDevice = MutableStateFlow<TvDevice?>(null)
          override val activeConnection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
          override val lastCommandFeedback = MutableStateFlow<CommandResult?>(null)
          override val imeInputState = MutableStateFlow(ImeInputState())
          override val isUserDisconnected = MutableStateFlow(false)
          override suspend fun connect(device: TvDevice): ConnectionState {
            activeDevice.value = device
            return ConnectionState.Connected(device, device.capabilities).also {
              activeConnection.value = it
            }
          }
          override suspend fun setReconnecting(device: TvDevice, attempt: Int, maxAttempts: Int) = Unit
          override suspend fun disconnect() = Unit
          override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
          override suspend fun sendText(text: String) = CommandResult.Success
          override fun activeCapabilityMatrix(): List<CapabilityStatus> = emptyList()
          override fun clearCommandFeedback() = Unit
        }

      val vm =
        PairingViewModel(
          savedStateHandle =
            SavedStateHandle(
              mapOf(
                "deviceId" to "adb_1",
                "name" to "Living Room Box",
                "hostAddress" to "192.168.0.246",
                "port" to 5555,
                "brand" to DeviceBrand.ANDROID_BOX.name,
                "deviceType" to DeviceType.ANDROID_TV_BOX.name,
                "protocol" to ProtocolType.ADB_NETWORK.name,
              )
            ),
          driverRegistry = registry,
          deviceRepository = repo,
          connectToDeviceUseCase = ConnectToDeviceUseCase(sessionRepo, repo),
          dispatchers = dispatchers,
        )
      mainTestDispatcher.scheduler.advanceUntilIdle()

      assertTrue(vm.pairingState.value is PairingState.Connected)
      assertTrue(savedDevices.value.first().isPaired)
    }

  @Test
  fun `diagnostic engine for ADB_NETWORK tests port 5555 and never returns Remote v2 CASE_E`() =
    runBlocking {
      val app = context as Application
      Shadows.shadowOf(app).grantPermissions(Manifest.permission.INTERNET)

      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
      val shadowCm = Shadows.shadowOf(cm)
      val activeNetwork = cm.activeNetwork ?: org.robolectric.shadows.ShadowNetwork.newInstance(1)
      val caps = ShadowNetworkCapabilities.newInstance()
      Shadows.shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
      shadowCm.setNetworkCapabilities(activeNetwork, caps)

      val simpleDriver =
        object : TvRemoteDriver {
          override val protocol = ProtocolType.ADB_NETWORK
          override val supportedDeviceTypes = setOf(DeviceType.ANDROID_TV_BOX)
          override val supportedCapabilities = setOf(DeviceCapability.DPAD_NAVIGATION)
          override val isProtocolImplemented = true
          override val connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
          override val imeInputState = MutableStateFlow(ImeInputState())
          override val pairingDriver: TvPairingDriver? = null
          override fun capabilityMatrix() = emptyList<CapabilityStatus>()
          override suspend fun connect(device: TvDevice) = ConnectionState.Connected(device, supportedCapabilities)
          override suspend fun disconnect() = Unit
          override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
          override suspend fun sendText(text: String) = CommandResult.Success
        }
      val registry =
        object : TvDriverRegistry {
          override fun driverFor(device: TvDevice) = simpleDriver
          override fun driverForProtocol(protocol: ProtocolType) = simpleDriver
          override fun defaultProtocolFor(deviceType: DeviceType) = ProtocolType.ADB_NETWORK
          override fun allDrivers() = listOf(simpleDriver)
        }
      val cec =
        object : CecCapabilityAdapter {
          override fun inspectCecSupport() = CecHardwareReport(false, false, "Unavailable")
          override suspend fun sendDisplayPowerViaCecBridge(boxDevice: TvDevice?) = CommandResult.NotConnected
          override suspend fun switchInputViaCecBridge(boxDevice: TvDevice?) = CommandResult.NotConnected
        }
      val ir =
        object : IrCapabilityAdapter {
          private val r = IrHardwareReport(false, emptyList(), "None")
          override fun inspectIrSupport() = r
          override fun inspectWaltonIrAvailabilityCached() = IrAvailabilityState.NoIrHardware(r, "None")
          override suspend fun inspectWaltonIrAvailability() = IrAvailabilityState.NoIrHardware(r, "None")
          override suspend fun sendWaltonIrCommand(command: RemoteCommand) = CommandResult.NotConnected
        }
      val capProvider = DefaultConnectionCapabilityProvider(registry, cec, ir)
      val neverCalledDetector =
        object : ProtocolDetector {
          override suspend fun detectProtocols(
            host: String,
            preferredType: DeviceType?,
            controlPortOverride: Int?,
            pairingPortOverride: Int?,
          ): ProtocolDetectionResult {
            throw AssertionError("Remote v2 ProtocolDetector must NOT run for ADB_NETWORK diagnostics")
          }
        }
      val engine =
        ConnectionDiagnosticEngine(
          context = context,
          networkMonitor = NetworkMonitor(context),
          permissionHelper = LocalNetworkPermissionHelper(context),
          protocolDetector = neverCalledDetector,
          capabilityProvider = capProvider,
        )

      val closedPort = ServerSocket(0).use { it.localPort }
      val bundle =
        engine.runDiagnostics(
          DiagnosticRequest(
            targetHost = "127.0.0.1",
            targetName = "ADB Box",
            expectedProtocol = ProtocolType.ADB_NETWORK,
            controlPortOverride = closedPort,
          )
        )

      assertNotEquals(
        DiagnosticFailureCase.CASE_E_PROTOCOL_MISMATCH_OR_TLS_REJECTED,
        bundle.report.failureCase,
      )
      assertNotEquals(
        DiagnosticFailureCase.CASE_D_NO_ATV_V2_SERVICE,
        bundle.report.failureCase,
      )
      assertEquals(ProtocolType.ADB_NETWORK.displayName, bundle.report.deviceInfo.protocolExpected)
      assertTrue(bundle.report.endpointProbes.any { it.port == closedPort && it.label.contains("ADB") })
    }

  @Test
  fun `manual ip dialog displays raw exception text on adb failure and Save & Connect on success`() {
    var shouldSucceed = false
    var confirmed = false

    composeRule.setContent {
      NexRemoteTheme {
        ManualIpDialog(
          onDismiss = {},
          onVerifySmart = { host, _, _, _ ->
            if (!shouldSucceed) {
              ManualVerificationOutcome(
                isCompatible = false,
                resolvedHost = host,
                resolvedName = "Box ($host)",
                resolvedPort = 5555,
                resolvedBrand = DeviceBrand.ANDROID_BOX,
                resolvedType = DeviceType.ANDROID_TV_BOX,
                resolvedProtocol = ProtocolType.ADB_NETWORK,
                detectedProtocolSummary = "ADB-over-network (5555)",
                plainExplanation = "Port 5555 is closed on the box. Network ADB is not enabled.",
                errorMessage = "Port 5555 is closed on the box. Network ADB is not enabled.",
                rawExceptionInfo = "ConnectException: Connection refused",
              )
            } else {
              ManualVerificationOutcome(
                isCompatible = true,
                resolvedHost = host,
                resolvedName = "Box ($host)",
                resolvedPort = 5555,
                resolvedBrand = DeviceBrand.ANDROID_BOX,
                resolvedType = DeviceType.ANDROID_TV_BOX,
                resolvedProtocol = ProtocolType.ADB_NETWORK,
                detectedProtocolSummary = "ADB-over-network (5555)",
                plainExplanation = "ADB Wi-Fi verified on port 5555.",
              )
            }
          },
          onConfirm = { _, _, _, _, _ -> confirmed = true },
          onConfirmOutcome = { confirmed = true },
        )
      }
    }

    composeRule.onNodeWithTag("manual_mode_adb_wifi").performScrollTo().performClick()
    composeRule.onNodeWithTag("manual_ip_input").performScrollTo().performTextInput("192.168.0.246")
    composeRule.onNodeWithTag("manual_ip_save_button").performClick()
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("manual_ip_error_text").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("manual_ip_raw_error_text").performScrollTo().assertIsDisplayed()

    shouldSucceed = true
    composeRule.onNodeWithTag("manual_ip_retry_button").performScrollTo().performClick()
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("manual_ip_verified_card").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("manual_ip_connect_verified_button").performScrollTo().performClick()
    assertTrue(confirmed)
  }
}
