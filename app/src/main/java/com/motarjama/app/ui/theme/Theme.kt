package com.motarjama.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val MotarjamaColorScheme = darkColorScheme(
    primary = Color(0xFF22D3EE),
    onPrimary = Color(0xFF042026),
    primaryContainer = Color(0xFF0E3A46),
    onPrimaryContainer = Color(0xFFCFFAFE),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF062030),
    background = Color(0xFF0B141A),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF111D26),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF182834),
    onSurfaceVariant = Color(0xFF9FB3C8),
    error = Color(0xFFF87171),
    onError = Color(0xFF2B0A0A),
    outline = Color(0xFF263B4B)
)

@Composable
fun MotarjamaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MotarjamaColorScheme,
        content = content
    )
}
