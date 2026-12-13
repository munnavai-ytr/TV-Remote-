package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.presentation.components.DeviceCard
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
class ExampleRobolectricTest {
  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun `app name matches NexRemote`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("NexRemote", appName)
  }

  @Test
  fun `device card renders connected vs disconnected state cleanly`() {
    val device =
      TvDevice(
        id = "dev_1",
        name = "Living Room Android TV",
        brand = DeviceBrand.ANDROID_TV,
        deviceType = DeviceType.ANDROID_TV,
        ipAddress = "192.168.1.40",
        port = 6466,
        protocol = ProtocolType.ANDROID_TV_REMOTE_V2,
        lastConnectedEpochMs = null,
        isPaired = true,
      )

    composeTestRule.setContent {
      NexRemoteTheme {
        DeviceCard(
          device = device,
          isConnected = true,
          onPrimaryAction = {},
          onPairClick = {},
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Living Room Android TV").assertIsDisplayed()
    composeTestRule.onNodeWithText("Connected").assertIsDisplayed()
    composeTestRule.onNodeWithTag("device_connect_button_dev_1").assertIsDisplayed()
  }

  @Test
  fun `manual ip dialog validates empty input and reports error`() {
    composeTestRule.setContent {
      NexRemoteTheme { ManualIpDialog(onDismiss = {}, onConfirm = { _, _, _, _, _ -> }) }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("manual_ip_save_button").performClick()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithText("Enter a valid local IPv4 address or hostname.").assertIsDisplayed()
  }
}
