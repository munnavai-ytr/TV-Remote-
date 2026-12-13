package com.example.nexremote.domain.usecase

import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DiscoveredDevice
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.repository.DiscoveryRepository
import com.example.nexremote.domain.repository.RemoteSessionRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow

class DiscoverDevicesUseCase @Inject constructor(
  private val discoveryRepository: DiscoveryRepository
) {
  suspend operator fun invoke(
    timeoutMs: Long = 8_000L,
    filter: com.example.nexremote.domain.model.DiscoveryScanFilter =
      com.example.nexremote.domain.model.DiscoveryScanFilter.AUTO_SMART,
    includeSubnetFallback: Boolean = false,
  ): Flow<List<DiscoveredDevice>> =
    discoveryRepository.startScan(
      timeoutMs = timeoutMs,
      filter = filter,
      includeSubnetFallback = includeSubnetFallback,
    )

  fun stop() = discoveryRepository.stopScan()
}

class ConnectToDeviceUseCase @Inject constructor(
  private val sessionRepository: RemoteSessionRepository,
  private val deviceRepository: DeviceRepository,
) {
  suspend operator fun invoke(device: TvDevice): ConnectionState {
    val state = sessionRepository.connect(device)
    if (state is ConnectionState.Connected) {
      deviceRepository.saveOrUpdateDevice(
        device.copy(lastConnectedEpochMs = System.currentTimeMillis())
      )
    }
    return state
  }
}

class SendRemoteCommandUseCase @Inject constructor(
  private val sessionRepository: RemoteSessionRepository
) {
  suspend operator fun invoke(command: RemoteCommand): CommandResult =
    sessionRepository.sendCommand(command)
}

class SendTextInputUseCase @Inject constructor(
  private val sessionRepository: RemoteSessionRepository
) {
  suspend operator fun invoke(text: String): CommandResult = sessionRepository.sendText(text)
}

class ManageSavedDevicesUseCase @Inject constructor(
  private val deviceRepository: DeviceRepository
) {
  fun observeDevices(): Flow<List<TvDevice>> = deviceRepository.observeSavedDevices()

  suspend fun saveDevice(device: TvDevice) = deviceRepository.saveOrUpdateDevice(device)

  suspend fun renameDevice(deviceId: String, newName: String) =
    deviceRepository.renameDevice(deviceId, newName)

  suspend fun forgetDevice(deviceId: String) = deviceRepository.deleteDevice(deviceId)
}
