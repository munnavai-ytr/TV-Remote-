package com.example.nexremote.domain.driver

import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice

interface TvDriverRegistry {
  fun driverFor(device: TvDevice): TvRemoteDriver

  fun driverForProtocol(protocol: ProtocolType): TvRemoteDriver

  fun defaultProtocolFor(deviceType: DeviceType): ProtocolType

  fun allDrivers(): List<TvRemoteDriver>
}
