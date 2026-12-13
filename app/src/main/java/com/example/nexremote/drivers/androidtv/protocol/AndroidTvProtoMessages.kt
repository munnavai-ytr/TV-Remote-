package com.example.nexremote.drivers.androidtv.protocol

import com.example.nexremote.domain.model.KeyAction
import com.example.nexremote.domain.model.RemoteKey
import java.nio.charset.StandardCharsets

/**
 * Exact wire definitions for Android TV Remote Protocol v2:
 * - pairingmessage.proto (port 6467)
 * - remotemessage.proto (port 6466)
 */
object AndroidTvProtoMessages {
  const val PROTOCOL_VERSION_2 = 2
  const val STATUS_OK = 200
  const val STATUS_ERROR = 400
  const val STATUS_BAD_CONFIGURATION = 401
  const val STATUS_BAD_SECRET = 402

  const val ENCODING_TYPE_ALPHANUMERIC = 1
  const val ENCODING_TYPE_NUMERIC = 2
  const val ENCODING_TYPE_HEXADECIMAL = 3

  const val ROLE_TYPE_INPUT = 1
  const val ROLE_TYPE_OUTPUT = 2

  const val DIRECTION_START_LONG = 1
  const val DIRECTION_END_LONG = 2
  const val DIRECTION_SHORT = 3

  const val CLIENT_CAPABILITIES_BITMASK = 622

  // PairingMessage field tags
  private const val TAG_PAIRING_PROTOCOL_VERSION = 1
  private const val TAG_PAIRING_STATUS = 2
  private const val TAG_PAIRING_REQUEST = 10
  private const val TAG_PAIRING_REQUEST_ACK = 11
  private const val TAG_PAIRING_OPTION = 20
  private const val TAG_PAIRING_CONFIGURATION = 30
  private const val TAG_PAIRING_CONFIGURATION_ACK = 31
  private const val TAG_PAIRING_SECRET = 40
  private const val TAG_PAIRING_SECRET_ACK = 41

  // RemoteMessage field tags
  private const val TAG_REMOTE_CONFIGURE = 1
  private const val TAG_REMOTE_SET_ACTIVE = 2
  private const val TAG_REMOTE_ERROR = 3
  private const val TAG_REMOTE_PING_REQUEST = 8
  private const val TAG_REMOTE_PING_RESPONSE = 9
  private const val TAG_REMOTE_KEY_INJECT = 10
  private const val TAG_REMOTE_IME_KEY_INJECT = 20
  private const val TAG_REMOTE_IME_BATCH_EDIT = 21
  private const val TAG_REMOTE_IME_SHOW_REQUEST = 22
  private const val TAG_REMOTE_START = 40

  data class ParsedPairingMessage(
    val protocolVersion: Int,
    val status: Int,
    val hasRequestAck: Boolean = false,
    val serverName: String? = null,
    val hasOptions: Boolean = false,
    val hasConfigurationAck: Boolean = false,
    val hasSecretAck: Boolean = false,
    val secretAckBytes: ByteArray? = null,
  )

  data class ParsedImeFieldStatus(
    val counterField: Int,
    val value: String,
    val start: Int,
    val end: Int,
    val label: String?,
  )

  data class ParsedImeInfo(
    val imeCounter: Int,
    val appPackage: String?,
    val fieldStatus: ParsedImeFieldStatus?,
  )

  sealed interface ParsedRemoteMessage {
    data class Configure(val code1: Int) : ParsedRemoteMessage

    data class SetActive(val active: Int) : ParsedRemoteMessage

    data class PingRequest(val val1: Int, val val2: Int) : ParsedRemoteMessage

    data class Start(val started: Boolean) : ParsedRemoteMessage

    data class ImeKeyInject(val imeInfo: ParsedImeInfo) : ParsedRemoteMessage

    data class ImeShowRequest(val fieldStatus: ParsedImeFieldStatus) : ParsedRemoteMessage

    data class Error(val value: Int, val message: String) : ParsedRemoteMessage

    data class Unknown(val fieldNumbers: List<Int>) : ParsedRemoteMessage
  }

