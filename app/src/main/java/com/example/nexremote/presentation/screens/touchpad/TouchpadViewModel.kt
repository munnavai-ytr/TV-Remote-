package com.example.nexremote.presentation.screens.touchpad

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.TouchDirection
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.usecase.SendRemoteCommandUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TouchpadUiState(
  val deviceName: String? = null,
  val isConnected: Boolean = false,
  val lastGestureLabel: String = "Swipe or tap inside the surface",
  val statusBanner: String? = null,
)

@HiltViewModel
class TouchpadViewModel @Inject constructor(
  private val sessionRepository: RemoteSessionRepository,
  private val sendRemoteCommandUseCase: SendRemoteCommandUseCase,
) : ViewModel() {
  private val lastGesture = MutableStateFlow("Swipe or tap inside the surface")
  private val feedback = MutableStateFlow<String?>(null)

  val uiState: StateFlow<TouchpadUiState> =
    combine(
        sessionRepository.activeConnection,
        sessionRepository.activeDevice,
        lastGesture,
        feedback,
      ) { conn, device, gesture, msg ->
        TouchpadUiState(
          deviceName = device?.name,
          isConnected = conn is ConnectionState.Connected,
          lastGestureLabel = gesture,
          statusBanner = msg,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = TouchpadUiState(),
      )

  fun onSwipe(direction: TouchDirection) {
    lastGesture.value = "Swipe ${direction.name.lowercase().replaceFirstChar { it.uppercase() }}"
    dispatch(RemoteCommand.TouchpadSwipe(direction))
  }

  fun onTapSelect() {
    lastGesture.value = "Tap Select"
    dispatch(RemoteCommand.TouchpadTap)
  }

  fun onScroll(deltaY: Float) {
    lastGesture.value = if (deltaY < 0) "Scroll Up" else "Scroll Down"
    dispatch(RemoteCommand.Scroll(deltaX = 0f, deltaY = deltaY))
  }

  private fun dispatch(command: RemoteCommand) {
    viewModelScope.launch {
      feedback.value =
        when (val result = sendRemoteCommandUseCase(command)) {
          CommandResult.Success -> null
          CommandResult.NotConnected -> "No TV connected. Connect a TV before using Touchpad."
          is CommandResult.DriverPending -> result.reason
          is CommandResult.Unsupported -> result.reason
          is CommandResult.Failed -> result.reason
        }
    }
  }
}
