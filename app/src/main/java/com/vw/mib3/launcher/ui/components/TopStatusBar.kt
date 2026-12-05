package com.vw.mib3.launcher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.SignalCellular4Bar
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.can.CarTelemetryState
import com.vw.mib3.launcher.data.system.SystemStatusState
import com.vw.mib3.launcher.ui.theme.VwColors
import java.util.Locale

/**
 * 36dp VW MIB3 OEM top status bar:
 * - Left: White VW logo + subtle MIB3/CAN status badge
 * - Right: Signal, Wi-Fi, Bluetooth, real CAN ambient temp (with GPS/weather fallback), digital clock
 */
@Composable
fun TopStatusBar(
    telemetry: CarTelemetryState,
    systemStatus: SystemStatusState,
    modifier: Modifier = Modifier
) {
    val ambientTemp = telemetry.ambientTempC ?: systemStatus.fallbackWeatherTempC
    val tempLabel = if (ambientTemp != null) {
        String.format(Locale.US, "%.1f%s", ambientTemp, telemetry.ambientTempUnit)
    } else {
        "--°C"
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .background(VwColors.PianoBlack85)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: VW Logo + subtle model/mode badge
            Row(verticalAlignment = Alignment.CenterVertically) {
                VwLogo(size = 22.dp, tint = VwColors.PureWhite)
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "VW GOL MIB3",
                    color = VwColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.6.sp
                )
                if (telemetry.isSimulatorMode) {
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "SIMULADOR",
                        color = VwColors.GtiRed,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                }
            }

            // Right: Signal, Wi-Fi, Bluetooth, Ambient Temp, Digital Clock
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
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

                // Ambient temperature (CAN onAmbient_Temp with weather/GPS fallback)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Thermostat,
                        contentDescription = "Temperatura exterior",
                        tint = if (telemetry.ambientTempC != null) VwColors.GtiRed else VwColors.TextSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = tempLabel,
                        color = VwColors.PureWhite,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.4.sp
                    )
                }

                // Vertical separator
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(14.dp)
                        .background(VwColors.MetallicBorder)
                )

                // Digital Clock
                Text(
                    text = systemStatus.clockText,
                    color = VwColors.PureWhite,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.0.sp
                )
            }
        }

        // Bottom hairline divider
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(1.dp)
                .background(VwColors.MetallicBorder)
        )
    }
}
