package com.vw.mib3.launcher.ui.screens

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DiscFull
import androidx.compose.material.icons.filled.OilBarrel
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TireRepair
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.can.CarTelemetryState
import com.vw.mib3.launcher.data.db.MaintenanceRecordEntity
import com.vw.mib3.launcher.data.db.MaintenanceSyncStatus
import com.vw.mib3.launcher.ui.components.MibPanel
import com.vw.mib3.launcher.ui.theme.VwColors
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class QuickServiceOption(
    val title: String,
    val subtitle: String,
    val icon: ImageVector
)

private val QUICK_SERVICES = listOf(
    QuickServiceOption("Cambio de aceite", "Aceite sintético y filtro", Icons.Default.OilBarrel),
    QuickServiceOption("Afinación", "Bujías, filtros y cuerpo aceleración", Icons.Default.Build),
    QuickServiceOption("Frenos", "Balatas, discos y líquido", Icons.Default.DiscFull),
    QuickServiceOption("Llantas", "Rotación, balanceo o reemplazo", Icons.Default.TireRepair),
    QuickServiceOption("Batería", "Reemplazo o carga 12V", Icons.Default.BatteryChargingFull)
)

/**
 * Quick-touch vehicle maintenance screen:
 * Automatically captures current odometer, stores records in Room, and dispatches
 * HTTP POST requests to the configurable local server (e.g., Ubuntu Server).
 */
@Composable
fun ServicesScreen(
    telemetry: CarTelemetryState,
    serverUrl: String,
    records: List<MaintenanceRecordEntity>,
    feedbackMessage: String?,
    onLogMaintenance: (serviceType: String, notes: String) -> Unit,
    onRetrySync: () -> Unit,
    onDeleteRecord: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var notesText by remember { mutableStateOf("") }
    val numberFmt = remember { NumberFormat.getIntegerInstance(Locale.US) }
    val dateFmt = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }

    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Left Panel (52%): Quick Touch Registration Cards
        MibPanel(
            modifier = Modifier
                .weight(0.52f)
                .fillMaxHeight()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "REGISTRO RÁPIDO DE MANTENIMIENTO",
                            color = VwColors.PureWhite,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.4.sp
                        )
                        Text(
                            text = "${numberFmt.format(telemetry.totalMileageKm.toLong())} km",
                            color = VwColors.GtiRed,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Toca un servicio para registrar con el odómetro actual y enviar a $serverUrl",
                        color = VwColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Quick service buttons grid (2 columns + wide 5th card)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ServiceActionTile(
                            option = QUICK_SERVICES[0],
                            onClick = {
                                onLogMaintenance(QUICK_SERVICES[0].title, notesText)
                                notesText = ""
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                        ServiceActionTile(
                            option = QUICK_SERVICES[1],
                            onClick = {
                                onLogMaintenance(QUICK_SERVICES[1].title, notesText)
                                notesText = ""
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ServiceActionTile(
                            option = QUICK_SERVICES[2],
                            onClick = {
                                onLogMaintenance(QUICK_SERVICES[2].title, notesText)
                                notesText = ""
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                        ServiceActionTile(
                            option = QUICK_SERVICES[3],
                            onClick = {
                                onLogMaintenance(QUICK_SERVICES[3].title, notesText)
                                notesText = ""
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }

                    ServiceActionTile(
                        option = QUICK_SERVICES[4],
                        onClick = {
                            onLogMaintenance(QUICK_SERVICES[4].title, notesText)
                            notesText = ""
                        },
                        modifier = Modifier
                            .weight(0.85f)
                            .fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Optional quick note input
                OutlinedTextField(
                    value = notesText,
                    onValueChange = { notesText = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = "Nota opcional (ej. Castrol 5W-40, Taller VW)...",
                            color = VwColors.TextMuted,
                            fontSize = 13.sp
                        )
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VwColors.GtiRed,
                        unfocusedBorderColor = VwColors.MetallicBorder,
                        focusedTextColor = VwColors.PureWhite,
                        unfocusedTextColor = VwColors.PureWhite,
                        cursorColor = VwColors.GtiRed
                    ),
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (!feedbackMessage.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = feedbackMessage,
                        color = VwColors.OkGreen,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Right Panel (48%): Persisted Room History + Server Sync Controls
        MibPanel(
            modifier = Modifier
                .weight(0.48f)
                .fillMaxHeight()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "HISTORIAL DE SERVICIOS (${records.size})",
                        color = VwColors.PureWhite,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(VwColors.GraphiteActive)
                            .border(1.dp, VwColors.GtiRed, RoundedCornerShape(4.dp))
                            .clickable(onClick = onRetrySync)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = "Sincronizar",
                            tint = VwColors.PureWhite,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "SINCRONIZAR",
                            color = VwColors.PureWhite,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.0.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (records.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(4.dp))
                            .background(VwColors.DeepBlack.copy(alpha = 0.55f))
                            .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Sin registros todavía.\nSelecciona un servicio a la izquierda.",
                            color = VwColors.TextMuted,
                            fontSize = 14.sp
                        )
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(records, key = { it.id }) { record ->
                            MaintenanceHistoryRow(
                                record = record,
                                formattedOdometer = "${numberFmt.format(record.odometerKm)} km",
                                formattedDate = dateFmt.format(Date(record.timestamp)),
                                onDelete = { onDeleteRecord(record.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServiceActionTile(
    option: QuickServiceOption,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(VwColors.DeepBlack.copy(alpha = 0.85f))
            .border(1.dp, VwColors.GtiRed.copy(alpha = 0.72f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = option.icon,
            contentDescription = option.title,
            tint = VwColors.GtiRed,
            modifier = Modifier.size(34.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column {
            Text(
                text = option.title.uppercase(),
                color = VwColors.PureWhite,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = option.subtitle,
                color = VwColors.TextSecondary,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun MaintenanceHistoryRow(
    record: MaintenanceRecordEntity,
    formattedOdometer: String,
    formattedDate: String,
    onDelete: () -> Unit
) {
    val (syncColor, syncIcon, syncLabel) = when (record.syncStatus) {
        MaintenanceSyncStatus.SYNCED -> Triple(VwColors.OkGreen, Icons.Default.CloudDone, "SYNC")
        MaintenanceSyncStatus.FAILED -> Triple(VwColors.AlertRedBright, Icons.Default.CloudOff, "LOCAL")
        else -> Triple(VwColors.WarningAmber, Icons.Default.CloudUpload, "PEND.")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(VwColors.DeepBlack.copy(alpha = 0.78f))
            .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = record.serviceType,
                    color = VwColors.PureWhite,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = formattedOdometer,
                    color = VwColors.GtiRed,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (record.notes.isNotBlank()) "$formattedDate  •  ${record.notes}" else formattedDate,
                color = VwColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(syncColor.copy(alpha = 0.14f))
                    .border(1.dp, syncColor.copy(alpha = 0.7f), RoundedCornerShape(3.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Icon(
                    imageVector = syncIcon,
                    contentDescription = syncLabel,
                    tint = syncColor,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = syncLabel,
                    color = syncColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "Eliminar",
                tint = VwColors.TextMuted,
                modifier = Modifier
                    .size(20.dp)
                    .clickable(onClick = onDelete)
            )
        }
    }
}
