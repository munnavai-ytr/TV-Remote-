package com.example.nexremote.core.common

import android.util.Log

sealed class NexRemoteError(
  val userMessage: String,
  val technicalDetail: String,
  val cause: Throwable? = null,
) {
  class DiscoveryFailed(detail: String, cause: Throwable? = null) :
    NexRemoteError(
      userMessage = "Local TV discovery failed. Verify Wi-Fi and try again.",
      technicalDetail = detail,
      cause = cause,
    )

  class DeviceNotFound(host: String) :
    NexRemoteError(
      userMessage = "No TV found at $host. Verify the TV is powered on and on the same Wi-Fi.",
      technicalDetail = "Device unreachable or not found at $host",
    )

  class UnsupportedProtocol(
    detail: String,
    userFacingMessage: String = detail,
  ) :
    NexRemoteError(
      userMessage = userFacingMessage,
      technicalDetail = detail,
    )

  class ConnectionTimeout(host: String, port: Int, cause: Throwable? = null) :
    NexRemoteError(
      userMessage = "Connection timed out reaching $host:$port.",
      technicalDetail = "TCP/TLS connect timeout to $host:$port",
      cause = cause,
    )

  class TlsHandshakeFailed(detail: String, cause: Throwable? = null) :
    NexRemoteError(
      userMessage = "Secure TLS handshake with TV failed. Re-pairing may be required.",
      technicalDetail = detail,
      cause = cause,
    )

  class PairingRejected(detail: String) :
    NexRemoteError(
      userMessage = "Pairing was rejected by the TV.",
      technicalDetail = detail,
    )

  class InvalidPairingCode(detail: String = "Pairing code verification failed.") :
    NexRemoteError(
      userMessage = "Invalid pairing PIN. Check the code displayed on your TV screen and retry.",
      technicalDetail = detail,
    )

  class AuthenticationFailed(detail: String, cause: Throwable? = null) :
    NexRemoteError(
      userMessage = "TV authentication failed. Your pairing certificate may have been revoked.",
      technicalDetail = detail,
      cause = cause,
    )

  class CredentialsMissing(deviceId: String) :
    NexRemoteError(
      userMessage = "Pairing credentials are missing for this device. Please pair again.",
      technicalDetail = "No credential reference found for device=$deviceId",
    )

  class CredentialsCorrupted(deviceId: String, cause: Throwable? = null) :
    NexRemoteError(
      userMessage = "Saved pairing credentials could not be decrypted. Please pair again.",
      technicalDetail = "Encrypted credential payload unreadable for device=$deviceId",
      cause = cause,
    )

  class NetworkUnavailable(detail: String = "Wi-Fi or LAN connection unavailable.") :
    NexRemoteError(
      userMessage = "Local network unavailable. Connect your phone to Wi-Fi.",
      technicalDetail = detail,
    )

  class RemoteCommandFailed(detail: String, cause: Throwable? = null) :
    NexRemoteError(
      userMessage = "Remote command could not be delivered to the TV.",
      technicalDetail = detail,
      cause = cause,
    )

  class TextInputUnsupported(detail: String) :
    NexRemoteError(
      userMessage = detail,
      technicalDetail = detail,
    )

  class UnsupportedModel(model: String, detail: String) :
    NexRemoteError(
      userMessage = detail,
      technicalDetail = "Unsupported model=$model: $detail",
    )

  class DeviceInStandby(deviceName: String) :
    NexRemoteError(
      userMessage = "$deviceName is in standby. Power on the TV before pairing or connecting.",
      technicalDetail = "Device in standby mode: $deviceName",
    )
}

object NexRemoteLogger {
  private const val TAG = "NexRemote"

  fun d(component: String, message: String) {
    runCatching { Log.d(TAG, "[$component] $message") }
  }

  fun w(component: String, message: String, error: Throwable? = null) {
    runCatching {
      if (error != null) Log.w(TAG, "[$component] $message", error)
      else Log.w(TAG, "[$component] $message")
    }
  }

  fun e(component: String, error: NexRemoteError) {
    runCatching {
      Log.e(TAG, "[$component] ${error::class.simpleName}: ${error.technicalDetail}", error.cause)
    }
  }
}
