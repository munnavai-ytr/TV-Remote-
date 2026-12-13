package com.example.nexremote.core.network

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface LocalNetworkAccessStatus {
  data object Granted : LocalNetworkAccessStatus

  data class RequiresRuntimeGrant(val permissionName: String, val rationale: String) :
    LocalNetworkAccessStatus

  data class Denied(val permissionName: String, val message: String) : LocalNetworkAccessStatus

  data class MissingManifestPermission(val permissionName: String) : LocalNetworkAccessStatus
}

@Singleton
class LocalNetworkPermissionHelper @Inject constructor(
  @ApplicationContext private val context: Context
) {
  companion object {
    const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
  }

  private val _accessStatus = MutableStateFlow(evaluate())
  val accessStatus: StateFlow<LocalNetworkAccessStatus> = _accessStatus.asStateFlow()

  private var userExplicitlyDenied = false

  /**
   * Per Android Local Network Protection split model:
   * - targetSdk <= 36 receives implicit local network access via INTERNET permission.
   * - Android 17 (API 37+) with targetSdk >= 37 requires runtime ACCESS_LOCAL_NETWORK grant.
   */
  fun checkLocalNetworkAccess(): LocalNetworkAccessStatus {
    val evaluated = evaluate()
    _accessStatus.value = evaluated
    return evaluated
  }

  fun onRuntimePermissionResult(granted: Boolean) {
    userExplicitlyDenied = !granted
    checkLocalNetworkAccess()
  }

  private fun evaluate(): LocalNetworkAccessStatus {
    val hasInternet =
      ContextCompat.checkSelfPermission(context, Manifest.permission.INTERNET) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasInternet) {
      return LocalNetworkAccessStatus.MissingManifestPermission(Manifest.permission.INTERNET)
    }

    val targetSdk = context.applicationInfo.targetSdkVersion
    if (Build.VERSION.SDK_INT >= 37 && targetSdk >= 37) {
      val granted =
        ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_LOCAL_NETWORK) ==
          PackageManager.PERMISSION_GRANTED
      if (!granted) {
        return if (userExplicitlyDenied) {
          LocalNetworkAccessStatus.Denied(
            permissionName = PERMISSION_ACCESS_LOCAL_NETWORK,
            message =
              "Local network permission was denied. Enable Nearby Devices / Local Network in App Settings to discover and control TVs.",
          )
        } else {
          LocalNetworkAccessStatus.RequiresRuntimeGrant(
            permissionName = PERMISSION_ACCESS_LOCAL_NETWORK,
            rationale =
              "Local network access is required to discover and communicate with Smart TVs on your Wi-Fi.",
          )
        }
      }
    }

    return LocalNetworkAccessStatus.Granted
  }
}
