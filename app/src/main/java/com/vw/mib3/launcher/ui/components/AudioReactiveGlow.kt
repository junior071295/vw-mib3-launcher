package com.vw.mib3.launcher.ui.components

import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.vw.mib3.launcher.data.media.AudioReactiveState
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Crimson red (#D50000) reactive ambient glow rising from the bottom and subtly illuminating
 * the perimeter behind the MIB3 panels. Pulses in real time with Android Visualizer API energy
 * and gracefully runs a smooth GTI breathing pulse fallback when audio is via BT/ZLink or silent.
 */
@Composable
fun AudioReactiveGlow(
    audioState: AudioReactiveState,
    isMusicPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "gti_breathing_glow")
    val breathingFactor by infiniteTransition.animateFloat(
        initialValue = 0.28f,
        targetValue = if (isMusicPlaying) 0.85f else 0.50f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isMusicPlaying) 2_100 else 3_600,
                easing = EaseInOutSine
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathing_factor"
    )

    val targetEnergy = if (audioState.isVisualizerLive) {
        (0.25f + audioState.level * 0.75f).coerceIn(0.22f, 1.0f)
    } else {
        breathingFactor
    }

    val smoothEnergy by animateFloatAsState(
        targetValue = targetEnergy,
        animationSpec = tween(durationMillis = if (audioState.isVisualizerLive) 85 else 420),
        label = "smooth_glow_energy"
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        val baseAlpha = 0.12f + (smoothEnergy * 0.24f)
        val glowHeight = size.height * (0.38f + smoothEnergy * 0.16f)

        // Primary vertical crimson glow rising from the bottom
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.Transparent,
                    VwColors.CrimsonGlow.copy(alpha = baseAlpha * 0.35f),
                    VwColors.CrimsonGlow.copy(alpha = baseAlpha)
                ),
                startY = size.height - glowHeight,
                endY = size.height
            )
        )

        // Centered radial bottom crimson bloom
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    VwColors.CrimsonGlow.copy(alpha = baseAlpha * 1.0f),
                    VwColors.CrimsonGlow.copy(alpha = baseAlpha * 0.38f),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.50f, size.height * 1.02f),
                radius = size.width * (0.50f + smoothEnergy * 0.12f)
            ),
            radius = size.width * 0.65f,
            center = Offset(size.width * 0.50f, size.height * 1.02f)
        )

        // Subtle left & right perimeter crimson ambient halos matching reference screenshots
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    VwColors.CrimsonGlow.copy(alpha = baseAlpha * 0.55f),
                    Color.Transparent
                ),
                center = Offset(0f, size.height * 0.55f),
                radius = size.width * 0.28f
            ),
            radius = size.width * 0.28f,
            center = Offset(0f, size.height * 0.55f)
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    VwColors.CrimsonGlow.copy(alpha = baseAlpha * 0.55f),
                    Color.Transparent
                ),
                center = Offset(size.width, size.height * 0.55f),
                radius = size.width * 0.28f
            ),
            radius = size.width * 0.28f,
            center = Offset(size.width, size.height * 0.55f)
        )
    }
}
