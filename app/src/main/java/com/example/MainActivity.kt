package com.example

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexremote.data.repository.AutoReconnectCoordinator
import com.example.nexremote.domain.model.AppSettings
import com.example.nexremote.domain.repository.SettingsRepository
import com.example.nexremote.presentation.navigation.NexRemoteRootScaffold
import com.example.nexremote.presentation.theme.NexRemoteTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
  @Inject lateinit var settingsRepository: SettingsRepository
  @Inject lateinit var autoReconnectCoordinator: AutoReconnectCoordinator

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    autoReconnectCoordinator.start()
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
    setContent {
      val settings by
        settingsRepository.settings.collectAsStateWithLifecycle(initialValue = AppSettings())

      LaunchedEffect(settings.keepScreenAwake) {
        if (settings.keepScreenAwake) {
          window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
          window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
      }

      NexRemoteTheme { NexRemoteRootScaffold() }
    }
  }
}
