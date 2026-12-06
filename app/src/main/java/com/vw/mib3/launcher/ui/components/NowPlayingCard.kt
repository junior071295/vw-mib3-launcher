package com.vw.mib3.launcher.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircleFilled
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import com.vw.mib3.launcher.data.media.NowPlayingState
import com.vw.mib3.launcher.data.radio.RadioState
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Full-height Hero "AHORA SUENA" Card shown on the right column of Home whenever
 * there is NO active navigation route — giving full vertical space and visual priority
 * to the large square album artwork or FM/AM Radio RDS logo/animated cover.
 */
@Composable
fun HeroNowPlayingCard(
    nowPlaying: NowPlayingState,
    radioState: RadioState,
    sharedMotionPlayer: ExoPlayer?,
    notificationAccessGranted: Boolean,
    onArtworkClick: () -> Unit,
    onSelectRadioMode: (Boolean) -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onRadioSeekPrev: () -> Unit,
    onRadioToggleBand: () -> Unit,
    onRadioSeekNext: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isRadio = radioState.isRadioAudioActive
    val isActiveGlow = isRadio || nowPlaying.isPlaying

    MibPanel(
        modifier = modifier,
        borderColor = if (isActiveGlow) VwColors.GtiRed.copy(alpha = 0.78f) else VwColors.MetallicBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header: Dynamic Source Icon + Title | Compact Source Switcher + Expand icon
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MediaSourceBadgeIcon(
                        isRadio = isRadio,
                        packageName = nowPlaying.packageName,
                        sourceLabel = nowPlaying.sourceLabel,
                        sizeDp = 24
                    )
                    Text(
                        text = if (isRadio) "RADIO ${radioState.band}" else "AHORA SUENA",
                        color = VwColors.PureWhite,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!notificationAccessGranted && !isRadio) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(VwColors.GtiRed.copy(alpha = 0.22f))
                                .border(1.dp, VwColors.GtiRed, RoundedCornerShape(4.dp))
                                .clickable(onClick = onOpenNotificationSettings)
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = "Permisos",
                                color = VwColors.PureWhite,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    SourceModePill(
                        isRadioSelected = isRadio,
                        onSelectRadio = onSelectRadioMode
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
            }

            Spacer(modifier = Modifier.height(8.dp))

            // HERO SQUARE ARTWORK — Maximized vertical space after removing bottom footer & nav chips!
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
                            color = if (isActiveGlow) VwColors.GtiRed.copy(alpha = 0.65f) else VwColors.MetallicBorder,
                            shape = RoundedCornerShape(6.dp)
                        )
                        .clickable(onClick = onArtworkClick),
                    contentAlignment = Alignment.Center
                ) {
                    if (isRadio) {
                        RadioArtworkContent(
                            radioState = radioState,
                            sharedMotionPlayer = sharedMotionPlayer,
                            largeMode = true
                        )
                    } else {
                        ArtworkContent(
                            nowPlaying = nowPlaying,
                            sharedMotionPlayer = sharedMotionPlayer,
                            placeholderIconSizeDp = 84
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Title & Subtitle (Song/Artist OR Station/RDS)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isRadio) radioState.displayTitle else nowPlaying.title,
                    color = VwColors.PureWhite,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (isRadio) radioState.displaySubtitle else nowPlaying.artist,
                    color = VwColors.TextSecondary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Red Progress / Frequency Dial Bar
            val barProgress = if (isRadio) radioState.frequencyProgress else nowPlaying.progress
            Column(modifier = Modifier.fillMaxWidth()) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                ) {
                    val r = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())
                    drawRoundRect(color = Color(0xFF2E3035), size = size, cornerRadius = r)
                    val fillW = size.width * barProgress
                    if (fillW > 0f) {
                        drawRoundRect(color = VwColors.GtiRed, size = Size(fillW, size.height), cornerRadius = r)
                    }
                }
                if (isRadio) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (radioState.isAmBand) "530 kHz" else "87.5 MHz",
                            color = VwColors.TextMuted,
                            fontSize = 11.sp
                        )
                        Text(
                            text = "${radioState.formattedFrequency} ${if (radioState.isAmBand) "kHz" else "MHz"}",
                            color = VwColors.GtiRed,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (radioState.isAmBand) "1710 kHz" else "108.0 MHz",
                            color = VwColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                } else if (nowPlaying.durationMs > 0L) {
                    Spacer(modifier = Modifier.height(3.dp))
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

            Spacer(modifier = Modifier.height(4.dp))

            // Large Pure-White Automotive Controls (Playback OR Radio Seek/Band)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = if (isRadio) onRadioSeekPrev else onPrevious),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.FastRewind,
                        contentDescription = if (isRadio) "Buscar anterior" else "Anterior",
                        tint = VwColors.PureWhite,
                        modifier = Modifier.size(40.dp)
                    )
                }

                if (isRadio) {
                    Box(
                        modifier = Modifier
                            .height(46.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(VwColors.DeepBlack.copy(alpha = 0.85f))
                            .border(1.dp, VwColors.GtiRed.copy(alpha = 0.75f), RoundedCornerShape(6.dp))
                            .clickable(onClick = onRadioToggleBand)
                            .padding(horizontal = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (radioState.isAmBand) "AM · FM" else "FM · AM",
                            color = VwColors.PureWhite,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.0.sp
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(60.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onPlayPause),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (nowPlaying.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (nowPlaying.isPlaying) "Pausar" else "Reproducir",
                            tint = VwColors.PureWhite,
                            modifier = Modifier.size(48.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = if (isRadio) onRadioSeekNext else onNext),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.FastForward,
                        contentDescription = if (isRadio) "Buscar siguiente" else "Siguiente",
                        tint = VwColors.PureWhite,
                        modifier = Modifier.size(40.dp)
                    )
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
    radioState: RadioState,
    sharedMotionPlayer: ExoPlayer?,
    notificationAccessGranted: Boolean,
    onArtworkClick: () -> Unit,
    onSelectRadioMode: (Boolean) -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onRadioSeekPrev: () -> Unit,
    onRadioToggleBand: () -> Unit,
    onRadioSeekNext: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isRadio = radioState.isRadioAudioActive
    val isActiveGlow = isRadio || nowPlaying.isPlaying

    MibPanel(
        modifier = modifier,
        borderColor = if (isActiveGlow) VwColors.GtiRed.copy(alpha = 0.72f) else VwColors.MetallicBorder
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MediaSourceBadgeIcon(
                        isRadio = isRadio,
                        packageName = nowPlaying.packageName,
                        sourceLabel = nowPlaying.sourceLabel,
                        sizeDp = 22
                    )
                    Text(
                        text = if (isRadio) "RADIO ${radioState.band}" else "AHORA SUENA",
                        color = VwColors.PureWhite,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.0.sp
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!notificationAccessGranted && !isRadio) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(VwColors.GtiRed.copy(alpha = 0.22f))
                                .border(1.dp, VwColors.GtiRed, RoundedCornerShape(4.dp))
                                .clickable(onClick = onOpenNotificationSettings)
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = "Permisos",
                                color = VwColors.PureWhite,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    SourceModePill(
                        isRadioSelected = isRadio,
                        onSelectRadio = onSelectRadioMode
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
                    if (isRadio) {
                        RadioArtworkContent(
                            radioState = radioState,
                            sharedMotionPlayer = sharedMotionPlayer,
                            largeMode = false
                        )
                    } else {
                        ArtworkContent(
                            nowPlaying = nowPlaying,
                            sharedMotionPlayer = sharedMotionPlayer,
                            placeholderIconSizeDp = 44
                        )
                    }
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
                            text = if (isRadio) radioState.displayTitle else nowPlaying.title,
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
                            text = if (isRadio) radioState.displaySubtitle else nowPlaying.artist,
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
                                .clickable(onClick = if (isRadio) onRadioSeekPrev else onPrevious),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.FastRewind,
                                contentDescription = "Anterior",
                                tint = VwColors.PureWhite,
                                modifier = Modifier.size(38.dp)
                            )
                        }

                        if (isRadio) {
                            Box(
                                modifier = Modifier
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(VwColors.DeepBlack.copy(alpha = 0.85f))
                                    .border(1.dp, VwColors.GtiRed.copy(alpha = 0.75f), RoundedCornerShape(6.dp))
                                    .clickable(onClick = onRadioToggleBand)
                                    .padding(horizontal = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = radioState.band,
                                    color = VwColors.PureWhite,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        } else {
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
                        }

                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = if (isRadio) onRadioSeekNext else onNext),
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

                    val barProgress = if (isRadio) radioState.frequencyProgress else nowPlaying.progress
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                    ) {
                        val r = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        drawRoundRect(color = Color(0xFF2E3035), size = size, cornerRadius = r)
                        val fillW = size.width * barProgress
                        if (fillW > 0f) {
                            drawRoundRect(color = VwColors.GtiRed, size = Size(fillW, size.height), cornerRadius = r)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SourceModePill(
    isRadioSelected: Boolean,
    onSelectRadio: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val btBg by animateColorAsState(
        targetValue = if (!isRadioSelected) VwColors.GtiRed.copy(alpha = 0.25f) else Color.Transparent,
        animationSpec = tween(180),
        label = "src_bt_bg"
    )
    val radioBg by animateColorAsState(
        targetValue = if (isRadioSelected) VwColors.GtiRed.copy(alpha = 0.25f) else Color.Transparent,
        animationSpec = tween(180),
        label = "src_radio_bg"
    )

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(VwColors.DeepBlack.copy(alpha = 0.9f))
            .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp))
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(3.dp))
                .background(btBg)
                .clickable { onSelectRadio(false) }
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = "BT / MÓVIL",
                color = if (!isRadioSelected) VwColors.PureWhite else VwColors.TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(3.dp))
                .background(radioBg)
                .clickable { onSelectRadio(true) }
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = "RADIO",
                color = if (isRadioSelected) VwColors.PureWhite else VwColors.TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
        }
    }
}

