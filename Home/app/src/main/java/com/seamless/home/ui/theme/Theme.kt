package com.seamless.home.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// A dock should look the same at night and in daylight, so: one fixed dark palette,
// no dynamic (wallpaper) colors.
val Background = Color(0xFF0E1116)
val Surface = Color(0xFF171C24)
val SurfaceHigh = Color(0xFF202734)
val Accent = Color(0xFF7AA2F7)
val Warm = Color(0xFFFFB86B)
val TextPrimary = Color(0xFFE6EAF0)
val TextMuted = Color(0xFF8B95A5)
val Ok = Color(0xFF5FD39A)
val Bad = Color(0xFFFF7A7A)

private val DockColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF0B1220),
    secondary = Warm,
    background = Background,
    onBackground = TextPrimary,
    surface = Surface,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceHigh,
    onSurfaceVariant = TextMuted,
    secondaryContainer = SurfaceHigh,
    onSecondaryContainer = TextPrimary,
    error = Bad,
)

@Composable
fun HomeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DockColors,
        typography = Typography,
        content = content,
    )
}