  fun encodePairingRequest(serviceName: String = "androidtvremote2", clientName: String = "NEXREMOTE"): ByteArray =
    ProtobufWireCodec.Writer()
      .apply {
        writeVarintField(TAG_PAIRING_PROTOCOL_VERSION, PROTOCOL_VERSION_2)
        writeVarintField(TAG_PAIRING_STATUS, STATUS_OK)
        writeMessageField(TAG_PAIRING_REQUEST) {
          writeStringField(1, serviceName)
          writeStringField(2, clientName)
        }
      }
      .toByteArray()

  fun encodePairingOptionHex(symbolLength: Int = 6): ByteArray =
    ProtobufWireCodec.Writer()
      .apply {
        writeVarintField(TAG_PAIRING_PROTOCOL_VERSION, PROTOCOL_VERSION_2)
        writeVarintField(TAG_PAIRING_STATUS, STATUS_OK)
        writeMessageField(TAG_PAIRING_OPTION) {
          writeMessageField(1) {
            writeVarintField(1, ENCODING_TYPE_HEXADECIMAL)
            writeVarintField(2, symbolLength)
          }
          writeMessageField(2) {
            writeVarintField(1, ENCODING_TYPE_HEXADECIMAL)
            writeVarintField(2, symbolLength)
          }
          writeVarintField(3, ROLE_TYPE_INPUT)
        }
      }
      .toByteArray()

  fun encodePairingConfigurationHex(symbolLength: Int = 6): ByteArray =
    ProtobufWireCodec.Writer()
      .apply {
        writeVarintField(TAG_PAIRING_PROTOCOL_VERSION, PROTOCOL_VERSION_2)
        writeVarintField(TAG_PAIRING_STATUS, STATUS_OK)
        writeMessageField(TAG_PAIRING_CONFIGURATION) {
          writeMessageField(1) {
            writeVarintField(1, ENCODING_TYPE_HEXADECIMAL)
            writeVarintField(2, symbolLength)
          }
          writeVarintField(2, ROLE_TYPE_INPUT)
        }
      }
      .toByteArray()

  fun encodePairingSecret(secretDigest: ByteArray): ByteArray =
    ProtobufWireCodec.Writer()
      .apply {
        writeVarintField(TAG_PAIRING_PROTOCOL_VERSION, PROTOCOL_VERSION_2)
        writeVarintField(TAG_PAIRING_STATUS, STATUS_OK)
        writeMessageField(TAG_PAIRING_SECRET) { writeBytesField(1, secretDigest) }
      }
      .toByteArray()

  fun decodePairingMessage(bytes: ByteArray): ParsedPairingMessage {
    val fields = ProtobufWireCodec.decodeFields(bytes)
    var version = 0
    var status = 0
    var hasRequestAck = false
    var serverName: String? = null
    var hasOptions = false
    var hasConfigAck = false
    var hasSecretAck = false
    var secretAckBytes: ByteArray? = null

    for (f in fields) {
      when (f.number) {
        TAG_PAIRING_PROTOCOL_VERSION -> version = f.varintValue.toInt()
        TAG_PAIRING_STATUS -> status = f.varintValue.toInt()
        TAG_PAIRING_REQUEST_ACK -> {
          hasRequestAck = true
          val nested = ProtobufWireCodec.decodeFields(f.bytesValue)
          serverName =
            nested.firstOrNull { it.number == 1 }?.bytesValue?.toString(StandardCharsets.UTF_8)
        }
        TAG_PAIRING_OPTION -> hasOptions = true
        TAG_PAIRING_CONFIGURATION_ACK -> hasConfigAck = true
        TAG_PAIRING_SECRET_ACK -> {
          hasSecretAck = true
          val nested = ProtobufWireCodec.decodeFields(f.bytesValue)
          secretAckBytes = nested.firstOrNull { it.number == 1 }?.bytesValue
        }
      }
    }
    return ParsedPairingMessage(
      protocolVersion = version,
      status = status,
      hasRequestAck = hasRequestAck,
      serverName = serverName,
      hasOptions = hasOptions,
      hasConfigurationAck = hasConfigAck,
      hasSecretAck = hasSecretAck,
      secretAckBytes = secretAckBytes,
    )
  }

  fun encodeRemoteConfigure(
    model: String,
    vendor: String,
    packageName: String,
    appVersion: String = "1.0",
    capabilitiesBitmask: Int = CLIENT_CAPABILITIES_BITMASK,
  ): ByteArray =
    ProtobufWireCodec.Writer()
      .apply {
        writeMessageField(TAG_REMOTE_CONFIGURE) {
          writeVarintField(1, capabilitiesBitmask)
          writeMessageField(2) {
            writeStringField(1, model)
            writeStringField(2, vendor)
            writeVarintField(3, 1)
            writeStringField(4, "1")
            writeStringField(5, packageName)
            writeStringField(6, appVersion)
          }
        }
      }
      .toByteArray()

