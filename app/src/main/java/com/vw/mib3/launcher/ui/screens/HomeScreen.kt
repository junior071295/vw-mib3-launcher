package com.vw.mib3.launcher.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vw.mib3.launcher.data.can.CarTelemetryState
import com.vw.mib3.launcher.data.media.NowPlayingState
import com.vw.mib3.launcher.data.navigation.NavigationState
import com.vw.mib3.launcher.data.radio.RadioState
import com.vw.mib3.launcher.ui.components.ExpandedNowPlayingView
import com.vw.mib3.launcher.ui.components.HeroNowPlayingCard
import com.vw.mib3.launcher.ui.components.NavigationCard
import com.vw.mib3.launcher.ui.components.NowPlayingCard
import com.vw.mib3.launcher.ui.components.VehicleCard
import com.vw.mib3.launcher.ui.components.rememberSharedMotionPlayer

/**
 * Main VW MIB3 Home Screen:
 * - Left 55%: Vehicle Card (Speedometer, Red VW Gol Sedan, RPM/Odometer/Temp)
 * - Right 45%:
 *     * When a navigation route IS active -> Stacked NavigationCard + Compact NowPlayingCard.
 *     * When NO navigation route is active -> Full-height HeroNowPlayingCard prioritizing large artwork!
 * - Supports seamless switching between Bluetooth/ZLink/App Media and Native FM/AM Radio + RDS.
 * - Shares ONE continuous ExoPlayer instance across Hero/Compact/Expanded views so animated covers
 *   never pause or reload on tap.
 */
@Composable
fun HomeScreen(
    telemetry: CarTelemetryState,
    navigation: NavigationState,
    nowPlaying: NowPlayingState,
    radioState: RadioState,
    isNowPlayingExpanded: Boolean,
    spatialDspEnabled: Boolean,
    notificationAccessGranted: Boolean,
    onToggleNowPlayingExpanded: () -> Unit,
    onSelectRadioMode: (Boolean) -> Unit,
    onToggleSpatialDsp: () -> Unit,
    onPreviousTrack: () -> Unit,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onRadioSeekPrev: () -> Unit,
    onRadioStepPrev: () -> Unit,
    onRadioToggleBand: () -> Unit,
    onRadioStepNext: () -> Unit,
    onRadioSeekNext: () -> Unit,
    onRadioTuneFraction: (Float) -> Unit,
    onRadioSelectPreset: (Int) -> Unit,
    onRadioSavePreset: (Int) -> Unit,
    onOpenZLink: () -> Unit,
    onOpenGoogleMaps: () -> Unit,
    onOpenWaze: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeAnimatedPath = if (radioState.isRadioAudioActive) {
        radioState.animatedArtworkPath
    } else {
        nowPlaying.animatedArtworkPath
    }
    val sharedMotionPlayer = rememberSharedMotionPlayer(activeAnimatedPath)

    AnimatedContent(
        targetState = isNowPlayingExpanded,
        transitionSpec = {
            (fadeIn(com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultEffectsFloat()) +
                scaleIn(
                    initialScale = 0.93f,
                    animationSpec = com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultSpatialFloat()
                ))
                .togetherWith(
                    fadeOut(com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultEffectsFloat()) +
                        scaleOut(
                            targetScale = 0.95f,
                            animationSpec = com.vw.mib3.launcher.ui.theme.VwExpressiveMotion.defaultSpatialFloat()
                        )
                )
        },
        label = "home_expand_transition",
        modifier = modifier.fillMaxSize()
    ) { expanded ->
        if (expanded) {
            ExpandedNowPlayingView(
                nowPlaying = nowPlaying,
                radioState = radioState,
                sharedMotionPlayer = sharedMotionPlayer,
                spatialDspEnabled = spatialDspEnabled,
                onCollapse = onToggleNowPlayingExpanded,
                onSelectRadioMode = onSelectRadioMode,
                onToggleSpatialDsp = onToggleSpatialDsp,
                onPrevious = onPreviousTrack,
                onPlayPause = onPlayPause,
                onNext = onNextTrack,
                onSeekTo = onSeekTo,
                onRadioSeekPrev = onRadioSeekPrev,
                onRadioStepPrev = onRadioStepPrev,
                onRadioToggleBand = onRadioToggleBand,
                onRadioStepNext = onRadioStepNext,
                onRadioSeekNext = onRadioSeekNext,
                onRadioTuneFraction = onRadioTuneFraction,
                onRadioSelectPreset = onRadioSelectPreset,
                onRadioSavePreset = onRadioSavePreset
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                VehicleCard(
                    telemetry = telemetry,
                    modifier = Modifier
                        .weight(0.55f)
                        .fillMaxHeight()
                )

                // Right Column (45%): Dynamic Navigation+Media split OR Full-Height Hero Now Playing
                Box(
                    modifier = Modifier
                        .weight(0.45f)
                        .fillMaxHeight()
                ) {
                    AnimatedContent(
                        targetState = navigation.hasActiveRoute,
                        transitionSpec = {
                            fadeIn(tween(260)).togetherWith(fadeOut(tween(200)))
                        },
                        label = "right_column_route_mode",
                        modifier = Modifier.fillMaxSize()
                    ) { hasRoute ->
                        if (hasRoute) {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                NavigationCard(
                                    navigation = navigation,
                                    notificationAccessGranted = notificationAccessGranted,
                                    onOpenZLink = onOpenZLink,
                                    onOpenGoogleMaps = onOpenGoogleMaps,
                                    onOpenWaze = onOpenWaze,
                                    onOpenNotificationSettings = onOpenNotificationSettings,
                                    modifier = Modifier
                                        .weight(0.49f)
                                        .fillMaxSize()
                                )

                                NowPlayingCard(
                                    nowPlaying = nowPlaying,
                                    radioState = radioState,
                                    sharedMotionPlayer = sharedMotionPlayer,
                                    notificationAccessGranted = notificationAccessGranted,
                                    onArtworkClick = onToggleNowPlayingExpanded,
                                    onSelectRadioMode = onSelectRadioMode,
                                    onPrevious = onPreviousTrack,
                                    onPlayPause = onPlayPause,
                                    onNext = onNextTrack,
                                    onRadioSeekPrev = onRadioSeekPrev,
                                    onRadioToggleBand = onRadioToggleBand,
                                    onRadioSeekNext = onRadioSeekNext,
                                    onOpenNotificationSettings = onOpenNotificationSettings,
                                    modifier = Modifier
                                        .weight(0.51f)
                                        .fillMaxSize()
                                )
                            }
                        } else {
                            HeroNowPlayingCard(
                                nowPlaying = nowPlaying,
                                radioState = radioState,
                                sharedMotionPlayer = sharedMotionPlayer,
                                notificationAccessGranted = notificationAccessGranted,
                                onArtworkClick = onToggleNowPlayingExpanded,
                                onSelectRadioMode = onSelectRadioMode,
                                onPrevious = onPreviousTrack,
                                onPlayPause = onPlayPause,
                                onNext = onNextTrack,
                                onRadioSeekPrev = onRadioSeekPrev,
                                onRadioToggleBand = onRadioToggleBand,
                                onRadioSeekNext = onRadioSeekNext,
                                onOpenNotificationSettings = onOpenNotificationSettings,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}
