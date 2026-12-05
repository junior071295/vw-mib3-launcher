package com.vw.mib3.launcher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AirlineSeatReclineNormal
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.OilBarrel
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.can.CarTelemetryState
import com.vw.mib3.launcher.ui.components.MibPanel
import com.vw.mib3.launcher.ui.theme.VwColors
import java.text.NumberFormat
import java.util.Locale

/**
 * Extended VW Digital Cockpit / Trip Computer screen driven directly by Topway TS10 AIDL callbacks:
 * Battery voltage, remaining fuel, average & instant consumption, oil & coolant temperature,
 * trip counters, and visual telltale indicators (handbrake, seatbelts, lights, turn signals).
 */
@Composable
fun ClusterScreen(
    telemetry: CarTelemetryState,
    modifier: Modifier = Modifier
) {
    val numberFmt = NumberFormat.getIntegerInstance(Locale.US)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Top Strip: Live Visual Telltale Indicators
        MibPanel(
            modifier = Modifier
                .fillMaxWidth()
                .height(86.dp),
            borderColor = VwColors.MetallicBorder
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TelltaleBadge(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    label = "DIR. IZQ",
                    active = telemetry.leftTurnSignal || telemetry.hazardLights,
                    activeColor = VwColors.OkGreen
                )
                TelltaleBadge(
                    icon = Icons.Default.DoNotDisturbOn,
                    label = "FRENO MANO",
                    active = telemetry.handbrakeEngaged,
                    activeColor = VwColors.AlertRedBright
                )
                TelltaleBadge(
                    icon = Icons.Default.AirlineSeatReclineNormal,
                    label = "CINT. PILOTO",
                    active = telemetry.driverSeatbeltWarning,
                    activeColor = VwColors.AlertRedBright
                )
                TelltaleBadge(
                    icon = Icons.Default.AirlineSeatReclineNormal,
                    label = "CINT. COPIL.",
                    active = telemetry.passengerSeatbeltWarning,
                    activeColor = VwColors.AlertRedBright
                )
                TelltaleBadge(
                    icon = Icons.Default.Highlight,
                    label = "LUCES",
                    active = telemetry.headlightsOn,
                    activeColor = VwColors.OkGreen
                )
                TelltaleBadge(
                    icon = Icons.Default.Warning,
                    label = "INTERMIT.",
                    active = telemetry.hazardLights,
                    activeColor = VwColors.AlertRedBright
                )
                TelltaleBadge(
                    icon = Icons.Default.WaterDrop,
                    label = "LIMPIAPAR.",
                    active = telemetry.washingFluidWarning,
                    activeColor = VwColors.WarningAmber
                )
                TelltaleBadge(
                    icon = Icons.AutoMirrored.Filled.ArrowForward,
                    label = "DIR. DER",
                    active = telemetry.rightTurnSignal || telemetry.hazardLights,
                    activeColor = VwColors.OkGreen
                )
            }
        }

        // Row 1: Primary Mechanical & Energy Metrics
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val lowBattery = telemetry.voltageWarning || telemetry.batteryVoltage < 11.8f
            ClusterMetricCard(
                title = "VOLTAJE BATERÍA",
                value = String.format(Locale.US, "%.1f", telemetry.batteryVoltage),
                unit = telemetry.batteryVoltageUnit,
                subtitle = if (lowBattery) "ALERTA DE VOLTAJE" else "Sistema de carga normal",
                icon = Icons.Default.BatteryChargingFull,
                accentColor = if (lowBattery) VwColors.AlertRedBright else VwColors.OkGreen,
                highlightBorder = lowBattery,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )

            val lowFuel = telemetry.fuelVolumeLiters <= 7f || telemetry.oilWarning
            ClusterMetricCard(
                title = "COMBUSTIBLE RESTANTE",
                value = String.format(Locale.US, "%.1f", telemetry.fuelVolumeLiters),
                unit = telemetry.fuelVolumeUnit,
                subtitle = "Autonomía aprox: ${telemetry.rangeKm.toInt()} km",
                icon = Icons.Default.LocalGasStation,
                accentColor = if (lowFuel) VwColors.WarningAmber else VwColors.GtiRed,
                highlightBorder = lowFuel,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )

            ClusterMetricCard(
                title = "CONSUMO PROMEDIO",
                value = String.format(Locale.US, "%.1f", telemetry.avgFuelConsumption),
                unit = telemetry.fuelConsumptionUnit,
                subtitle = String.format(Locale.US, "Viaje actual: %.1f %s", telemetry.tripAvgFuelConsumption, telemetry.fuelConsumptionUnit),
                icon = Icons.Default.Speed,
                accentColor = VwColors.PureWhite,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )

            ClusterMetricCard(
                title = "CONSUMO INSTANTÁNEO",
                value = String.format(Locale.US, "%.1f", telemetry.instantFuelConsumption),
                unit = telemetry.fuelConsumptionUnit,
                subtitle = "${telemetry.speedKmh} km/h  •  ${telemetry.engineRpm} RPM",
                icon = Icons.Default.DirectionsCar,
                accentColor = VwColors.GtiRed,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }

        // Row 2: Thermal & Trip Computer Metrics
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val hotWater = telemetry.waterTempC >= 105
            ClusterMetricCard(
                title = "TEMP. ANTICONGELANTE",
                value = "${telemetry.waterTempC}",
                unit = telemetry.waterTempUnit,
                subtitle = if (hotWater) "SOBRECALENTAMIENTO" else "Rango óptimo 85–95 °C",
                icon = Icons.Default.Thermostat,
                accentColor = if (hotWater) VwColors.AlertRedBright else VwColors.CoolBlue,
                highlightBorder = hotWater,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )

            val hotOil = telemetry.oilTempC >= 120f
            ClusterMetricCard(
                title = "TEMP. ACEITE MOTOR",
                value = "${telemetry.oilTempC.toInt()}",
                unit = "°C",
                subtitle = if (hotOil) "TEMPERATURA ALTA" else "Lubricación nominal",
                icon = Icons.Default.OilBarrel,
                accentColor = if (hotOil) VwColors.AlertRedBright else VwColors.WarningAmber,
                highlightBorder = hotOil,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )

            ClusterMetricCard(
                title = "VIAJE ACTUAL",
                value = "${telemetry.drivenDistanceKm}",
                unit = "km",
                subtitle = "Tiempo: ${formatMinutes(telemetry.drivingTimeMinutes)}  •  Marcha: ${formatGear(telemetry.gear, telemetry.reverseGear)}",
                icon = Icons.Default.Timer,
                accentColor = VwColors.PureWhite,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )

            ClusterMetricCard(
                title = "ODÓMETRO & BUS CAN",
                value = numberFmt.format(telemetry.totalMileageKm.toLong()),
                unit = telemetry.totalMileageUnit,
                subtitle = when {
                    telemetry.isSimulatorMode -> "Fuente: Modo Simulador"
                    telemetry.isConnected -> if (telemetry.isUsingOdometerFallback) "CAN Activo (Odómetro est.)" else "CAN Topway TS10 Activo"
                    else -> "CAN desconectado (Fallback)"
                },
                icon = Icons.Default.Speed,
                accentColor = if (telemetry.isConnected) VwColors.OkGreen else VwColors.TextSecondary,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }
    }
}

