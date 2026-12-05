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
 * - Left Column (55% width): Vehicle Card (Speedometer + Red VW Gol Sedan 2D + RPM/Odo/Coolant)
 * - Right Column (45% width): Stacked Cluster Navigation Card + Now Playing Card
 */
@Composable
fun HomeScreen(
    telemetry: CarTelemetryState,
    navigation: NavigationState,
    nowPlaying: NowPlayingState,
    onPreviousTrack: () -> Unit,
    onPlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Left 55%: Vehicle Telemetry & 2D Gol Sedan Render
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
                modifier = Modifier
                    .weight(0.47f)
                    .fillMaxSize()
            )

            NowPlayingCard(
                nowPlaying = nowPlaying,
                onPrevious = onPreviousTrack,
                onPlayPause = onPlayPause,
                onNext = onNextTrack,
                modifier = Modifier
                    .weight(0.53f)
                    .fillMaxSize()
            )
        }
    }
}
