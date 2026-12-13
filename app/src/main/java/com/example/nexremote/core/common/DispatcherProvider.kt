package com.example.nexremote.core.common

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

interface DispatcherProvider {
  val main: CoroutineDispatcher
  val io: CoroutineDispatcher
  val default: CoroutineDispatcher
}

class DefaultDispatcherProvider : DispatcherProvider {
  override val main: CoroutineDispatcher = Dispatchers.Main
  override val io: CoroutineDispatcher = Dispatchers.IO
  override val default: CoroutineDispatcher = Dispatchers.Default
}

object NetworkInputValidator {
  private val ipv4Regex =
    Regex(
      "^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$"
    )
  private val hostnameRegex =
    Regex("^[a-zA-Z0-9]([a-zA-Z0-9\\-]{0,61}[a-zA-Z0-9])?(\\.[a-zA-Z0-9]([a-zA-Z0-9\\-]{0,61}[a-zA-Z0-9])?)*$")

  fun isValidHost(host: String): Boolean {
    val trimmed = host.trim()
    if (trimmed.isEmpty()) return false
    if (ipv4Regex.matches(trimmed)) return true
    val parts = trimmed.split('.')
    if (parts.all { it.all(Char::isDigit) }) return false
    return hostnameRegex.matches(trimmed)
  }

  fun isValidPort(portText: String): Boolean {
    val port = portText.trim().toIntOrNull() ?: return false
    return port in 1..65535
  }
}
