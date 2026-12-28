package com.vw.mib3.launcher.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.data.media.AutoEqTarget
import com.vw.mib3.launcher.data.media.CabinAutoEqEngine
import com.vw.mib3.launcher.data.media.CabinAutoEqState
import com.vw.mib3.launcher.ui.theme.ExpressiveVwButton
import com.vw.mib3.launcher.ui.theme.VwColors
import com.vw.mib3.launcher.ui.theme.VwExpressiveMotion

/**
 * VW MIB3 × Material 3 Expressive Cabin Auto-EQ Panel:
 * Measures the Gol's cabin acoustics using pink noise + cabin microphone FFT, then programs
 * the Topway TS10 Hardware DSP (equalizing Radio FM/AM, Bluetooth, ZLink & Android apps!).
 */
@Composable
fun CabinAutoEqCard(
    state: CabinAutoEqState,
    onStartCalibration: () -> Unit,
    onCancelCalibration: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleDynamicVolumeEq: (Boolean) -> Unit,
    onSelectTarget: (AutoEqTarget) -> Unit,
    onAdjustBand: (Int, Float) -> Unit,
    onResetFlat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val animatedProgress by animateFloatAsState(
        targetValue = state.progress,
        animationSpec = VwExpressiveMotion.defaultEffectsFloat(),
        label = "autoeq_progress"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xD9101114))
            .border(
                width = 1.dp,
                color = if (state.isCalibrating || state.isEnabled) VwColors.GtiRed.copy(alpha = 0.78f) else VwColors.MetallicBorder,
                shape = RoundedCornerShape(12.dp)
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header: Title + DSP chip & live volume badge + ON/OFF + DINÁMICO + PLANO
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = VwColors.GtiRed,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = "AUTO-EC DE CABINA (4CH · 5 VOL)",
                        color = VwColors.PureWhite,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                    val volBadge = if (state.currentSystemVolume >= 0) {
                        val pct = ((state.currentSystemVolume * 100f) / state.maxSystemVolume.coerceAtLeast(1)).toInt()
                        " · Vol ${state.currentSystemVolume}/${state.maxSystemVolume} ($pct% · ${state.dynamicModeLabel})"
                    } else ""
                    Text(
                        text = state.dspChipLabel + volBadge,
                        color = VwColors.TextSecondary,
                        fontSize = 10.sp
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ExpressiveVwButton(
                    onClick = { onToggleDynamicVolumeEq(!state.isDynamicVolumeEq) },
                    selected = state.isDynamicVolumeEq,
                    restCornerRadius = 14.dp,
                    pressedCornerRadius = 7.dp
                ) {
                    Text(
                        text = if (state.isDynamicVolumeEq) "DINÁMICO" else "FIJO",
                        color = if (state.isDynamicVolumeEq) VwColors.PureWhite else VwColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                    )
                }

                ExpressiveVwButton(
                    onClick = { onToggleEnabled(!state.isEnabled) },
                    selected = state.isEnabled,
                    accentFill = state.isEnabled,
                    restCornerRadius = 14.dp,
                    pressedCornerRadius = 7.dp
                ) {
                    Text(
                        text = if (state.isEnabled) "ACTIVO" else "APAGADO",
                        color = VwColors.PureWhite,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                ExpressiveVwButton(
                    onClick = onResetFlat,
                    restCornerRadius = 14.dp,
                    pressedCornerRadius = 7.dp
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Plano",
                            tint = VwColors.TextSecondary,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "PLANO",
                            color = VwColors.TextSecondary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Real-time 10-band Acoustic Spectrum & EQ Curve Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF07080A))
                .border(1.dp, VwColors.MetallicBorder.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(106.dp)) {
                val w = size.width
                val h = size.height
                val midY = h / 2f

                // Horizontal dB guide lines (+6, 0, -6 dB)
                val gridColor = Color(0xFF23252A)
                drawLine(gridColor, Offset(0f, h * 0.15f), Offset(w, h * 0.15f), strokeWidth = 1f)
                drawLine(Color(0xFF3A3D45), Offset(0f, midY), Offset(w, midY), strokeWidth = 1.5f)
                drawLine(gridColor, Offset(0f, h * 0.85f), Offset(w, h * 0.85f), strokeWidth = 1f)

                val stepX = w / 9f

                if (state.isCalibrating) {
                    // Live stepped frequency sweep bars (active band highlighted in bright white->crimson!)
                    val barW = (w / 10f) * 0.58f
                    for (i in 0 until 10) {
                        val rawDb = state.liveSpectrumDb.getOrElse(i) { -65f }
                        val db = if (rawDb.isFinite()) rawDb else -65f
                        val isCurrent = i == state.activeBandIndex
                        val isDone = state.activeBandIndex >= 0 && i < state.activeBandIndex
                        val norm = if (!isCurrent && !isDone) 0.06f else ((db + 65f) / 60f).coerceIn(0.08f, 1f)
                        val barH = (h * norm).coerceIn(2f, h)
                        val x = i * (w / 10f) + ((w / 10f) - barW) / 2f
                        val colors = when {
                            isCurrent -> listOf(VwColors.PureWhite, VwColors.GtiRed)
                            isDone -> listOf(VwColors.GtiRed, VwColors.GtiRed.copy(alpha = 0.35f))
                            else -> listOf(Color(0xFF2B2E35), Color(0xFF191B20))
                        }
                        drawRoundRect(
                            brush = Brush.verticalGradient(colors),
                            topLeft = Offset(x, h - barH),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                        )
                    }
                } else {
                    // Dashed silver curve: measured raw cabin response (when calibrated)
                    if (state.hasCalibration) {
                        val measuredPath = Path()
                        for (i in 0 until 10) {
                            val x = i * stepX
                            val db = state.measuredCurveDb.getOrElse(i) { 0f }.coerceIn(-8f, 8f)
                            val y = midY - (db / 8f) * (h * 0.40f)
                            if (i == 0) measuredPath.moveTo(x, y) else measuredPath.lineTo(x, y)
                        }
                        drawPath(
                            path = measuredPath,
                            color = Color(0xFF8C929C).copy(alpha = 0.7f),
                            style = Stroke(
                                width = 2.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                            )
                        )
                    }

                    // Solid crimson curve: applied 10-band EQ correction (±10 dB full scale)
                    val eqPath = Path()
                    val fillPath = Path()
                    for (i in 0 until 10) {
                        val x = i * stepX
                        val db = (if (state.isEnabled) state.appliedGainsDb.getOrElse(i) { 0f } else 0f)
                            .coerceIn(-10f, 10f)
                        val y = midY - (db / 10f) * (h * 0.42f)
                        if (i == 0) {
                            eqPath.moveTo(x, y)
                            fillPath.moveTo(x, midY)
                            fillPath.lineTo(x, y)
                        } else {
                            eqPath.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }
                        if (i == 9) {
                            fillPath.lineTo(x, midY)
                            fillPath.close()
                        }
                    }
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            listOf(VwColors.GtiRed.copy(alpha = 0.28f), Color.Transparent)
                        )
                    )
                    drawPath(
                        path = eqPath,
                        color = if (state.isEnabled) VwColors.GtiRed else VwColors.TextMuted,
                        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                    )

                    // Node dots (+ amber halo on bands where speaker saturation/THD was detected)
                    for (i in 0 until 10) {
                        val x = i * stepX
                        val db = (if (state.isEnabled) state.appliedGainsDb.getOrElse(i) { 0f } else 0f)
                            .coerceIn(-10f, 10f)
                        val y = midY - (db / 10f) * (h * 0.42f)
                        val sat = state.saturationScore.getOrElse(i) { 0f }
                        if (state.hasCalibration && sat >= 0.35f) {
                            drawCircle(
                                color = Color(0xFFFFB300).copy(alpha = 0.45f),
                                radius = 7.dp.toPx(),
                                center = Offset(x, y)
                            )
                        }
                        drawCircle(
                            color = when {
                                !state.isEnabled -> VwColors.TextMuted
                                state.hasCalibration && sat >= 0.35f -> Color(0xFFFFB300)
                                else -> VwColors.PureWhite
                            },
                            radius = 3.5.dp.toPx(),
                            center = Offset(x, y)
                        )
                    }
                }
            }
        }

        // Calibration progress bar & live status message
        if (state.isCalibrating) {
            LinearProgressIndicator(
                progress = { animatedProgress },
                color = VwColors.GtiRed,
                trackColor = VwColors.MetallicBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
            )
        }
        Text(
            text = state.statusMessage,
            color = if (state.isCalibrating) VwColors.PureWhite else VwColors.TextSecondary,
            fontSize = 12.sp
        )

        // Target Curve Selector + Main Calibrate Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AutoEqTarget.entries.forEach { target ->
                val isSelected = state.selectedTarget == target
                ExpressiveVwButton(
                    onClick = { onSelectTarget(target) },
                    selected = isSelected,
                    restCornerRadius = 14.dp,
                    pressedCornerRadius = 7.dp,
                    modifier = Modifier.weight(1f).height(42.dp)
                ) {
                    Text(
                        text = target.label,
                        color = if (isSelected) VwColors.PureWhite else VwColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }

            ExpressiveVwButton(
                onClick = if (state.isCalibrating) onCancelCalibration else onStartCalibration,
                accentFill = true,
                restCornerRadius = 18.dp,
                pressedCornerRadius = 9.dp,
                modifier = Modifier.weight(1.35f).height(44.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 10.dp)
                ) {
                    Icon(
                        imageVector = if (state.isCalibrating) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = null,
                        tint = VwColors.PureWhite,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (state.isCalibrating) "DETENER" else "CALIBRAR CABINA",
                        color = VwColors.PureWhite,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    )
                }
            }
        }

        // Compact 10-Band Touch Fine-Tuning Strip (31 Hz .. 16 kHz, ±0.5 dB steps)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            for (i in 0 until 10) {
                val gain = state.appliedGainsDb.getOrElse(i) { 0f }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    ExpressiveVwButton(
                        onClick = { onAdjustBand(i, gain + 1.0f) },
                        restCornerRadius = 8.dp,
                        pressedCornerRadius = 4.dp,
                        modifier = Modifier.fillMaxWidth().height(26.dp)
                    ) {
                        Text("+", color = VwColors.PureWhite, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = if (gain >= 0f) "+%.1f".format(gain) else "%.1f".format(gain),
                        color = if (gain != 0f && state.isEnabled) VwColors.GtiRed else VwColors.PureWhite,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    ExpressiveVwButton(
                        onClick = { onAdjustBand(i, gain - 1.0f) },
                        restCornerRadius = 8.dp,
                        pressedCornerRadius = 4.dp,
                        modifier = Modifier.fillMaxWidth().height(26.dp)
                    ) {
                        Text("−", color = VwColors.PureWhite, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = CabinAutoEqEngine.BAND_LABELS[i],
                        color = VwColors.TextMuted,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}