  fun encodeRemoteSetActive(activeBitmask: Int = CLIENT_CAPABILITIES_BITMASK): ByteArray =
    ProtobufWireCodec.Writer()
      .apply { writeMessageField(TAG_REMOTE_SET_ACTIVE) { writeVarintField(1, activeBitmask) } }
      .toByteArray()

  fun encodeRemotePingResponse(val1: Int): ByteArray =
    ProtobufWireCodec.Writer()
      .apply { writeMessageField(TAG_REMOTE_PING_RESPONSE) { writeVarintField(1, val1) } }
      .toByteArray()

  fun encodeRemoteKeyInject(keyCode: Int, direction: Int): ByteArray =
    ProtobufWireCodec.Writer()
      .apply {
        writeMessageField(TAG_REMOTE_KEY_INJECT) {
          writeVarintField(1, keyCode)
          writeVarintField(2, direction)
        }
      }
      .toByteArray()

  fun encodeRemoteImeBatchEdit(
    imeCounter: Int,
    fieldCounter: Int,
    insertCount: Int,
    start: Int,
    end: Int,
    value: String,
  ): ByteArray =
    ProtobufWireCodec.Writer()
      .apply {
        writeMessageField(TAG_REMOTE_IME_BATCH_EDIT) {
          writeVarintField(1, imeCounter)
          writeVarintField(2, fieldCounter)
          writeMessageField(3) {
            writeVarintField(1, insertCount)
            writeMessageField(2) {
              writeVarintField(1, start)
              writeVarintField(2, end)
              writeStringField(3, value)
            }
          }
        }
      }
      .toByteArray()

  fun decodeRemoteMessage(bytes: ByteArray): ParsedRemoteMessage {
    val fields = ProtobufWireCodec.decodeFields(bytes)
    for (f in fields) {
      when (f.number) {
        TAG_REMOTE_CONFIGURE -> {
          val nested = ProtobufWireCodec.decodeFields(f.bytesValue)
          val code1 = nested.firstOrNull { it.number == 1 }?.varintValue?.toInt() ?: 0
          return ParsedRemoteMessage.Configure(code1)
        }
        TAG_REMOTE_SET_ACTIVE -> {
          val nested = ProtobufWireCodec.decodeFields(f.bytesValue)
          val active = nested.firstOrNull { it.number == 1 }?.varintValue?.toInt() ?: 0
          return ParsedRemoteMessage.SetActive(active)
        }
        TAG_REMOTE_PING_REQUEST -> {
          val nested = ProtobufWireCodec.decodeFields(f.bytesValue)
          val val1 = nested.firstOrNull { it.number == 1 }?.varintValue?.toInt() ?: 0
          val val2 = nested.firstOrNull { it.number == 2 }?.varintValue?.toInt() ?: 0
          return ParsedRemoteMessage.PingRequest(val1, val2)
        }
        TAG_REMOTE_START -> {
          val nested = ProtobufWireCodec.decodeFields(f.bytesValue)
          val started = (nested.firstOrNull { it.number == 1 }?.varintValue ?: 0L) != 0L
          return ParsedRemoteMessage.Start(started)
        }
        TAG_REMOTE_IME_KEY_INJECT -> {
          val nested = ProtobufWireCodec.decodeFields(f.bytesValue)
          var counter = 0
          var pkg: String? = null
          var status: ParsedImeFieldStatus? = null
          for (nf in nested) {
            when (nf.number) {
              1 -> {
                val appFields = ProtobufWireCodec.decodeFields(nf.bytesValue)
                counter = appFields.firstOrNull { it.number == 1 }?.varintValue?.toInt() ?: 0
                pkg =
                  appFields.firstOrNull { it.number == 12 }?.bytesValue?.toString(
                    StandardCharsets.UTF_8
                  )
              }
              2 -> status = decodeTextFieldStatus(nf.bytesValue)
            }
          }
          return ParsedRemoteMessage.ImeKeyInject(ParsedImeInfo(counter, pkg, status))
        }
        TAG_REMOTE_IME_SHOW_REQUEST -> {
          val nested = ProtobufWireCodec.decodeFields(f.bytesValue)
          val statusBytes = nested.firstOrNull { it.number == 1 }?.bytesValue ?: ByteArray(0)
          return ParsedRemoteMessage.ImeShowRequest(decodeTextFieldStatus(statusBytes))
        }
        TAG_REMOTE_ERROR -> {
          val nested = ProtobufWireCodec.decodeFields(f.bytesValue)
          val value = nested.firstOrNull { it.number == 1 }?.varintValue?.toInt() ?: -1
          val msg =
            nested.firstOrNull { it.number == 2 }?.bytesValue?.toString(StandardCharsets.UTF_8)
              ?: "Remote protocol error ($value)"
          return ParsedRemoteMessage.Error(value, msg)
        }
      }
    }
    return ParsedRemoteMessage.Unknown(fields.map { it.number })
  }

