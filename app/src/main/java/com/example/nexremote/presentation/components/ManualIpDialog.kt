package com.example.nexremote.presentation.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.nexremote.core.common.NetworkInputValidator
import com.example.nexremote.core.network.LanConnectivityState
import com.example.nexremote.core.network.NetworkMonitor
import com.example.nexremote.domain.model.DeviceBrand
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.presentation.theme.AmberSignal
import com.example.nexremote.presentation.theme.CoralDanger
import com.example.nexremote.presentation.theme.EmeraldOnline
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing
import kotlinx.coroutines.launch

enum class ManualTargetMode(val label: String, val mappedType: DeviceType?, val defaultPort: Int = 6466) {
  AUTO_DETECT("Auto Detect", null, 6466),
  ANDROID_TV("Android TV", DeviceType.ANDROID_TV, 6466),
  GOOGLE_TV("Google TV", DeviceType.GOOGLE_TV, 6466),
  ANDROID_TV_BOX("TV Box", DeviceType.ANDROID_TV_BOX, 6466),
  ADB_WIFI("ADB (Wi-Fi)", DeviceType.ANDROID_TV_BOX, 5555),
  SAMSUNG_TV("Samsung", DeviceType.SAMSUNG_SMART_TV, 8002),
  WALTON_BOX("Walton + Box", DeviceType.WALTON_TV_WITH_BOX, 6466),
}

data class ManualVerificationOutcome(
  val isCompatible: Boolean,
  val resolvedHost: String,
  val resolvedName: String,
  val resolvedPort: Int,
  val resolvedBrand: DeviceBrand,
  val resolvedType: DeviceType,
  val resolvedProtocol: ProtocolType,
  val detectedProtocolSummary: String,
  val plainExplanation: String,
  val suggestedFix: String? = null,
  val errorMessage: String? = null,
  val rawExceptionInfo: String? = null,
)

