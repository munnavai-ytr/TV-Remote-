package com.example.nexremote.drivers.samsung

import com.example.nexremote.core.common.NexRemoteError
import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.RemoteKey
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
data class SamsungTvDeviceInfo(
  val id: String = "",
  val name: String = "",
  val modelName: String = "",
  val os: String = "",
  val deviceTypeHeader: String = "",
  val powerState: String = "on",
  val tokenAuthSupport: Boolean = true,
  val wifiMac: String? = null,
  val supportsPointer: Boolean = false,
  val supportsImeStartEvents: Boolean = false,
  val isTizenSmartTv: Boolean = false,
) {
  val isInStandby: Boolean
    get() = powerState.equals("standby", ignoreCase = true)
}

@Serializable
data class SamsungCredentialBundle(
  val deviceId: String,
  val token: String? = null,
  val tokenAuthRequired: Boolean = true,
  val port: Int = 8002,
  val useTls: Boolean = true,
  val serverCertSha256: String? = null,
  val modelName: String = "",
  val wifiMac: String? = null,
  val pairedAtEpochMs: Long,
)

sealed interface SamsungProbeOutcome {
  data class Compatible(
    val host: String,
    val port: Int,
    val useTls: Boolean,
    val tokenAuthRequired: Boolean,
    val info: SamsungTvDeviceInfo,
    val latencyMs: Long,
  ) : SamsungProbeOutcome

  data class TvInStandby(
    val host: String,
    val info: SamsungTvDeviceInfo,
  ) : SamsungProbeOutcome

  data class UnsupportedModel(
    val host: String,
    val reason: String,
    val detectedServices: List<String> = emptyList(),
  ) : SamsungProbeOutcome

  data class InvalidAddress(val host: String, val reason: String) : SamsungProbeOutcome

  data class ConnectionTimeout(
    val host: String,
    val port: Int,
    val error: NexRemoteError.ConnectionTimeout,
  ) : SamsungProbeOutcome

  data class DeviceUnreachable(
    val host: String,
    val error: NexRemoteError,
  ) : SamsungProbeOutcome
}

sealed interface SamsungWsEvent {
  data class ChannelConnect(
    val token: String?,
    val clientId: String?,
  ) : SamsungWsEvent

  data class Unauthorized(val reason: String) : SamsungWsEvent

  data class TimedOut(val reason: String) : SamsungWsEvent

  data class ClientDisconnected(val reason: String) : SamsungWsEvent

  data class ProtocolError(val message: String) : SamsungWsEvent

  data class ImeStarted(val supportsUnicode: Boolean) : SamsungWsEvent

  data object ImeEnded : SamsungWsEvent

  data class Ignored(val eventName: String) : SamsungWsEvent
}

object SamsungKeyCodeMapper {
  fun toSamsungKeyCode(key: RemoteKey): String? =
    when (key) {
      RemoteKey.UP -> "KEY_UP"
      RemoteKey.DOWN -> "KEY_DOWN"
      RemoteKey.LEFT -> "KEY_LEFT"
      RemoteKey.RIGHT -> "KEY_RIGHT"
      RemoteKey.OK,
      RemoteKey.ENTER -> "KEY_ENTER"
      RemoteKey.BACK -> "KEY_RETURN"
      RemoteKey.HOME -> "KEY_HOME"
      RemoteKey.MENU -> "KEY_MENU"
      RemoteKey.VOLUME_UP -> "KEY_VOLUP"
      RemoteKey.VOLUME_DOWN -> "KEY_VOLDOWN"
      RemoteKey.MUTE -> "KEY_MUTE"
      RemoteKey.POWER -> "KEY_POWER"
      RemoteKey.PLAY -> "KEY_PLAY"
      RemoteKey.PAUSE -> "KEY_PAUSE"
      RemoteKey.PLAY_PAUSE -> "KEY_PLAY_PAUSE"
      RemoteKey.STOP -> "KEY_STOP"
      RemoteKey.REWIND -> "KEY_REWIND"
      RemoteKey.FAST_FORWARD -> "KEY_FF"
      RemoteKey.CHANNEL_UP -> "KEY_CHUP"
      RemoteKey.CHANNEL_DOWN -> "KEY_CHDOWN"
      RemoteKey.INPUT_SOURCE -> "KEY_SOURCE"
      RemoteKey.BACKSPACE -> null // Standard Samsung remote key protocol has no universal global backspace
    }

