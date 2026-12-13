package com.example.nexremote.core.hardware

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class IrHardwareReport(
  val hasIrEmitter: Boolean,
  val carrierFrequencyRangesHz: List<IntRange>,
  val statusMessage: String,
)

data class CecHardwareReport(
  val isDirectCecAvailable: Boolean,
  val isVerifiedBridgeAvailable: Boolean = false,
  val statusMessage: String,
)

@Singleton
class DeviceHardwareCapabilities @Inject constructor(
  @ApplicationContext private val context: Context
) {
  fun inspectIrHardware(): IrHardwareReport {
    val hasFeature =
      context.packageManager.hasSystemFeature(PackageManager.FEATURE_CONSUMER_IR)
    val irManager = context.getSystemService(ConsumerIrManager::class.java)
    val hasEmitter = hasFeature && (irManager?.hasIrEmitter() == true)
    val ranges =
      if (hasEmitter && irManager != null) {
        runCatching {
            irManager.carrierFrequencies.map { it.minFrequency..it.maxFrequency }
          }
          .getOrDefault(emptyList())
      } else {
        emptyList()
      }

    val message =
      if (hasEmitter) {
        "Built-in IR blaster detected (${ranges.size} carrier ranges). Load a verified Walton TV IR profile to enable TV power/input."
      } else {
        "This Android device does not contain an onboard IR blaster."
      }

    return IrHardwareReport(
      hasIrEmitter = hasEmitter,
      carrierFrequencyRangesHz = ranges,
      statusMessage = message,
    )
  }

  fun inspectCecCapability(): CecHardwareReport {
    // Standard Android phones cannot hold system-privileged android.permission.HDMI_CEC and have
    // no HDMI-CEC bus. Android TV Remote Protocol v2 also provides no API to verify or query
    // whether an external Android TV Box forwards CEC power/volume/input to a Walton TV.
    return CecHardwareReport(
      isDirectCecAvailable = false,
      isVerifiedBridgeAvailable = false,
      statusMessage =
        "HDMI-CEC unavailable: phones lack system HDMI-CEC access, and Android TV Remote v2 does not expose a verifiable Box-to-Walton CEC bridge.",
    )
  }
}