@Composable
internal fun RadioArtworkContent(
    radioState: RadioState,
    sharedMotionPlayer: ExoPlayer?,
    largeMode: Boolean
) {
    val stationBitmap = radioState.stationLogoBitmap
    when {
        sharedMotionPlayer != null -> {
            MotionArtworkSurface(
                exoPlayer = sharedMotionPlayer,
                modifier = Modifier.fillMaxSize()
            )
        }

        stationBitmap != null -> {
            val img = remember(stationBitmap) { stationBitmap.asImageBitmap() }
            Image(
                bitmap = img,
                contentDescription = "Logo de estación de radio",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        else -> {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Radio,
                    contentDescription = "Radio FM",
                    tint = VwColors.GtiRed,
                    modifier = Modifier.size(if (largeMode) 48.dp else 28.dp)
                )
                Spacer(modifier = Modifier.height(if (largeMode) 8.dp else 4.dp))
                Text(
                    text = radioState.formattedFrequency,
                    color = VwColors.PureWhite,
                    fontSize = if (largeMode) 42.sp else 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1.0).sp
                )
                Text(
                    text = "${radioState.band} · ${if (radioState.isAmBand) "kHz" else "MHz"}",
                    color = VwColors.GtiRed,
                    fontSize = if (largeMode) 13.sp else 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp
                )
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

private enum class MediaSourceKind(val color: Color) {
    RADIO(Color(0xFFE50914)),
    SPOTIFY(Color(0xFF1DB954)),
    YT_MUSIC(Color(0xFFFF0000)),
    APPLE_MUSIC(Color(0xFFFA2D48)),
    PROJECTION(Color(0xFF4FC3F7)),
    BLUETOOTH(Color(0xFF42A5F5)),
    GENERIC(Color(0xFF9E9E9E))
}

private fun resolveSourceKind(isRadio: Boolean, pkg: String, label: String): MediaSourceKind {
    if (isRadio) return MediaSourceKind.RADIO
    val p = pkg.lowercase()
    val l = label.lowercase()
    return when {
        "spotify" in p || "spotify" in l -> MediaSourceKind.SPOTIFY
        "youtube" in p || "youtube" in l || "yt music" in l -> MediaSourceKind.YT_MUSIC
        "apple" in p || "apple" in l -> MediaSourceKind.APPLE_MUSIC
        "zlink" in p || "zlink" in l || "carplay" in l || "android auto" in l ||
            "projection" in p -> MediaSourceKind.PROJECTION
        "bt" in p.split('.') || "bluetooth" in p || "bluetooth" in l || l.startsWith("bt") ||
            "com.tw.bt" in p -> MediaSourceKind.BLUETOOTH
        else -> MediaSourceKind.GENERIC
    }
}

/**
 * Small dynamic source badge shown left of "AHORA SUENA". Uses the real installed launcher icon
 * of the active media app (Spotify, YouTube Music, Apple Music, Poweramp…) when available,
 * otherwise a color-coded circular vector badge (Bluetooth, Radio, ZLink/CarPlay…).
 */
@Composable
fun MediaSourceBadgeIcon(
    isRadio: Boolean,
    packageName: String,
    sourceLabel: String,
    sizeDp: Int = 24,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val kind = resolveSourceKind(isRadio, packageName, sourceLabel)
    val useAppIcon = !isRadio && packageName.isNotBlank() &&
        kind != MediaSourceKind.BLUETOOTH && kind != MediaSourceKind.PROJECTION
    val appIcon = remember(packageName, useAppIcon) {
        if (!useAppIcon) return@remember null
        runCatching {
            val d = context.packageManager.getApplicationIcon(packageName)
            val px = 96
            val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            val c = AndroidCanvas(bmp)
            d.setBounds(0, 0, px, px)
            d.draw(c)
            bmp.asImageBitmap()
        }.getOrNull()
    }

    if (appIcon != null) {
        Image(
            bitmap = appIcon,
            contentDescription = sourceLabel,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
        )
    } else {
        val vector = when (kind) {
            MediaSourceKind.RADIO -> Icons.Default.Radio
            MediaSourceKind.BLUETOOTH -> Icons.Default.BluetoothAudio
            MediaSourceKind.PROJECTION -> Icons.Default.Smartphone
            MediaSourceKind.YT_MUSIC -> Icons.Default.PlayCircleFilled
            MediaSourceKind.SPOTIFY -> Icons.Default.GraphicEq
            MediaSourceKind.APPLE_MUSIC -> Icons.Default.MusicNote
            MediaSourceKind.GENERIC -> Icons.Default.MusicNote
        }
        Box(
            modifier = modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(kind.color),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = vector,
                contentDescription = sourceLabel,
                tint = Color.White,
                modifier = Modifier.size((sizeDp * 0.62f).dp)
            )
        }
    }
}

private fun formatCardTime(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}
