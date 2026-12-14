package org.privatenav.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

val LocalPnPalette = staticCompositionLocalOf { PnColors.Day }

private fun scheme(p: PnPalette) = if (p.dark) {
    darkColorScheme(
        primary = p.guide, onPrimary = p.onGuide,
        secondary = p.guide, onSecondary = p.onGuide,
        background = p.surface, onBackground = p.onSurface,
        surface = p.surface, onSurface = p.onSurface,
        surfaceVariant = p.surface2, onSurfaceVariant = p.onSurface2,
        surfaceContainer = p.surface2, surfaceContainerHigh = p.surface3,
        outline = p.outline, outlineVariant = p.outline,
        error = p.danger,
    )
} else {
    lightColorScheme(
        primary = p.guide, onPrimary = p.onGuide,
        secondary = p.guide, onSecondary = p.onGuide,
        background = p.surface, onBackground = p.onSurface,
        surface = p.surface, onSurface = p.onSurface,
        surfaceVariant = p.surface2, onSurfaceVariant = p.onSurface2,
        surfaceContainer = p.surface2, surfaceContainerHigh = p.surface3,
        outline = p.outline, outlineVariant = p.outline,
        error = p.danger,
    )
}

private val typography = Typography(
    headlineMedium = PnType.head,
    titleLarge = PnType.title,
    titleMedium = PnType.driveM,
    bodyLarge = PnType.body,
    bodyMedium = PnType.body,
    labelLarge = PnType.label,
    labelMedium = PnType.label,
)

@Composable
fun PrivateNavTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = if (dark) PnColors.Night else PnColors.Day
    CompositionLocalProvider(LocalPnPalette provides palette) {
        MaterialTheme(colorScheme = scheme(palette), typography = typography, content = content)
    }
}
