package com.polemarxos.movieroom.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Cinema colours from the icon: dark room, red screen, blue couch. */
object C {
    val Bg = Color(0xFF0B0E14)
    val Surface = Color(0xFF141821)
    val Surface2 = Color(0xFF1B2030)
    val Border = Color(0xFF2A3142)
    val Red = Color(0xFFEF4444)
    val RedDark = Color(0xFFB91C1C)
    val Blue = Color(0xFF3B82F6)
    val BlueSoft = Color(0xFF60A5FA)
    val Green = Color(0xFF22C55E)
    val Amber = Color(0xFFF59E0B)
    val Text = Color(0xFFF1F5F9)
    val Muted = Color(0xFF94A3B8)
    val Faint = Color(0xFF64748B)
}

private val scheme = darkColorScheme(
    primary = C.Red,
    onPrimary = Color.White,
    primaryContainer = C.RedDark,
    onPrimaryContainer = Color.White,
    secondary = C.Blue,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF1E3A8A),
    onSecondaryContainer = Color(0xFFDBEAFE),
    tertiary = C.BlueSoft,
    background = C.Bg,
    onBackground = C.Text,
    surface = C.Bg,
    onSurface = C.Text,
    surfaceVariant = C.Surface2,
    onSurfaceVariant = C.Muted,
    surfaceContainerLowest = C.Bg,
    surfaceContainerLow = C.Surface,
    surfaceContainer = C.Surface,
    surfaceContainerHigh = C.Surface2,
    surfaceContainerHighest = Color(0xFF232A3B),
    outline = C.Border,
    outlineVariant = Color(0xFF222838),
    error = Color(0xFFF87171),
)

@Composable
fun MovieRoomTheme(content: @Composable () -> Unit) {
    val base = Typography()
    MaterialTheme(
        colorScheme = scheme,
        typography = base.copy(
            titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        ),
    ) {
        // text outside a Surface would otherwise default to black
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides C.Text, content = content)
    }
}
