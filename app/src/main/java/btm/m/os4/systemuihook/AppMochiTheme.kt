// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import ui.feice.mochi.theme.MochiColorScheme
import ui.feice.mochi.theme.MochiTheme

@Composable
internal fun AppMochiTheme(content: @Composable () -> Unit) {
    // Mochi 0.3.0's generated defaults call a MaterialKolor 4.x constructor.
    val appColors = MiuixTheme.colorScheme
    val colors = remember(appColors) { appColors.toMochiColors() }
    MochiTheme(colors = colors, systemBarAppearance = false, content = content)
}

private fun Colors.toMochiColors(): MochiColorScheme = MochiColorScheme(
    isDark = surface.luminance() < 0.5f,
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    inversePrimary = primaryVariant,
    secondary = secondary,
    onSecondary = onSecondary,
    secondaryContainer = lerp(surface, onSurface.copy(alpha = 1f), if (surface.luminance() < .5f) .19f else .11f),
    onSecondaryContainer = onSurface.copy(alpha = 1f),
    tertiary = tertiaryContainer,
    onTertiary = onTertiaryContainer,
    tertiaryContainer = tertiaryContainer,
    onTertiaryContainer = onTertiaryContainer,
    background = background,
    onBackground = onBackground,
    surface = surface,
    onSurface = onSurface,
    surfaceVariant = surfaceVariant,
    onSurfaceVariant = onSurfaceVariantSummary,
    surfaceTint = primary,
    inverseSurface = onSurface,
    inverseOnSurface = surface,
    error = error,
    onError = onError,
    errorContainer = errorContainer,
    onErrorContainer = onErrorContainer,
    outline = outline,
    outlineVariant = dividerLine,
    scrim = Color.Black,
    shadow = Color.Black,
    surfaceBright = surface,
    surfaceDim = background,
    surfaceContainerLowest = background,
    surfaceContainerLow = surface,
    surfaceContainer = surfaceContainer,
    surfaceContainerHigh = surfaceContainerHigh,
    surfaceContainerHighest = surfaceContainerHighest,
)
