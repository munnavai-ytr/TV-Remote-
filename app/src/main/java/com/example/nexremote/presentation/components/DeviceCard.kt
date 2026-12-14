package com.example.nexremote.presentation.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.nexremote.domain.model.DeviceType
import com.example.nexremote.domain.model.ProtocolType
import com.example.nexremote.domain.model.TvDevice
import com.example.nexremote.presentation.theme.EmeraldOnline
import com.example.nexremote.presentation.theme.HairlineBorder
import com.example.nexremote.presentation.theme.NexMonoTextStyle
import com.example.nexremote.presentation.theme.NexSpacing

@Composable
fun DeviceCard(
  device: TvDevice,
  isConnected: Boolean,
  onPrimaryAction: () -> Unit,
  onPairClick: () -> Unit,
  onDetailsClick: (() -> Unit)? = null,
  onRenameClick: (() -> Unit)? = null,
  onForgetClick: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  var menuExpanded by remember { mutableStateOf(false) }

  val borderColor =
    if (isConnected) MaterialTheme.colorScheme.primary.copy(alpha = 0.7f) else HairlineBorder
  val containerColor =
    if (isConnected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
    else MaterialTheme.colorScheme.surface

  Surface(
    modifier = modifier.fillMaxWidth().testTag("device_card_${device.id}"),
    shape = MaterialTheme.shapes.medium,
    color = containerColor,
    border = BorderStroke(1.dp, borderColor),
  ) {
    Column(modifier = Modifier.padding(NexSpacing.lg)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
          shape = MaterialTheme.shapes.small,
          color =
            if (isConnected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant,
          border = BorderStroke(1.dp, borderColor),
          modifier = Modifier.size(44.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector =
                when (device.deviceType) {
                  DeviceType.ANDROID_TV_BOX -> Icons.Rounded.CastConnected
                  DeviceType.WALTON_TV_WITH_BOX -> Icons.Rounded.DesktopWindows
                  else -> Icons.Rounded.Tv
                },
              contentDescription = device.deviceType.displayName,
              tint =
                if (isConnected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        Spacer(modifier = Modifier.width(NexSpacing.md))

        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = device.name,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          Spacer(modifier = Modifier.height(2.dp))
          Text(
            text = "${device.brand.displayName} · ${device.deviceType.shortLabel}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        Box {
          IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier.testTag("device_more_button_${device.id}"),
          ) {
            Icon(
              imageVector = Icons.Rounded.MoreVert,
              contentDescription = "More options for ${device.name}",
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
            if (device.protocol != ProtocolType.ADB_NETWORK) {
              DropdownMenuItem(
                text = { Text("Pair / Authenticate") },
                onClick = {
                  menuExpanded = false
                  onPairClick()
                },
              )
            }
            if (onDetailsClick != null) {
              DropdownMenuItem(
                text = { Text("Device Details") },
                onClick = {
                  menuExpanded = false
                  onDetailsClick()
                },
              )
            }
            if (onRenameClick != null) {
              DropdownMenuItem(
                text = { Text("Rename") },
                onClick = {
                  menuExpanded = false
                  onRenameClick()
                },
              )
            }
            if (onForgetClick != null) {
              DropdownMenuItem(
                text = {
                  Text("Forget Device", color = MaterialTheme.colorScheme.error)
                },
                onClick = {
                  menuExpanded = false
                  onForgetClick()
                },
              )
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(NexSpacing.md))

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text =
              if (!device.ipAddress.isNullOrBlank()) {
                "${device.ipAddress}:${device.port}"
              } else {
                "No IP assigned"
              },
            style = NexMonoTextStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Spacer(modifier = Modifier.height(4.dp))
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            val isAdbDevice = device.protocol == ProtocolType.ADB_NETWORK
            val isReadyToConnect = device.isPaired || isConnected || isAdbDevice
            Surface(
              shape = CircleShape,
              color =
                when {
                  isConnected -> EmeraldOnline
                  device.isPaired || isAdbDevice -> MaterialTheme.colorScheme.primary
                  else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
              modifier = Modifier.size(7.dp),
              content = {},
            )
            Text(
              text =
                when {
                  isConnected -> "Connected"
                  isAdbDevice -> "ADB Wi-Fi · Ready"
                  device.isPaired -> "Paired · Ready"
                  else -> "Disconnected · Needs Pairing"
                },
              style = MaterialTheme.typography.labelMedium,
              color =
                if (isConnected) EmeraldOnline
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        if (device.isPaired || isConnected || device.protocol == ProtocolType.ADB_NETWORK) {
          FilledTonalButton(
            onClick = onPrimaryAction,
            modifier = Modifier.testTag("device_connect_button_${device.id}"),
            colors =
              ButtonDefaults.filledTonalButtonColors(
                containerColor =
                  if (isConnected) MaterialTheme.colorScheme.surfaceVariant
                  else MaterialTheme.colorScheme.primaryContainer,
                contentColor =
                  if (isConnected) MaterialTheme.colorScheme.onSurface
                  else MaterialTheme.colorScheme.onPrimaryContainer,
              ),
          ) {
            Text(if (isConnected) "Disconnect" else "Connect")
          }
        } else {
          OutlinedButton(
            onClick = onPairClick,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
            modifier = Modifier.testTag("device_pair_button_${device.id}"),
          ) {
            Text("Pair", color = MaterialTheme.colorScheme.primary)
          }
        }
      }
    }
  }
}
