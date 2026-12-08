package com.vw.mib3.launcher.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

/**
 * Material 3 Expressive motion physics tuned for VW MIB3 / GTI automotive HMI:
 * - Fast Spatial: lively spring bounce & shape morph on buttons, dock capsules, presets, and toggles.
 * - Default Spatial: expressive spring slide + scale on screen/tab/card transitions.
 * - Effects: critically damped springs for crisp color, border, and alpha transitions without flicker.
 */
object VwExpressiveMotion {
    fun fastSpatialFloat() = spring<Float>(
        dampingRatio = 0.62f,
        stiffness = 800f
    )

    fun fastSpatialDp() = spring<Dp>(
        dampingRatio = 0.65f,
        stiffness = 750f
    )

    fun defaultSpatialFloat() = spring<Float>(
        dampingRatio = 0.75f,
        stiffness = 380f
    )

    fun defaultSpatialIntOffset() = spring<IntOffset>(
        dampingRatio = 0.78f,
        stiffness = 380f
    )

    fun fastEffectsColor() = spring<Color>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 1400f
    )

    fun defaultEffectsFloat() = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 900f
    )
}

/**
 * VW MIB3 × Material 3 Expressive tactile button:
 * - Compresses with snappy M3 Expressive spring physics on press.
 * - Morphs its corner radius smoothly between resting (squircle/pill) and pressed (tighter squircle).
 * - Preserves VW GTI dark brushed surface, metallic hairline border, and crimson accent.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExpressiveVwButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean = false,
    accentFill: Boolean = false,
    restCornerRadius: Dp = 14.dp,
    pressedCornerRadius: Dp = 8.dp,
    pressedScale: Float = 0.93f,
    backgroundColor: Color? = null,
    borderColor: Color? = null,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = VwExpressiveMotion.fastSpatialFloat(),
        label = "m3e_btn_scale"
    )
    val cornerRadius by animateDpAsState(
        targetValue = if (isPressed) pressedCornerRadius else restCornerRadius,
        animationSpec = VwExpressiveMotion.fastSpatialDp(),
        label = "m3e_btn_corner"
    )

    val resolvedBg = backgroundColor ?: when {
        accentFill -> VwColors.GtiRed
        selected -> VwColors.GtiRed.copy(alpha = 0.24f)
        isPressed -> VwColors.GraphiteActive
        else -> VwColors.DeepBlack.copy(alpha = 0.86f)
    }
    val resolvedBorder = borderColor ?: when {
        accentFill -> VwColors.GtiRed.copy(alpha = 0.95f)
        selected || isPressed -> VwColors.GtiRed
        else -> VwColors.MetallicBorder
    }

    val animatedBg by animateColorAsState(
        targetValue = resolvedBg,
        animationSpec = VwExpressiveMotion.fastEffectsColor(),
        label = "m3e_btn_bg"
    )
    val animatedBorder by animateColorAsState(
        targetValue = resolvedBorder,
        animationSpec = VwExpressiveMotion.fastEffectsColor(),
        label = "m3e_btn_border"
    )

    val shape = RoundedCornerShape(cornerRadius)
    val clickModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick,
            onLongClick = onLongClick
        )
    } else {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick
        )
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(animatedBg)
            .border(width = 1.dp, color = animatedBorder, shape = shape)
            .then(clickModifier),
        contentAlignment = contentAlignment,
        content = content
    )
}

/**
 * Signature Material 3 Expressive Play/Pause morphing button in VW GTI Crimson:
 * - Paused: bold full-circle pill (`size / 2`) inviting tap.
 * - Playing: morphs smoothly with spring physics into an expressive rounded squircle (`16.dp`).
 * - Pressed: compresses to `0.90f` and tightens corners to `12.dp`.
 */
@Composable
fun ExpressivePlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    sizeDp: Dp = 62.dp,
    iconSizeDp: Dp = 36.dp,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.89f else 1f,
        animationSpec = VwExpressiveMotion.fastSpatialFloat(),
        label = "m3e_play_scale"
    )
    val targetCorner = when {
        isPressed -> 12.dp
        isPlaying -> 16.dp
        else -> sizeDp / 2
    }
    val cornerRadius by animateDpAsState(
        targetValue = targetCorner,
        animationSpec = VwExpressiveMotion.fastSpatialDp(),
        label = "m3e_play_corner"
    )
    val bgColor by animateColorAsState(
        targetValue = if (isPlaying) VwColors.GtiRed else VwColors.GraphiteActive,
        animationSpec = VwExpressiveMotion.fastEffectsColor(),
        label = "m3e_play_bg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (isPlaying || isPressed) VwColors.GtiRed else VwColors.MetallicBorder,
        animationSpec = VwExpressiveMotion.fastEffectsColor(),
        label = "m3e_play_border"
    )

    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(sizeDp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bgColor)
            .border(width = 1.2.dp, color = borderColor, shape = shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
            contentDescription = if (isPlaying) "Pausar" else "Reproducir",
            tint = VwColors.PureWhite,
            modifier = Modifier.size(iconSizeDp)
        )
    }
}
