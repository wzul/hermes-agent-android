package com.wanzul.hermesagent.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Tokens for the dark theme, taken as values from the reference app's published palette
 * (canvas/weak/code-band/user-bubble/border/accent). Values are facts; the composables in
 * this package are written fresh against them.
 */
object Ink {
    val canvas = Color(0xFF121212)
    val canvasWeak = Color(0xFF191919)
    val codeBand = Color(0xFF1C1C1C)
    val userBubble = Color(0xFF282727)
    val surfaceStrong = Color(0xFF313030)
    val text = Color(0xFFEDEDED)
    val bodyText = Color(0xFFD9D9D9)
    val textWeak = Color(0xFFA0A0A0)
    val textTertiary = Color(0xFF686868)
    val border = Color(0xFF4D4C4A)
    val accent = Color(0xFFFAB283)
    val onAccent = Color(0xFF121212)
    val positive = Color(0xFF96E3A6)
    val negative = Color(0xFFF0999B)
}

private val DarkScheme = darkColorScheme(
    primary = Ink.accent,
    onPrimary = Ink.onAccent,
    primaryContainer = Ink.surfaceStrong,
    onPrimaryContainer = Ink.text,
    background = Ink.canvas,
    onBackground = Ink.text,
    surface = Ink.canvas,
    onSurface = Ink.text,
    surfaceVariant = Ink.canvasWeak,
    onSurfaceVariant = Ink.textWeak,
    surfaceContainer = Ink.canvasWeak,
    surfaceContainerHigh = Ink.codeBand,
    secondaryContainer = Ink.userBubble,
    onSecondaryContainer = Ink.text,
    outline = Ink.border,
    outlineVariant = Ink.canvasWeak,
    error = Ink.negative
)

private val Mono = FontFamily.Monospace

private val HermesTypography = Typography(
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        color = Ink.bodyText
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = Ink.bodyText
    ),
    labelSmall = TextStyle(
        fontFamily = Mono,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp,
        fontWeight = FontWeight.Medium,
        color = Ink.textTertiary
    )
)

@Composable
fun HermesTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        typography = HermesTypography,
        content = content
    )
}
