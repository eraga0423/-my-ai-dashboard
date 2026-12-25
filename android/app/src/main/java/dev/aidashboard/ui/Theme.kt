package dev.aidashboard.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Color(0xFF7DB0FF),
    onPrimary = Color(0xFF06224D),
    secondaryContainer = Color(0xFF1E3A6B),
    onSecondaryContainer = Color(0xFFDCE8FF),
    background = Color(0xFF0F172A),
    onBackground = Color(0xFFE2E8F0),
    surface = Color(0xFF0F172A),
    onSurface = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFFA3B1C6),
    surfaceContainer = Color(0xFF1E293B),
    // Фон диалогов: карточки на нём должны выделяться.
    surfaceContainerHigh = Color(0xFF172033),
    surfaceContainerHighest = Color(0xFF1E293B),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFF334155),
)

private val Light = lightColorScheme(
    primary = Color(0xFF1D4ED8),
    onPrimary = Color.White,
    secondaryContainer = Color(0xFFDCE8FF),
    onSecondaryContainer = Color(0xFF0B2A6B),
    background = Color(0xFFF5F7FB),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF5F7FB),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF5F7FB),
    surfaceContainerHighest = Color.White,
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFFD5DCE6),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

@Composable
fun Tone.color(): Color {
    val dark = isSystemInDarkTheme()
    return when (this) {
        Tone.Blue -> if (dark) Color(0xFF7DB0FF) else Color(0xFF1D4ED8)
        Tone.Gray -> if (dark) Color(0xFFA3B1C6) else Color(0xFF475569)
        Tone.Amber -> if (dark) Color(0xFFFBBF24) else Color(0xFF92400E)
        Tone.Green -> if (dark) Color(0xFF4ADE80) else Color(0xFF166534)
        Tone.Red -> if (dark) Color(0xFFFCA5A5) else Color(0xFFB91C1C)
    }
}