  private fun decodeTextFieldStatus(bytes: ByteArray): ParsedImeFieldStatus {
    val fields = ProtobufWireCodec.decodeFields(bytes)
    var counterField = 0
    var value = ""
    var start = 0
    var end = 0
    var label: String? = null
    for (f in fields) {
      when (f.number) {
        1 -> counterField = f.varintValue.toInt()
        2 -> value = f.bytesValue.toString(StandardCharsets.UTF_8)
        3 -> start = f.varintValue.toInt()
        4 -> end = f.varintValue.toInt()
        6 -> label = f.bytesValue.toString(StandardCharsets.UTF_8)
      }
    }
    return ParsedImeFieldStatus(
      counterField = counterField,
      value = value,
      start = start,
      end = end,
      label = label,
    )
  }
}

object AndroidTvKeyCodeMapper {
  fun toAndroidKeyCode(key: RemoteKey): Int? =
    when (key) {
      RemoteKey.UP -> 19 // KEYCODE_DPAD_UP
      RemoteKey.DOWN -> 20 // KEYCODE_DPAD_DOWN
      RemoteKey.LEFT -> 21 // KEYCODE_DPAD_LEFT
      RemoteKey.RIGHT -> 22 // KEYCODE_DPAD_RIGHT
      RemoteKey.OK -> 23 // KEYCODE_DPAD_CENTER
      RemoteKey.BACK -> 4 // KEYCODE_BACK
      RemoteKey.HOME -> 3 // KEYCODE_HOME
      RemoteKey.MENU -> 82 // KEYCODE_MENU
      RemoteKey.VOLUME_UP -> 24 // KEYCODE_VOLUME_UP
      RemoteKey.VOLUME_DOWN -> 25 // KEYCODE_VOLUME_DOWN
      RemoteKey.MUTE -> 164 // KEYCODE_VOLUME_MUTE
      RemoteKey.POWER -> 26 // KEYCODE_POWER
      RemoteKey.BACKSPACE -> 67 // KEYCODE_DEL
      RemoteKey.ENTER -> 66 // KEYCODE_ENTER
      RemoteKey.PLAY -> 126 // KEYCODE_MEDIA_PLAY
      RemoteKey.PAUSE -> 127 // KEYCODE_MEDIA_PAUSE
      RemoteKey.PLAY_PAUSE -> 85 // KEYCODE_MEDIA_PLAY_PAUSE
      RemoteKey.STOP -> 86 // KEYCODE_MEDIA_STOP
      RemoteKey.REWIND -> 89 // KEYCODE_MEDIA_REWIND
      RemoteKey.FAST_FORWARD -> 90 // KEYCODE_MEDIA_FAST_FORWARD
      RemoteKey.CHANNEL_UP -> 166 // KEYCODE_CHANNEL_UP
      RemoteKey.CHANNEL_DOWN -> 167 // KEYCODE_CHANNEL_DOWN
      RemoteKey.INPUT_SOURCE -> 178 // KEYCODE_TV_INPUT
    }

  fun toRemoteDirection(action: KeyAction): Int =
    when (action) {
      KeyAction.SHORT -> AndroidTvProtoMessages.DIRECTION_SHORT
      KeyAction.START_LONG -> AndroidTvProtoMessages.DIRECTION_START_LONG
      KeyAction.END_LONG -> AndroidTvProtoMessages.DIRECTION_END_LONG
    }
}