  fun toCmdAction(action: KeyAction): String =
    when (action) {
      KeyAction.SHORT -> "Click"
      KeyAction.START_LONG -> "Press"
      KeyAction.END_LONG -> "Release"
    }
}

object SamsungProtocolCodec {
  const val DEFAULT_WSS_PORT = 8002
  const val DEFAULT_WS_PORT = 8001
  const val APP_NAME = "NexRemote"

  private val json = Json { ignoreUnknownKeys = true }

  fun buildWebSocketUrl(
    host: String,
    port: Int,
    useTls: Boolean,
    token: String? = null,
    appName: String = APP_NAME,
  ): String {
    val scheme = if (useTls) "wss" else "ws"
    val encodedName = encodeBase64(appName.toByteArray(StandardCharsets.UTF_8))
    val base = "$scheme://$host:$port/api/v2/channels/samsung.remote.control?name=$encodedName"
    return if (!token.isNullOrBlank()) {
      val safeToken = URLEncoder.encode(token, StandardCharsets.UTF_8.name())
      "$base&token=$safeToken"
    } else {
      base
    }
  }

  fun encodeRemoteKeyCommand(keyCode: String, cmdAction: String = "Click"): String {
    val payload =
      buildJsonObject {
        put("method", "ms.remote.control")
        put(
          "params",
          buildJsonObject {
            put("Cmd", cmdAction)
            put("DataOfCmd", keyCode)
            put("Option", "false")
            put("TypeOfRemote", "SendRemoteKey")
          },
        )
      }
    return payload.toString()
  }

  fun encodeInputStringCommand(text: String): String {
    val base64Text = encodeBase64(text.toByteArray(StandardCharsets.UTF_8))
    val payload =
      buildJsonObject {
        put("method", "ms.remote.control")
        put(
          "params",
          buildJsonObject {
            put("Cmd", base64Text)
            put("DataOfCmd", "base64")
            put("TypeOfRemote", "SendInputString")
          },
        )
      }
    return payload.toString()
  }

  fun isAsciiPrintableOrWhitespace(text: String): Boolean =
    text.all { ch -> ch.code in 0x20..0x7E || ch == '\n' || ch == '\r' || ch == '\t' }

