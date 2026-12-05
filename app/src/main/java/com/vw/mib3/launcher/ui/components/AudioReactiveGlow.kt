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
 * Crimson red (#D50000) reactive ambient glow rising from the bottom of the screen.
 * Pulses dynamically with Android Visualizer API energy when available, and gracefully falls
 * back to a smooth GTI breathing pulse when audio plays via Bluetooth/ZLink or is idle.
 */
@Composable
fun AudioReactiveGlow(
    audioState: AudioReactiveState,
    isMusicPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "gti_breathing_glow")
    val breathingFactor by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = if (isMusicPlaying) 0.78f else 0.45f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isMusicPlaying) 2_200 else 3_800,
                easing = EaseInOutSine
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathing_factor"
    )

    val targetEnergy = if (audioState.isVisualizerLive) {
        (0.22f + audioState.level * 0.78f).coerceIn(0.2f, 1.0f)
    } else {
        breathingFactor
    }

    val smoothEnergy by animateFloatAsState(
        targetValue = targetEnergy,
        animationSpec = tween(durationMillis = if (audioState.isVisualizerLive) 90 else 450),
        label = "smooth_glow_energy"
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        val baseAlpha = 0.08f + (smoothEnergy * 0.22f)
        val glowHeight = size.height * (0.34f + smoothEnergy * 0.16f)

        // Vertical crimson wash rising from bottom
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

        // Focused radial crimson underglow centered near the bottom edge
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    VwColors.CrimsonGlow.copy(alpha = baseAlpha * 0.95f),
                    VwColors.CrimsonGlow.copy(alpha = baseAlpha * 0.35f),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.5f, size.height * 1.06f),
                radius = size.width * (0.48f + smoothEnergy * 0.12f)
            ),
            radius = size.width * 0.65f,
            center = Offset(size.width * 0.5f, size.height * 1.06f)
        )
    }
}
