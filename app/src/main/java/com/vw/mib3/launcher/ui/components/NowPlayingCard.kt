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
import androidx.compose.material.icons.filled.Navigation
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
import androidx.media3.exoplayer.ExoPlayer
import com.vw.mib3.launcher.data.media.NowPlayingState
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Full-height Hero "AHORA SUENA" Card shown on the right column of Home whenever
 * there is NO active navigation route — giving full vertical space and visual priority
 * to the large square album artwork (animated MP4 loop via shared ExoPlayer or static HD cover).
 */
@Composable
fun HeroNowPlayingCard(
    nowPlaying: NowPlayingState,
    sharedMotionPlayer: ExoPlayer?,
    notificationAccessGranted: Boolean,
    onArtworkClick: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onOpenGoogleMaps: () -> Unit,
    onOpenWaze: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    MibPanel(
        modifier = modifier,
        borderColor = if (nowPlaying.isPlaying) VwColors.GtiRed.copy(alpha = 0.78f) else VwColors.MetallicBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 22.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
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
                    letterSpacing = 1.2.sp
                )

                Icon(
                    imageVector = Icons.Default.OpenInFull,
                    contentDescription = "Expandir Ahora Suena",
                    tint = VwColors.TextSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable(onClick = onArtworkClick)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // HERO SQUARE ALBUM ARTWORK (takes the bulk of vertical height!)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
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
                        .border(
                            width = 1.2.dp,
                            color = if (nowPlaying.isPlaying) VwColors.GtiRed.copy(alpha = 0.65f) else VwColors.MetallicBorder,
                            shape = RoundedCornerShape(6.dp)
                        )
                        .clickable(onClick = onArtworkClick),
                    contentAlignment = Alignment.Center
                ) {
                    ArtworkContent(
                        nowPlaying = nowPlaying,
                        sharedMotionPlayer = sharedMotionPlayer,
                        placeholderIconSizeDp = 76
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Track Title & Artist
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = nowPlaying.title,
                    color = VwColors.PureWhite,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = nowPlaying.artist,
                    color = VwColors.TextSecondary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Red Progress Bar + Timestamps
            Column(modifier = Modifier.fillMaxWidth()) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                ) {
                    val r = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())
                    drawRoundRect(color = Color(0xFF2E3035), size = size, cornerRadius = r)
                    val fillW = size.width * nowPlaying.progress
                    if (fillW > 0f) {
                        drawRoundRect(color = VwColors.GtiRed, size = Size(fillW, size.height), cornerRadius = r)
                    }
                }
                if (nowPlaying.durationMs > 0L) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatCardTime(nowPlaying.positionMs),
                            color = VwColors.TextMuted,
                            fontSize = 11.sp
                        )
                        Text(
                            text = formatCardTime(nowPlaying.durationMs),
                            color = VwColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Large Pure-White Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onPrevious),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.FastRewind,
                        contentDescription = "Anterior",
                        tint = VwColors.PureWhite,
                        modifier = Modifier.size(42.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onPlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (nowPlaying.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (nowPlaying.isPlaying) "Pausar" else "Reproducir",
                        tint = VwColors.PureWhite,
                        modifier = Modifier.size(52.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onNext),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.FastForward,
                        contentDescription = "Siguiente",
                        tint = VwColors.PureWhite,
                        modifier = Modifier.size(42.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Footer: Source Label Left + Quick Navigation Pills (Maps / Waze) Right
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!notificationAccessGranted) {
                        MiniNavChip(
                            label = "Permisos",
                            accent = true,
                            onClick = onOpenNotificationSettings
                        )
                    }
                    MiniNavChip(label = "Maps", accent = false, onClick = onOpenGoogleMaps)
                    MiniNavChip(label = "Waze", accent = false, onClick = onOpenWaze)
                }
            }
        }
    }
}

/**
 * Compact "AHORA SUENA" Card shown on the bottom half of the right column when an active
 * turn-by-turn navigation route is displayed above it.
 */
@Composable
fun NowPlayingCard(
    nowPlaying: NowPlayingState,
    sharedMotionPlayer: ExoPlayer?,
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

                Icon(
                    imageVector = Icons.Default.OpenInFull,
                    contentDescription = "Expandir Ahora Suena",
                    tint = VwColors.TextSecondary,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable(onClick = onArtworkClick)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                    ArtworkContent(
                        nowPlaying = nowPlaying,
                        sharedMotionPlayer = sharedMotionPlayer,
                        placeholderIconSizeDp = 44
                    )
                }

                Spacer(modifier = Modifier.width(18.dp))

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
                                imageVector = if (nowPlaying.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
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

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                    ) {
                        val r = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        drawRoundRect(color = Color(0xFF2E3035), size = size, cornerRadius = r)
                        val fillW = size.width * nowPlaying.progress
                        if (fillW > 0f) {
                            drawRoundRect(color = VwColors.GtiRed, size = Size(fillW, size.height), cornerRadius = r)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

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

@Composable
private fun ArtworkContent(
    nowPlaying: NowPlayingState,
    sharedMotionPlayer: ExoPlayer?,
    placeholderIconSizeDp: Int
) {
    val staticBitmap = nowPlaying.staticArtwork
    when {
        sharedMotionPlayer != null -> {
            MotionArtworkSurface(
                exoPlayer = sharedMotionPlayer,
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
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = "Tocar para expandir",
                tint = VwColors.GtiRed.copy(alpha = 0.85f),
                modifier = Modifier.size(placeholderIconSizeDp.dp)
            )
        }
    }
}

@Composable
private fun MiniNavChip(
    label: String,
    accent: Boolean,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (accent) VwColors.GtiRed.copy(alpha = 0.22f) else VwColors.DeepBlack)
            .border(
                width = 1.dp,
                color = if (accent) VwColors.GtiRed else VwColors.MetallicBorder,
                shape = RoundedCornerShape(4.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        if (!accent) {
            Icon(
                imageVector = Icons.Default.Navigation,
                contentDescription = null,
                tint = VwColors.GtiRed,
                modifier = Modifier.size(11.dp)
            )
            Spacer(modifier = Modifier.width(3.dp))
        }
        Text(
            text = label,
            color = VwColors.PureWhite,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

private fun formatCardTime(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}
