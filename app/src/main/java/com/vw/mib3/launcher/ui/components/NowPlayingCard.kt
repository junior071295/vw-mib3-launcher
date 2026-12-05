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
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Smartphone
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.media.NowPlayingState
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Bottom-Right "AHORA SUENA" Card on Home.
 * Tapping the square artwork area expands the Now Playing view above the bottom dock.
 */
@Composable
fun NowPlayingCard(
    nowPlaying: NowPlayingState,
    notificationAccessGranted: Boolean,
    onArtworkClick: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    MibPanel(
        modifier = modifier,
        borderColor = if (nowPlaying.isPlaying) VwColors.GtiRed.copy(alpha = 0.72f) else VwColors.MetallicBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "AHORA SUENA",
                    color = VwColors.PureWhite,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.0.sp
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (nowPlaying.animatedArtworkPath != null) {
                        Text(
                            text = "MOTION",
                            color = VwColors.GtiRed,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.OpenInFull,
                        contentDescription = "Expandir Ahora Suena",
                        tint = VwColors.TextSecondary,
                        modifier = Modifier
                            .size(16.dp)
                            .clickable(onClick = onArtworkClick)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Body: Clickable Square Artwork (Left) + Centered Track Info, Controls & Red Progress (Right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Clickable Square Album Artwork Container (expands Now Playing above the dock)
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF1F2227), Color(0xFF0A0A0A))
                            )
                        )
                        .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(6.dp))
                        .clickable(onClick = onArtworkClick),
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
                                contentDescription = "Carátula del álbum (tocar para expandir)",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        else -> {
                            Icon(
                                imageVector = Icons.Default.MusicNote,
                                contentDescription = "Tocar para expandir",
                                tint = VwColors.GtiRed.copy(alpha = 0.85f),
                                modifier = Modifier.size(44.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(18.dp))

                // Right Column: Centered Title & Artist, Pure White Controls, Red Progress Bar
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = nowPlaying.title,
                            color = VwColors.PureWhite,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = nowPlaying.artist,
                            color = VwColors.TextSecondary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Large Clean Pure-White Transport Controls
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onPrevious),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.FastRewind,
                                contentDescription = "Anterior",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(38.dp)
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(6.dp))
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
                                modifier = Modifier.size(46.dp)
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onNext),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.FastForward,
                                contentDescription = "Siguiente",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(38.dp)
                            )
                        }
                    }

                    // Thin Red Progress Bar
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                    ) {
                        val r = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        drawRoundRect(
                            color = Color(0xFF2E3035),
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
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Footer: Source label
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Smartphone,
                        contentDescription = null,
                        tint = VwColors.TextMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (nowPlaying.hasActiveSession) {
                            "Conectado vía ${nowPlaying.sourceLabel}"
                        } else {
                            nowPlaying.sourceLabel
                        },
                        color = VwColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (!notificationAccessGranted) {
                    Text(
                        text = "Habilitar permiso",
                        color = VwColors.GtiRed,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable(onClick = onOpenNotificationSettings)
                    )
                }
            }
        }
    }
}
