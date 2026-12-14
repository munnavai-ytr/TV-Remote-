package com.example.nexremote.presentation.screens.pairing

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.driver.TvPairingDriver
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.PairingState
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.presentation.navigation.NexRemoteRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class PairingViewModel @Inject constructor(
  savedStateHandle: SavedStateHandle,
  driverRegistry: TvDriverRegistry,
  private val deviceRepository: DeviceRepository,
  private val connectToDeviceUseCase: ConnectToDeviceUseCase,
  private val dispatchers: DispatcherProvider,
) : ViewModel() {
  private val args = savedStateHandle.toRoute<NexRemoteRoute.Pairing>()

  val targetDevice: TvDevice =
    TvDevice(
      id = args.deviceId,
      name = args.name,
      brand = runCatching { DeviceBrand.valueOf(args.brand) }.getOrDefault(DeviceBrand.GENERIC),
      deviceType =
        runCatching { DeviceType.valueOf(args.deviceType) }.getOrDefault(DeviceType.ANDROID_TV),
      ipAddress = args.hostAddress,
      port = args.port,
      protocol =
        runCatching { ProtocolType.valueOf(args.protocol) }
          .getOrDefault(ProtocolType.ANDROID_TV_REMOTE_V2),
      lastConnectedEpochMs = null,
      isPaired = false,
      capabilities =
        driverRegistry
          .driverForProtocol(
            runCatching { ProtocolType.valueOf(args.protocol) }
              .getOrDefault(ProtocolType.ANDROID_TV_REMOTE_V2)
          )
          .supportedCapabilities,
    )

  private val pairingDriver: TvPairingDriver? =
    driverRegistry.driverFor(targetDevice).pairingDriver

  private val _pairingState = MutableStateFlow<PairingState>(PairingState.DeviceFound(targetDevice))
  val pairingState: StateFlow<PairingState> = _pairingState.asStateFlow()

  private var autoConnectLaunched = false
  @Volatile private var pairingStartedForTarget = false
  @Volatile private var pairingCompleted = false

  init {
    if (targetDevice.protocol == ProtocolType.ADB_NETWORK) {
      connectAdbDirectly()
    } else {
      viewModelScope.launch {
        pairingDriver?.pairingState?.collect { state ->
          if (!pairingStartedForTarget) return@collect
          val emittedDeviceId = state.deviceOrNull()?.id
          if (emittedDeviceId != null && emittedDeviceId != targetDevice.id) return@collect

          if (state != PairingState.Idle) {
            _pairingState.value = state
            if (state is PairingState.Connected && !autoConnectLaunched) {
              pairingCompleted = true
              autoConnectLaunched = true
              deviceRepository.saveOrUpdateDevice(state.device)
              state.device.credentialRefId?.let { ref ->
                deviceRepository.markPaired(state.device.id, ref)
              }
              // Automatically connect to TLS control channel (port 6466) with pinned cert
              connectToDeviceUseCase(state.device)
            }
          }
        }
      }
    }
  }

  private fun connectAdbDirectly() {
    autoConnectLaunched = true
    pairingCompleted = false
    viewModelScope.launch {
      val adbDevice =
        targetDevice.copy(
          port = if (targetDevice.port > 0) targetDevice.port else 5555,
          isPaired = true,
        )
      _pairingState.value = PairingState.Authenticating(adbDevice)
      deviceRepository.saveOrUpdateDevice(adbDevice)
      when (val result = connectToDeviceUseCase(adbDevice)) {
        is ConnectionState.Connected -> {
          pairingCompleted = true
          _pairingState.value = PairingState.Connected(adbDevice)
        }
        is ConnectionState.Error -> {
          _pairingState.value =
            PairingState.Failed(
              device = adbDevice,
              reason = result.message,
              recoverable = true,
            )
        }
        else -> {
          _pairingState.value =
            PairingState.Failed(
              device = adbDevice,
              reason = "Could not establish ADB connection.",
              recoverable = true,
            )
        }
      }
    }
  }

  fun startPairing() {
    if (targetDevice.protocol == ProtocolType.ADB_NETWORK) {
      connectAdbDirectly()
      return
    }
    autoConnectLaunched = false
    pairingCompleted = false
    viewModelScope.launch {
      val driver = pairingDriver
      if (driver == null) {
        _pairingState.value =
          PairingState.Failed(
            device = targetDevice,
            reason = "No pairing driver registered for ${targetDevice.protocol.displayName}.",
          )
        return@launch
      }
      // Clear any leftover singleton pairing state from a previously paired device
      pairingStartedForTarget = false
      driver.cancelPairing()
      pairingStartedForTarget = true
      _pairingState.value = PairingState.Authenticating(targetDevice)
      driver.startPairing(targetDevice)
    }
  }

  fun submitPin(pin: String) {
    viewModelScope.launch { pairingDriver?.submitPin(pin) }
  }

  fun confirmTvApproval() {
    viewModelScope.launch { pairingDriver?.confirmTvApproval() }
  }

  fun cancelPairing() {
    pairingStartedForTarget = false
    viewModelScope.launch { pairingDriver?.cancelPairing() }
  }

  override fun onCleared() {
    super.onCleared()
    if (pairingStartedForTarget && !pairingCompleted) {
      val driver = pairingDriver ?: return
      CoroutineScope(SupervisorJob() + dispatchers.io).launch {
        driver.cancelPairing()
      }
    }
  }
}

private fun PairingState.deviceOrNull(): TvDevice? =
  when (this) {
    PairingState.Idle -> null
    is PairingState.DeviceFound -> device
    is PairingState.Authenticating -> device
    is PairingState.PairingRequired -> device
    is PairingState.PinRequired -> device
    is PairingState.WaitingForTvApproval -> device
    is PairingState.Connected -> device
    is PairingState.Failed -> device
    is PairingState.RetryRequired -> device
  }
