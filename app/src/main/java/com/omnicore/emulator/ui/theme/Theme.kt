package com.omnicore.emulator.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omnicore.emulator.model.ConsoleSystem

/**
 * Material 3 Expressive identity on a pure-black AMOLED base (Alpha 10).
 * Surfaces stay opaque and single-pass for scroll performance on modest
 * GPUs; expression comes from shape, type weight and per-system accents
 * instead of gradients or translucency.
 */
val OmniBlack = Color(0xFF000000)
val OmniSurface = Color(0xFF101018)
val OmniSurfaceHigh = Color(0xFF1A1A26)
val OmniSurfaceHighest = Color(0xFF242433)
val OmniTextSoft = Color(0xFFB9BCCF)
val OmniTextFaint = Color(0xFF83869C)
val OmniAccent = Color(0xFFB39DFF)
val OmniAccent2 = Color(0xFF7FE3FF)
val OmniGold = Color(0xFFFFD85A)

/** One recognizable accent per system, used across hub and settings. */
fun systemAccent(system: ConsoleSystem): Color = when (system) {
    ConsoleSystem.PLAYSTATION_1 -> Color(0xFF9DB4FF)
    ConsoleSystem.NINTENDO_64 -> Color(0xFFFF8A7A)
    ConsoleSystem.PLAYSTATION_2 -> Color(0xFF7FE3FF)
    ConsoleSystem.PSP -> Color(0xFFB39DFF)
    else -> OmniAccent
}

private val OmniAmoled = darkColorScheme(
    primary = OmniAccent,
    onPrimary = Color(0xFF241447),
    primaryContainer = Color(0xFF3A2A6E),
    onPrimaryContainer = Color(0xFFF1ECFF),
    secondary = OmniAccent2,
    onSecondary = Color(0xFF002631),
    secondaryContainer = Color(0xFF123D4B),
    onSecondaryContainer = Color(0xFFD9F6FF),
    tertiary = OmniGold,
    onTertiary = Color(0xFF352B00),
    tertiaryContainer = Color(0xFF4A3A00),
    onTertiaryContainer = Color(0xFFFFF0C2),
    background = OmniBlack,
    onBackground = Color(0xFFF5F2FF),
    surface = OmniSurface,
    onSurface = Color(0xFFF5F2FF),
    surfaceVariant = OmniSurfaceHigh,
    onSurfaceVariant = OmniTextSoft,
    surfaceContainerLowest = OmniBlack,
    surfaceContainerLow = Color(0xFF0B0B12),
    surfaceContainer = OmniSurface,
    surfaceContainerHigh = OmniSurfaceHigh,
    surfaceContainerHighest = OmniSurfaceHighest,
    outline = Color(0xFF5B5E75),
    outlineVariant = Color(0xFF2C2C3D),
    error = Color(0xFFFF8FA3),
    onError = Color(0xFF4A0010)
)

/** Expressive shape scale: generous, friendly corners everywhere. */
private val OmniShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp)
)

private val OmniTypography = Typography(
    displaySmall = TextStyle(fontSize = 36.sp, lineHeight = 40.sp, fontWeight = FontWeight.Black),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Black),
    headlineSmall = TextStyle(fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Black),
    titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 25.sp, fontWeight = FontWeight.ExtraBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold)
)

@Composable
fun OmniCoreTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OmniAmoled,
        shapes = OmniShapes,
        typography = OmniTypography,
        content = content
    )
}
