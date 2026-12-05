package com.vw.mib3.launcher.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Deep black (#080808) automotive surface with subtle dark gray (#1A1A1A) dot-grid matrix.
 */
@Composable
fun DotGridBackground(modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(VwColors.DeepBlack)
    ) {
        val spacingPx = 18.dp.toPx()
        val radiusPx = 1.15.dp.toPx()

        var y = spacingPx / 2f
        while (y < size.height) {
            var x = spacingPx / 2f
            while (x < size.width) {
                drawCircle(
                    color = VwColors.DotGridGray,
                    radius = radiusPx,
                    center = Offset(x, y)
                )
                x += spacingPx
            }
            y += spacingPx
        }
    }
}
