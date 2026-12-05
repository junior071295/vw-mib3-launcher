package com.vw.mib3.launcher.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.NotificationsOff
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.navigation.ManeuverDirection
import com.vw.mib3.launcher.data.navigation.NavigationState
import com.vw.mib3.launcher.ui.theme.VwColors

/**
 * Top-Right Cluster-Style Navigation Card matching the VW MIB3 reference design.
 * - Live Route (Priority 1: ZLink Android Auto/CarPlay; Priority 2: Google Maps / Waze):
 *   Upper black inset panel with bold turn arrow + distance/street; lower bar split into ETA & Destination.
 * - No Active Route: Clean "Sin ruta activa" state with quick-launch buttons for ZLink, Maps & Waze
 *   (and a direct button to grant Notification Listener permission if not yet granted).
 */
@Composable
fun NavigationCard(
    navigation: NavigationState,
    notificationAccessGranted: Boolean,
    onOpenZLink: () -> Unit,
    onOpenGoogleMaps: () -> Unit,
    onOpenWaze: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    MibPanel(
        modifier = modifier,
        borderColor = if (navigation.hasActiveRoute) VwColors.GtiRed.copy(alpha = 0.72f) else VwColors.MetallicBorder
    ) {
        if (navigation.hasActiveRoute) {
            ActiveNavigationContent(navigation = navigation)
        } else {
            IdleNavigationContent(
                notificationAccessGranted = notificationAccessGranted,
                onOpenZLink = onOpenZLink,
                onOpenGoogleMaps = onOpenGoogleMaps,
                onOpenWaze = onOpenWaze,
                onOpenNotificationSettings = onOpenNotificationSettings
            )
        }
    }
}

@Composable
private fun ActiveNavigationContent(navigation: NavigationState) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(10.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Upper black inset instruction box matching reference screenshot
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xFF070707))
                .border(1.dp, VwColors.MetallicBorder.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Large maneuver arrow with subtle red halo (or live notification maneuver bitmap)
            Box(
                modifier = Modifier.size(92.dp),
                contentAlignment = Alignment.Center
            ) {
                val bmp = navigation.maneuverBitmap
                if (bmp != null) {
                    val imgBmp = remember(bmp) { bmp.asImageBitmap() }
                    Image(
                        bitmap = imgBmp,
                        contentDescription = "Maniobra",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(76.dp)
                    )
                } else {
                    // Red outer glow + crisp pure white arrow
                    Icon(
                        imageVector = maneuverIcon(navigation.maneuver),
                        contentDescription = null,
                        tint = VwColors.GtiRed.copy(alpha = 0.65f),
                        modifier = Modifier.size(86.dp)
                    )
                    Icon(
                        imageVector = maneuverIcon(navigation.maneuver),
                        contentDescription = "Dirección",
                        tint = VwColors.PureWhite,
                        modifier = Modifier.size(78.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            // Right: Bold Distance + Street Instruction
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = navigation.distanceText,
                    color = VwColors.PureWhite,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = navigation.streetInstruction,
                    color = VwColors.PureWhite.copy(alpha = 0.90f),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 25.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Lower split strip: ETA left | vertical divider | Red pin + Destination right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.width(106.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "ETA:",
                    color = VwColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal
                )
                Text(
                    text = navigation.etaText.ifBlank { "--" },
                    color = VwColors.PureWhite,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight(0.75f)
                    .background(VwColors.MetallicBorder)
            )

            Spacer(modifier = Modifier.width(12.dp))

            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.LocationOn,
                    contentDescription = null,
                    tint = VwColors.GtiRed,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(
                        text = "Destino: ${navigation.destinationText}",
                        color = VwColors.PureWhite,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (navigation.sourceApp.isNotBlank()) {
                        Text(
                            text = navigation.sourceApp,
                            color = VwColors.TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IdleNavigationContent(
    notificationAccessGranted: Boolean,
    onOpenZLink: () -> Unit,
    onOpenGoogleMaps: () -> Unit,
    onOpenWaze: () -> Unit,
    onOpenNotificationSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF0A0A0A))
                    .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(6.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Navigation,
                    contentDescription = null,
                    tint = VwColors.GtiRed,
                    modifier = Modifier.size(30.dp)
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Sin ruta activa",
                    color = VwColors.PureWhite,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (notificationAccessGranted) {
                        "Inicia una ruta en ZLink, Google Maps o Waze"
                    } else {
                        "Activa el acceso a notificaciones para leer rutas en vivo"
                    },
                    color = VwColors.TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 2
                )
            }
        }

        if (!notificationAccessGranted) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(VwColors.GtiRed.copy(alpha = 0.20f))
                    .border(1.dp, VwColors.GtiRed, RoundedCornerShape(4.dp))
                    .clickable(onClick = onOpenNotificationSettings)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.NotificationsOff,
                    contentDescription = null,
                    tint = VwColors.PureWhite,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "HABILITAR ACCESO A NOTIFICACIONES",
                    color = VwColors.PureWhite,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
            }
        }

        // Quick-launch navigation shortcuts
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            NavQuickButton(
                label = "ZLink",
                highlighted = true,
                onClick = onOpenZLink,
                modifier = Modifier.weight(1f)
            )
            NavQuickButton(
                label = "Google Maps",
                highlighted = false,
                onClick = onOpenGoogleMaps,
                modifier = Modifier.weight(1f)
            )
            NavQuickButton(
                label = "Waze",
                highlighted = false,
                onClick = onOpenWaze,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun NavQuickButton(
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier = modifier
            .height(42.dp)
            .clip(shape)
            .background(if (highlighted) VwColors.GraphiteActive else Color(0xFF0A0A0A))
            .border(
                width = 1.dp,
                color = if (highlighted) VwColors.GtiRed else VwColors.MetallicBorder,
                shape = shape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = VwColors.PureWhite,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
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
