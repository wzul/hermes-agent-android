package com.wanzul.hermesagent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * One palette per appearance. The values are the published light and dark values of the
 * reference theme; the composables that consume them are written fresh.
 */
data class Palette(
    val canvas: Color,
    val canvasWeak: Color,
    val codeBand: Color,
    val userBubble: Color,
    val surfaceStrong: Color,
    val text: Color,
    val bodyText: Color,
    val textWeak: Color,
    val textTertiary: Color,
    val border: Color,
    val accent: Color,
    val onAccent: Color,
    val positive: Color,
    val negative: Color
)

val DarkPalette = Palette(
    canvas = Color(0xFF121212),
    canvasWeak = Color(0xFF191919),
    codeBand = Color(0xFF1C1C1C),
    userBubble = Color(0xFF282727),
    surfaceStrong = Color(0xFF313030),
    text = Color(0xFFEDEDED),
    bodyText = Color(0xFFD9D9D9),
    textWeak = Color(0xFFA0A0A0),
    textTertiary = Color(0xFF686868),
    border = Color(0xFF4D4C4A),
    accent = Color(0xFFFAB283),
    onAccent = Color(0xFF121212),
    positive = Color(0xFF96E3A6),
    negative = Color(0xFFF0999B)
)

val LightPalette = Palette(
    canvas = Color(0xFFF8F8F8),
    canvasWeak = Color(0xFFEDEDED),
    codeBand = Color(0xFFEDEDED),
    userBubble = Color(0xFFE2E2E2),
    surfaceStrong = Color(0xFFD8D8D7),
    text = Color(0xFF171717),
    bodyText = Color(0xFF262626),
    textWeak = Color(0xFF6F6F6F),
    textTertiary = Color(0xFF9E9E9E),
    border = Color(0xFFC1C0C0),
    accent = Color(0xFF1C4DC2),
    onAccent = Color(0xFFF8F8F8),
    positive = Color(0xFF03823A),
    negative = Color(0xFFAA1D2A)
)

val LocalPalette = staticCompositionLocalOf { DarkPalette }

/** The palette in scope; readable only inside a composable. */
val ink: Palette
    @Composable get() = LocalPalette.current

private fun schemeFor(p: Palette, dark: Boolean) = if (dark) {
    darkColorScheme(
        primary = p.accent,
        onPrimary = p.onAccent,
        primaryContainer = p.surfaceStrong,
        onPrimaryContainer = p.text,
        background = p.canvas,
        onBackground = p.text,
        surface = p.canvas,
        onSurface = p.text,
        surfaceVariant = p.canvasWeak,
        onSurfaceVariant = p.textWeak,
        surfaceContainer = p.canvasWeak,
        surfaceContainerHigh = p.codeBand,
        secondaryContainer = p.userBubble,
        onSecondaryContainer = p.text,
        outline = p.border,
        outlineVariant = p.canvasWeak,
        error = p.negative
    )
} else {
    lightColorScheme(
        primary = p.accent,
        onPrimary = p.onAccent,
        primaryContainer = p.surfaceStrong,
        onPrimaryContainer = p.text,
        background = p.canvas,
        onBackground = p.text,
        surface = p.canvas,
        onSurface = p.text,
        surfaceVariant = p.canvasWeak,
        onSurfaceVariant = p.textWeak,
        surfaceContainer = p.canvasWeak,
        surfaceContainerHigh = p.codeBand,
        secondaryContainer = p.userBubble,
        onSecondaryContainer = p.text,
        outline = p.border,
        outlineVariant = p.canvasWeak,
        error = p.negative
    )
}

private val Mono = FontFamily.Monospace

private fun typographyFor(p: Palette) = Typography(
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        color = p.bodyText
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = p.bodyText
    ),
    labelSmall = TextStyle(
        fontFamily = Mono,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
        fontWeight = FontWeight.Medium,
        color = p.textTertiary
    )
)

/** Both appearances are real themes; the system setting decides. */
@Composable
fun HermesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val palette = if (darkTheme) DarkPalette else LightPalette
    CompositionLocalProvider(LocalPalette provides palette) {
        MaterialTheme(
            colorScheme = schemeFor(palette, darkTheme),
            typography = typographyFor(palette),
            content = content
        )
    }
}