@Composable
private fun TelltaleBadge(
    icon: ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color
) {
    val tint = if (active) activeColor else VwColors.TextMuted.copy(alpha = 0.45f)
    val bg = if (active) activeColor.copy(alpha = 0.14f) else VwColors.DeepBlack.copy(alpha = 0.5f)
    val border = if (active) activeColor else VwColors.MetallicBorder.copy(alpha = 0.6f)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .width(126.dp)
            .height(62.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            color = if (active) VwColors.PureWhite else VwColors.TextMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.9.sp
        )
    }
}

@Composable
private fun ClusterMetricCard(
    title: String,
    value: String,
    unit: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    modifier: Modifier = Modifier,
    highlightBorder: Boolean = false
) {
    MibPanel(
        modifier = modifier,
        borderColor = if (highlightBorder) accentColor else VwColors.MetallicBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(18.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    color = VwColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(22.dp)
                )
            }

            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = value,
                    color = VwColors.PureWhite,
                    fontSize = 44.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1).sp
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = unit,
                    color = accentColor,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 7.dp)
                )
            }

            Column {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(accentColor.copy(alpha = 0.55f))
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = subtitle,
                    color = VwColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

private fun formatMinutes(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) "${h}h ${m}m" else "${m} min"
}

private fun formatGear(gear: Int, reverse: Boolean): String {
    if (reverse) return "R"
    return when (gear) {
        0 -> "P/N"
        1 -> "1ª"
        2 -> "2ª"
        3 -> "3ª"
        4 -> "4ª"
        5 -> "5ª"
        6 -> "6ª"
        else -> "D"
    }
}
