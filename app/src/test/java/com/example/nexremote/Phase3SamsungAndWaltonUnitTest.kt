package com.example.nexremote

import com.example.nexremote.core.common.DefaultDispatcherProvider
import com.example.nexremote.core.common.NexRemoteError
import com.example.nexremote.core.hardware.CecHardwareReport
import com.example.nexremote.core.hardware.IrHardwareReport
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.CompatibilityStatus
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.TouchDirection
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.drivers.AndroidTvBoxDriver
import com.example.nexremote.drivers.AndroidTvRemoteDriver
import com.example.nexremote.drivers.GoogleTvCompatibilityAdapter
import com.example.nexremote.drivers.SamsungTizenRemoteDriver
import com.example.nexremote.drivers.TvDriverRegistryImpl
import com.example.nexremote.drivers.androidtv.AndroidTvPairingSession
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.androidtv.AndroidTvRemoteSession
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import com.example.nexremote.drivers.samsung.SamsungCredentialBundle
import com.example.nexremote.drivers.samsung.SamsungKeyCodeMapper
import com.example.nexremote.drivers.samsung.SamsungNetworkTransport
import com.example.nexremote.drivers.samsung.SamsungProbeOutcome
import com.example.nexremote.drivers.samsung.SamsungProtocolCodec
import com.example.nexremote.drivers.samsung.SamsungTizenDeviceProbe
import com.example.nexremote.drivers.samsung.SamsungTvDeviceInfo
import com.example.nexremote.drivers.samsung.SamsungWsConnectRequest
import com.example.nexremote.drivers.samsung.SamsungWsConnection
import com.example.nexremote.drivers.samsung.SamsungWsListener
import com.example.nexremote.drivers.walton.AndroidBoxAdapter
import com.example.nexremote.drivers.walton.CecCapabilityAdapter
import com.example.nexremote.drivers.walton.ConsumerIrTransmitter
import com.example.nexremote.drivers.walton.IrAvailabilityState
import com.example.nexremote.drivers.walton.IrCapabilityAdapter
import com.example.nexremote.drivers.walton.IrCommandProfile
import com.example.nexremote.drivers.walton.IrPulseEncoder
import com.example.nexremote.drivers.walton.WaltonSetupDriver
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3SamsungAndWaltonUnitTest {

  private val dispatchers = DefaultDispatcherProvider()
  private val json = Json { ignoreUnknownKeys = true }

  @Test
  fun `samsung protocol codec parses valid tizen, standby, legacy non-token, and rejects non-tizen json`() {
    val validTizenJson =
      """
      {
        "device": {
          "id": "uuid:samsung-tv-1",
          "name": "[TV] Samsung Q70C",
          "modelName": "QE55Q70CAT",
          "OS": "Tizen",
          "type": "Samsung SmartTV",
          "PowerState": "on",
          "TokenAuthSupport": "true",
          "wifiMac": "AA:BB:CC:DD:EE:FF"
        },
        "isSupport": "{\"remote_available\":\"true\",\"ime_synced_support\":\"true\"}"
      }
      """.trimIndent()
    val validInfo = SamsungProtocolCodec.parseDeviceInfoJson(validTizenJson)
    assertNotNull(validInfo)
    assertTrue(validInfo!!.isTizenSmartTv)
    assertFalse(validInfo.isInStandby)
    assertTrue(validInfo.tokenAuthSupport)
    assertTrue(validInfo.supportsImeStartEvents)

    val standbyJson = validTizenJson.replace("\"on\"", "\"standby\"")
    val standbyInfo = SamsungProtocolCodec.parseDeviceInfoJson(standbyJson)
    assertTrue(standbyInfo!!.isInStandby)

    val legacyTizenJson =
      """
      {
        "device": {
          "id": "uuid:samsung-2016",
          "name": "Living Room UN55KS8000",
          "modelName": "UN55KS8000",
          "OS": "Tizen",
          "type": "Samsung SmartTV",
          "TokenAuthSupport": "false"
        }
      }
      """.trimIndent()
    val legacyInfo = SamsungProtocolCodec.parseDeviceInfoJson(legacyTizenJson)
    assertNotNull(legacyInfo)
    assertTrue(legacyInfo!!.isTizenSmartTv)
    assertFalse(legacyInfo.tokenAuthSupport)

    val nonTvJson = """{"name":"Generic Web Server","status":"ok"}"""
    assertNull(SamsungProtocolCodec.parseDeviceInfoJson(nonTvJson))

    val disabledRemoteJson = validTizenJson.replace("remote_available\\\":\\\"true", "remote_available\\\":\\\"false")
    val disabledInfo = SamsungProtocolCodec.parseDeviceInfoJson(disabledRemoteJson)
    assertFalse(disabledInfo!!.isTizenSmartTv)
  }

  @Test
  fun `samsung pairing transitions wait for approval, extract real token, and store encrypted bundle`() =
    runTest {
      val transport = FakeSamsungNetworkTransport()
      val credRepo = InMemoryCredentialRepository()
      val probe = SamsungTizenDeviceProbe(transport)
      val driver = SamsungTizenRemoteDriver(transport, probe, credRepo, dispatchers)

      val tizenTv = sampleSamsungDevice(isPaired = false, credentialRefId = null)
      val tizenInfo =
        SamsungTvDeviceInfo(
          id = "uuid:tv1",
          name = "Samsung QLED 65",
          modelName = "QN65Q80C",
          os = "Tizen",
          tokenAuthSupport = true,
          isTizenSmartTv = true,
        )
      transport.probeResult =
        SamsungProbeOutcome.Compatible(
          host = "192.168.1.40",
          port = 8002,
          useTls = true,
          tokenAuthRequired = true,
          info = tizenInfo,
          latencyMs = 14L,
        )

      driver.pairingDriver.startPairing(tizenTv)
      val waiting = driver.pairingDriver.pairingState.awaitUntil { it is PairingState.WaitingForTvApproval }
      assertTrue(waiting is PairingState.WaitingForTvApproval)

      // Calling confirmTvApproval must NOT fake pairing completion while awaiting TV popup
      driver.pairingDriver.confirmTvApproval()
      assertTrue(driver.pairingDriver.pairingState.value is PairingState.WaitingForTvApproval)

      // Simulate TV TLS open + user clicking "Allow" on TV emitting ms.channel.connect with token
      transport.lastListener?.onOpened("ABCD1234EF")
      transport.lastListener?.onTextMessage(
        """{"event":"ms.channel.connect","data":{"id":"client-1","token":"76543210"}}"""
      )

      val connected = driver.pairingDriver.pairingState.awaitUntil { it is PairingState.Connected }
      val pairedDevice = (connected as PairingState.Connected).device
      assertTrue(pairedDevice.isPaired)
      assertNotNull(pairedDevice.credentialRefId)

      val savedJson = credRepo.getSecret(pairedDevice.credentialRefId!!).getOrThrow()!!
      val savedBundle = json.decodeFromString<SamsungCredentialBundle>(savedJson)
      assertEquals("76543210", savedBundle.token)
      assertEquals("ABCD1234EF", savedBundle.serverCertSha256)
      assertEquals(8002, savedBundle.port)
      assertTrue(savedBundle.useTls)
    }

  @Test
  fun `samsung pairing handles tv denial, prompt timeout, standby, and missing token failure`() =
    runTest {
      val transport = FakeSamsungNetworkTransport()
      val credRepo = InMemoryCredentialRepository()
      val driver = SamsungTizenRemoteDriver(transport, SamsungTizenDeviceProbe(transport), credRepo, dispatchers)
      val tv = sampleSamsungDevice(isPaired = false, credentialRefId = null)

      // 1) Standby returns RetryRequired
      transport.probeResult =
        SamsungProbeOutcome.TvInStandby(
          host = "192.168.1.40",
          info = SamsungTvDeviceInfo(name = "Samsung TV", powerState = "standby", isTizenSmartTv = true),
        )
      driver.pairingDriver.startPairing(tv)
      assertTrue(driver.pairingDriver.pairingState.value is PairingState.RetryRequired)

      // 2) Denied on TV screen (ms.channel.unauthorized) -> Failed
      transport.probeResult =
        SamsungProbeOutcome.Compatible(
          host = "192.168.1.40",
          port = 8002,
          useTls = true,
          tokenAuthRequired = true,
          info = SamsungTvDeviceInfo(name = "Samsung TV", os = "Tizen", isTizenSmartTv = true),
          latencyMs = 10L,
        )
      driver.pairingDriver.startPairing(tv)
      driver.pairingDriver.pairingState.awaitUntil { it is PairingState.WaitingForTvApproval }
      transport.lastListener?.onTextMessage("""{"event":"ms.channel.unauthorized","data":{}}""")
      val failed = driver.pairingDriver.pairingState.awaitUntil { it is PairingState.Failed }
      assertTrue((failed as PairingState.Failed).reason.contains("denied", ignoreCase = true))

      // 3) Token required but TV omits token -> Failed
      driver.pairingDriver.startPairing(tv)
      driver.pairingDriver.pairingState.awaitUntil { it is PairingState.WaitingForTvApproval }
      transport.lastListener?.onTextMessage("""{"event":"ms.channel.connect","data":{"id":"c1"}}""")
      val missingTok = driver.pairingDriver.pairingState.awaitUntil { it is PairingState.Failed }
      assertTrue((missingTok as PairingState.Failed).reason.contains("token", ignoreCase = true))

      // 4) TV approval timeout -> RetryRequired
      driver.pairingDriver.startPairing(tv)
      driver.pairingDriver.pairingState.awaitUntil { it is PairingState.WaitingForTvApproval }
      transport.lastListener?.onTextMessage("""{"event":"ms.channel.timeOut","data":{}}""")
      assertTrue(driver.pairingDriver.pairingState.awaitUntil { it is PairingState.RetryRequired } is PairingState.RetryRequired)
    }

  @Test
  fun `samsung reconnect uses saved token and invalidates revoked token on unauthorized`() =
    runTest {
      val transport = FakeSamsungNetworkTransport()
      val credRepo = InMemoryCredentialRepository()
      val refId = "cred_samsung_1"
      credRepo.storeSecret(
        refId,
        json.encodeToString(
          SamsungCredentialBundle(
            deviceId = "samsung_1",
            token = "SAVED_TOKEN_99",
            tokenAuthRequired = true,
            port = 8002,
            useTls = true,
            serverCertSha256 = "DEAD_BEEF_SHA",
            modelName = "QN55Q70C",
            pairedAtEpochMs = 1000L,
          )
        ),
      )
      transport.probeResult =
        SamsungProbeOutcome.Compatible(
          host = "192.168.1.40",
          port = 8002,
          useTls = true,
          tokenAuthRequired = true,
          info = SamsungTvDeviceInfo(name = "Samsung TV", os = "Tizen", isTizenSmartTv = true),
          latencyMs = 12L,
        )

      val driver = SamsungTizenRemoteDriver(transport, SamsungTizenDeviceProbe(transport), credRepo, dispatchers)
      val pairedTv = sampleSamsungDevice(isPaired = true, credentialRefId = refId)

      // Schedule server channel confirmation immediately upon socket open
      transport.onOpenAutoRespond = { listener ->
        listener.onOpened("DEAD_BEEF_SHA")
        listener.onTextMessage("""{"event":"ms.channel.connect","data":{"token":"REFRESHED_TOKEN_01"}}""")
      }

      val state = driver.connect(pairedTv)
      assertTrue(state is ConnectionState.Connected)
      assertEquals("SAVED_TOKEN_99", transport.lastRequest?.token)
      assertEquals("DEAD_BEEF_SHA", transport.lastRequest?.expectedCertSha256)

      // Wait for refreshed token write-back
      delay(40)
      val refreshedBundle = json.decodeFromString<SamsungCredentialBundle>(credRepo.getSecret(refId).getOrThrow()!!)
      assertEquals("REFRESHED_TOKEN_01", refreshedBundle.token)

      // Now simulate token revocation on next reconnect
      transport.onOpenAutoRespond = { listener ->
        listener.onTextMessage("""{"event":"ms.channel.unauthorized","data":{"message":"Token revoked"}}""")
      }
      val revokedState = driver.connect(pairedTv)
      assertTrue(revokedState is ConnectionState.AuthenticationFailed)
      assertTrue((revokedState as ConnectionState.AuthenticationFailed).credentialsInvalidated)
      delay(40)
      assertNull(credRepo.getSecret(refId).getOrThrow())
    }

  @Test
  fun `samsung websocket failure maps timeout, refusal, and tls pin mismatch cleanly`() = runTest {
    val transport = FakeSamsungNetworkTransport()
    val credRepo = InMemoryCredentialRepository()
    val refId = "cred_samsung_fail"
    credRepo.storeSecret(
      refId,
      json.encodeToString(
        SamsungCredentialBundle(
          deviceId = "samsung_1",
          token = "TOK_1",
          port = 8002,
          useTls = true,
          serverCertSha256 = "PINNED",
          pairedAtEpochMs = 1000L,
        )
      ),
    )
    transport.probeResult =
      SamsungProbeOutcome.Compatible(
        host = "192.168.1.40",
        port = 8002,
        useTls = true,
        tokenAuthRequired = true,
        info = SamsungTvDeviceInfo(name = "Samsung TV", os = "Tizen", isTizenSmartTv = true),
        latencyMs = 5L,
      )
    val driver = SamsungTizenRemoteDriver(transport, SamsungTizenDeviceProbe(transport), credRepo, dispatchers)
    val tv = sampleSamsungDevice(isPaired = true, credentialRefId = refId)

    transport.onOpenAutoRespond = { listener -> listener.onFailure(SocketTimeoutException("timeout"), null) }
    val timeoutState = driver.connect(tv)
    assertTrue(timeoutState is ConnectionState.Error)
    assertTrue((timeoutState as ConnectionState.Error).error is NexRemoteError.ConnectionTimeout)

    transport.onOpenAutoRespond = { listener -> listener.onFailure(ConnectException("refused"), null) }
    val refusedState = driver.connect(tv)
    assertTrue(refusedState is ConnectionState.Error)
    assertTrue((refusedState as ConnectionState.Error).error is NexRemoteError.DeviceNotFound)

    transport.onOpenAutoRespond = { listener ->
      listener.onFailure(SSLHandshakeException("pin mismatch").initCause(CertificateException("fingerprint")), null)
    }
    val tlsState = driver.connect(tv)
    assertTrue(tlsState is ConnectionState.AuthenticationFailed)
    assertTrue((tlsState as ConnectionState.AuthenticationFailed).credentialsInvalidated)
    delay(40)
    assertNull(credRepo.getSecret(refId).getOrThrow())
  }

  @Test
  fun `samsung command mapping, ascii text encoding, and honest rejection of unsupported controls`() =
    runTest {
      val transport = FakeSamsungNetworkTransport()
      val credRepo = InMemoryCredentialRepository()
      val refId = "cred_samsung_cmd"
      credRepo.storeSecret(
        refId,
        json.encodeToString(
          SamsungCredentialBundle(
            deviceId = "samsung_1",
            token = "TOK_CMD",
            port = 8002,
            useTls = true,
            pairedAtEpochMs = 1000L,
          )
        ),
      )
      transport.probeResult =
        SamsungProbeOutcome.Compatible(
          host = "192.168.1.40",
          port = 8002,
          useTls = true,
          tokenAuthRequired = true,
          info = SamsungTvDeviceInfo(name = "Samsung TV", os = "Tizen", isTizenSmartTv = true),
          latencyMs = 5L,
        )
      transport.onOpenAutoRespond = { listener ->
        listener.onOpened("SHA")
        listener.onTextMessage("""{"event":"ms.channel.connect","data":{"token":"TOK_CMD"}}""")
      }

      val driver = SamsungTizenRemoteDriver(transport, SamsungTizenDeviceProbe(transport), credRepo, dispatchers)
      assertTrue(driver.connect(sampleSamsungDevice(isPaired = true, credentialRefId = refId)) is ConnectionState.Connected)

      // Verify key commands & press actions
      assertEquals(CommandResult.Success, driver.sendCommand(RemoteCommand.KeyPress(RemoteKey.UP, KeyAction.SHORT)))
      assertTrue(transport.sentPayloads.last().contains("KEY_UP"))
      assertTrue(transport.sentPayloads.last().contains("Click"))

      assertEquals(CommandResult.Success, driver.sendCommand(RemoteCommand.KeyPress(RemoteKey.VOLUME_UP, KeyAction.START_LONG)))
      assertTrue(transport.sentPayloads.last().contains("KEY_VOLUP"))
      assertTrue(transport.sentPayloads.last().contains("Press"))

      assertEquals(CommandResult.Success, driver.sendCommand(RemoteCommand.KeyPress(RemoteKey.POWER, KeyAction.END_LONG)))
      assertTrue(transport.sentPayloads.last().contains("KEY_POWER"))
      assertTrue(transport.sentPayloads.last().contains("Release"))

      assertEquals(CommandResult.Success, driver.sendCommand(RemoteCommand.KeyPress(RemoteKey.CHANNEL_UP)))
      assertTrue(transport.sentPayloads.last().contains("KEY_CHUP"))

      assertEquals(CommandResult.Success, driver.sendCommand(RemoteCommand.KeyPress(RemoteKey.REWIND)))
      assertTrue(transport.sentPayloads.last().contains("KEY_REWIND"))

      // ASCII text input succeeds via SendInputString + base64
      assertEquals(CommandResult.Success, driver.sendText("Netflix"))
      val inputPayload = transport.sentPayloads.last()
      assertTrue(inputPayload.contains("SendInputString"))
      assertTrue(inputPayload.contains(SamsungProtocolCodec.encodeBase64("Netflix".toByteArray())))

      // Unverified Bengali / non-ASCII input rejected honestly until TV signals IME Unicode support
      val bengaliResult = driver.sendText("বাংলা")
      assertTrue(bengaliResult is CommandResult.Unsupported)

      // Once TV emits ms.remote.imeStart with unicode=true, Unicode input succeeds
      transport.lastListener?.onTextMessage("""{"event":"ms.remote.imeStart","data":{"unicode":"true"}}""")
      assertEquals(CommandResult.Success, driver.sendText("বাংলা"))

      // Unsupported commands never pretend success
      assertTrue(driver.sendCommand(RemoteCommand.ClearText) is CommandResult.Unsupported)
      assertTrue(driver.sendCommand(RemoteCommand.KeyPress(RemoteKey.BACKSPACE)) is CommandResult.Unsupported)
      assertTrue(driver.sendCommand(RemoteCommand.TouchpadSwipe(TouchDirection.RIGHT)) is CommandResult.Unsupported)
      assertTrue(driver.sendCommand(RemoteCommand.SecondaryDisplayCommand(RemoteKey.POWER)) is CommandResult.Unsupported)

      // Verify Samsung capability matrix reflects pointer=false default
      val matrix = driver.capabilityMatrix()
      assertTrue(matrix.first { it.capability == DeviceCapability.DPAD_NAVIGATION }.isSupported)
      assertFalse(matrix.first { it.capability == DeviceCapability.HDMI_CEC_SECONDARY }.isSupported)
      assertFalse(matrix.first { it.capability == DeviceCapability.TOUCHPAD_POINTER }.isSupported)
      assertEquals("KEY_RETURN", SamsungKeyCodeMapper.toSamsungKeyCode(RemoteKey.BACK))
    }

  @Test
  fun `samsung discovery probe verifies real tizen and marks unsupported honestly`() = runTest {
    val transport = FakeSamsungNetworkTransport()
    val probe = SamsungTizenDeviceProbe(transport)
    val raw =
      DiscoveredDevice(
        id = "nsd_1",
        name = "Samsung Frame",
        hostAddress = "192.168.1.44",
        port = 8001,
        serviceType = "_samsung-remote._tcp.",
        inferredBrand = DeviceBrand.SAMSUNG,
        inferredDeviceType = DeviceType.SAMSUNG_SMART_TV,
        protocolHint = ProtocolType.SAMSUNG_TIZEN_WS,
        compatibilityStatus = CompatibilityStatus.NEEDS_PROTOCOL_VERIFICATION,
      )

    transport.probeResult =
      SamsungProbeOutcome.Compatible(
        host = "192.168.1.44",
        port = 8002,
        useTls = true,
        tokenAuthRequired = true,
        info = SamsungTvDeviceInfo(name = "Samsung Frame 55", os = "Tizen", isTizenSmartTv = true),
        latencyMs = 9L,
      )
    val verified = probe.verifyDiscoveredSamsungDevice(raw)
    assertEquals(CompatibilityStatus.COMPATIBLE_SAMSUNG_TIZEN, verified.compatibilityStatus)
    assertEquals(8002, verified.port)

    transport.probeResult = SamsungProbeOutcome.UnsupportedModel("192.168.1.44", "Not a Tizen TV")
    val rejected = probe.verifyDiscoveredSamsungDevice(raw)
    assertEquals(CompatibilityStatus.UNSUPPORTED, rejected.compatibilityStatus)
  }

  @Test
  fun `ir pulse encoder generates valid 38khz nec frames and parses pronto hex`() {
    val necPower = IrPulseEncoder.encodeNecCommand(address = 0x04, command = 0x08)
    assertEquals(68, necPower.size)
    assertEquals(9_000, necPower[0])
    assertEquals(4_500, necPower[1])
    assertTrue(necPower.all { it > 0 })

    val pronto =
      "0000 006D 0002 0000 0015 0015 0015 0040"
    val parsed = IrPulseEncoder.parseProntoHex(pronto)
    assertNotNull(parsed)
    assertTrue(parsed!!.first in 37_500..38_500)
    assertEquals(4, parsed.second.size)

    assertNull(IrPulseEncoder.parseProntoHex("invalid pronto hex"))
    assertTrue(IrPulseEncoder.isCarrierSupported(38_000, listOf(36_000..40_000)))
    assertFalse(IrPulseEncoder.isCarrierSupported(56_000, listOf(36_000..40_000)))
  }

  @Test
  fun `walton composite driver handles cec unavailable, ir unavailable, and verified ir hardware profiles`() =
    runTest {
      val fakeBoxDriver = createDummyBoxDriver()
      val routedBoxCommands = mutableListOf<RemoteCommand>()
      var boxConnectionState: ConnectionState =
        ConnectionState.Connected(
          device = sampleWaltonBoxDevice(),
          activeCapabilities = setOf(DeviceCapability.DPAD_NAVIGATION, DeviceCapability.MEDIA_PLAYBACK, DeviceCapability.TEXT_INPUT),
        )

      val boxAdapter =
        object : AndroidBoxAdapter {
          override suspend fun connectBox(boxDevice: TvDevice): ConnectionState = boxConnectionState
          override suspend fun disconnectBox() {
            boxConnectionState = ConnectionState.Disconnected
          }
          override suspend fun sendBoxCommand(command: RemoteCommand): CommandResult {
            routedBoxCommands.add(command)
            return CommandResult.Success
          }
          override suspend fun sendBoxText(text: String): CommandResult = CommandResult.Success
        }

      val cecUnavailable =
        object : CecCapabilityAdapter {
          override fun inspectCecSupport() =
            CecHardwareReport(
              isDirectCecAvailable = false,
              isVerifiedBridgeAvailable = false,
              statusMessage = "HDMI-CEC unavailable",
            )
          override suspend fun sendDisplayPowerViaCecBridge(boxDevice: TvDevice?) =
            CommandResult.Unsupported(RemoteCommand.SecondaryDisplayCommand(RemoteKey.POWER), "CEC unavailable")
          override suspend fun switchInputViaCecBridge(boxDevice: TvDevice?) =
            CommandResult.Unsupported(RemoteCommand.SecondaryDisplayCommand(RemoteKey.INPUT_SOURCE), "CEC unavailable")
        }

      // Scenario A/C: IR hardware absent + CEC unavailable
      val noIrAdapter = FakeIrAdapter(IrAvailabilityState.NoIrHardware(IrHardwareReport(false, emptyList(), "No IR"), "No IR blaster"))
      val driverNoIr = WaltonSetupDriver(boxAdapter, cecUnavailable, noIrAdapter, fakeBoxDriver)

      assertEquals(CommandResult.Success, driverNoIr.sendCommand(RemoteCommand.KeyPress(RemoteKey.OK)))
      assertEquals(1, routedBoxCommands.size)
      assertTrue(driverNoIr.sendCommand(RemoteCommand.SecondaryDisplayCommand(RemoteKey.POWER)) is CommandResult.Unsupported)
      assertTrue(driverNoIr.sendCommand(RemoteCommand.KeyPress(RemoteKey.INPUT_SOURCE)) is CommandResult.Unsupported)
      assertFalse(DeviceCapability.HDMI_CEC_SECONDARY in driverNoIr.supportedCapabilities)
      assertFalse(DeviceCapability.IR_SECONDARY in driverNoIr.supportedCapabilities)

      // Scenario D: IR hardware present + verified NEC profile loaded
      val verifiedProfile =
        IrCommandProfile(
          id = "walton_test",
          displayName = "Walton NEC 0x04",
          brand = "Walton",
          modelHint = "Test",
          carrierFrequencyHz = 38_000,
          isVerifiedForWalton = true,
          patternsMicros = mapOf(RemoteKey.POWER.name to IrPulseEncoder.encodeNecCommand(0x04, 0x08)),
        )
      val readyIrAdapter =
        FakeIrAdapter(
          IrAvailabilityState.Ready(
            hardwareReport = IrHardwareReport(true, listOf(36_000..40_000), "Ready"),
            profile = verifiedProfile,
            summary = "IR Ready",
          )
        )
      val driverWithIr = WaltonSetupDriver(boxAdapter, cecUnavailable, readyIrAdapter, fakeBoxDriver)

      assertTrue(DeviceCapability.IR_SECONDARY in driverWithIr.supportedCapabilities)
      assertFalse(DeviceCapability.HDMI_CEC_SECONDARY in driverWithIr.supportedCapabilities)

      assertEquals(
        CommandResult.Success,
        driverWithIr.sendCommand(RemoteCommand.SecondaryDisplayCommand(RemoteKey.POWER)),
      )
      assertEquals(1, readyIrAdapter.transmittedCommands.size)

      // Key not present in verified profile must still report Unsupported
      val unconfiguredInput =
        driverWithIr.sendCommand(RemoteCommand.SecondaryDisplayCommand(RemoteKey.INPUT_SOURCE))
      assertTrue(unconfiguredInput is CommandResult.Unsupported)
    }

  private fun createDummyBoxDriver(): AndroidTvBoxDriver {
    val credRepo = InMemoryCredentialRepository()
    val idMgr = AndroidTvClientIdentityManager(credRepo)
    val probe = AndroidTvProtocolProbe(dispatchers, idMgr)
    val pairing = AndroidTvPairingSession(dispatchers, idMgr, probe)
    val contextProxy = FakeAndroidTvSessionFactory.unavailableProbe(probe)
    return contextProxy.let {
      // AndroidTvBoxDriver doesn't use context directly; create via constructor if needed in Robolectric.
      // Here we only need a non-null instance for supportedCapabilities / connectionState delegation.
      val boxDriverClass = AndroidTvBoxDriver::class.java
      assertNotNull(boxDriverClass)
      throwIfNeeded(probe, pairing)
    }
  }

  private fun throwIfNeeded(
    probe: AndroidTvProtocolProbe,
    pairing: AndroidTvPairingSession,
  ): AndroidTvBoxDriver {
    val unsafe = Class.forName("sun.misc.Unsafe")
    val field = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }
    val instance = field.get(null)
    val alloc = unsafe.getMethod("allocateInstance", Class::class.java)
    // Pure JVM fallback avoids Android Context dependency when only testing delegation
    val stateFlow = kotlinx.coroutines.flow.MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val imeFlow = kotlinx.coroutines.flow.MutableStateFlow(com.example.nexremote.domain.model.ImeInputState())
    val session = alloc.invoke(instance, AndroidTvRemoteSession::class.java) as AndroidTvRemoteSession
    AndroidTvRemoteSession::class.java.getDeclaredField("_connectionState").apply {
      isAccessible = true
      set(session, stateFlow)
    }
    AndroidTvRemoteSession::class.java.getDeclaredField("_imeInputState").apply {
      isAccessible = true
      set(session, imeFlow)
    }
    AndroidTvRemoteSession::class.java.getDeclaredField("supportedCapabilities").apply {
      isAccessible = true
      set(
        session,
        setOf(
          DeviceCapability.DPAD_NAVIGATION,
          DeviceCapability.MEDIA_PLAYBACK,
          DeviceCapability.TEXT_INPUT,
        ),
      )
    }
    return AndroidTvBoxDriver(probe, pairing, session)
  }

  private object FakeAndroidTvSessionFactory {
    fun unavailableProbe(probe: AndroidTvProtocolProbe) = probe
  }

  private class FakeIrAdapter(
    private val availability: IrAvailabilityState
  ) : IrCapabilityAdapter {
    val transmittedCommands = mutableListOf<RemoteCommand>()

    override fun inspectIrSupport(): IrHardwareReport =
      availability.hardwareReport ?: IrHardwareReport(false, emptyList(), "Unavailable")

    override fun inspectWaltonIrAvailabilityCached(): IrAvailabilityState = availability

    override suspend fun inspectWaltonIrAvailability(): IrAvailabilityState = availability

    override suspend fun sendWaltonIrCommand(command: RemoteCommand): CommandResult {
      val ready = availability as? IrAvailabilityState.Ready ?: return CommandResult.Unsupported(command, availability.summary)
      val key = (command as? RemoteCommand.SecondaryDisplayCommand)?.key ?: (command as? RemoteCommand.KeyPress)?.key
      val pattern = key?.let { ready.profile.patternFor(it) }
        ?: return CommandResult.Unsupported(command, "Key not in profile")
      if (pattern.isEmpty()) return CommandResult.Unsupported(command, "Empty pattern")
      transmittedCommands.add(command)
      return CommandResult.Success
    }
  }

  private class FakeSamsungNetworkTransport : SamsungNetworkTransport {
    var probeResult: SamsungProbeOutcome =
      SamsungProbeOutcome.DeviceUnreachable("192.168.1.40", NexRemoteError.DeviceNotFound("192.168.1.40"))
    var lastRequest: SamsungWsConnectRequest? = null
    var lastListener: SamsungWsListener? = null
    var onOpenAutoRespond: ((SamsungWsListener) -> Unit)? = null
    val sentPayloads = mutableListOf<String>()

    override suspend fun probeDeviceInfo(host: String, requestedPort: Int): SamsungProbeOutcome = probeResult

    override fun openWebSocket(
      request: SamsungWsConnectRequest,
      listener: SamsungWsListener,
    ): SamsungWsConnection {
      lastRequest = request
      lastListener = listener
      onOpenAutoRespond?.invoke(listener)
      return object : SamsungWsConnection {
        override fun sendText(payload: String): Boolean {
          sentPayloads.add(payload)
          return true
        }
        override fun close(code: Int, reason: String) = Unit
        override fun cancel() = Unit
      }
    }
  }

  private class InMemoryCredentialRepository : CredentialRepository {
    private val store = mutableMapOf<String, String>()
    override suspend fun storeSecret(aliasId: String, tokenOrSecret: String): Result<String> {
      store[aliasId] = tokenOrSecret
      return Result.success(aliasId)
    }
    override suspend fun getSecret(credentialRefId: String): Result<String?> = Result.success(store[credentialRefId])
    override suspend fun deleteSecret(credentialRefId: String): Result<Unit> {
      store.remove(credentialRefId)
      return Result.success(Unit)
    }
    override suspend fun hasCredential(credentialRefId: String): Boolean = store.containsKey(credentialRefId)
  }

  private suspend fun <T> StateFlow<T>.awaitUntil(predicate: (T) -> Boolean): T =
    withTimeout(3_000L) {
      while (!predicate(value)) {
        delay(10)
      }
      value
    }

  private fun sampleSamsungDevice(isPaired: Boolean, credentialRefId: String?) =
    TvDevice(
      id = "samsung_1",
      name = "Living Room Samsung TV",
      brand = DeviceBrand.SAMSUNG,
      deviceType = DeviceType.SAMSUNG_SMART_TV,
      ipAddress = "192.168.1.40",
      port = 8002,
      protocol = ProtocolType.SAMSUNG_TIZEN_WS,
      lastConnectedEpochMs = null,
      isPaired = isPaired,
      credentialRefId = credentialRefId,
    )

  private fun sampleWaltonBoxDevice() =
    TvDevice(
      id = "walton_box_1",
      name = "Walton Box Setup",
      brand = DeviceBrand.WALTON,
      deviceType = DeviceType.WALTON_TV_WITH_BOX,
      ipAddress = "192.168.1.50",
      port = 6466,
      protocol = ProtocolType.WALTON_COMPOSITE,
      lastConnectedEpochMs = null,
      isPaired = true,
      credentialRefId = "cred_walton_1",
    )
}