  fun parseDeviceInfoJson(rawJson: String): SamsungTvDeviceInfo? {
    val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
    val deviceObj = root["device"] as? JsonObject ?: return null

    val id = deviceObj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val name = deviceObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val modelName = deviceObj["modelName"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val os = deviceObj["OS"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val type = deviceObj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val powerState = deviceObj["PowerState"]?.jsonPrimitive?.contentOrNull ?: "on"
    val wifiMac = deviceObj["wifiMac"]?.jsonPrimitive?.contentOrNull

    val tokenAuthRaw = deviceObj["TokenAuthSupport"]?.jsonPrimitive?.contentOrNull
    val tokenAuthSupported =
      when {
        tokenAuthRaw.equals("false", ignoreCase = true) -> false
        tokenAuthRaw.equals("true", ignoreCase = true) -> true
        else -> true
      }

    val isSupportRaw = root["isSupport"]?.jsonPrimitive?.contentOrNull
    val isSupportObj =
      if (!isSupportRaw.isNullOrBlank()) {
        runCatching { json.parseToJsonElement(isSupportRaw).jsonObject }.getOrNull()
      } else {
        root["isSupport"] as? JsonObject
      }

    val remoteExplicitlyDisabled =
      isSupportObj?.get("remote_available")?.jsonPrimitive?.contentOrNull.equals(
        "false",
        ignoreCase = true,
      )
    val imeSupport =
      isSupportObj?.get("ime_synced_support")?.jsonPrimitive?.contentOrNull.equals(
        "true",
        ignoreCase = true,
      )
    val pointerSupport =
      deviceObj["VoiceSupport"]?.jsonPrimitive?.contentOrNull.equals("true", ignoreCase = true) &&
        isSupportObj?.get("pointer_support")?.jsonPrimitive?.contentOrNull.equals(
          "true",
          ignoreCase = true,
        )

    val looksLikeTizenTv =
      !remoteExplicitlyDisabled &&
        (os.contains("Tizen", ignoreCase = true) ||
          (type.contains("SmartTV", ignoreCase = true) && (modelName.isNotBlank() || id.isNotBlank())))

    return SamsungTvDeviceInfo(
      id = id,
      name = name,
      modelName = modelName,
      os = os,
      deviceTypeHeader = type,
      powerState = powerState,
      tokenAuthSupport = tokenAuthSupported,
      wifiMac = wifiMac,
      supportsPointer = pointerSupport,
      supportsImeStartEvents = imeSupport,
      isTizenSmartTv = looksLikeTizenTv,
    )
  }

  fun parseWebSocketEvent(rawMessage: String): SamsungWsEvent {
    val obj =
      runCatching { json.parseToJsonElement(rawMessage).jsonObject }.getOrNull()
        ?: return SamsungWsEvent.Ignored("non_json")
    val event = obj["event"]?.jsonPrimitive?.contentOrNull ?: return SamsungWsEvent.Ignored("missing_event")
    val dataObj = obj["data"] as? JsonObject

    return when (event) {
      "ms.channel.connect" -> {
        val token = (dataObj?.get("token") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val clientId = (dataObj?.get("id") as? JsonPrimitive)?.contentOrNull
        SamsungWsEvent.ChannelConnect(token = token, clientId = clientId)
      }
      "ms.channel.unauthorized" -> {
        val msg =
          (dataObj?.get("message") as? JsonPrimitive)?.contentOrNull
            ?: "Authorization was denied on the Samsung TV or token expired."
        SamsungWsEvent.Unauthorized(msg)
      }
      "ms.channel.timeOut" -> {
        SamsungWsEvent.TimedOut("Samsung TV authorization prompt timed out.")
      }
      "ms.channel.clientDisconnect" -> {
        SamsungWsEvent.ClientDisconnected("Samsung TV closed the remote control channel.")
      }
      "ms.error" -> {
        val msg =
          (dataObj?.get("message") as? JsonPrimitive)?.contentOrNull
            ?: "Samsung TV reported a remote channel error."
        SamsungWsEvent.ProtocolError(msg)
      }
      "ms.remote.imeStart" -> {
        val utf8Capable =
          (dataObj?.get("unicode") as? JsonPrimitive)?.contentOrNull.equals("true", ignoreCase = true)
        SamsungWsEvent.ImeStarted(supportsUnicode = utf8Capable)
      }
      "ms.remote.imeEnd" -> SamsungWsEvent.ImeEnded
      else -> SamsungWsEvent.Ignored(event)
    }
  }

  fun encodeBase64(bytes: ByteArray): String {
    if (bytes.isEmpty()) return ""
    val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val out = StringBuilder(((bytes.size + 2) / 3) * 4)
    var i = 0
    while (i < bytes.size) {
      val b0 = bytes[i].toInt() and 0xFF
      val hasB1 = i + 1 < bytes.size
      val hasB2 = i + 2 < bytes.size
      val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
      val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0

      out.append(table[b0 ushr 2])
      out.append(table[((b0 and 0x03) shl 4) or (b1 ushr 4)])
      out.append(if (hasB1) table[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
      out.append(if (hasB2) table[b2 and 0x3F] else '=')
      i += 3
    }
    return out.toString()
  }
}
