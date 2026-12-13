package com.example.nexremote.domain.model

enum class SecondaryControlTransport(val label: String) {
  HDMI_CEC("HDMI-CEC"),
  IR_BLASTER("Infrared (IR)"),
  NONE("Manual TV Remote"),
}

data class WaltonCompositeGroup(
  val groupId: String,
  val name: String,
  val primaryBoxDevice: TvDevice,
  val secondaryTvName: String,
  val secondaryTvModel: String,
  val preferredSecondaryTransport: SecondaryControlTransport,
  val cecSupported: Boolean,
  val irSupported: Boolean,
)
