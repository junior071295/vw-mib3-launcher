package com.vw.mib3.launcher.ui.components

import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.media.NowPlayingState
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Expanded "AHORA SUENA" view rendered strictly within the central content area
 * (below the 36dp TopStatusBar and above the 72dp BottomDock — NEVER covering either bar).
 *
 * Horizontal 1280x800 layout:
 * - Left half: Large square artwork (6dp corners, thin frame) looping cached Apple Music MP4
 *   via Media3/ExoPlayer, or smooth subtle animated static artwork; tap artwork or button to collapse.
 * - Right half: Source badge, tactile "SPATIAL DSP" badge, large title/artist/album, interactive
 *   seekable red progress slider with elapsed & total times, and large pure white transport controls.
 */
@Composable
fun ExpandedNowPlayingView(
    nowPlaying: NowPlayingState,
    spatialDspEnabled: Boolean,
    onCollapse: () -> Unit,
    onToggleSpatialDsp: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    // Gentle subtle breathing scale animation for static artwork while music plays
    val staticBreathTransition = rememberInfiniteTransition(label = "static_art_breath")
    val staticScale by staticBreathTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (nowPlaying.isPlaying) 1.035f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        ),
        label = "static_art_scale"
    )

    var isDraggingSlider by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(nowPlaying.progress) }

    val displayedProgress = if (isDraggingSlider) dragFraction else nowPlaying.progress
    val displayedPositionMs = if (isDraggingSlider && nowPlaying.durationMs > 0L) {
        (dragFraction * nowPlaying.durationMs).toLong()
    } else {
        nowPlaying.positionMs
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        MibPanel(
            modifier = Modifier.fillMaxSize(),
            backgroundColor = Color(0xD9121212),
            borderColor = if (nowPlaying.isPlaying) VwColors.GtiRed.copy(alpha = 0.80f) else VwColors.MetallicBorder
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // LEFT HALF: Large Square Artwork (Motion MP4 loop or HD static with smooth animation)
                Box(
                    modifier = Modifier
                        .weight(0.46f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight(0.96f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF202328), Color(0xFF0A0A0A))
                                )
                            )
                            .border(
                                width = 1.5.dp,
                                color = if (nowPlaying.animatedArtworkPath != null) {
                                    VwColors.GtiRed.copy(alpha = 0.78f)
                                } else {
                                    VwColors.MetallicBorder
                                },
                                shape = RoundedCornerShape(6.dp)
                            )
                            .clickable(onClick = onCollapse),
                        contentAlignment = Alignment.Center
                    ) {
                        val videoPath = nowPlaying.animatedArtworkPath
                        val staticBitmap = nowPlaying.staticArtwork

                        when {
                            !videoPath.isNullOrBlank() -> {
                                MotionArtworkPlayer(
                                    localVideoPath = videoPath,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            staticBitmap != null -> {
                                val imageBitmap = remember(staticBitmap) { staticBitmap.asImageBitmap() }
                                Image(
                                    bitmap = imageBitmap,
                                    contentDescription = "Carátula ampliada (tocar para contraer)",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            scaleX = staticScale
                                            scaleY = staticScale
                                        }
                                )
                            }

                            else -> {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        imageVector = Icons.Default.MusicNote,
                                        contentDescription = null,
                                        tint = VwColors.GtiRed,
                                        modifier = Modifier.size(92.dp)
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = "AHORA SUENA",
                                        color = VwColors.TextMuted,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.6.sp
                                    )
                                }
                            }
                        }

                        // Subtle collapse badge in top-left corner of artwork
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(10.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xB3080808))
                                .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (nowPlaying.animatedArtworkPath != null) "APPLE MOTION • TOCAR PARA CONTRAER" else "TOCAR PARA CONTRAER",
                                color = VwColors.PureWhite.copy(alpha = 0.88f),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp
                            )
                        }
                    }
                }

                // RIGHT HALF: Source + SPATIAL DSP + Collapse, Large Track Metadata, Interactive Slider, Big Controls
                Column(
                    modifier = Modifier
                        .weight(0.54f)
                        .fillMaxHeight()
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Top Row: Active Source Chip + Tactile SPATIAL DSP Badge + Collapse Button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // Active Source Badge
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(VwColors.DeepBlack.copy(alpha = 0.85f))
                                    .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Smartphone,
                                    contentDescription = null,
                                    tint = VwColors.GtiRed,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = nowPlaying.sourceLabel.uppercase(),
                                    color = VwColors.PureWhite,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.0.sp
                                )
                            }

                            // Tactile SPATIAL DSP Toggle Badge
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(
                                        if (spatialDspEnabled) {
                                            VwColors.GtiRed.copy(alpha = 0.24f)
                                        } else {
                                            VwColors.DeepBlack.copy(alpha = 0.85f)
                                        }
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (spatialDspEnabled) VwColors.GtiRed else VwColors.MetallicBorder,
                                        shape = RoundedCornerShape(4.dp)
                                    )
                                    .clickable(onClick = onToggleSpatialDsp)
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SurroundSound,
                                    contentDescription = "Spatial DSP",
                                    tint = if (spatialDspEnabled) VwColors.GtiRed else VwColors.TextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "SPATIAL DSP",
                                    color = if (spatialDspEnabled) VwColors.PureWhite else VwColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.0.sp
                                )
                            }
                        }

                        // Collapse Button
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(VwColors.GraphiteActive)
                                .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp))
                                .clickable(onClick = onCollapse)
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloseFullscreen,
                                contentDescription = "Volver a Inicio",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "CONTRAER",
                                color = VwColors.PureWhite,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.9.sp
                            )
                        }
                    }

                    // Middle: Large Track Title, Artist, and Album
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = nowPlaying.title,
                            color = VwColors.PureWhite,
                            fontSize = 36.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.5).sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 40.sp
                        )
                        Text(
                            text = nowPlaying.artist,
                            color = VwColors.TextSecondary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (nowPlaying.album.isNotBlank()) {
                            Text(
                                text = nowPlaying.album,
                                color = VwColors.TextMuted,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Interactive Seekable Red Progress Bar + Elapsed / Total Timestamps
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Slider(
                            value = displayedProgress.coerceIn(0f, 1f),
                            onValueChange = { fraction ->
                                isDraggingSlider = true
                                dragFraction = fraction
                            },
                            onValueChangeFinished = {
                                if (nowPlaying.durationMs > 0L) {
                                    onSeekTo((dragFraction * nowPlaying.durationMs).toLong())
                                }
                                isDraggingSlider = false
                            },
                            enabled = nowPlaying.durationMs > 0L,
                            colors = SliderDefaults.colors(
                                thumbColor = VwColors.PureWhite,
                                activeTrackColor = VwColors.GtiRed,
                                inactiveTrackColor = VwColors.MetallicBorder,
                                disabledThumbColor = VwColors.TextMuted,
                                disabledActiveTrackColor = VwColors.GtiRed.copy(alpha = 0.5f),
                                disabledInactiveTrackColor = VwColors.MetallicBorder
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = formatExpandedTime(displayedPositionMs),
                                color = VwColors.TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = formatExpandedTime(nowPlaying.durationMs),
                                color = VwColors.TextSecondary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    // Large Pure-White Automotive Transport Controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(VwColors.DeepBlack.copy(alpha = 0.72f))
                                .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(6.dp))
                                .clickable(onClick = onPrevious),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.FastRewind,
                                contentDescription = "Anterior",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(44.dp)
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(88.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(VwColors.GraphiteActive)
                                .border(1.5.dp, VwColors.GtiRed, RoundedCornerShape(6.dp))
                                .clickable(onClick = onPlayPause),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (nowPlaying.isPlaying) {
                                    Icons.Default.Pause
                                } else {
                                    Icons.Default.PlayArrow
                                },
                                contentDescription = if (nowPlaying.isPlaying) "Pausar" else "Reproducir",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(54.dp)
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(VwColors.DeepBlack.copy(alpha = 0.72f))
                                .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(6.dp))
                                .clickable(onClick = onNext),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.FastForward,
                                contentDescription = "Siguiente",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(44.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatExpandedTime(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}
