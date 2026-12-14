package com.example.nexremote

import android.Manifest
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import org.robolectric.Shadows
import com.example.nexremote.core.common.DefaultDispatcherProvider
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticEngine
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticProvider
import com.example.nexremote.core.diagnostics.ConnectionDiagnosticReport
import com.example.nexremote.core.diagnostics.DiagnosticDeviceInfo
import com.example.nexremote.core.diagnostics.DiagnosticFailureCase
import com.example.nexremote.core.diagnostics.DiagnosticRequest
import com.example.nexremote.core.diagnostics.DiagnosticRunBundle
import com.example.nexremote.core.diagnostics.DiagnosticStepStatus
import com.example.nexremote.core.diagnostics.DiagnosticTestItem
import com.example.nexremote.core.diagnostics.DiagnosticTraceStep
import com.example.nexremote.core.diagnostics.JsonDiagnosticReportExporter
import com.example.nexremote.core.diagnostics.LatestDiagnosticStore
import com.example.nexremote.core.diagnostics.SafeErrorDetails
import com.example.nexremote.core.discovery.DefaultConnectionCapabilityProvider
import com.example.nexremote.core.discovery.NsdLocalDiscoveryService
import com.example.nexremote.core.discovery.ProtocolDetectionResult
import com.example.nexremote.core.discovery.ProtocolDetector
import com.example.nexremote.core.discovery.SsdpDiscoveryService
import com.example.nexremote.core.discovery.SubnetFallbackDiscoveryProvider
import com.example.nexremote.core.hardware.CecHardwareReport
import com.example.nexremote.core.hardware.IrHardwareReport
import com.example.nexremote.core.network.LanConnectivityState
import com.example.nexremote.core.network.LocalNetworkPermissionHelper
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.core.network.SubnetMatchStatus
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.driver.TvPairingDriver
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.CapabilitySupportState
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.CompatibilityMatrixCategory
import com.example.nexremote.domain.model.CompatibilityMatrixEntry
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceCompatibilityMatrix
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.DiscoveryMethod
import com.example.nexremote.domain.model.EndpointCheckStatus
import com.example.nexremote.domain.model.EndpointProbeRecord
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.domain.usecase.ManageSavedDevicesUseCase
import com.example.nexremote.drivers.androidtv.AndroidTvProbeOutcome
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import com.example.nexremote.drivers.walton.CecCapabilityAdapter
import com.example.nexremote.drivers.walton.IrAvailabilityState
import com.example.nexremote.drivers.walton.IrCapabilityAdapter
import com.example.nexremote.drivers.walton.IrCommandProfile
import com.example.nexremote.presentation.components.ManualIpDialog
import com.example.nexremote.presentation.components.ManualVerificationOutcome
import com.example.nexremote.presentation.screens.details.DeviceDetailScreen
import com.example.nexremote.presentation.screens.details.DeviceDetailViewModel
import com.example.nexremote.presentation.screens.diagnostics.DeveloperDiagnosticsScreen
import com.example.nexremote.presentation.screens.diagnostics.DeveloperDiagnosticsViewModel
import com.example.nexremote.presentation.theme.NexRemoteTheme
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DiscoveryAndDiagnosticsTest {

  @get:Rule val composeRule = createComposeRule()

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
  fun `nsd classification distinguishes androidtvremote2, googlecast, tv box, and samsung`() {
    val googleTv =
      NsdLocalDiscoveryService.classifyNsdService(
        name = "Living Room Google TV",
        serviceType = "_androidtvremote2._tcp.",
        txt = mapOf("md" to "GoogleTV"),
      )
    assertEquals(DeviceBrand.GOOGLE_TV, googleTv.brand)
    assertEquals(DeviceType.GOOGLE_TV, googleTv.deviceType)
    assertEquals(CompatibilityStatus.COMPATIBLE_ANDROID_TV_V2, googleTv.compatibility)

    val castOnlyBox =
      NsdLocalDiscoveryService.classifyNsdService(
        name = "Amlogic TV Box",
        serviceType = "_googlecast._tcp.",
        txt = mapOf("md" to "Android Box"),
      )
    assertEquals(DeviceBrand.ANDROID_BOX, castOnlyBox.brand)
    assertEquals(DeviceType.ANDROID_TV_BOX, castOnlyBox.deviceType)
    assertEquals(CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION, castOnlyBox.compatibility)

    val samsung =
      NsdLocalDiscoveryService.classifyNsdService(
        name = "Samsung QN65",
        serviceType = "_samsung-remote._tcp.",
      )
    assertEquals(DeviceBrand.SAMSUNG, samsung.brand)
    assertEquals(DeviceType.SAMSUNG_SMART_TV, samsung.deviceType)
    assertEquals(ProtocolType.SAMSUNG_TIZEN_WS, samsung.protocol)
  }

  @Test
  fun `ssdp xml parser and response classification handle tv, unknown renderer, and ignore routers`() {
    val samsungXml =
      """
      <?xml version="1.0"?>
      <root xmlns="urn:schemas-upnp-org:device-1-0">
        <device>
          <deviceType>urn:samsung.com:device:RemoteControlReceiver:1</deviceType>
          <friendlyName>Living Room Samsung QLED</friendlyName>
          <manufacturer>Samsung Electronics</manufacturer>
          <modelName>QE55Q80</modelName>
          <modelNumber>Tizen 6.5</modelNumber>
        </device>
      </root>
      """.trimIndent()

    val descriptor = SsdpDiscoveryService.parseUpnpDeviceXml(samsungXml)
    assertNotNull(descriptor)
    assertEquals("Living Room Samsung QLED", descriptor!!.friendlyName)
    assertEquals("Samsung Electronics", descriptor.manufacturer)

    val samsungDevice =
      SsdpDiscoveryService.parseSsdpResponse(
        host = "192.168.0.120",
        raw = "HTTP/1.1 200 OK\r\nST: urn:samsung.com:device:RemoteControlReceiver:1\r\nLOCATION: http://192.168.0.120:9197/dmr\r\n",
        descriptor = descriptor,
      )
    assertNotNull(samsungDevice)
    assertEquals(DeviceBrand.SAMSUNG, samsungDevice!!.inferredBrand)
    assertEquals(8002, samsungDevice.port)

    val genericRenderer =
      SsdpDiscoveryService.parseSsdpResponse(
        host = "192.168.0.210",
        raw = "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\nSERVER: Linux UPnP/1.0\r\n",
      )
    assertNotNull(genericRenderer)
    assertEquals(CompatibilityStatus.DETECTED_PROTOCOL_UNKNOWN, genericRenderer!!.compatibilityStatus)

    val router =
      SsdpDiscoveryService.parseSsdpResponse(
        host = "192.168.0.1",
        raw = "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\nSERVER: RouterOS\r\n",
      )
    assertNull(router)
  }

  @Test
  fun `bounded subnet fallback generates only local slash 24 targets excluding self and rejects public ips`() {
    val targets = SubnetFallbackDiscoveryProvider.computeBoundedLocalSubnetTargets("192.168.0.105")
    assertEquals(253, targets.size)
    assertTrue(targets.contains("192.168.0.1"))
    assertTrue(targets.contains("192.168.0.246"))
    assertFalse(targets.contains("192.168.0.105"))
    assertFalse(targets.contains("192.168.0.0"))
    assertFalse(targets.contains("192.168.0.255"))

    assertTrue(SubnetFallbackDiscoveryProvider.computeBoundedLocalSubnetTargets("8.8.8.8").isEmpty())
    assertEquals(
      SubnetMatchStatus.DIFFERENT_SUBNET,
      NetworkMonitor.evaluateSubnetMatch("192.168.1.50", 24, "192.168.0.246").status,
    )
    assertEquals(
      SubnetMatchStatus.SAME_SUBNET,
      NetworkMonitor.evaluateSubnetMatch("192.168.0.50", 24, "192.168.0.246").status,
    )
  }

  @Test
  fun `protocol probe distinguishes connection refused from open non-tls tcp endpoints`() =
    runBlocking {
      val credRepo =
        object : CredentialRepository {
          override suspend fun storeSecret(aliasId: String, tokenOrSecret: String) = Result.success(aliasId)
          override suspend fun getSecret(credentialRefId: String): Result<String?> = Result.success(null)
          override suspend fun deleteSecret(credentialRefId: String) = Result.success(Unit)
          override suspend fun hasCredential(credentialRefId: String) = false
        }
      val probe = AndroidTvProtocolProbe(dispatchers, AndroidTvClientIdentityManager(credRepo))

      // Open a plain TCP socket that accepts and closes cleanly without TLS to simulate a non-TLS service
      ServerSocket(0).use { plainControlServer ->
        val acceptThread =
          Thread {
            runCatching {
              plainControlServer.accept().use { accepted ->
                accepted.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray())
                accepted.getOutputStream().flush()
              }
            }
          }.apply { start() }

        ServerSocket(0).use { closedRefusedHolder ->
          val unusedPairingPort = closedRefusedHolder.localPort
          closedRefusedHolder.close()

          val tlsFailDiag =
            probe.diagnoseEndpoints(
              rawHost = "127.0.0.1",
              controlPortOverride = plainControlServer.localPort,
              pairingPortOverride = unusedPairingPort,
              scanAlternateServices = false,
            )
          assertFalse(tlsFailDiag.outcome is AndroidTvProbeOutcome.Compatible)
          assertEquals(EndpointCheckStatus.TLS_HANDSHAKE_FAILED, tlsFailDiag.controlProbe.status)
          assertEquals(EndpointCheckStatus.CONNECTION_REFUSED, tlsFailDiag.pairingProbe.status)
        }
        acceptThread.join(1_000L)
      }
    }

  @Test
  fun `diagnostic engine classifies case A, case B, and exporter redacts secrets`() =
    runTest {
      val app = context as Application
      val shadowApp = Shadows.shadowOf(app)
      shadowApp.denyPermissions(Manifest.permission.INTERNET)

      val permHelper = LocalNetworkPermissionHelper(context)
      val registry = createRegistry()
      val capProvider = createCapabilityProvider(registry)
      val stubDetector =
        object : ProtocolDetector {
          override suspend fun detectProtocols(
            host: String,
            preferredType: DeviceType?,
            controlPortOverride: Int?,
            pairingPortOverride: Int?,
          ) =
            ProtocolDetectionResult(
              host = host,
              isReachable = false,
              androidTvV2Ready = false,
              samsungTizenReady = false,
              pairingPort6467Reachable = false,
              controlPort6466Reachable = false,
              samsungPort8001Open = false,
              samsungPort8002TlsOpen = false,
              samsungStandbyDetected = false,
              detectedProtocolName = "None",
              recommendedProtocol = ProtocolType.UNCONFIGURED,
              recommendedPort = 6466,
              alternateServices = emptyList(),
              testedEndpoints = emptyList(),
              summary = "No Wi-Fi",
            )
        }

      val engine =
        ConnectionDiagnosticEngine(
          context = context,
          networkMonitor = NetworkMonitor(context),
          permissionHelper = permHelper,
          protocolDetector = stubDetector,
          capabilityProvider = capProvider,
        )

      val caseABundle =
        engine.runDiagnostics(
          DiagnosticRequest(
            targetHost = "192.168.0.246",
            targetName = "GoogleTV",
          )
        )
      assertEquals(DiagnosticFailureCase.CASE_A_PERMISSION_DENIED, caseABundle.report.failureCase)

      // Now grant permission and explicitly disconnect all networks to verify CASE_B_NO_WIFI_OR_LAN
      shadowApp.grantPermissions(Manifest.permission.INTERNET)
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
      Shadows.shadowOf(cm).clearAllNetworks()
      val bundle =
        engine.runDiagnostics(
          DiagnosticRequest(
            targetHost = "192.168.0.246",
            targetName = "GoogleTV",
            knownModel = "GoogleTV",
            knownOsLabel = "Android 24.0",
          )
        )

      assertEquals(DiagnosticFailureCase.CASE_B_NO_WIFI_OR_LAN, bundle.report.failureCase)
      assertFalse(bundle.report.isCompatible)
      assertEquals(12, bundle.compatibilityMatrix.entries.size)

      val exporter = JsonDiagnosticReportExporter()
      val reportWithSensitiveWords =
        bundle.report.copy(
          plainSummary = "token=secret_abc123 password=my_pw -----BEGIN CERTIFICATE-----\nXYZ\n-----END CERTIFICATE-----"
        )
      val text = exporter.toReadableText(reportWithSensitiveWords)
      val json = exporter.toJson(reportWithSensitiveWords)
      assertFalse(text.contains("secret_abc123"))
      assertFalse(text.contains("my_pw"))
      assertFalse(text.contains("BEGIN CERTIFICATE"))
      assertFalse(json.contains("secret_abc123"))
      assertTrue(json.contains("\"reportId\""))
    }

  @Test
  fun `manual ip dialog auto detect mode shows retry, clear error, and opens diagnostics`() {
    var diagnosticsHost: String? = null

    composeRule.setContent {
      NexRemoteTheme {
        ManualIpDialog(
          onDismiss = {},
          lanState =
            LanConnectivityState(
              isLocalNetworkAvailable = true,
              isWifiConnected = true,
              isEthernetConnected = false,
              transportLabel = "Wi-Fi",
              localIpv4Address = "192.168.0.100",
              subnetPrefixLength = 24,
              subnetCidr = "192.168.0.0/24",
            ),
          onVerifySmart = { host, _, _, _ ->
            ManualVerificationOutcome(
              isCompatible = false,
              resolvedHost = host,
              resolvedName = "Target ($host)",
              resolvedPort = 6466,
              resolvedBrand = DeviceBrand.ANDROID_TV,
              resolvedType = DeviceType.ANDROID_TV,
              resolvedProtocol = ProtocolType.ANDROID_TV_REMOTE_V2,
              detectedProtocolSummary = "ADB TCP (5555)",
              plainExplanation = "Device at $host answered on ADB (5555), not Android TV Remote v2.",
              suggestedFix = "Check Android TV Remote Service on the box.",
              errorMessage = "Device at $host answered on ADB (5555), not Android TV Remote v2.",
            )
          },
          onOpenDiagnostics = { host, _ -> diagnosticsHost = host },
          onConfirm = { _, _, _, _, _ -> },
        )
      }
    }

    composeRule.onNodeWithTag("manual_mode_auto_detect").assertIsDisplayed()
    composeRule.onNodeWithTag("manual_advanced_toggle").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("manual_ip_input").performScrollTo().performTextInput("192.168.0.246")
    composeRule.onNodeWithTag("manual_ip_save_button").performClick()

    composeRule.waitForIdle()
    composeRule.onNodeWithTag("manual_ip_error_text").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("manual_ip_retry_button").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("manual_ip_diagnostics_button").performScrollTo().performClick()
    assertEquals("192.168.0.246", diagnosticsHost)

    composeRule.onNodeWithTag("manual_ip_clear_error_button").performScrollTo().performClick()
    composeRule.onNodeWithTag("manual_ip_error_text").assertDoesNotExist()
  }

  @Test
  fun `developer diagnostics screen renders sections A to F, copy notice, and json export`() {
    val store = LatestDiagnosticStore()
    val sampleReport = sampleDiagnosticReport("192.168.0.246")
    val sampleMatrix = sampleMatrix("192.168.0.246")
    store.recordReport(sampleReport, sampleMatrix)

    val provider =
      object : ConnectionDiagnosticProvider {
        override suspend fun runDiagnostics(request: DiagnosticRequest) =
          DiagnosticRunBundle(sampleReport, sampleMatrix)
      }

    val vm =
      DeveloperDiagnosticsViewModel(
        savedStateHandle = SavedStateHandle(mapOf("hostAddress" to "192.168.0.246")),
        diagnosticProvider = provider,
        exporter = JsonDiagnosticReportExporter(),
        diagnosticStore = store,
        deviceRepository = createNoOpDeviceRepo(),
      )

    composeRule.setContent {
      NexRemoteTheme {
        DeveloperDiagnosticsScreen(
          onBackClick = {},
          viewModel = vm,
        )
      }
    }

    composeRule.onNodeWithTag("diagnostics_classification_card").assertIsDisplayed()
    val listNode = composeRule.onNodeWithTag("diagnostics_lazy_list")
    listNode.performScrollToNode(hasTestTag("diagnostics_section_device"))
    composeRule.onNodeWithTag("diagnostics_section_device").assertIsDisplayed()
    listNode.performScrollToNode(hasTestTag("diagnostics_section_network"))
    composeRule.onNodeWithTag("diagnostics_section_network").assertIsDisplayed()
    listNode.performScrollToNode(hasTestTag("diagnostics_section_protocol"))
    composeRule.onNodeWithTag("diagnostics_section_protocol").assertIsDisplayed()
    listNode.performScrollToNode(hasTestTag("diagnostics_section_trace"))
    composeRule.onNodeWithTag("diagnostics_section_trace").assertIsDisplayed()
    listNode.performScrollToNode(hasTestTag("diagnostics_section_errors"))
    composeRule.onNodeWithTag("diagnostics_section_errors").assertIsDisplayed()

    listNode.performScrollToNode(hasTestTag("diagnostics_copy_button"))
    composeRule.onNodeWithTag("diagnostics_copy_button").performClick()
    mainTestDispatcher.scheduler.advanceUntilIdle()
    composeRule.waitForIdle()
    listNode.performScrollToNode(hasTestTag("diagnostics_action_notice"))
    composeRule.onNodeWithTag("diagnostics_action_notice").assertIsDisplayed()

    listNode.performScrollToNode(hasTestTag("diagnostics_export_json_button"))
    composeRule.onNodeWithTag("diagnostics_export_json_button").performClick()
    mainTestDispatcher.scheduler.advanceUntilIdle()
    composeRule.waitForIdle()
    listNode.performScrollToNode(hasTestTag("diagnostics_json_preview"))
    composeRule.onNodeWithTag("diagnostics_json_preview").assertIsDisplayed()
  }

  @Test
  fun `device detail screen renders endpoints and compatibility matrix`() {
    val store = LatestDiagnosticStore()
    val discovered =
      DiscoveredDevice(
        id = "dev_gtv_246",
        name = "GoogleTV",
        hostAddress = "192.168.0.246",
        port = 6466,
        serviceType = "_googlecast._tcp.",
        inferredBrand = DeviceBrand.ANDROID_BOX,
        inferredDeviceType = DeviceType.ANDROID_TV_BOX,
        protocolHint = ProtocolType.ANDROID_TV_REMOTE_V2,
        compatibilityStatus = CompatibilityStatus.COMPATIBLE_PAIRING_REQUIRED,
        manufacturer = "Amlogic",
        model = "GoogleTV",
        osLabel = "Android 24.0",
        discoveryMethods = setOf(DiscoveryMethod.MDNS_NSD),
        testedEndpoints =
          listOf(
            EndpointProbeRecord(
              port = 6467,
              label = "Android TV Pairing (6467)",
              status = EndpointCheckStatus.OPEN_TLS_VERIFIED,
              latencyMs = 14L,
              detail = "TLSv1.2 verified",
            )
          ),
      )
    store.recordDiscoveredDevices(listOf(discovered))
    val sampleReport = sampleDiagnosticReport("192.168.0.246")
    val sampleMatrix = sampleMatrix("192.168.0.246")

    val registry = createRegistry()
    val capProvider = createCapabilityProvider(registry)
    val diagProvider =
      object : ConnectionDiagnosticProvider {
        override suspend fun runDiagnostics(request: DiagnosticRequest) =
          DiagnosticRunBundle(sampleReport, sampleMatrix)
      }
    val fakeDeviceRepo = createNoOpDeviceRepo()
    val fakeSessionRepo =
      object : RemoteSessionRepository {
        override val activeDevice = MutableStateFlow<TvDevice?>(null)
        override val activeConnection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
        override val lastCommandFeedback = MutableStateFlow<CommandResult?>(null)
        override val imeInputState = MutableStateFlow(ImeInputState())
        override val isUserDisconnected = MutableStateFlow(false)
        override suspend fun connect(device: TvDevice) = ConnectionState.Connected(device, device.capabilities)
        override suspend fun setReconnecting(device: TvDevice, attempt: Int, maxAttempts: Int) = Unit
        override suspend fun disconnect() = Unit
        override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
        override suspend fun sendText(text: String) = CommandResult.Success
        override fun activeCapabilityMatrix() = emptyList<com.example.nexremote.domain.model.CapabilityStatus>()
        override fun clearCommandFeedback() = Unit
      }

    val vm =
      DeviceDetailViewModel(
        savedStateHandle =
          SavedStateHandle(
            mapOf(
              "deviceId" to "dev_gtv_246",
              "hostAddress" to "192.168.0.246",
            )
          ),
        deviceRepository = fakeDeviceRepo,
        manageSavedDevicesUseCase = ManageSavedDevicesUseCase(fakeDeviceRepo),
        connectToDeviceUseCase = ConnectToDeviceUseCase(fakeSessionRepo, fakeDeviceRepo),
        driverRegistry = registry,
        capabilityProvider = capProvider,
        diagnosticProvider = diagProvider,
        diagnosticStore = store,
      )
    mainTestDispatcher.scheduler.advanceUntilIdle()

    var openedDiagHost: String? = null
    composeRule.setContent {
      NexRemoteTheme {
        DeviceDetailScreen(
          onBackClick = {},
          onPairDevice = {},
          onOpenDiagnostics = { host, _, _ -> openedDiagHost = host },
          viewModel = vm,
        )
      }
    }

    composeRule.onAllNodesWithText("GoogleTV").onFirst().assertIsDisplayed()
    val detailList = composeRule.onNodeWithTag("device_detail_lazy_list")
    detailList.performScrollToNode(hasTestTag("device_detail_endpoints_card"))
    composeRule.onNodeWithTag("device_detail_endpoints_card").assertIsDisplayed()
    detailList.performScrollToNode(hasText("COMPATIBILITY MATRIX"))
    composeRule.onNodeWithText("COMPATIBILITY MATRIX").assertIsDisplayed()
    detailList.performScrollToNode(hasTestTag("device_detail_diagnostics_button"))
    composeRule.onNodeWithTag("device_detail_diagnostics_button").performClick()
    assertEquals("192.168.0.246", openedDiagHost)
  }

  private fun createRegistry(): TvDriverRegistry {
    val simpleDriver =
      object : TvRemoteDriver {
        override val protocol = ProtocolType.ANDROID_TV_REMOTE_V2
        override val supportedDeviceTypes = setOf(DeviceType.ANDROID_TV, DeviceType.ANDROID_TV_BOX)
        override val supportedCapabilities =
          setOf(
            DeviceCapability.DPAD_NAVIGATION,
            DeviceCapability.VOLUME_CONTROL,
            DeviceCapability.TEXT_INPUT,
            DeviceCapability.POWER_CONTROL,
            DeviceCapability.MEDIA_PLAYBACK,
          )
        override val isProtocolImplemented = true
        override val connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
        override val imeInputState = MutableStateFlow(ImeInputState())
        override val pairingDriver: TvPairingDriver? = null
        override fun capabilityMatrix() = emptyList<com.example.nexremote.domain.model.CapabilityStatus>()
        override suspend fun connect(device: TvDevice) = ConnectionState.Connected(device, supportedCapabilities)
        override suspend fun disconnect() = Unit
        override suspend fun sendCommand(command: RemoteCommand) = CommandResult.Success
        override suspend fun sendText(text: String) = CommandResult.Success
      }
    return object : TvDriverRegistry {
      override fun driverFor(device: TvDevice) = simpleDriver
      override fun driverForProtocol(protocol: ProtocolType) = simpleDriver
      override fun defaultProtocolFor(deviceType: DeviceType) = ProtocolType.ANDROID_TV_REMOTE_V2
      override fun allDrivers() = listOf(simpleDriver)
    }
  }

  private fun createCapabilityProvider(registry: TvDriverRegistry): DefaultConnectionCapabilityProvider {
    val cec =
      object : CecCapabilityAdapter {
        override fun inspectCecSupport() = CecHardwareReport(false, false, "Unavailable")
        override suspend fun sendDisplayPowerViaCecBridge(boxDevice: TvDevice?) = CommandResult.NotConnected
        override suspend fun switchInputViaCecBridge(boxDevice: TvDevice?) = CommandResult.NotConnected
      }
    val ir =
      object : IrCapabilityAdapter {
        private val report = IrHardwareReport(false, emptyList(), "Unavailable")
        override fun inspectIrSupport() = report
        override fun inspectWaltonIrAvailabilityCached() = IrAvailabilityState.NoIrHardware(report, "None")
        override suspend fun inspectWaltonIrAvailability() = IrAvailabilityState.NoIrHardware(report, "None")
        override suspend fun sendWaltonIrCommand(command: RemoteCommand) =
          CommandResult.Unsupported(command, "No IR")
      }
    return DefaultConnectionCapabilityProvider(registry, cec, ir)
  }

  private fun createNoOpDeviceRepo(): DeviceRepository =
    object : DeviceRepository {
      override fun observeSavedDevices(): Flow<List<TvDevice>> = flowOf(emptyList())
      override fun observeWaltonGroups(): Flow<List<WaltonCompositeGroup>> = flowOf(emptyList())
      override suspend fun getDeviceById(deviceId: String): TvDevice? = null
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

  private fun sampleDiagnosticReport(host: String) =
    ConnectionDiagnosticReport(
      reportId = "diag_test_01",
      generatedAtIso = "2026-12-13T00:00:00Z",
      failureCase = DiagnosticFailureCase.CASE_D_NO_ATV_V2_SERVICE,
      isCompatible = false,
      plainSummary = "Reachable on Cast/ADB, but Android TV Remote Service v2 (6467/6466) refused.",
      suggestedActions = listOf("Install or enable Android TV Remote Service on the box."),
      phoneWifiConnected = true,
      phoneIp = "192.168.0.100",
      phoneSubnetCidr = "192.168.0.0/24",
      permissionStatus = "Granted",
      deviceInfo =
        DiagnosticDeviceInfo(
          deviceName = "GoogleTV",
          manufacturer = "Amlogic",
          model = "GoogleTV",
          osLabel = "Android 24.0",
          ipAddress = host,
          controlPort = 6466,
          pairingPort = 6467,
          protocolExpected = "Android TV Remote v2",
          protocolDetected = "Cast HTTP (8008), ADB TCP (5555)",
          discoveryMethods = listOf("Manual IP"),
        ),
      networkTests =
        listOf(
          DiagnosticTestItem(
            group = "Network",
            name = "Wi-Fi Interface",
            status = DiagnosticStepStatus.PASS,
            detail = "Phone IP 192.168.0.100",
            timestampIso = "2026-12-13T00:00:00Z",
          )
        ),
      protocolTests =
        listOf(
          DiagnosticTestItem(
            group = "Protocol",
            name = "Android TV Pairing (6467)",
            status = DiagnosticStepStatus.FAIL,
            detail = "Connection refused",
            responseTimeMs = 18L,
            timestampIso = "2026-12-13T00:00:00Z",
          )
        ),
      endpointProbes =
        listOf(
          EndpointProbeRecord(
            port = 6467,
            label = "Android TV Pairing (6467)",
            status = EndpointCheckStatus.CONNECTION_REFUSED,
            latencyMs = 18L,
            detail = "Connection refused",
          )
        ),
      traceSteps =
        listOf(
          DiagnosticTraceStep(
            order = 1,
            stepName = "Wi-Fi / LAN Active",
            status = DiagnosticStepStatus.PASS,
            detail = "Connected",
          )
        ),
      errorDetails =
        SafeErrorDetails(
          exceptionClass = "ConnectException",
          safeMessage = "Refused on 6467/6466",
          protocolStage = "Protocol Verification",
          endpointPort = 6467,
          appVersion = "1.0",
          androidApiLevel = 35,
        ),
    )

  private fun sampleMatrix(host: String) =
    DeviceCompatibilityMatrix(
      deviceId = "dev_gtv_246",
      deviceName = "GoogleTV",
      hostAddress = host,
      overallStatusLabel = "Unsupported / Service Missing",
      entries =
        CompatibilityMatrixCategory.entries.map { cat ->
          CompatibilityMatrixEntry(
            category = cat,
            state =
              if (cat == CompatibilityMatrixCategory.NETWORK_REACHABILITY) {
                CapabilitySupportState.SUPPORTED
              } else {
                CapabilitySupportState.UNSUPPORTED
              },
            evidence = "Diagnostic evidence for ${cat.label}",
          )
        },
      supportedProtocols = listOf("Detected non-remote: Cast HTTP (8008)"),
      pairingInstructions = "Enable Android TV Remote Service v2 on the TV Box.",
      knownLimitations = listOf("ADB TCP (5555) is not auto-paired."),
    )
}
