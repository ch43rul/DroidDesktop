package com.droiddesktop.launcher.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp

object GlassPalette {
    val DeepObsidian = Color(0xFF070C17)
    val GlassSurface = Color(0x380D1B2E)
    val GlassSurfaceElevated = Color(0x5212263F)
    val GlassBorderHighlight = Color(0x99DDF4FF)
    val GlassBorderSubtle = Color(0x38A7DCFF)
    val PrismCyan = Color(0xFF72E8FF)
    val PrismBlue = Color(0xFF7AA7FF)
    val PrismViolet = Color(0xFFA78BFA)
    val PrismEmerald = Color(0xFF5CF2B8)
    val PrismAmber = Color(0xFFFFCA6B)
    val PrismRose = Color(0xFFFF6B8A)
    val TextPrimary = Color(0xFFF3F8FF)
    val TextSecondary = Color(0xC2CFE3F5)
    val TextMuted = Color(0x88A7C0D8)
    val TextShadow = Shadow(
        color = Color(0x9902060D),
        offset = Offset(0f, 1.5f),
        blurRadius = 4f
    )
}

private val DroidDesktopColorScheme = darkColorScheme(
    primary = GlassPalette.PrismCyan,
    secondary = GlassPalette.PrismBlue,
    tertiary = GlassPalette.PrismViolet,
    background = GlassPalette.DeepObsidian,
    surface = GlassPalette.GlassSurface,
    surfaceVariant = GlassPalette.GlassSurfaceElevated,
    onPrimary = Color(0xFF04131E),
    onSecondary = Color(0xFF041020),
    onBackground = GlassPalette.TextPrimary,
    onSurface = GlassPalette.TextPrimary,
    onSurfaceVariant = GlassPalette.TextSecondary,
    error = GlassPalette.PrismRose
)

private val DroidDesktopTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        letterSpacing = (-0.2).sp,
        color = GlassPalette.TextPrimary,
        shadow = GlassPalette.TextShadow
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        color = GlassPalette.TextPrimary,
        shadow = GlassPalette.TextShadow
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        color = GlassPalette.TextPrimary,
        shadow = GlassPalette.TextShadow
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        letterSpacing = 0.2.sp,
        color = GlassPalette.TextSecondary,
        shadow = GlassPalette.TextShadow
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        letterSpacing = 0.3.sp,
        color = GlassPalette.TextMuted,
        shadow = GlassPalette.TextShadow
    )
)

@Composable
fun DroidDesktopTheme(
    uiScale: Float = 1f,
    content: @Composable () -> Unit
) {
    val baseDensity = LocalDensity.current
    val clampedScale = uiScale.coerceIn(0.50f, 3.20f)
    val scaledDensity = remember(baseDensity.density, baseDensity.fontScale, clampedScale) {
        Density(
            density = baseDensity.density * clampedScale,
            fontScale = baseDensity.fontScale
        )
    }
    CompositionLocalProvider(LocalDensity provides scaledDensity) {
        MaterialTheme(
            colorScheme = DroidDesktopColorScheme,
            typography = DroidDesktopTypography,
            content = content
        )
    }
}
