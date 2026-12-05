package com.vw.mib3.launcher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.RoundaboutRight
import androidx.compose.material.icons.filled.Straight
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.navigation.ManeuverDirection
import com.vw.mib3.launcher.data.navigation.NavigationState
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Top-Right Cluster-Style Navigation Card fed by NavigationNotificationListenerService
 * (Google Maps / Waze live guidance, or simulated demo cues when no route is active).
 */
@Composable
fun NavigationCard(
    navigation: NavigationState,
    modifier: Modifier = Modifier
) {
    MibPanel(
        modifier = modifier,
        borderColor = if (navigation.isLiveRoute) VwColors.GtiRed.copy(alpha = 0.8f) else VwColors.MetallicBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Card Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Navigation,
                        contentDescription = null,
                        tint = VwColors.GtiRed,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "NAVEGACIÓN",
                        color = VwColors.PureWhite,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.6.sp
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(
                            if (navigation.isLiveRoute) {
                                VwColors.GtiRed.copy(alpha = 0.20f)
                            } else {
                                VwColors.GraphiteActive
                            }
                        )
                        .border(
                            width = 1.dp,
                            color = if (navigation.isLiveRoute) VwColors.GtiRed else VwColors.MetallicBorder,
                            shape = RoundedCornerShape(3.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = navigation.sourceApp.uppercase(),
                        color = if (navigation.isLiveRoute) VwColors.PureWhite else VwColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.0.sp
                    )
                }
            }

            // Main Turn-by-Turn Row: Large Arrow Left + Distance & Street Right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(86.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(VwColors.DeepBlack)
                        .border(1.dp, VwColors.GtiRed.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = maneuverIcon(navigation.maneuver),
                        contentDescription = "Dirección",
                        tint = VwColors.PureWhite,
                        modifier = Modifier.size(58.dp)
                    )
                }

                Spacer(modifier = Modifier.width(18.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = navigation.distanceText,
                        color = VwColors.PureWhite,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = navigation.streetInstruction,
                        color = VwColors.TextSecondary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 22.sp
                    )
                }
            }

            // Bottom Footer: ETA, Remaining Time & Destination
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(VwColors.DeepBlack.copy(alpha = 0.72f))
                    .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "ETA ",
                        color = VwColors.GtiRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = navigation.etaText,
                        color = VwColors.PureWhite,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "  •  ${navigation.remainingTimeText}",
                        color = VwColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Text(
                    text = navigation.destinationText,
                    color = VwColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp)
                )
            }
        }
    }
}

private fun maneuverIcon(maneuver: ManeuverDirection): ImageVector = when (maneuver) {
    ManeuverDirection.STRAIGHT -> Icons.Default.Straight
    ManeuverDirection.TURN_LEFT -> Icons.Default.TurnLeft
    ManeuverDirection.TURN_RIGHT -> Icons.Default.TurnRight
    ManeuverDirection.SLIGHT_LEFT -> Icons.Default.TurnSlightLeft
    ManeuverDirection.SLIGHT_RIGHT -> Icons.Default.TurnSlightRight
    ManeuverDirection.UTURN -> Icons.Default.UTurnLeft
    ManeuverDirection.ROUNDABOUT -> Icons.Default.RoundaboutRight
    ManeuverDirection.MERGE -> Icons.Default.Merge
    ManeuverDirection.ARRIVE -> Icons.Default.Flag
}
