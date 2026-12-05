package com.vw.mib3.launcher.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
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
import com.vw.mib3.launcher.ui.components.ExpandedNowPlayingView
import com.vw.mib3.launcher.ui.components.NavigationCard
import com.vw.mib3.launcher.ui.components.NowPlayingCard
import com.vw.mib3.launcher.ui.components.VehicleCard
import com.vw.mib3.launcher.ui.components.rememberSharedMotionPlayer

/**
 * Main VW MIB3 Home Screen:
 * Hoists a single shared ExoPlayer instance so tapping the album cover smoothly animates
 * between Home and Expanded Now Playing with ZERO pause or video reload.
 */
@Composable
fun HomeScreen(
    telemetry: CarTelemetryState,
    navigation: NavigationState,
    nowPlaying: NowPlayingState,
    isNowPlayingExpanded: Boolean,
    spatialDspEnabled: Boolean,
    notificationAccessGranted: Boolean,
    onToggleNowPlayingExpanded: () -> Unit,
    onToggleSpatialDsp: () -> Unit,
    onPreviousTrack: () -> Unit,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onOpenZLink: () -> Unit,
    onOpenGoogleMaps: () -> Unit,
    onOpenWaze: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Hoisted single ExoPlayer for the active animated cover: never pauses/reloads on expand!
    val sharedMotionPlayer = rememberSharedMotionPlayer(nowPlaying.animatedArtworkPath)

    AnimatedContent(
        targetState = isNowPlayingExpanded,
        transitionSpec = {
            (fadeIn(tween(240)) + scaleIn(initialScale = 0.96f, animationSpec = tween(240)))
                .togetherWith(
                    fadeOut(tween(170)) + scaleOut(targetScale = 0.98f, animationSpec = tween(170))
                )
        },
        label = "home_expand_transition",
        modifier = modifier.fillMaxSize()
    ) { expanded ->
        if (expanded) {
            ExpandedNowPlayingView(
                nowPlaying = nowPlaying,
                sharedMotionPlayer = sharedMotionPlayer,
                spatialDspEnabled = spatialDspEnabled,
                onCollapse = onToggleNowPlayingExpanded,
                onToggleSpatialDsp = onToggleSpatialDsp,
                onPrevious = onPreviousTrack,
                onPlayPause = onPlayPause,
                onNext = onNextTrack,
                onSeekTo = onSeekTo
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

                Column(
                    modifier = Modifier
                        .weight(0.45f)
                        .fillMaxHeight(),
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
                        sharedMotionPlayer = sharedMotionPlayer,
                        notificationAccessGranted = notificationAccessGranted,
                        onArtworkClick = onToggleNowPlayingExpanded,
                        onPrevious = onPreviousTrack,
                        onPlayPause = onPlayPause,
                        onNext = onNextTrack,
                        onOpenNotificationSettings = onOpenNotificationSettings,
                        modifier = Modifier
                            .weight(0.51f)
                            .fillMaxSize()
                    )
                }
            }
        }
    }
}
