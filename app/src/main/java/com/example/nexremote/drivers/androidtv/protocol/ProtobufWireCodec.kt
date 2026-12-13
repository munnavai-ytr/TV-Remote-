package com.example.nexremote.drivers.androidtv.protocol

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Minimal, allocation-safe Protobuf binary wire codec and varint socket framer
 * for Android TV Remote Protocol v2 (pairingmessage.proto & remotemessage.proto).
 */
object ProtobufWireCodec {
  const val WIRE_VARINT = 0
  const val WIRE_FIXED64 = 1
  const val WIRE_LENGTH_DELIMITED = 2
  const val WIRE_FIXED32 = 5

  private const val MAX_FRAME_BYTES = 1024 * 1024 // 1 MB guard

  data class Field(
    val number: Int,
    val wireType: Int,
    val varintValue: Long = 0L,
    val bytesValue: ByteArray = ByteArray(0),
  )

  fun writeVarintDelimitedFrame(output: OutputStream, payload: ByteArray) {
    val header = encodeVarint(payload.size.toLong())
    output.write(header)
    output.write(payload)
    output.flush()
  }

  fun readVarintDelimitedFrame(input: InputStream): ByteArray {
    var shift = 0
    var length = 0
    while (shift < 32) {
      val b = input.read()
      if (b == -1) throw EOFException("Stream closed while reading frame length")
      length = length or ((b and 0x7F) shl shift)
      if ((b and 0x80) == 0) break
      shift += 7
    }
    require(length in 0..MAX_FRAME_BYTES) { "Invalid protobuf frame size: $length" }
    val buffer = ByteArray(length)
    var offset = 0
    while (offset < length) {
      val read = input.read(buffer, offset, length - offset)
      if (read == -1) throw EOFException("Unexpected EOF reading protobuf frame ($offset/$length)")
      offset += read
    }
    return buffer
  }

  fun encodeVarint(value: Long): ByteArray {
    val out = ByteArrayOutputStream(10)
    var v = value
    while ((v and 0x7FL.inv()) != 0L) {
      out.write(((v.toInt() and 0x7F) or 0x80))
      v = v ushr 7
    }
    out.write(v.toInt() and 0x7F)
    return out.toByteArray()
  }

  fun decodeFields(bytes: ByteArray): List<Field> {
    val result = mutableListOf<Field>()
    var pos = 0
    while (pos < bytes.size) {
      val (tag, nextPos) = readVarint(bytes, pos)
      pos = nextPos
      val fieldNumber = (tag ushr 3).toInt()
      val wireType = (tag and 0x07L).toInt()
      when (wireType) {
        WIRE_VARINT -> {
          val (v, afterVal) = readVarint(bytes, pos)
          pos = afterVal
          result.add(Field(fieldNumber, wireType, varintValue = v))
        }
        WIRE_LENGTH_DELIMITED -> {
          val (len, afterLen) = readVarint(bytes, pos)
          pos = afterLen
          val intLen = len.toInt()
          require(intLen >= 0 && pos + intLen <= bytes.size) {
            "Truncated length-delimited field $fieldNumber"
          }
          val slice = bytes.copyOfRange(pos, pos + intLen)
          pos += intLen
          result.add(Field(fieldNumber, wireType, bytesValue = slice))
        }
        WIRE_FIXED64 -> {
          require(pos + 8 <= bytes.size) { "Truncated fixed64 field $fieldNumber" }
          val slice = bytes.copyOfRange(pos, pos + 8)
          pos += 8
          result.add(Field(fieldNumber, wireType, bytesValue = slice))
        }
        WIRE_FIXED32 -> {
          require(pos + 4 <= bytes.size) { "Truncated fixed32 field $fieldNumber" }
          val slice = bytes.copyOfRange(pos, pos + 4)
          pos += 4
          result.add(Field(fieldNumber, wireType, bytesValue = slice))
        }
        else -> error("Unsupported protobuf wire type $wireType")
      }
    }
    return result
  }

  private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int> {
    var pos = start
    var shift = 0
    var value = 0L
    while (shift < 64) {
      require(pos < bytes.size) { "Unexpected end of varint" }
      val b = bytes[pos++].toInt() and 0xFF
      value = value or ((b.toLong() and 0x7FL) shl shift)
      if ((b and 0x80) == 0) return value to pos
      shift += 7
    }
    error("Malformed varint")
  }

  class Writer {
    private val out = ByteArrayOutputStream()

    fun writeVarintField(fieldNumber: Int, value: Int) {
      writeVarintField(fieldNumber, value.toLong())
    }

    fun writeVarintField(fieldNumber: Int, value: Long) {
      val tag = ((fieldNumber shl 3) or WIRE_VARINT).toLong()
      out.write(encodeVarint(tag))
      out.write(encodeVarint(value))
    }

    fun writeBoolField(fieldNumber: Int, value: Boolean) {
      writeVarintField(fieldNumber, if (value) 1L else 0L)
    }

    fun writeBytesField(fieldNumber: Int, data: ByteArray) {
      val tag = ((fieldNumber shl 3) or WIRE_LENGTH_DELIMITED).toLong()
      out.write(encodeVarint(tag))
      out.write(encodeVarint(data.size.toLong()))
      out.write(data)
    }

    fun writeStringField(fieldNumber: Int, text: String) {
      writeBytesField(fieldNumber, text.toByteArray(StandardCharsets.UTF_8))
    }

    fun writeMessageField(fieldNumber: Int, block: Writer.() -> Unit) {
      val nested = Writer().apply(block).toByteArray()
      writeBytesField(fieldNumber, nested)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
  }
}
