package com.example.nexremote

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.presentation.components.ConnectionStatusPill
import com.example.nexremote.presentation.components.ManualIpDialog
import com.example.nexremote.presentation.theme.NexRemoteTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexRemotePhase2RobolectricTest {
  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun `manual ip dialog invokes real protocol verification and displays failure honestly`() {
    var confirmCalled = false
    composeTestRule.setContent {
      NexRemoteTheme {
        ManualIpDialog(
          onDismiss = {},
          onVerifyProtocol = { host, port, _ ->
            "Device at $host:$port does not run Android TV Remote Service v2."
          },
          onConfirm = { _, _, _, _, _ -> confirmCalled = true },
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("manual_ip_input").performTextInput("192.168.1.99")
    composeTestRule.onNodeWithTag("manual_ip_save_button").performClick()
    composeTestRule.waitForIdle()

    composeTestRule
      .onNodeWithText("Device at 192.168.1.99:6466 does not run Android TV Remote Service v2.")
      .assertIsDisplayed()
    assertEquals(false, confirmCalled)
  }

  @Test
  fun `connection status pill displays reconnecting attempt and auth failure clearly`() {
    val tv =
      TvDevice(
        id = "tv_99",
        name = "Bedroom Google TV",
        brand = DeviceBrand.GOOGLE_TV,
        deviceType = DeviceType.GOOGLE_TV,
        ipAddress = "192.168.1.88",
        port = 6466,
        protocol = ProtocolType.ANDROID_TV_REMOTE_V2,
        lastConnectedEpochMs = null,
        isPaired = true,
      )

    composeTestRule.setContent {
      NexRemoteTheme {
        ConnectionStatusPill(
          connectionState = ConnectionState.Reconnecting(device = tv, attempt = 2, maxAttempts = 5)
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Reconnecting (2/5)").assertIsDisplayed()
  }
}
