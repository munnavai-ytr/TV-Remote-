package com.example.nexremote.drivers

import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.driver.TvRemoteDriver
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.drivers.walton.WaltonSetupDriver
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TvDriverRegistryImpl @Inject constructor(
  private val androidTvDriver: AndroidTvRemoteDriver,
  private val samsungDriver: SamsungTizenRemoteDriver,
  private val androidBoxDriver: AndroidTvBoxDriver,
  private val waltonSetupDriver: WaltonSetupDriver,
  private val adbNetworkDriver: AdbNetworkRemoteDriver,
) : TvDriverRegistry {
  private val drivers: List<TvRemoteDriver> =
    listOf(androidTvDriver, samsungDriver, androidBoxDriver, waltonSetupDriver, adbNetworkDriver)

  override fun driverFor(device: TvDevice): TvRemoteDriver {
    if (device.deviceType == DeviceType.WALTON_TV_WITH_BOX ||
      device.protocol == ProtocolType.WALTON_COMPOSITE
    ) {
      return waltonSetupDriver
    }
    return driverForProtocol(device.protocol)
  }

  override fun driverForProtocol(protocol: ProtocolType): TvRemoteDriver =
    when (protocol) {
      ProtocolType.ANDROID_TV_REMOTE_V2 -> androidTvDriver
      ProtocolType.SAMSUNG_TIZEN_WS -> samsungDriver
      ProtocolType.ANDROID_BOX_BRIDGE -> androidBoxDriver
      ProtocolType.WALTON_COMPOSITE -> waltonSetupDriver
      ProtocolType.ADB_NETWORK -> adbNetworkDriver
      ProtocolType.HDMI_CEC_BRIDGE,
      ProtocolType.IR_BLASTER,
      ProtocolType.UNCONFIGURED -> androidTvDriver
    }

  override fun defaultProtocolFor(deviceType: DeviceType): ProtocolType =
    when (deviceType) {
      DeviceType.ANDROID_TV,
      DeviceType.GOOGLE_TV -> ProtocolType.ANDROID_TV_REMOTE_V2
      DeviceType.ANDROID_TV_BOX -> ProtocolType.ANDROID_BOX_BRIDGE
      DeviceType.SAMSUNG_SMART_TV -> ProtocolType.SAMSUNG_TIZEN_WS
      DeviceType.WALTON_TV_WITH_BOX -> ProtocolType.WALTON_COMPOSITE
    }

  override fun allDrivers(): List<TvRemoteDriver> = drivers
}