@Composable
fun ManualIpDialog(
  onDismiss: () -> Unit,
  onConfirm: (name: String, host: String, port: Int, brand: DeviceBrand, type: DeviceType) -> Unit,
  onVerifyProtocol: (suspend (host: String, port: Int, type: DeviceType) -> String?)? = null,
  onVerifySmart: (
    suspend (host: String, name: String?, mode: ManualTargetMode, portOverride: Int?) -> ManualVerificationOutcome
  )? = null,
  onOpenDiagnostics: ((host: String, name: String?) -> Unit)? = null,
  lanState: LanConnectivityState? = null,
  onConfirmOutcome: ((ManualVerificationOutcome) -> Unit)? = null,
  onOpenDiagnosticsWithMode: ((host: String, name: String?, protocol: ProtocolType?, port: Int?) -> Unit)? = null,
) {
  var name by remember { mutableStateOf("") }
  var ipHost by remember { mutableStateOf("") }
  var selectedMode by remember { mutableStateOf(ManualTargetMode.AUTO_DETECT) }
  var showAdvanced by remember { mutableStateOf(false) }
  var optionalPortText by remember { mutableStateOf("") }
  var errorText by remember { mutableStateOf<String?>(null) }
  var verificationOutcome by remember { mutableStateOf<ManualVerificationOutcome?>(null) }
  var isProbing by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()

  val phoneSubnetMismatchWarning =
    remember(ipHost, lanState?.localIpv4Address, lanState?.subnetPrefixLength) {
      val host = ipHost.trim()
      val phoneIp = lanState?.localIpv4Address
      if (phoneIp != null && NetworkInputValidator.isValidHost(host)) {
        val phoneInt = NetworkMonitor.ipv4ToInt(phoneIp)
        val targetInt = NetworkMonitor.ipv4ToInt(host)
        if (phoneInt != null && targetInt != null) {
          val prefix = (lanState.subnetPrefixLength ?: 24).coerceIn(8, 30)
          val mask = (-1L shl (32 - prefix)).toInt()
          if ((phoneInt and mask) != (targetInt and mask)) {
            "Subnet notice: your phone is on ${lanState.subnetCidr ?: phoneIp}, which differs from $host."
          } else {
            null
          }
        } else null
      } else null
    }

  fun resolveDefaultLegacyTypeAndPort(mode: ManualTargetMode, portText: String): Pair<DeviceType, Int> {
    val parsedPort = portText.trim().toIntOrNull()
    val fallbackType = mode.mappedType ?: DeviceType.ANDROID_TV
    val fallbackPort =
      parsedPort
        ?: mode.defaultPort
    return fallbackType to fallbackPort
  }

  fun triggerVerification() {
    val host = ipHost.trim()
    if (!NetworkInputValidator.isValidHost(host)) {
      errorText = "Enter a valid local IPv4 address or hostname."
      verificationOutcome = null
      return
    }
    if (optionalPortText.isNotBlank() && !NetworkInputValidator.isValidPort(optionalPortText)) {
      errorText = "Port must be between 1 and 65535."
      verificationOutcome = null
      return
    }

    val portOverride = optionalPortText.trim().toIntOrNull()
    val (fallbackType, legacyPort) = resolveDefaultLegacyTypeAndPort(selectedMode, optionalPortText)
    val resolvedBrand = brandForType(fallbackType)
    val resolvedName = name.trim().ifBlank { "${selectedMode.label} ($host)" }

    if (onVerifySmart != null) {
      scope.launch {
        isProbing = true
        errorText = null
        verificationOutcome = null
        val outcome = onVerifySmart(host, name.trim().ifBlank { null }, selectedMode, portOverride)
        isProbing = false
        verificationOutcome = outcome
        if (!outcome.isCompatible) {
          errorText = outcome.errorMessage ?: outcome.plainExplanation
        }
      }
    } else if (onVerifyProtocol != null) {
      scope.launch {
        isProbing = true
        errorText = null
        verificationOutcome = null
        val failureReason = onVerifyProtocol(host, legacyPort, fallbackType)
        isProbing = false
        if (failureReason != null) {
          errorText = failureReason
        } else {
          onConfirm(resolvedName, host, legacyPort, resolvedBrand, fallbackType)
        }
      }
    } else {
      onConfirm(resolvedName, host, legacyPort, resolvedBrand, fallbackType)
    }
  }

  AlertDialog(
    onDismissRequest = { if (!isProbing) onDismiss() },
    title = {
      Text(
        text = "Connect by IP Address",
        style = MaterialTheme.typography.titleLarge,
      )
    },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(NexSpacing.md),
      ) {
        if (lanState != null) {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text =
                "Phone: ${lanState.localIpv4Address ?: "No Wi-Fi IP"} · Subnet: ${lanState.subnetCidr ?: "Unavailable"}",
              style = NexMonoTextStyle,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            )
          }
        }

        Text(
          text = "Device / Protocol Mode",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
          modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(NexSpacing.sm),
        ) {
          ManualTargetMode.entries.forEach { mode ->
            FilterChip(
              selected = selectedMode == mode,
              enabled = !isProbing,
              onClick = {
                selectedMode = mode
                errorText = null
                verificationOutcome = null
              },
              label = { Text(mode.label) },
              modifier = Modifier.testTag("manual_mode_${mode.name.lowercase()}"),
            )
          }
        }

        OutlinedTextField(
          value = ipHost,
          onValueChange = {
            ipHost = it
            errorText = null
            verificationOutcome = null
          },
          enabled = !isProbing,
          label = { Text("TV or Box IP Address (Required)") },
          placeholder = { Text("192.168.1.50") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
          modifier = Modifier.fillMaxWidth().testTag("manual_ip_input"),
        )

        if (!errorText.isNullOrBlank()) {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
            border = BorderStroke(1.dp, CoralDanger.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
               Text(
                text = errorText!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("manual_ip_error_text"),
              )
              verificationOutcome?.rawExceptionInfo?.let { raw ->
                Text(
                  text = raw,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f),
                  modifier = Modifier.testTag("manual_ip_raw_error_text"),
                )
              }
              verificationOutcome?.suggestedFix?.let { fix ->
                Text(
                  text = fix,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                TextButton(
                  onClick = { triggerVerification() },
                  modifier = Modifier.testTag("manual_ip_retry_button"),
                ) {
                  Text("Retry")
                }
                TextButton(
                  onClick = {
                    errorText = null
                    verificationOutcome = null
                  },
                  modifier = Modifier.testTag("manual_ip_clear_error_button"),
                ) {
                  Text("Clear Error")
                }
              }
              if ((onOpenDiagnostics != null || onOpenDiagnosticsWithMode != null) && ipHost.isNotBlank()) {
                OutlinedButton(
                  onClick = {
                    val hostTrimmed = ipHost.trim()
                    val nameTrimmed = name.trim().ifBlank { null }
                    if (onOpenDiagnosticsWithMode != null) {
                      val isAdbMode =
                        selectedMode == ManualTargetMode.ADB_WIFI ||
                          optionalPortText.trim().toIntOrNull() == 5555 ||
                          verificationOutcome?.resolvedProtocol == ProtocolType.ADB_NETWORK
                      val proto =
                        if (isAdbMode) ProtocolType.ADB_NETWORK
                        else verificationOutcome?.resolvedProtocol
                      val port = optionalPortText.trim().toIntOrNull() ?: verificationOutcome?.resolvedPort
                      onOpenDiagnosticsWithMode(hostTrimmed, nameTrimmed, proto, port)
                    } else {
                      onOpenDiagnostics?.invoke(hostTrimmed, nameTrimmed)
                    }
                  },
                  border = BorderStroke(1.dp, HairlineBorder),
                  modifier = Modifier.fillMaxWidth().testTag("manual_ip_diagnostics_button"),
                ) {
                  Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("Developer Diagnostics")
                }
              }
            }
          }
        }

        verificationOutcome?.takeIf { it.isCompatible }?.let { ok ->
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
            border = BorderStroke(1.dp, EmeraldOnline.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth().testTag("manual_ip_verified_card"),
          ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = EmeraldOnline, modifier = Modifier.size(18.dp))
                Text(
                  text = "Compatible Protocol Verified",
                  style = MaterialTheme.typography.labelLarge,
                  color = EmeraldOnline,
                )
              }
              Text(
                text = ok.plainExplanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = "Protocol: ${ok.resolvedProtocol.displayName} · Port ${ok.resolvedPort}",
                style = NexMonoTextStyle,
                color = MaterialTheme.colorScheme.primary,
              )
              Button(
                onClick = {
                  if (onConfirmOutcome != null) {
                    onConfirmOutcome(ok)
                  } else {
                    onConfirm(
                      ok.resolvedName,
                      ok.resolvedHost,
                      ok.resolvedPort,
                      ok.resolvedBrand,
                      ok.resolvedType,
                    )
                  }
                },
                modifier = Modifier.fillMaxWidth().testTag("manual_ip_connect_verified_button"),
              ) {
                Text(if (ok.resolvedProtocol == ProtocolType.ADB_NETWORK || ok.resolvedPort == 5555) "Save & Connect" else "Save & Pair")
              }
            }
          }
        }

        OutlinedTextField(
          value = name,
          onValueChange = { name = it },
          enabled = !isProbing,
          label = { Text("Device Name (Optional)") },
          placeholder = { Text("Living Room TV") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth().testTag("manual_name_input"),
        )

        if (phoneSubnetMismatchWarning != null) {
          Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.tertiaryContainer,
            border = BorderStroke(1.dp, AmberSignal.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Row(
              modifier = Modifier.padding(10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = AmberSignal,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = phoneSubnetMismatchWarning,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }

        Row(
          modifier =
            Modifier
              .fillMaxWidth()
              .clickable(enabled = !isProbing) { showAdvanced = !showAdvanced }
              .padding(vertical = 4.dp)
              .testTag("manual_advanced_toggle"),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "Advanced Settings (Optional Port Override)",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
          )
          Icon(
            imageVector = if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = if (showAdvanced) "Collapse Advanced Settings" else "Expand Advanced Settings",
            tint = MaterialTheme.colorScheme.primary,
          )
        }

        AnimatedVisibility(visible = showAdvanced) {
          OutlinedTextField(
            value = optionalPortText,
            onValueChange = {
              optionalPortText = it
              errorText = null
              verificationOutcome = null
            },
            enabled = !isProbing,
            label = { Text("Port Override (Leave blank for Auto Detect)") },
            placeholder = { Text("6466 / 6467 / 8002") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth().testTag("manual_port_input"),
          )
        }

        if (selectedMode == ManualTargetMode.WALTON_BOX) {
          Text(
            text =
              "Walton Setup: Enter the IP address of the external Android TV Box connected to your Walton TV.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
          )
        }

        if (isProbing) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.testTag("manual_ip_probing_row"),
          ) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(modifier = Modifier.width(NexSpacing.sm))
            Text(
              text =
                when (selectedMode) {
                  ManualTargetMode.AUTO_DETECT ->
                    "Auto-detecting Android TV Remote v2 (6467/6466) & Samsung Tizen..."
                  ManualTargetMode.ADB_WIFI ->
                    "Verifying ADB (Wi-Fi) on port 5555 — tap Allow on TV if prompted..."
                  ManualTargetMode.SAMSUNG_TV -> "Verifying Samsung Tizen Smart TV (/api/v2/)..."
                  else -> "Verifying Android TV Remote Protocol v2 (6467/6466)..."
                },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    },
    confirmButton = {
      if (verificationOutcome?.isCompatible == true) {
        val ok = verificationOutcome!!
        val isAdb = ok.resolvedProtocol == ProtocolType.ADB_NETWORK || ok.resolvedPort == 5555
        TextButton(
          enabled = !isProbing,
          onClick = {
            if (onConfirmOutcome != null) {
              onConfirmOutcome(ok)
            } else {
              onConfirm(ok.resolvedName, ok.resolvedHost, ok.resolvedPort, ok.resolvedBrand, ok.resolvedType)
            }
          },
          modifier = Modifier.testTag("manual_ip_save_button"),
        ) {
          Text(if (isAdb) "Save & Connect" else "Save & Continue")
        }
      } else {
        TextButton(
          enabled = !isProbing,
          modifier = Modifier.testTag("manual_ip_save_button"),
          onClick = { triggerVerification() },
        ) {
          Text(
            if (onVerifySmart != null || onVerifyProtocol != null) "Verify Device" else "Add & Save"
          )
        }
      }
    },
    dismissButton = {
      TextButton(enabled = !isProbing, onClick = onDismiss) {
        Text("Cancel")
      }
    },
  )
}

private fun brandForType(type: DeviceType): DeviceBrand =
  when (type) {
    DeviceType.ANDROID_TV -> DeviceBrand.ANDROID_TV
    DeviceType.GOOGLE_TV -> DeviceBrand.GOOGLE_TV
    DeviceType.ANDROID_TV_BOX -> DeviceBrand.ANDROID_BOX
    DeviceType.SAMSUNG_SMART_TV -> DeviceBrand.SAMSUNG
    DeviceType.WALTON_TV_WITH_BOX -> DeviceBrand.WALTON
  }
