package com.example.nexremote.presentation.screens.keyboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nexremote.domain.model.CommandResult
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceCapability
import com.example.nexremote.domain.model.ImeInputState
import com.example.nexremote.domain.model.RemoteCommand
import com.example.nexremote.domain.model.RemoteKey
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.usecase.SendRemoteCommandUseCase
import com.example.nexremote.domain.usecase.SendTextInputUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class KeyboardUiState(
  val text: String = "",
  val activeDevice: TvDevice? = null,
  val isConnected: Boolean = false,
  val supportsTextInput: Boolean = false,
  val supportsUnicode: Boolean = false,
  val imeState: ImeInputState = ImeInputState(),
  val statusMessage: String? = null,
)

@HiltViewModel
class KeyboardViewModel @Inject constructor(
  private val sessionRepository: RemoteSessionRepository,
  private val sendTextInputUseCase: SendTextInputUseCase,
  private val sendRemoteCommandUseCase: SendRemoteCommandUseCase,
) : ViewModel() {
  private val inputText = MutableStateFlow("")
  private val feedback = MutableStateFlow<String?>(null)

  val uiState: StateFlow<KeyboardUiState> =
    combine(
        inputText,
        sessionRepository.activeConnection,
        sessionRepository.activeDevice,
        sessionRepository.imeInputState,
        feedback,
      ) { text, conn, device, ime, msg ->
        val connected = conn is ConnectionState.Connected
        val caps =
          when (conn) {
            is ConnectionState.Connected -> conn.activeCapabilities
            else -> device?.capabilities.orEmpty()
          }
        KeyboardUiState(
          text = text,
          activeDevice = device,
          isConnected = connected,
          supportsTextInput = DeviceCapability.TEXT_INPUT in caps,
          supportsUnicode = DeviceCapability.UNICODE_TEXT_INPUT in caps,
          imeState = ime,
          statusMessage = msg,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = KeyboardUiState(),
      )

  fun onTextChanged(newText: String) {
    inputText.value = newText
  }

  fun sendCurrentText() {
    val payload = inputText.value
    if (payload.isEmpty()) return
    viewModelScope.launch {
      feedback.value =
        when (val result = sendTextInputUseCase(payload)) {
          CommandResult.Success -> {
            inputText.value = ""
            "Text sent to TV"
          }
          CommandResult.NotConnected -> "No TV connected. Connect a device to send text."
          is CommandResult.DriverPending -> result.reason
          is CommandResult.Unsupported -> result.reason
          is CommandResult.Failed -> result.reason
        }
    }
  }

  fun sendBackspace() {
    if (inputText.value.isNotEmpty()) {
      inputText.value = inputText.value.dropLast(1)
    }
    viewModelScope.launch {
      feedback.value = mapResult(sendRemoteCommandUseCase(RemoteCommand.KeyPress(RemoteKey.BACKSPACE)))
    }
  }

  fun sendEnter() {
    viewModelScope.launch {
      feedback.value = mapResult(sendRemoteCommandUseCase(RemoteCommand.KeyPress(RemoteKey.ENTER)))
    }
  }

  fun clearAll() {
    inputText.value = ""
    viewModelScope.launch {
      feedback.value = mapResult(sendRemoteCommandUseCase(RemoteCommand.ClearText))
    }
  }

  private fun mapResult(result: CommandResult): String? =
    when (result) {
      CommandResult.Success -> null
      CommandResult.NotConnected -> "No TV connected."
      is CommandResult.DriverPending -> result.reason
      is CommandResult.Unsupported -> result.reason
      is CommandResult.Failed -> result.reason
    }
}
