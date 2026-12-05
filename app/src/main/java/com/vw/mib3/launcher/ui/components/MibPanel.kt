package com.vw.mib3.launcher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * VW MIB3 / GTI OEM sharp-cornered panel (max 6dp radius), translucent piano black (#121212 @ 85%)
 * with thin metallic gray (#2C2C2C) or GTI red (#E50914) hairline border.
 */
@Composable
fun MibPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 6.dp,
    borderColor: Color = VwColors.MetallicBorder,
    borderWidth: Dp = 1.dp,
    backgroundColor: Color = VwColors.PianoBlack85,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius.coerceAtMost(6.dp))
    Box(
        modifier = modifier
            .clip(shape)
            .background(backgroundColor)
            .border(width = borderWidth, color = borderColor, shape = shape),
        content = content
    )
}
