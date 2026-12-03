package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val SrDarkColorScheme = darkColorScheme(
    primary = NeonCyan,
    onPrimary = BackgroundVoid,
    primaryContainer = PillCyanBg,
    onPrimaryContainer = NeonCyan,
    secondary = NeonPink,
    onSecondary = TextPrimary,
    secondaryContainer = SurfaceElevated,
    onSecondaryContainer = TextPrimary,
    tertiary = NeonGreen,
    onTertiary = BackgroundVoid,
    tertiaryContainer = PillGreenBg,
    onTertiaryContainer = NeonGreen,
    error = NeonRed,
    onError = TextPrimary,
    errorContainer = PillRedBg,
    onErrorContainer = NeonRed,
    background = BackgroundVoid,
    onBackground = TextPrimary,
    surface = SurfaceConsole,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = BorderSubtle,
    outlineVariant = BorderSubtle
)

val SrShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun SrTermHostTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SrDarkColorScheme,
        typography = SrTypography,
        shapes = SrShapes,
        content = content
    )
}
