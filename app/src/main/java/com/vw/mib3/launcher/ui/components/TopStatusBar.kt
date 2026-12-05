package com.vw.mib3.launcher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.SignalCellular4Bar
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.can.CarTelemetryState
import com.vw.mib3.launcher.data.system.SystemStatusState
import com.vw.mib3.launcher.ui.theme.VwColors
import kotlin.math.roundToInt

/**
 * 36dp VW MIB3 OEM top status bar:
 * - Left: Clean white VW emblem (plus subtle SIM or Update Available badge when active)
 * - Right: Cellular signal / LTE, Wi-Fi, Bluetooth, real CAN ambient temp (with weather fallback),
 *   vertical separator, and 12h digital clock.
 * - Bottom edge: Crisp thin GTI crimson hairline.
 */
@Composable
fun TopStatusBar(
    telemetry: CarTelemetryState,
    systemStatus: SystemStatusState,
    hasUpdateAvailable: Boolean = false,
    onUpdateBadgeClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val ambientTemp = telemetry.ambientTempC ?: systemStatus.fallbackWeatherTempC
    val tempLabel = if (ambientTemp != null) {
        "${ambientTemp.roundToInt()}${telemetry.ambientTempUnit}"
    } else {
        "--°C"
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .background(VwColors.DeepBlack.copy(alpha = 0.92f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: Pure white VW emblem + optional SIM / OTA update indicator
            Row(verticalAlignment = Alignment.CenterVertically) {
                VwLogo(size = 24.dp, tint = VwColors.PureWhite)
                if (telemetry.isSimulatorMode) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(VwColors.GtiRed.copy(alpha = 0.22f))
                            .border(1.dp, VwColors.GtiRed, RoundedCornerShape(3.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp)
                    ) {
                        Text(
                            text = "SIMULADOR",
                            color = VwColors.PureWhite,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.0.sp
                        )
                    }
                }
                if (hasUpdateAvailable) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(VwColors.GtiRed.copy(alpha = 0.28f))
                            .border(1.dp, VwColors.GtiRed, RoundedCornerShape(3.dp))
                            .clickable(onClick = onUpdateBadgeClick)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SystemUpdate,
                            contentDescription = "Actualización disponible",
                            tint = VwColors.PureWhite,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "ACTUALIZACIÓN",
                            color = VwColors.PureWhite,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp
                        )
                    }
                }
            }

            // Right: Signal + LTE, Wi-Fi, Bluetooth, Ambient Temp, Separator, Clock
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (systemStatus.cellularConnected) {
                            Icons.Default.SignalCellular4Bar
                        } else {
                            Icons.Default.SignalCellularOff
                        },
                        contentDescription = "Señal móvil",
                        tint = if (systemStatus.cellularConnected) VwColors.PureWhite else VwColors.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    if (systemStatus.cellularConnected) {
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "LTE",
                            color = VwColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Icon(
                    imageVector = if (systemStatus.wifiConnected) Icons.Default.Wifi else Icons.Default.WifiOff,
                    contentDescription = "Wi-Fi",
                    tint = if (systemStatus.wifiConnected) VwColors.PureWhite else VwColors.TextMuted,
                    modifier = Modifier.size(16.dp)
                )

                Icon(
                    imageVector = if (systemStatus.bluetoothEnabled) {
                        Icons.Default.Bluetooth
                    } else {
                        Icons.Default.BluetoothDisabled
                    },
                    contentDescription = "Bluetooth",
                    tint = if (systemStatus.bluetoothEnabled) VwColors.PureWhite else VwColors.TextMuted,
                    modifier = Modifier.size(16.dp)
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Thermostat,
                        contentDescription = "Temperatura exterior",
                        tint = VwColors.TextSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = tempLabel,
                        color = VwColors.PureWhite,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(15.dp)
                        .background(VwColors.MetallicBorder)
                )

                Text(
                    text = systemStatus.clockText,
                    color = VwColors.PureWhite,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.5.sp
                )
            }
        }

        // Crisp GTI crimson bottom hairline
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            VwColors.GtiRed.copy(alpha = 0.45f),
                            VwColors.GtiRed.copy(alpha = 0.90f),
                            VwColors.GtiRed.copy(alpha = 0.45f)
                        )
                    )
                )
        )
    }
}
