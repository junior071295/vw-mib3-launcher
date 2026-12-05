package com.vw.mib3.launcher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.can.CarTelemetryState
import com.vw.mib3.launcher.data.prefs.LauncherSettings
import com.vw.mib3.launcher.ui.components.MibPanel
import com.vw.mib3.launcher.ui.theme.VwColors
import com.vw.mib3.launcher.viewmodel.ArtworkCacheSummary
import java.util.Locale

/**
 * Settings & CAN Bus Simulator Screen:
 * - Left: Server URL, Manual Base Odometer Fallback, Factory Topway CAN Settings (`com.tw.car/.VWActivitySeting`),
 *   Android Settings, Notification Listener & Audio Visualizer permissions, Wi-Fi Motion Artwork cache status.
 * - Right: Simulator Mode toggle (OFF by default) with live sliders & switches for RPM, speed, temps,
 *   odometer, doors, and cluster telltales (including Líq. Limpiaparabrisas).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: LauncherSettings,
    telemetry: CarTelemetryState,
    artworkCacheSummary: ArtworkCacheSummary,
    notificationAccessGranted: Boolean,
    audioPermissionGranted: Boolean,
    onSaveServerUrl: (String) -> Unit,
    onSaveBaseOdometer: (Double) -> Unit,
    onToggleSimulator: (Boolean) -> Unit,
    onUpdateSimulator: ((CarTelemetryState) -> CarTelemetryState) -> Unit,
    onOpenFactoryCanSettings: () -> Unit,
    onOpenAndroidSettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onTriggerWifiArtworkSync: () -> Unit,
    modifier: Modifier = Modifier
) {
    var urlInput by remember { mutableStateOf(settings.serverBaseUrl) }
    var odoInput by remember { mutableStateOf(settings.baseOdometerKm.toInt().toString()) }
    var savedNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(settings.serverBaseUrl) {
        urlInput = settings.serverBaseUrl
    }
    LaunchedEffect(settings.baseOdometerKm) {
        odoInput = settings.baseOdometerKm.toInt().toString()
    }

    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Left Column (48%): Server, Odometer Fallback, Shortcuts & Wi-Fi Artwork Cache
        MibPanel(
            modifier = Modifier
                .weight(0.48f)
                .fillMaxHeight()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "CONFIGURACIÓN DEL SISTEMA",
                    color = VwColors.PureWhite,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp
                )

                // Server URL
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "SERVIDOR LOCAL DE SERVICIOS / TELEMETRÍA (HTTP POST)",
                        color = VwColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.0.sp
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            singleLine = true,
                            colors = textFieldColors(),
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.weight(1f)
                        )
                        ActionPillButton(
                            label = "GUARDAR",
                            highlighted = true,
                            onClick = {
                                onSaveServerUrl(urlInput)
                                savedNotice = "URL del servidor actualizada."
                            }
                        )
                    }
                }

                // Base Odometer Fallback
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "ODÓMETRO BASE MANUAL (FALLBACK SI CAN = -1 O 0)",
                        color = VwColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.0.sp
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = odoInput,
                            onValueChange = { odoInput = it.filter { ch -> ch.isDigit() } },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            suffix = { Text("km", color = VwColors.TextSecondary) },
                            colors = textFieldColors(),
                            shape = RoundedCornerShape(4.dp),
                            modifier = Modifier.weight(1f)
                        )
                        ActionPillButton(
                            label = "APLICAR",
                            highlighted = true,
                            onClick = {
                                val parsed = odoInput.toDoubleOrNull()
                                if (parsed != null) {
                                    onSaveBaseOdometer(parsed)
                                    savedNotice = "Odómetro base establecido en ${parsed.toInt()} km."
                                }
                            }
                        )
                    }
                }

                if (!savedNotice.isNullOrBlank()) {
                    Text(
                        text = savedNotice!!,
                        color = VwColors.OkGreen,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // OEM & System Shortcuts
                Text(
                    text = "ACCESOS DIRECTOS Y PERMISOS",
                    color = VwColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.0.sp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ShortcutTile(
                        title = "Ajustes CAN Fábrica",
                        subtitle = "com.tw.car/.VWActivitySeting",
                        icon = Icons.Default.DirectionsCar,
                        accent = true,
                        onClick = onOpenFactoryCanSettings,
                        modifier = Modifier.weight(1f)
                    )
                    ShortcutTile(
                        title = "Ajustes Android",
                        subtitle = "Red, Bluetooth, Pantalla",
                        icon = Icons.Default.Settings,
                        accent = false,
                        onClick = onOpenAndroidSettings,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ShortcutTile(
                        title = "Notificaciones / Media",
                        subtitle = if (notificationAccessGranted) "Activo (ZLink/Maps/Waze)" else "Tocar para habilitar",
                        icon = Icons.Default.NotificationsActive,
                        accent = !notificationAccessGranted,
                        onClick = onOpenNotificationSettings,
                        modifier = Modifier.weight(1f)
                    )
                    ShortcutTile(
                        title = "Visualizador Audio",
                        subtitle = if (audioPermissionGranted) "Permiso concedido" else "Usando fallback respiración",
                        icon = Icons.Default.GraphicEq,
                        accent = !audioPermissionGranted,
                        onClick = onRequestAudioPermission,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Wi-Fi Motion Artwork Cache Box
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp))
                        .background(VwColors.DeepBlack.copy(alpha = 0.78f))
                        .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Wifi,
                                contentDescription = null,
                                tint = VwColors.GtiRed,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "CACHÉ CARÁTULAS ANIMADAS (SOLO WI-FI)",
                                color = VwColors.PureWhite,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "En caché: ${artworkCacheSummary.cachedCount}  •  Pendientes: ${artworkCacheSummary.pendingCount}  •  No disp.: ${artworkCacheSummary.unavailableCount}",
                            color = VwColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }

                    ActionPillButton(
                        label = "SYNC WI-FI",
                        highlighted = false,
                        onClick = onTriggerWifiArtworkSync
                    )
                }
            }
        }

        // Right Column (52%): Interactive CAN Bus Simulator Mode (OFF by default)
        MibPanel(
            modifier = Modifier
                .weight(0.52f)
                .fillMaxHeight(),
            borderColor = if (settings.isSimulatorEnabled) VwColors.GtiRed else VwColors.MetallicBorder
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "MODO SIMULADOR CAN BUS",
                            color = VwColors.PureWhite,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.4.sp
                        )
                        Text(
                            text = "Desactivado por defecto. Actívalo solo para pruebas sin vehículo.",
                            color = VwColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }

                    Switch(
                        checked = settings.isSimulatorEnabled,
                        onCheckedChange = onToggleSimulator,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = VwColors.PureWhite,
                            checkedTrackColor = VwColors.GtiRed,
                            uncheckedThumbColor = VwColors.TextSecondary,
                            uncheckedTrackColor = VwColors.GraphiteActive
                        )
                    )
                }

                // Sliders
                SimSlider(
                    label = "Velocidad",
                    valueText = "${telemetry.speedKmh} km/h",
                    value = telemetry.speedKmh.toFloat(),
                    range = 0f..240f,
                    enabled = settings.isSimulatorEnabled,
                    onValueChange = { v -> onUpdateSimulator { it.copy(speedKmh = v.toInt()) } }
                )

                SimSlider(
                    label = "RPM Motor",
                    valueText = "${telemetry.rpm} RPM",
                    value = telemetry.rpm.toFloat(),
                    range = 0f..8000f,
                    enabled = settings.isSimulatorEnabled,
                    onValueChange = { v -> onUpdateSimulator { it.copy(rpm = v.toInt()) } }
                )

                SimSlider(
                    label = "Temp. Refrigerante",
                    valueText = "${telemetry.coolantTempC} °C",
                    value = telemetry.coolantTempC.toFloat().coerceIn(50f, 130f),
                    range = 50f..130f,
                    enabled = settings.isSimulatorEnabled,
                    onValueChange = { v -> onUpdateSimulator { it.copy(coolantTempC = v.toInt()) } }
                )

                SimSlider(
                    label = "Temp. Exterior",
                    valueText = String.format(Locale.US, "%.1f °C", telemetry.ambientTempC ?: 21f),
                    value = (telemetry.ambientTempC ?: 21f).coerceIn(-5f, 45f),
                    range = -5f..45f,
                    enabled = settings.isSimulatorEnabled,
                    onValueChange = { v -> onUpdateSimulator { it.copy(ambientTempC = v) } }
                )

                SimSlider(
                    label = "Odómetro Simulado",
                    valueText = "${telemetry.odometerKm.toInt()} km",
                    value = telemetry.odometerKm.toFloat().coerceIn(0f, 300_000f),
                    range = 0f..300_000f,
                    enabled = settings.isSimulatorEnabled,
                    onValueChange = { v -> onUpdateSimulator { it.copy(odometerKm = v.toDouble()) } }
                )

                SimSlider(
                    label = "Voltaje Batería",
                    valueText = String.format(Locale.US, "%.1f V", telemetry.batteryVoltage),
                    value = telemetry.batteryVoltage.coerceIn(10.5f, 15.0f),
                    range = 10.5f..15.0f,
                    enabled = settings.isSimulatorEnabled,
                    onValueChange = { v ->
                        onUpdateSimulator {
                            it.copy(batteryVoltage = v, voltageWarning = v < 11.8f)
                        }
                    }
                )

                SimSlider(
                    label = "Combustible",
                    valueText = String.format(Locale.US, "%.1f L", telemetry.fuelLiters),
                    value = telemetry.fuelLiters.coerceIn(0f, 55f),
                    range = 0f..55f,
                    enabled = settings.isSimulatorEnabled,
                    onValueChange = { v ->
                        onUpdateSimulator {
                            it.copy(fuelLiters = v, rangeKm = v * 12.5f)
                        }
                    }
                )

                // Doors Switches
                Text(
                    text = "APERTURA DE PUERTAS Y CAJUELA",
                    color = VwColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.0.sp
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SimToggleChip("Piloto", telemetry.leftFrontDoorOpen, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(leftFrontDoorOpen = checked) }
                    }
                    SimToggleChip("Copiloto", telemetry.rightFrontDoorOpen, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(rightFrontDoorOpen = checked) }
                    }
                    SimToggleChip("Tras. Izq", telemetry.leftRearDoorOpen, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(leftRearDoorOpen = checked) }
                    }
                    SimToggleChip("Tras. Der", telemetry.rightRearDoorOpen, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(rightRearDoorOpen = checked) }
                    }
                    SimToggleChip("Cajuela", telemetry.backDoorOpen, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(backDoorOpen = checked) }
                    }
                }

                // Telltales Switches
                Text(
                    text = "TESTIGOS DEL CLÚSTER",
                    color = VwColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.0.sp
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SimToggleChip("Freno Mano", telemetry.handbrakeEngaged, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(handbrakeEngaged = checked) }
                    }
                    SimToggleChip("Luces", telemetry.headlightsOn, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(headlightsOn = checked) }
                    }
                    SimToggleChip("Cinturón", telemetry.driverSeatbeltWarning, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(driverSeatbeltWarning = checked) }
                    }
                    SimToggleChip("Líq. Limpiaparabrisas", telemetry.washingFluidWarning, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(washingFluidWarning = checked) }
                    }
                    SimToggleChip("Dir. Izq", telemetry.leftTurnSignal, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(leftTurnSignal = checked) }
                    }
                    SimToggleChip("Dir. Der", telemetry.rightTurnSignal, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(rightTurnSignal = checked) }
                    }
                    SimToggleChip("Intermitentes", telemetry.hazardLights, settings.isSimulatorEnabled) { checked ->
                        onUpdateSimulator { it.copy(hazardLights = checked) }
                    }
                }
            }
        }
    }
}

@Composable
private fun textFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = VwColors.GtiRed,
    unfocusedBorderColor = VwColors.MetallicBorder,
    focusedTextColor = VwColors.PureWhite,
    unfocusedTextColor = VwColors.PureWhite,
    cursorColor = VwColors.GtiRed
)

@Composable
private fun ActionPillButton(
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (highlighted) VwColors.GtiRed else VwColors.GraphiteActive)
            .border(1.dp, if (highlighted) VwColors.GtiRed else VwColors.MetallicBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = VwColors.PureWhite,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.0.sp
        )
    }
}

@Composable
private fun ShortcutTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(4.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(VwColors.DeepBlack.copy(alpha = 0.82f))
            .border(
                width = 1.dp,
                color = if (accent) VwColors.GtiRed.copy(alpha = 0.75f) else VwColors.MetallicBorder,
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = if (accent) VwColors.GtiRed else VwColors.PureWhite,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column {
            Text(
                text = title,
                color = VwColors.PureWhite,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                color = VwColors.TextSecondary,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun SimSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                color = if (enabled) VwColors.TextSecondary else VwColors.TextMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = valueText,
                color = if (enabled) VwColors.PureWhite else VwColors.TextMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = VwColors.PureWhite,
                activeTrackColor = VwColors.GtiRed,
                inactiveTrackColor = VwColors.MetallicBorder
            ),
            modifier = Modifier.height(30.dp)
        )
    }
}

@Composable
private fun SimToggleChip(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val shape = RoundedCornerShape(4.dp)
    val bg = when {
        !enabled -> VwColors.DeepBlack.copy(alpha = 0.4f)
        checked -> VwColors.GtiRed.copy(alpha = 0.25f)
        else -> VwColors.DeepBlack
    }
    val border = when {
        !enabled -> VwColors.MetallicBorder.copy(alpha = 0.4f)
        checked -> VwColors.GtiRed
        else -> VwColors.MetallicBorder
    }

    Box(
        modifier = Modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = label.uppercase(),
            color = if (!enabled) VwColors.TextMuted else if (checked) VwColors.PureWhite else VwColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        )
    }
}
