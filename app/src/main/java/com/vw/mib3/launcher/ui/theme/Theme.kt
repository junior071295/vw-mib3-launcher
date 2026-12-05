package com.vw.mib3.launcher.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val VwDarkColorScheme = darkColorScheme(
    primary = VwColors.GtiRed,
    onPrimary = VwColors.PureWhite,
    secondary = VwColors.GraphiteActive,
    onSecondary = VwColors.PureWhite,
    background = VwColors.DeepBlack,
    onBackground = VwColors.PureWhite,
    surface = VwColors.PianoBlackSolid,
    onSurface = VwColors.PureWhite,
    surfaceVariant = VwColors.GraphiteActive,
    onSurfaceVariant = VwColors.TextSecondary,
    outline = VwColors.MetallicBorder,
    error = VwColors.AlertRedBright
)

@Composable
fun VwMib3Theme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VwDarkColorScheme,
        typography = VwTypography,
        content = content
    )
}
