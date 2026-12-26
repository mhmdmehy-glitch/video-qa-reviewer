package com.videoqa.reviewer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF10B981),
    secondary = Color(0xFF38BDF8),
    background = Color(0xFF080C12),
    surface = Color(0xFF111824),
    surfaceVariant = Color(0xFF172131),
    error = Color(0xFFEF4444),
    onPrimary = Color(0xFF052218),
    onBackground = Color(0xFFF1F5F9),
    onSurface = Color(0xFFF1F5F9)
)

@Composable
fun VideoQATheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkScheme, content = content)
}
