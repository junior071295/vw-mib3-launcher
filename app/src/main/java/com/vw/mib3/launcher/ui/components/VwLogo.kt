package com.vw.mib3.launcher.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Clean flat 2D Volkswagen MIB3 white emblem drawn natively in Compose Canvas.
 */
@Composable
fun VwLogo(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = VwColors.PureWhite
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokeWidth = w * 0.085f
        val radius = (minOf(w, h) - strokeWidth) / 2f
        val center = Offset(w / 2f, h / 2f)

        // Outer circular ring
        drawCircle(
            color = tint,
            radius = radius,
            center = center,
            style = Stroke(width = strokeWidth)
        )

        // Upper V
        val upperV = Path().apply {
            moveTo(w * 0.30f, h * 0.16f)
            lineTo(w * 0.50f, h * 0.54f)
            lineTo(w * 0.70f, h * 0.16f)
        }
        drawPath(
            path = upperV,
            color = tint,
            style = Stroke(
                width = strokeWidth * 0.95f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Miter
            )
        )

        // Lower W (with subtle MIB3 signature gap below V)
        val lowerW = Path().apply {
            moveTo(w * 0.18f, h * 0.28f)
            lineTo(w * 0.38f, h * 0.80f)
            lineTo(w * 0.50f, h * 0.58f)
            lineTo(w * 0.62f, h * 0.80f)
            lineTo(w * 0.82f, h * 0.28f)
        }
        drawPath(
            path = lowerW,
            color = tint,
            style = Stroke(
                width = strokeWidth * 0.95f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Miter
            )
        )
    }
}
