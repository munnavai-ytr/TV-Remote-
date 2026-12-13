package com.example.nexremote.presentation.screens.remote

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexremote.core.hardware.CecHardwareReport
import com.example.nexremote.domain.model.AppSettings
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.model.WaltonCompositeGroup
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.repository.SettingsRepository
import com.example.nexremote.domain.usecase.ConnectToDeviceUseCase
import com.example.nexremote.domain.usecase.SendRemoteCommandUseCase
import com.example.nexremote.drivers.walton.DeviceGroupManager
import com.example.nexremote.drivers.walton.IrAvailabilityState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RemoteUiState(
  val connectionState: ConnectionState = ConnectionState.Disconnected,
  val activeDevice: TvDevice? = null,
  val activeCapabilities: Set<DeviceCapability> = emptySet(),
  val settings: AppSettings = AppSettings(),
  val feedbackMessage: String? = null,
  val isWarningFeedback: Boolean = false,
  val linkedWaltonGroup: WaltonCompositeGroup? = null,
  val cecReport: CecHardwareReport? = null,
  val irAvailability: IrAvailabilityState? = null,
)

@HiltViewModel
class RemoteViewModel @Inject constructor(
  private val sessionRepository: RemoteSessionRepository,
  settingsRepository: SettingsRepository,
  private val sendRemoteCommandUseCase: SendRemoteCommandUseCase,
  private val connectToDeviceUseCase: ConnectToDeviceUseCase,
  private val deviceGroupManager: DeviceGroupManager,
) : ViewModel() {
  private val secondaryReports = deviceGroupManager.inspectSecondaryCapabilities()
  private val irAvailabilityFlow = MutableStateFlow<IrAvailabilityState?>(null)

  init {
    refreshSecondaryStatus()
    viewModelScope.launch {
      deviceGroupManager.observeActiveIrProfile().collect {
        irAvailabilityFlow.value = deviceGroupManager.inspectIrAvailability()
      }
    }
  }

  private val baseSessionFlow =
    combine(
      sessionRepository.activeConnection,
      sessionRepository.activeDevice,
      settingsRepository.settings,
      sessionRepository.lastCommandFeedback,
    ) { conn, device, settings, lastFeedback ->
      val (msg, isWarn) =
        when (lastFeedback) {
          null -> null to false
          CommandResult.Success -> null to false
          CommandResult.NotConnected -> "No TV connected. Connect a device first." to true
          is CommandResult.DriverPending -> lastFeedback.reason to true
          is CommandResult.Unsupported -> lastFeedback.reason to true
          is CommandResult.Failed -> lastFeedback.reason to false
        }
      val caps =
        when (conn) {
          is ConnectionState.Connected -> conn.activeCapabilities
          else -> device?.capabilities.orEmpty()
        }
      RemoteUiState(
        connectionState = conn,
        activeDevice = device,
        activeCapabilities = caps,
        settings = settings,
        feedbackMessage = msg,
        isWarningFeedback = isWarn,
        cecReport = secondaryReports.first,
      )
    }

  val uiState: StateFlow<RemoteUiState> =
    combine(
        baseSessionFlow,
        deviceGroupManager.observeGroups(),
        deviceGroupManager.observeActiveIrProfile(),
        irAvailabilityFlow,
      ) { base, groups, _, irAvail ->
        val dev = base.activeDevice
        val matchedGroup =
          if (dev != null) {
            groups.firstOrNull { it.primaryBoxDevice.id == dev.id }
              ?: if (dev.deviceType == DeviceType.WALTON_TV_WITH_BOX) groups.firstOrNull() else null
          } else {
            null
          }
        base.copy(
          linkedWaltonGroup = matchedGroup,
          irAvailability = irAvail,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RemoteUiState(cecReport = secondaryReports.first),
      )

  fun refreshSecondaryStatus() {
    viewModelScope.launch {
      irAvailabilityFlow.value = deviceGroupManager.inspectIrAvailability()
    }
  }

  fun sendKey(key: RemoteKey, action: KeyAction = KeyAction.SHORT) {
    viewModelScope.launch { sendRemoteCommandUseCase(RemoteCommand.KeyPress(key, action)) }
  }

  fun sendSecondaryDisplayKey(key: RemoteKey) {
    viewModelScope.launch {
      sendRemoteCommandUseCase(RemoteCommand.SecondaryDisplayCommand(key))
    }
  }

  fun retryActiveConnection() {
    val device = sessionRepository.activeDevice.value ?: return
    viewModelScope.launch { connectToDeviceUseCase(device) }
  }

  fun dismissFeedback() {
    sessionRepository.clearCommandFeedback()
  }
}
