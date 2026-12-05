package com.vw.mib3.launcher.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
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

/**
 * Main VW MIB3 Home Screen:
 * - Standard mode: 55% Vehicle Card + 45% Stacked Navigation & Now Playing Cards.
 * - Expanded Now Playing mode (triggered by tapping the album cover): occupies the central area
 *   smoothly while ALWAYS keeping the 36dp TopStatusBar and 72dp BottomDock visible and interactive.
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
    Crossfade(
        targetState = isNowPlayingExpanded,
        animationSpec = tween(durationMillis = 220),
        label = "home_now_playing_expand",
        modifier = modifier.fillMaxSize()
    ) { expanded ->
        if (expanded) {
            ExpandedNowPlayingView(
                nowPlaying = nowPlaying,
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
                // Left 55%: Live Vehicle Telemetry & Studio Red VW Gol Sedan
                VehicleCard(
                    telemetry = telemetry,
                    modifier = Modifier
                        .weight(0.55f)
                        .fillMaxHeight()
                )

                // Right 45%: Stacked Live Navigation (Top) + Now Playing (Bottom)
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
