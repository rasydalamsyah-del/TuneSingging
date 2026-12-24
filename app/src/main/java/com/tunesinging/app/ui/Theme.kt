package com.tunesinging.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Colors = darkColorScheme(
    primary = Color(0xFFB388FF),
    onPrimary = Color(0xFF21005D),
    primaryContainer = Color(0xFF4F378B),
    onPrimaryContainer = Color(0xFFEADDFF),
    secondary = Color(0xFF80DEEA),
    onSecondary = Color(0xFF00363D),
    tertiary = Color(0xFFFF8A80),
    background = Color(0xFF121018),
    onBackground = Color(0xFFE6E1E5),
    surface = Color(0xFF1C1A23),
    onSurface = Color(0xFFE6E1E5),
    surfaceVariant = Color(0xFF2B2833),
    onSurfaceVariant = Color(0xFFCAC4D0),
    error = Color(0xFFFFB4AB)
)

@Composable
fun TuneTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
