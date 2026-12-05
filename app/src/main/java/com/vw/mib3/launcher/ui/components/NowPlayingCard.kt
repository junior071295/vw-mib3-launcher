package com.vw.mib3.launcher.ui.components

import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.media.NowPlayingState
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Bottom-Right "AHORA SUENA" Card:
 * - Header "AHORA SUENA" in pure white
 * - Left: Square album artwork container (supports cached silent looping MP4 via Media3/ExoPlayer
 *   or static Bitmap artwork from MediaSession)
 * - Right: Track title, artist, large pure white transport controls (Prev / Play-Pause / Next),
 *   red progress bar (#E50914), and connected source label at bottom.
 */
@Composable
fun NowPlayingCard(
    nowPlaying: NowPlayingState,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    MibPanel(
        modifier = modifier,
        borderColor = if (nowPlaying.isPlaying) VwColors.GtiRed.copy(alpha = 0.75f) else VwColors.MetallicBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(if (nowPlaying.isPlaying) VwColors.GtiRed else VwColors.TextMuted)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "AHORA SUENA",
                        color = VwColors.PureWhite,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.6.sp
                    )
                }

                if (nowPlaying.animatedArtworkPath != null) {
                    Text(
                        text = "MOTION HD",
                        color = VwColors.GtiRed,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Main Row: Square Artwork (Left) + Metadata & Controls (Right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Square Album Artwork Container
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(VwColors.GraphiteActive, VwColors.DeepBlack)
                            )
                        )
                        .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(6.dp)),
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
                                contentDescription = "Carátula del álbum",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        else -> {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = VwColors.GtiRed,
                                    modifier = Modifier.size(44.dp)
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "MIB3 AUDIO",
                                    color = VwColors.TextMuted,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.2.sp
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(18.dp))

                // Right Column: Title, Artist, Large White Transport Controls, Red Progress, Source
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = nowPlaying.title,
                            color = VwColors.PureWhite,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = nowPlaying.artist,
                            color = VwColors.TextSecondary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Large Pure White Transport Controls (Prev, Play/Pause, Next)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TransportButton(
                            onClick = onPrevious,
                            isPrimary = false
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipPrevious,
                                contentDescription = "Anterior",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(34.dp)
                            )
                        }

                        TransportButton(
                            onClick = onPlayPause,
                            isPrimary = true
                        ) {
                            Icon(
                                imageVector = if (nowPlaying.isPlaying) {
                                    Icons.Default.Pause
                                } else {
                                    Icons.Default.PlayArrow
                                },
                                contentDescription = if (nowPlaying.isPlaying) "Pausar" else "Reproducir",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(40.dp)
                            )
                        }

                        TransportButton(
                            onClick = onNext,
                            isPrimary = false
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipNext,
                                contentDescription = "Siguiente",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                    }

                    // Red Progress Bar + Bottom Source Tag
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                        ) {
                            val r = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                            drawRoundRect(
                                color = VwColors.MetallicBorder,
                                size = size,
                                cornerRadius = r
                            )
                            val fillW = size.width * nowPlaying.progress
                            if (fillW > 0f) {
                                drawRoundRect(
                                    color = VwColors.GtiRed,
                                    size = Size(fillW, size.height),
                                    cornerRadius = r
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.BluetoothAudio,
                                    contentDescription = null,
                                    tint = VwColors.GtiRed,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = nowPlaying.sourceLabel,
                                    color = VwColors.TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Text(
                                text = "${formatDuration(nowPlaying.positionMs)} / ${formatDuration(nowPlaying.durationMs)}",
                                color = VwColors.TextMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TransportButton(
    onClick: () -> Unit,
    isPrimary: Boolean,
    content: @Composable () -> Unit
) {
    val size = if (isPrimary) 56.dp else 48.dp
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(if (isPrimary) VwColors.GraphiteActive else VwColors.DeepBlack.copy(alpha = 0.7f))
            .border(
                width = 1.dp,
                color = if (isPrimary) VwColors.GtiRed else VwColors.MetallicBorder,
                shape = shape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

private fun formatDuration(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val minutes = totalSec / 60L
    val seconds = totalSec % 60L
    return "%d:%02d".format(minutes, seconds)
}
