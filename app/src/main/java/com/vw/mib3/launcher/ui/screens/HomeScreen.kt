package com.vw.mib3.launcher.ui.screens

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
import com.vw.mib3.launcher.ui.components.NavigationCard
import com.vw.mib3.launcher.ui.components.NowPlayingCard
import com.vw.mib3.launcher.ui.components.VehicleCard

/**
 * Main VW MIB3 Home Screen split:
 * - Left Column (55% width): Live Vehicle Card fed by TopwayCanRepository StateFlow
 * - Right Column (45% width): Stacked Live Navigation Card + Now Playing Card
 */
@Composable
fun HomeScreen(
    telemetry: CarTelemetryState,
    navigation: NavigationState,
    nowPlaying: NowPlayingState,
    notificationAccessGranted: Boolean,
    onPreviousTrack: () -> Unit,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onOpenZLink: () -> Unit,
    onOpenGoogleMaps: () -> Unit,
    onOpenWaze: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Left 55%: Vehicle Telemetry & Studio Red VW Gol Sedan
        VehicleCard(
            telemetry = telemetry,
            modifier = Modifier
                .weight(0.55f)
                .fillMaxHeight()
        )

        // Right 45%: Stacked Navigation (Top) + Now Playing (Bottom)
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
