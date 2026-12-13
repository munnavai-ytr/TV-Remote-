package com.example.nexremote.domain.model

enum class RemoteKey(val displayName: String) {
  UP("Up"),
  DOWN("Down"),
  LEFT("Left"),
  RIGHT("Right"),
  OK("OK"),
  BACK("Back"),
  HOME("Home"),
  MENU("Menu"),
  VOLUME_UP("Volume Up"),
  VOLUME_DOWN("Volume Down"),
  MUTE("Mute"),
  POWER("Power"),
  BACKSPACE("Backspace"),
  ENTER("Enter"),
  PLAY("Play"),
  PAUSE("Pause"),
  PLAY_PAUSE("Play / Pause"),
  STOP("Stop"),
  REWIND("Rewind"),
  FAST_FORWARD("Fast Forward"),
  CHANNEL_UP("Channel Up"),
  CHANNEL_DOWN("Channel Down"),
  INPUT_SOURCE("Source"),
}

enum class KeyAction {
  SHORT,
  START_LONG,
  END_LONG,
}

enum class TouchDirection {
  UP,
  DOWN,
  LEFT,
  RIGHT,
}

sealed interface RemoteCommand {
  val requiredCapability: DeviceCapability

  data class KeyPress(
    val key: RemoteKey,
    val action: KeyAction = KeyAction.SHORT,
  ) : RemoteCommand {
    override val requiredCapability: DeviceCapability
      get() =
        when (key) {
          RemoteKey.UP,
          RemoteKey.DOWN,
          RemoteKey.LEFT,
          RemoteKey.RIGHT,
          RemoteKey.OK,
          RemoteKey.BACK,
          RemoteKey.HOME,
          RemoteKey.MENU -> DeviceCapability.DPAD_NAVIGATION
          RemoteKey.VOLUME_UP,
          RemoteKey.VOLUME_DOWN,
          RemoteKey.MUTE -> DeviceCapability.VOLUME_CONTROL
          RemoteKey.POWER,
          RemoteKey.INPUT_SOURCE -> DeviceCapability.POWER_CONTROL
          RemoteKey.BACKSPACE,
          RemoteKey.ENTER -> DeviceCapability.TEXT_INPUT
          RemoteKey.PLAY,
          RemoteKey.PAUSE,
          RemoteKey.PLAY_PAUSE,
          RemoteKey.STOP,
          RemoteKey.REWIND,
          RemoteKey.FAST_FORWARD,
          RemoteKey.CHANNEL_UP,
          RemoteKey.CHANNEL_DOWN -> DeviceCapability.MEDIA_PLAYBACK
        }
  }

  /**
   * Explicitly targets the secondary TV display (e.g., Walton TV) in a composite setup
   * via ConsumerIrManager or a verified HDMI-CEC bridge rather than the primary Android TV Box.
   */
  data class SecondaryDisplayCommand(
    val key: RemoteKey,
    val action: KeyAction = KeyAction.SHORT,
  ) : RemoteCommand {
    override val requiredCapability: DeviceCapability = DeviceCapability.IR_SECONDARY
  }

  data class TextInput(val text: String) : RemoteCommand {
    override val requiredCapability: DeviceCapability = DeviceCapability.TEXT_INPUT
  }

  data object ClearText : RemoteCommand {
    override val requiredCapability: DeviceCapability = DeviceCapability.TEXT_INPUT
  }

  data class TouchpadSwipe(val direction: TouchDirection, val velocity: Float = 1f) : RemoteCommand {
    override val requiredCapability: DeviceCapability = DeviceCapability.TOUCHPAD_POINTER
  }

  data object TouchpadTap : RemoteCommand {
    override val requiredCapability: DeviceCapability = DeviceCapability.TOUCHPAD_POINTER
  }

  data class Scroll(val deltaX: Float, val deltaY: Float) : RemoteCommand {
    override val requiredCapability: DeviceCapability = DeviceCapability.SCROLL_GESTURE
  }
}
