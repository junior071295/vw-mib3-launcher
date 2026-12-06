package com.vw.mib3.launcher.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.EaseInOutSine
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.media3.exoplayer.ExoPlayer
import com.vw.mib3.launcher.data.media.NowPlayingState
import com.vw.mib3.launcher.data.radio.RadioState
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Expanded "AHORA SUENA" / Native Radio FM+RDS Tuner view rendered strictly within the central
 * content area (below the 36dp TopStatusBar and above the 72dp BottomDock — NEVER covering the dock).
 *
 * Reuses the shared continuous ExoPlayer (zero pause/reload), keeps the artwork completely clean
 * (no Apple Motion overlay text), displays the tactile "AUDIO ESPACIAL" badge, and seamlessly
 * switches between Bluetooth/ZLink/App Media and the full VW MIB3 FM/AM Radio Tuner with presets.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExpandedNowPlayingView(
    nowPlaying: NowPlayingState,
    radioState: RadioState,
    sharedMotionPlayer: ExoPlayer?,
    spatialDspEnabled: Boolean,
    onCollapse: () -> Unit,
    onSelectRadioMode: (Boolean) -> Unit,
    onToggleSpatialDsp: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onRadioSeekPrev: () -> Unit,
    onRadioStepPrev: () -> Unit,
    onRadioToggleBand: () -> Unit,
    onRadioStepNext: () -> Unit,
    onRadioSeekNext: () -> Unit,
    onRadioTuneFraction: (Float) -> Unit,
    onRadioSelectPreset: (Int) -> Unit,
    onRadioSavePreset: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val isRadio = radioState.isRadioAudioActive
    val isActiveGlow = isRadio || nowPlaying.isPlaying

    val staticBreathTransition = rememberInfiniteTransition(label = "static_art_breath")
    val staticScale by staticBreathTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = if (isActiveGlow) 1.035f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        ),
        label = "static_art_scale"
    )

    val spatialBg by animateColorAsState(
        targetValue = if (spatialDspEnabled) VwColors.GtiRed.copy(alpha = 0.24f) else VwColors.DeepBlack.copy(alpha = 0.85f),
        animationSpec = tween(220),
        label = "spatial_bg"
    )
    val spatialBorder by animateColorAsState(
        targetValue = if (spatialDspEnabled) VwColors.GtiRed else VwColors.MetallicBorder,
        animationSpec = tween(220),
        label = "spatial_border"
    )

    var isDraggingSlider by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(nowPlaying.progress) }

    var isDraggingRadioDial by remember { mutableStateOf(false) }
    var radioDragFraction by remember { mutableFloatStateOf(radioState.frequencyProgress) }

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
            borderColor = if (isActiveGlow) VwColors.GtiRed.copy(alpha = 0.80f) else VwColors.MetallicBorder
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // LEFT HALF: Large Clean Square Artwork / Station Logo / Radio Frequency Emblem (tap to collapse)
                Box(
                    modifier = Modifier
                        .weight(0.45f)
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
                                color = if (sharedMotionPlayer != null || isRadio) {
                                    VwColors.GtiRed.copy(alpha = 0.72f)
                                } else {
                                    VwColors.MetallicBorder
                                },
                                shape = RoundedCornerShape(6.dp)
                            )
                            .clickable(onClick = onCollapse),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isRadio) {
                            RadioArtworkContent(
                                radioState = radioState,
                                sharedMotionPlayer = sharedMotionPlayer,
                                largeMode = true
                            )
                        } else {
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
                                        contentDescription = "Carátula ampliada",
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
                        }
                    }
                }

                // RIGHT HALF: Source Switcher + AUDIO ESPACIAL + Collapse + Content (Media OR Radio Tuner)
                Column(
                    modifier = Modifier
                        .weight(0.55f)
                        .fillMaxHeight()
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Top Action Row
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
                            SourceModePill(
                                isRadioSelected = isRadio,
                                onSelectRadio = onSelectRadioMode
                            )

                            // Tactile AUDIO ESPACIAL Toggle Badge
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(spatialBg)
                                    .border(1.dp, spatialBorder, RoundedCornerShape(4.dp))
                                    .clickable(onClick = onToggleSpatialDsp)
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SurroundSound,
                                    contentDescription = "Audio Espacial",
                                    tint = if (spatialDspEnabled) VwColors.GtiRed else VwColors.TextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "AUDIO ESPACIAL",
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

                    if (isRadio) {
                        // -------- NATIVE VW MIB3 FM/AM RADIO + RDS TUNER --------
                        val displayedRadioFreqText = if (isDraggingRadioDial) {
                            val raw = if (radioState.isAmBand) {
                                val r = RadioState.AM_MIN_KHZ + (radioDragFraction.coerceIn(0f, 1f) * (RadioState.AM_MAX_KHZ - RadioState.AM_MIN_KHZ)).toInt()
                                ((r / RadioState.AM_STEP_KHZ) * RadioState.AM_STEP_KHZ).coerceIn(RadioState.AM_MIN_KHZ, RadioState.AM_MAX_KHZ)
                            } else {
                                val r = RadioState.FM_MIN_10KHZ + (radioDragFraction.coerceIn(0f, 1f) * (RadioState.FM_MAX_10KHZ - RadioState.FM_MIN_10KHZ)).toInt()
                                ((r / RadioState.FM_STEP_10KHZ) * RadioState.FM_STEP_10KHZ).coerceIn(RadioState.FM_MIN_10KHZ, RadioState.FM_MAX_10KHZ)
                            }
                            RadioState.formatFrequency(radioState.band, raw)
                        } else {
                            radioState.formattedFrequency
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = displayedRadioFreqText,
                                    color = if (isDraggingRadioDial) VwColors.GtiRed else VwColors.PureWhite,
                                    fontSize = 46.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-1.2).sp,
                                    lineHeight = 46.sp
                                )
                                Text(
                                    text = "${if (radioState.isAmBand) "kHz" else "MHz"} · ${radioState.band}",
                                    color = VwColors.GtiRed,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                            }
                            Text(
                                text = radioState.displayTitle,
                                color = VwColors.PureWhite,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = radioState.displaySubtitle,
                                color = VwColors.TextSecondary,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Interactive FM/AM Frequency Slider
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Slider(
                                value = (if (isDraggingRadioDial) radioDragFraction else radioState.frequencyProgress).coerceIn(0f, 1f),
                                onValueChange = { frac ->
                                    isDraggingRadioDial = true
                                    radioDragFraction = frac
                                },
                                onValueChangeFinished = {
                                    onRadioTuneFraction(radioDragFraction)
                                    isDraggingRadioDial = false
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = VwColors.PureWhite,
                                    activeTrackColor = VwColors.GtiRed,
                                    inactiveTrackColor = VwColors.MetallicBorder
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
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
                                    text = "Mantén pulsada una memoria para guardar",
                                    color = VwColors.TextMuted,
                                    fontSize = 11.sp
                                )
                                Text(
                                    text = if (radioState.isAmBand) "1710 kHz" else "108.0 MHz",
                                    color = VwColors.TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }

                        // 6 Tactile VW MIB3 Radio Presets (Tap to tune, Long-press to save)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            radioState.presets.forEach { preset ->
                                val selected = radioState.activePresetSlot == preset.slot
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(54.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(
                                            if (selected) VwColors.GtiRed.copy(alpha = 0.22f)
                                            else VwColors.DeepBlack.copy(alpha = 0.85f)
                                        )
                                        .border(
                                            width = 1.dp,
                                            color = if (selected) VwColors.GtiRed else VwColors.MetallicBorder,
                                            shape = RoundedCornerShape(4.dp)
                                        )
                                        .combinedClickable(
                                            onClick = { onRadioSelectPreset(preset.slot) },
                                            onLongClick = { onRadioSavePreset(preset.slot) }
                                        )
                                        .padding(horizontal = 4.dp)
                                ) {
                                    Text(
                                        text = preset.formattedFrequency,
                                        color = VwColors.PureWhite,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = preset.label.ifBlank { "P${preset.slot + 1}" },
                                        color = if (selected) VwColors.GtiRed else VwColors.TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Large Automotive Radio Tuning Bar: Seek << | -0.1 | FM/AM | +0.1 | Seek >>
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioControlTile(
                                label = null,
                                icon = Icons.Default.FastRewind,
                                highlighted = false,
                                onClick = onRadioSeekPrev,
                                modifier = Modifier.weight(1f)
                            )
                            RadioControlTile(
                                label = if (radioState.isAmBand) "-10" else "-0.1",
                                icon = null,
                                highlighted = false,
                                onClick = onRadioStepPrev,
                                modifier = Modifier.weight(0.9f)
                            )
                            RadioControlTile(
                                label = if (radioState.isAmBand) "AM / FM" else "FM / AM",
                                icon = null,
                                highlighted = true,
                                onClick = onRadioToggleBand,
                                modifier = Modifier.weight(1.2f)
                            )
                            RadioControlTile(
                                label = if (radioState.isAmBand) "+10" else "+0.1",
                                icon = null,
                                highlighted = false,
                                onClick = onRadioStepNext,
                                modifier = Modifier.weight(0.9f)
                            )
                            RadioControlTile(
                                label = null,
                                icon = Icons.Default.FastForward,
                                highlighted = false,
                                onClick = onRadioSeekNext,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else {
                        // -------- BT / ZLINK / MEDIA EXPANDED VIEW --------
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(VwColors.DeepBlack.copy(alpha = 0.85f))
                                .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp))
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Smartphone,
                                contentDescription = null,
                                tint = VwColors.GtiRed,
                                modifier = Modifier.size(14.dp)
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
}

@Composable
private fun RadioControlTile(
    label: String?,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(62.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (highlighted) VwColors.GraphiteActive else VwColors.DeepBlack.copy(alpha = 0.75f))
            .border(
                width = if (highlighted) 1.5.dp else 1.dp,
                color = if (highlighted) VwColors.GtiRed else VwColors.MetallicBorder,
                shape = RoundedCornerShape(6.dp)
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = VwColors.PureWhite,
                modifier = Modifier.size(34.dp)
            )
        } else if (label != null) {
            Text(
                text = label,
                color = VwColors.PureWhite,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp
            )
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
