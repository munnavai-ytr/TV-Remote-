package com.example.nexremote.data.repository

import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.common.NexRemoteLogger
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.domain.model.ConnectionState
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.repository.SettingsRepository
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

object ReconnectBackoffPolicy {
  const val MAX_ATTEMPTS = 5
  private val attemptDelaysMs = listOf(0L, 1_500L, 3_000L, 6_000L, 12_000L)

  fun delayForAttemptMs(attempt: Int): Long {
    if (attempt <= 1) return 0L
    val idx = (attempt - 1).coerceIn(0, attemptDelaysMs.lastIndex)
    return attemptDelaysMs[idx]
  }
}

/**
 * Coordinates automatic reconnection to the last paired Android TV / Google TV / compatible Box
 * on app startup and Wi-Fi recovery, using bounded exponential backoff without infinite loops.
 */
@Singleton
class AutoReconnectCoordinator @Inject constructor(
  private val deviceRepository: DeviceRepository,
  private val sessionRepository: RemoteSessionRepository,
  private val settingsRepository: SettingsRepository,
  private val networkMonitor: NetworkMonitor,
  dispatchers: DispatcherProvider,
) {
  private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
  private val started = AtomicBoolean(false)
  private var reconnectJob: Job? = null

  fun start() {
    if (!started.compareAndSet(false, true)) return

    // 1. Trigger on startup / Wi-Fi becoming available (including IP/SSID transitions)
    scope.launch {
      networkMonitor.state
        .map { it.isLocalNetworkAvailable to it.localIpv4Address }
        .distinctUntilChanged()
        .collect { (lanUp, _) ->
          if (!lanUp) {
            reconnectJob?.cancel()
            return@collect
          }
          val state = sessionRepository.activeConnection.value
          if ((state is ConnectionState.Disconnected || state is ConnectionState.Error) &&
            !sessionRepository.isUserDisconnected.value &&
            reconnectJob?.isActive != true
          ) {
            launchBoundedReconnect(
              preferredDevice = (state as? ConnectionState.Error)?.device ?: sessionRepository.activeDevice.value
            )
          }
        }
    }

    // 2. Recover cleanly when an active session drops unexpectedly while LAN stays connected
    scope.launch {
      sessionRepository.activeConnection.collect { state ->
        val candidate =
          when (state) {
            is ConnectionState.Error ->
              state.device?.takeIf { !state.isProtocolPending && (it.isPaired || it.protocol == ProtocolType.ADB_NETWORK) }
            ConnectionState.Disconnected ->
              sessionRepository.activeDevice.value?.takeIf { it.isPaired || it.protocol == ProtocolType.ADB_NETWORK }
            else -> null
          }
        if (candidate != null &&
          !sessionRepository.isUserDisconnected.value &&
          networkMonitor.state.value.isLocalNetworkAvailable &&
          reconnectJob?.isActive != true
        ) {
          launchBoundedReconnect(preferredDevice = candidate)
        }
      }
    }
  }

  private fun launchBoundedReconnect(preferredDevice: TvDevice?) {
    reconnectJob?.cancel()
    reconnectJob =
      scope.launch {
        val settings = settingsRepository.settings.first()
        if (!settings.autoReconnectEnabled) return@launch

        val target = preferredDevice ?: selectReconnectTarget() ?: return@launch
        if ((!target.isPaired && target.protocol != ProtocolType.ADB_NETWORK) || target.ipAddress.isNullOrBlank()) {
          return@launch
        }

        for (attempt in 1..ReconnectBackoffPolicy.MAX_ATTEMPTS) {
          if (sessionRepository.isUserDisconnected.value ||
            !networkMonitor.state.value.isLocalNetworkAvailable
          ) {
            return@launch
          }
          val current = sessionRepository.activeConnection.value
          if (current is ConnectionState.Connected) return@launch

          val waitMs = ReconnectBackoffPolicy.delayForAttemptMs(attempt)
          if (waitMs > 0L) {
            sessionRepository.setReconnecting(target, attempt, ReconnectBackoffPolicy.MAX_ATTEMPTS)
            delay(waitMs)
          } else {
            sessionRepository.setReconnecting(target, attempt, ReconnectBackoffPolicy.MAX_ATTEMPTS)
          }

          if (sessionRepository.isUserDisconnected.value ||
            !networkMonitor.state.value.isLocalNetworkAvailable
          ) {
            return@launch
          }

          NexRemoteLogger.d(
            "Reconnect",
            "Auto-reconnect attempt $attempt/${ReconnectBackoffPolicy.MAX_ATTEMPTS} for ${target.name}",
          )
          when (val result = sessionRepository.connect(target)) {
            is ConnectionState.Connected -> {
              deviceRepository.updateLastConnected(result.device.id, System.currentTimeMillis())
              return@launch
            }
            is ConnectionState.AuthenticationFailed,
            is ConnectionState.PairingRequired,
            is ConnectionState.Unsupported -> {
              NexRemoteLogger.w(
                "Reconnect",
                "Stopping auto-reconnect due to terminal auth/protocol state: $result",
              )
              return@launch
            }
            is ConnectionState.Error,
            ConnectionState.Disconnected,
            is ConnectionState.Connecting,
            is ConnectionState.Reconnecting -> Unit
          }
        }
      }
  }

  private suspend fun selectReconnectTarget(): TvDevice? {
    val saved = deviceRepository.observeSavedDevices().first()
    return saved
      .filter { device ->
        !device.ipAddress.isNullOrBlank() &&
          ((device.isPaired && !device.credentialRefId.isNullOrBlank() &&
            (device.protocol == ProtocolType.ANDROID_TV_REMOTE_V2 || device.protocol == ProtocolType.SAMSUNG_TIZEN_WS)) ||
            device.protocol == ProtocolType.ADB_NETWORK ||
            device.deviceType == DeviceType.ANDROID_TV_BOX ||
            device.deviceType == DeviceType.WALTON_TV_WITH_BOX ||
            device.deviceType == DeviceType.SAMSUNG_SMART_TV)
      }
      .maxByOrNull { it.lastConnectedEpochMs ?: 0L }
  }
}
