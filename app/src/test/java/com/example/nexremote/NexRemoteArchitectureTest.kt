package com.example.nexremote

import android.content.Context
import com.example.nexremote.core.common.DefaultDispatcherProvider
import com.example.nexremote.core.common.NetworkInputValidator
import com.example.nexremote.core.hardware.CecHardwareReport
import com.example.nexremote.core.hardware.IrHardwareReport
import com.example.nexremote.core.network.TcpReachabilityChecker
import com.example.nexremote.core.security.KeystoreCredentialVault
import com.example.nexremote.data.local.db.toDomain
import com.example.nexremote.data.local.db.toEntity
import com.example.nexremote.data.repository.CredentialRepositoryImpl
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.drivers.AndroidTvBoxDriver
import com.example.nexremote.drivers.AndroidTvRemoteDriver
import com.example.nexremote.drivers.AdbNetworkRemoteDriver
import com.example.nexremote.drivers.GoogleTvCompatibilityAdapter
import com.example.nexremote.drivers.SamsungTizenRemoteDriver
import com.example.nexremote.drivers.TvDriverRegistryImpl
import com.example.nexremote.drivers.androidtv.AndroidTvPairingSession
import com.example.nexremote.drivers.androidtv.AndroidTvProtocolProbe
import com.example.nexremote.drivers.androidtv.AndroidTvRemoteSession
import com.example.nexremote.drivers.androidtv.security.AndroidTvClientIdentityManager
import com.example.nexremote.drivers.samsung.OkHttpSamsungNetworkTransport
import com.example.nexremote.drivers.samsung.SamsungScopedTlsProvider
import com.example.nexremote.drivers.samsung.SamsungTizenDeviceProbe
import com.example.nexremote.drivers.walton.AndroidBoxAdapter
import com.example.nexremote.drivers.walton.CecCapabilityAdapter
import com.example.nexremote.drivers.walton.DefaultAndroidBoxAdapter
import com.example.nexremote.drivers.walton.IrAvailabilityState
import com.example.nexremote.drivers.walton.IrCapabilityAdapter
import com.example.nexremote.drivers.walton.WaltonSetupDriver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexRemoteArchitectureTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val dispatchers = DefaultDispatcherProvider()
  private val reachabilityChecker = TcpReachabilityChecker(dispatchers)

  private fun createRealAndroidTvDeps(): Triple<AndroidTvPairingSession, AndroidTvRemoteSession, AndroidTvProtocolProbe> {
    val credRepo = CredentialRepositoryImpl(KeystoreCredentialVault(context), dispatchers)
    val identityManager = AndroidTvClientIdentityManager(credRepo)
    val probe = AndroidTvProtocolProbe(dispatchers, identityManager)
    val pairingSession = AndroidTvPairingSession(dispatchers, identityManager, probe)
    val remoteSession = AndroidTvRemoteSession(context, dispatchers, identityManager, probe)
    return Triple(pairingSession, remoteSession, probe)
  }

  @Test
  fun `network validator accepts valid IPv4 and ports and rejects invalid input`() {
    assertTrue(NetworkInputValidator.isValidHost("192.168.1.55"))
    assertTrue(NetworkInputValidator.isValidHost("androidtv.local"))
    assertFalse(NetworkInputValidator.isValidHost("999.999.1.1"))
    assertFalse(NetworkInputValidator.isValidHost(""))
    assertTrue(NetworkInputValidator.isValidPort("6466"))
    assertFalse(NetworkInputValidator.isValidPort("70000"))
  }

  @Test
  fun `room entity mapper preserves credentialRefId without storing secrets`() {
    val domain =
      TvDevice(
        id = "tv_1",
        name = "Walton + Box",
        brand = DeviceBrand.WALTON,
        deviceType = DeviceType.WALTON_TV_WITH_BOX,
        ipAddress = "192.168.0.102",
        port = 6466,
        protocol = ProtocolType.WALTON_COMPOSITE,
        lastConnectedEpochMs = 123456L,
        isPaired = true,
        credentialRefId = "cred_tv_1",
      )
    val roundTrip = domain.toEntity().toDomain()
    assertEquals(domain.id, roundTrip.id)
    assertEquals("cred_tv_1", roundTrip.credentialRefId)
    assertEquals(DeviceType.WALTON_TV_WITH_BOX, roundTrip.deviceType)
    assertEquals(ProtocolType.WALTON_COMPOSITE, roundTrip.protocol)
  }

  @Test
  fun `android tv driver is implemented in phase 2 and never fakes disconnected commands`() =
    runTest {
      val (pairing, remote, _) = createRealAndroidTvDeps()
      val driver =
        AndroidTvRemoteDriver(pairing, remote, GoogleTvCompatibilityAdapter())
      assertTrue(driver.isProtocolImplemented)
      val result = driver.sendCommand(RemoteCommand.KeyPress(RemoteKey.OK))
      assertEquals(CommandResult.NotConnected, result)
    }

  @Test
  fun `walton composite driver routes box navigation and honestly reports unsupported cec or missing ir`() =
    runTest {
      val (pairing, remote, probe) = createRealAndroidTvDeps()
      val boxDriver = AndroidTvBoxDriver(probe, pairing, remote)
      val boxAdapter: AndroidBoxAdapter = DefaultAndroidBoxAdapter(boxDriver)
      val cecAdapter =
        object : CecCapabilityAdapter {
          override fun inspectCecSupport() =
            CecHardwareReport(isDirectCecAvailable = false, statusMessage = "Direct CEC unavailable")

          override suspend fun sendDisplayPowerViaCecBridge(boxDevice: TvDevice?) =
            CommandResult.Unsupported(RemoteCommand.KeyPress(RemoteKey.POWER), "CEC unavailable")

          override suspend fun switchInputViaCecBridge(boxDevice: TvDevice?) =
            CommandResult.Unsupported(
              RemoteCommand.KeyPress(RemoteKey.INPUT_SOURCE),
              "CEC unavailable",
            )
        }
      val irReport = IrHardwareReport(false, emptyList(), "No IR hardware")
      val irUnavailable = IrAvailabilityState.NoIrHardware(irReport, "No IR hardware")
      val irAdapter =
        object : IrCapabilityAdapter {
          override fun inspectIrSupport() = irReport

          override fun inspectWaltonIrAvailabilityCached() = irUnavailable

          override suspend fun inspectWaltonIrAvailability() = irUnavailable

          override suspend fun sendWaltonIrCommand(command: RemoteCommand) =
            CommandResult.Unsupported(command, "No IR hardware")
        }

      val waltonDriver = WaltonSetupDriver(boxAdapter, cecAdapter, irAdapter, boxDriver)
      assertTrue(waltonDriver.isProtocolImplemented)
      assertFalse(DeviceCapability.HDMI_CEC_SECONDARY in waltonDriver.supportedCapabilities)
      assertFalse(DeviceCapability.IR_SECONDARY in waltonDriver.supportedCapabilities)

      val inputResult = waltonDriver.sendCommand(RemoteCommand.KeyPress(RemoteKey.INPUT_SOURCE))
      assertTrue(inputResult is CommandResult.Unsupported)

      val navResult = waltonDriver.sendCommand(RemoteCommand.KeyPress(RemoteKey.OK))
      assertEquals(CommandResult.NotConnected, navResult)
    }

  @Test
  fun `driver registry selects correct driver per device type`() {
    val (pairing, remote, probe) = createRealAndroidTvDeps()
    val credRepo = CredentialRepositoryImpl(KeystoreCredentialVault(context), dispatchers)
    val baseHttp = OkHttpClient()
    val samsungTransport =
      OkHttpSamsungNetworkTransport(baseHttp, SamsungScopedTlsProvider(baseHttp), dispatchers)
    val androidTv = AndroidTvRemoteDriver(pairing, remote, GoogleTvCompatibilityAdapter())
    val samsung =
      SamsungTizenRemoteDriver(
        transport = samsungTransport,
        deviceProbe = SamsungTizenDeviceProbe(samsungTransport),
        credentialRepository = credRepo,
        dispatchers = dispatchers,
      )
    val box = AndroidTvBoxDriver(probe, pairing, remote)
    val cec =
      object : CecCapabilityAdapter {
        override fun inspectCecSupport() =
          CecHardwareReport(isDirectCecAvailable = false, statusMessage = "No CEC")
        override suspend fun sendDisplayPowerViaCecBridge(boxDevice: TvDevice?) =
          CommandResult.NotConnected
        override suspend fun switchInputViaCecBridge(boxDevice: TvDevice?) =
          CommandResult.NotConnected
      }
    val irReport = IrHardwareReport(false, emptyList(), "No IR")
    val irUnavailable = IrAvailabilityState.NoIrHardware(irReport, "No IR")
    val ir =
      object : IrCapabilityAdapter {
        override fun inspectIrSupport() = irReport
        override fun inspectWaltonIrAvailabilityCached() = irUnavailable
        override suspend fun inspectWaltonIrAvailability() = irUnavailable
        override suspend fun sendWaltonIrCommand(command: RemoteCommand) = CommandResult.NotConnected
      }
    val walton = WaltonSetupDriver(DefaultAndroidBoxAdapter(box), cec, ir, box)
    val adbDriver = AdbNetworkRemoteDriver(context)
    val registry = TvDriverRegistryImpl(androidTv, samsung, box, walton, adbDriver)

    assertEquals(ProtocolType.ANDROID_TV_REMOTE_V2, registry.defaultProtocolFor(DeviceType.GOOGLE_TV))
    assertEquals(ProtocolType.SAMSUNG_TIZEN_WS, registry.defaultProtocolFor(DeviceType.SAMSUNG_SMART_TV))
    assertEquals(ProtocolType.WALTON_COMPOSITE, registry.defaultProtocolFor(DeviceType.WALTON_TV_WITH_BOX))

    assertTrue(registry.driverForProtocol(ProtocolType.SAMSUNG_TIZEN_WS) === samsung)
    assertTrue(registry.driverForProtocol(ProtocolType.WALTON_COMPOSITE) === walton)
    assertTrue(registry.driverForProtocol(ProtocolType.ANDROID_BOX_BRIDGE) === box)
    assertTrue(registry.driverForProtocol(ProtocolType.ANDROID_TV_REMOTE_V2) === androidTv)
    assertTrue(registry.driverForProtocol(ProtocolType.ADB_NETWORK) === adbDriver)
  }

  private class NoOpDeviceRepository : DeviceRepository {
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
}
