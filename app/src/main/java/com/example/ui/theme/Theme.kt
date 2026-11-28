package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val ZeroBiasDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = ObsidianBackground,
    primaryContainer = DeepCyanContainer,
    onPrimaryContainer = ElectricCyan,
    secondary = SignalEmerald,
    onSecondary = ObsidianBackground,
    secondaryContainer = DeepEmeraldContainer,
    onSecondaryContainer = SignalEmerald,
    tertiary = SniperAmber,
    onTertiary = ObsidianBackground,
    tertiaryContainer = DeepAmberContainer,
    onTertiaryContainer = SniperAmber,
    error = AlertCrimson,
    onError = CrispWhiteText,
    errorContainer = DeepCrimsonContainer,
    onErrorContainer = AlertCrimson,
    background = ObsidianBackground,
    onBackground = CrispWhiteText,
    surface = CarbonSurface,
    onSurface = CrispWhiteText,
    surfaceVariant = SlateCardSurface,
    onSurfaceVariant = MutedSteelText,
    surfaceContainerHigh = ElevatedNavySurface,
    outline = SubtleBorderStroke,
    outlineVariant = DimTelemetryText
)

val ZeroBiasShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun ZeroBiasTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = ZeroBiasDarkColorScheme,
        typography = Typography,
        shapes = ZeroBiasShapes,
        content = content
    )
}
