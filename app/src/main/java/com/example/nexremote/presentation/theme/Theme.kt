package com.example.nexremote.presentation.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

object NexSpacing {
  val xs = 4.dp
  val sm = 8.dp
  val md = 12.dp
  val lg = 16.dp
  val xl = 24.dp
  val xxl = 32.dp
}

val NexRemoteShapes =
  Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
  )

private val NexRemoteDarkColorScheme =
  darkColorScheme(
    primary = ElectricTeal,
    onPrimary = ObsidianBg,
    primaryContainer = TealContainer,
    onPrimaryContainer = TealOnContainer,
    secondary = SlateSecondary,
    onSecondary = ObsidianBg,
    secondaryContainer = GraphiteElevated,
    onSecondaryContainer = AlabasterText,
    tertiary = AmberSignal,
    onTertiary = ObsidianBg,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = AlabasterText,
    background = ObsidianBg,
    onBackground = AlabasterText,
    surface = GraphiteSurface,
    onSurface = AlabasterText,
    surfaceVariant = GraphiteElevated,
    onSurfaceVariant = SlateSecondary,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = GraphiteSurface,
    surfaceContainer = GraphiteElevated,
    surfaceContainerHigh = GraphitePressed,
    outline = HairlineBorder,
    outlineVariant = HairlineSubtle,
    error = CoralDanger,
    onError = ObsidianBg,
    errorContainer = CoralContainer,
    onErrorContainer = AlabasterText,
  )

@Composable
fun NexRemoteTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = NexRemoteDarkColorScheme,
    typography = NexRemoteTypography,
    shapes = NexRemoteShapes,
    content = content,
  )
}
