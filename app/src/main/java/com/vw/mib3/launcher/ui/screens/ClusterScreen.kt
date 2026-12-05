package com.vw.mib3.launcher.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.filled.Eco
import androidx.compose.material.icons.filled.Highlight
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.R
import com.vw.mib3.launcher.data.can.CarTelemetryState
import com.vw.mib3.launcher.ui.components.MibPanel
import com.vw.mib3.launcher.ui.theme.VwColors
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Sporty VW Digital Cockpit / GTI Cluster screen matching the user's reference layout:
 * - Left Dial: 0–8 x1000 RPM tachometer with red needle + live Battery Voltage at base.
 * - Center Stage: Top OEM telltales (turn signals, handbrake, lights, seatbelt, washer fluid),
 *   rear-view red VW Gol Sedan on a glowing red-lined highway, ODÓMETROS card (TOTAL + TRIP with RESET),
 *   and live Average Fuel Consumption (km/L).
 * - Right Dial: 0–240 km/h speedometer with red needle + live Instant Fuel Consumption (km/L) at base.
 * - Bottom Strip: Fuel + Range segmented bar (left) | Coolant + Oil/Ambient temperature bar (right).
 */
@Composable
fun ClusterScreen(
    telemetry: CarTelemetryState,
    onResetTrip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val numberFmt = NumberFormat.getIntegerInstance(Locale.US)
    val totalOdoText = "${numberFmt.format(telemetry.odometerKm.toLong())} ${telemetry.odometerUnit}"
    val tripText = String.format(Locale.US, "%.1f km", telemetry.tripKm)
    val avgKmLText = if (telemetry.avgFuelKmL > 0f) {
        String.format(Locale.US, "%.1f km/L", telemetry.avgFuelKmL)
    } else {
        "--.- km/L"
    }

    // Smooth turn-signal blink animation when left/right/hazard active
    val blinkTransition = rememberInfiniteTransition(label = "turn_blink")
    val blinkPhase by blinkTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 420, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "blink_phase"
    )
    val blinkOn = blinkPhase > 0.35f

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        MibPanel(
            modifier = Modifier.fillMaxSize(),
            backgroundColor = Color(0xEE0B0B0C),
            borderColor = VwColors.MetallicBorder
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Background perspective highway lines flowing from center horizon
                ClusterHighwayBackdrop(
                    modifier = Modifier.fillMaxSize()
                )

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Main Upper Section: Left RPM Dial | Center Highway & Odometers | Right Speed Dial
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // LEFT DIAL: Tachometer (0–8 x1000 RPM) + Battery Voltage
                        Box(
                            modifier = Modifier
                                .weight(0.34f)
                                .fillMaxHeight(),
                            contentAlignment = Alignment.Center
                        ) {
                            RpmTachometerDial(
                                rpm = telemetry.rpm,
                                batteryVoltage = telemetry.batteryVoltage,
                                voltageWarning = telemetry.voltageWarning,
                                modifier = Modifier
                                    .fillMaxHeight(0.95f)
                                    .aspectRatio(1f)
                            )
                        }

                        // CENTER COLUMN: Telltales + Rear VW Gol Sedan + Odometers + Avg Consumption
                        Column(
                            modifier = Modifier
                                .weight(0.32f)
                                .fillMaxHeight()
                                .padding(horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            // Top OEM Telltales Strip
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Left Turn Signal
                                    val leftActive = (telemetry.leftTurnSignal || telemetry.hazardLights) && blinkOn
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Direccional izquierda",
                                        tint = if (leftActive) VwColors.OkGreen else VwColors.TextMuted.copy(alpha = 0.28f),
                                        modifier = Modifier.size(28.dp)
                                    )

                                    // Handbrake (P) - inverted VW Gol polarity applied in TopwayCanRepository
                                    HandbrakeTelltale(active = telemetry.handbrakeEngaged)

                                    // Headlights
                                    Icon(
                                        imageVector = Icons.Default.Highlight,
                                        contentDescription = "Luces",
                                        tint = if (telemetry.headlightsOn) VwColors.OkGreen else VwColors.TextMuted.copy(alpha = 0.28f),
                                        modifier = Modifier.size(24.dp)
                                    )

                                    // Seatbelt warning
                                    Icon(
                                        imageVector = Icons.Default.AirlineSeatReclineNormal,
                                        contentDescription = "Cinturón de seguridad",
                                        tint = if (telemetry.anySeatbeltWarning) VwColors.AlertRedBright else VwColors.TextMuted.copy(alpha = 0.28f),
                                        modifier = Modifier.size(25.dp)
                                    )

                                    // Washer Fluid Low Level (LÍQ. LIMPIAPARABRISAS)
                                    Icon(
                                        imageVector = Icons.Default.WaterDrop,
                                        contentDescription = "Líq. Limpiaparabrisas",
                                        tint = if (telemetry.washingFluidWarning) VwColors.WarningAmber else VwColors.TextMuted.copy(alpha = 0.28f),
                                        modifier = Modifier.size(24.dp)
                                    )

                                    // Right Turn Signal
                                    val rightActive = (telemetry.rightTurnSignal || telemetry.hazardLights) && blinkOn
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = "Direccional derecha",
                                        tint = if (rightActive) VwColors.OkGreen else VwColors.TextMuted.copy(alpha = 0.28f),
                                        modifier = Modifier.size(28.dp)
                                    )
                                }

                                // Explicit label when Washer Fluid low warning is active
                                if (telemetry.washingFluidWarning) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "LÍQ. LIMPIAPARABRISAS BAJO",
                                        color = VwColors.WarningAmber,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp
                                    )
                                }
                            }

                            // Center Rear-View Red VW Gol Sedan on Highway (Zero door overlays)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.gol_sedan_rear),
                                    contentDescription = "VW Gol Sedán vista trasera",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxHeight(0.84f)
                                        .aspectRatio(300f / 240f)
                                )
                            }

                            // ODÓMETROS Card (TOTAL + VIAJE TRIP + RESET button)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xD6121417))
                                    .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = "ODÓMETROS",
                                        color = VwColors.TextSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 1.2.sp,
                                        modifier = Modifier.align(Alignment.Center)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.CenterEnd)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(VwColors.GtiRed.copy(alpha = 0.16f))
                                            .border(1.dp, VwColors.GtiRed.copy(alpha = 0.85f), RoundedCornerShape(3.dp))
                                            .clickable(onClick = onResetTrip)
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "RESET",
                                            color = VwColors.GtiRed,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.8.sp
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(6.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = "TOTAL:",
                                            color = VwColors.TextMuted,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = totalOdoText,
                                            color = VwColors.PureWhite,
                                            fontSize = 17.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .width(1.dp)
                                            .height(30.dp)
                                            .background(VwColors.MetallicBorder)
                                    )

                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = "VIAJE (TRIP):",
                                            color = VwColors.TextMuted,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = tripText,
                                            color = VwColors.PureWhite,
                                            fontSize = 17.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }

                        // RIGHT DIAL: Speedometer (0–240 km/h) + Instant Fuel Consumption (km/L)
                        Box(
                            modifier = Modifier
                                .weight(0.34f)
                                .fillMaxHeight(),
                            contentAlignment = Alignment.Center
                        ) {
                            SpeedometerDial(
                                speedKmh = telemetry.speedKmh,
                                instantFuelKmL = telemetry.instantFuelKmL,
                                modifier = Modifier
                                    .fillMaxHeight(0.95f)
                                    .aspectRatio(1f)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    // Bottom Telemetry Strip: Fuel+Range (Left) | Average km/L (Center) | Coolant+Oil/Ambient (Right)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // Left: Fuel Volume + Range + Segmented Red Bar
                        val fuelFraction = (telemetry.fuelLiters / 55f).coerceIn(0f, 1f)
                        val fuelLabel = if (telemetry.fuelLiters > 0f || telemetry.rangeKm > 0f) {
                            "Combustible ${telemetry.fuelLiters.roundToInt()} ${telemetry.fuelUnit} / Auton. ${telemetry.rangeKm.roundToInt()} km"
                        } else {
                            "Combustible -- L / Auton. -- km"
                        }
                        Column(modifier = Modifier.weight(0.34f)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(VwColors.GtiRed.copy(alpha = 0.65f))
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = fuelLabel,
                                color = VwColors.PureWhite,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Normal,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            SegmentedFuelBar(
                                progress = fuelFraction,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(12.dp)
                            )
                        }

                        // Center: Average Consumption km/L
                        Box(
                            modifier = Modifier
                                .weight(0.32f)
                                .fillMaxHeight(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "PROMEDIO: $avgKmLText",
                                color = VwColors.PureWhite,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.5.sp,
                                textAlign = TextAlign.Center
                            )
                        }

                        // Right: Coolant & Oil / Ambient Temperature + Continuous Red Bar
                        val coolantDisplay = if (telemetry.coolantTempC > 0) "${telemetry.coolantTempC} °C" else "-- °C"
                        val secondaryTempLabel = when {
                            telemetry.oilTempC != null -> "ACEITE: ${telemetry.oilTempC.roundToInt()} °C"
                            telemetry.ambientTempC != null -> "EXT: ${telemetry.ambientTempC.roundToInt()} °C"
                            else -> "ACEITE: -- °C"
                        }
                        val tempFraction = if (telemetry.coolantTempC <= 0) {
                            0f
                        } else {
                            ((telemetry.coolantTempC - 50f) / 80f).coerceIn(0f, 1f)
                        }
                        Column(
                            modifier = Modifier.weight(0.34f),
                            horizontalAlignment = Alignment.End
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(VwColors.GtiRed.copy(alpha = 0.65f))
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "REFRIGERANTE: $coolantDisplay / $secondaryTempLabel",
                                color = VwColors.PureWhite,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Normal,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            ClusterTempBar(
                                progress = tempFraction,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(12.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HandbrakeTelltale(active: Boolean) {
    val color = if (active) VwColors.AlertRedBright else VwColors.TextMuted.copy(alpha = 0.28f)
    Box(
        modifier = Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(13.dp))
            .border(1.8.dp, color, RoundedCornerShape(13.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "P",
            color = color,
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

/**
 * Perspective night highway with glowing red edge lines disappearing into the center horizon.
 */
@Composable
private fun ClusterHighwayBackdrop(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val vanishX = w * 0.50f
        val vanishY = h * 0.26f
        val bottomY = h * 0.78f

        // Subtle asphalt road trapezoid
        val roadPath = Path().apply {
            moveTo(vanishX - w * 0.03f, vanishY)
            lineTo(vanishX + w * 0.03f, vanishY)
            lineTo(w * 0.69f, bottomY)
            lineTo(w * 0.31f, bottomY)
            close()
        }
        drawPath(
            path = roadPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.Transparent,
                    Color(0xFF1A1D22).copy(alpha = 0.65f),
                    Color(0xFF111317).copy(alpha = 0.85f)
                ),
                startY = vanishY,
                endY = bottomY
            )
        )

        // Glowing neon red road borders
        fun drawNeonRail(start: Offset, end: Offset) {
            drawLine(
                color = VwColors.GtiRed.copy(alpha = 0.26f),
                start = start,
                end = end,
                strokeWidth = 9.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawLine(
                color = VwColors.GtiRed.copy(alpha = 0.92f),
                start = start,
                end = end,
                strokeWidth = 2.6.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        drawNeonRail(Offset(vanishX - w * 0.03f, vanishY + 14.dp.toPx()), Offset(w * 0.31f, bottomY))
        drawNeonRail(Offset(vanishX + w * 0.03f, vanishY + 14.dp.toPx()), Offset(w * 0.69f, bottomY))

        // Subtle red outer speed rays
        val rayOffsets = listOf(0.24f, 0.27f, 0.73f, 0.76f)
        rayOffsets.forEach { rx ->
            drawLine(
                color = VwColors.GtiRed.copy(alpha = 0.16f),
                start = Offset(vanishX + (rx - 0.5f) * w * 0.15f, vanishY + 18.dp.toPx()),
                end = Offset(w * rx, h * 0.45f),
                strokeWidth = 1.dp.toPx()
            )
        }
    }
}

/**
 * Sporty GTI Tachometer Dial (0–8 x1000 RPM) with animated glowing red needle,
 * inner red ring/arc, digital RPM readout, and live Battery Voltage at the base.
 */
@Composable
private fun RpmTachometerDial(
    rpm: Int,
    batteryVoltage: Float,
    voltageWarning: Boolean,
    modifier: Modifier = Modifier
) {
    val fraction by animateFloatAsState(
        targetValue = (rpm / 8000f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 160),
        label = "rpm_dial_needle"
    )

    val voltageText = if (batteryVoltage > 0f) {
        String.format(Locale.US, "%.1f V", batteryVoltage)
    } else {
        "--.- V"
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val diameter = size.minDimension
            val radius = diameter / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            val startAngle = 135f
            val sweepTotal = 270f

            // Outer ambient red glow behind dial
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        VwColors.CrimsonGlow.copy(alpha = 0.18f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = radius
                ),
                radius = radius,
                center = center
            )

            // Dark dial face
            drawCircle(
                color = Color(0xFF0A0B0D),
                radius = radius * 0.94f,
                center = center
            )

            // Outer metallic bezel ring
            drawCircle(
                color = Color(0xFF6B7078),
                radius = radius * 0.94f,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )

            // Redline zone (6..8 -> 75%..100% of sweep)
            val redlineStart = startAngle + sweepTotal * 0.75f
            val redlineSweep = sweepTotal * 0.25f
            val arcInset = radius * 0.14f
            drawArc(
                color = VwColors.GtiRed.copy(alpha = 0.85f),
                startAngle = redlineStart,
                sweepAngle = redlineSweep,
                useCenter = false,
                topLeft = Offset(center.x - radius + arcInset, center.y - radius + arcInset),
                size = Size((radius - arcInset) * 2f, (radius - arcInset) * 2f),
                style = Stroke(width = 4.dp.toPx())
            )

            // Major & minor ticks + numerals 0..8
            val paint = android.graphics.Paint().apply {
                isAntiAlias = true
                textAlign = android.graphics.Paint.Align.CENTER
                textSize = diameter * 0.072f
                typeface = android.graphics.Typeface.DEFAULT
            }

            val totalMinorSteps = 40 // 5 sub-steps per 1000 RPM
            for (step in 0..totalMinorSteps) {
                val frac = step / totalMinorSteps.toFloat()
                val angleDeg = startAngle + frac * sweepTotal
                val rad = angleDeg * (PI / 180.0)
                val isMajor = step % 5 == 0
                val isRedZone = step >= 30

                val outerR = radius * 0.90f
                val innerR = radius * if (isMajor) 0.80f else 0.85f
                val tickColor = if (isRedZone) VwColors.AlertRedBright else VwColors.PureWhite.copy(alpha = if (isMajor) 0.95f else 0.55f)

                drawLine(
                    color = tickColor,
                    start = Offset(center.x + (innerR * cos(rad)).toFloat(), center.y + (innerR * sin(rad)).toFloat()),
                    end = Offset(center.x + (outerR * cos(rad)).toFloat(), center.y + (outerR * sin(rad)).toFloat()),
                    strokeWidth = if (isMajor) 2.2.dp.toPx() else 1.1.dp.toPx(),
                    cap = StrokeCap.Round
                )

                if (isMajor) {
                    val labelNum = step / 5
                    val textR = radius * 0.68f
                    val tx = center.x + (textR * cos(rad)).toFloat()
                    val ty = center.y + (textR * sin(rad)).toFloat() + (paint.textSize * 0.35f)
                    paint.color = if (labelNum >= 6) android.graphics.Color.parseColor("#FF2A36") else android.graphics.Color.WHITE
                    drawContext.canvas.nativeCanvas.drawText(labelNum.toString(), tx, ty, paint)
                }
            }

            // Inner metallic ring & glowing red active RPM arc
            val innerRingR = radius * 0.48f
            drawCircle(
                color = Color(0xFF3A3E45),
                radius = innerRingR,
                center = center,
                style = Stroke(width = 1.6.dp.toPx())
            )
            drawCircle(
                color = VwColors.GtiRed.copy(alpha = 0.72f),
                radius = innerRingR * 0.86f,
                center = center,
                style = Stroke(width = 1.4.dp.toPx())
            )

            if (fraction > 0.005f) {
                val activeSweep = sweepTotal * fraction
                drawArc(
                    color = VwColors.GtiRed,
                    startAngle = startAngle,
                    sweepAngle = activeSweep,
                    useCenter = false,
                    topLeft = Offset(center.x - innerRingR * 0.93f, center.y - innerRingR * 0.93f),
                    size = Size(innerRingR * 1.86f, innerRingR * 1.86f),
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Glowing Red GTI Needle
            val needleAngleRad = (startAngle + sweepTotal * fraction) * (PI / 180.0)
            val needleStartR = innerRingR * 0.75f
            val needleEndR = radius * 0.88f
            val nStart = Offset(
                center.x + (needleStartR * cos(needleAngleRad)).toFloat(),
                center.y + (needleStartR * sin(needleAngleRad)).toFloat()
            )
            val nEnd = Offset(
                center.x + (needleEndR * cos(needleAngleRad)).toFloat(),
                center.y + (needleEndR * sin(needleAngleRad)).toFloat()
            )
            drawLine(
                color = VwColors.GtiRed.copy(alpha = 0.35f),
                start = nStart,
                end = nEnd,
                strokeWidth = 8.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawLine(
                color = VwColors.AlertRedBright,
                start = nStart,
                end = nEnd,
                strokeWidth = 3.2.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        // Center Digital RPM Readout
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = rpm.toString(),
                color = VwColors.PureWhite,
                fontSize = 44.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = (-1).sp,
                lineHeight = 44.sp
            )
            Text(
                text = "RPM",
                color = VwColors.TextSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.2.sp
            )
        }

        // Base of Dial: Live Battery Voltage
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.BatteryChargingFull,
                contentDescription = "Batería",
                tint = if (voltageWarning || (batteryVoltage in 0.1f..11.7f)) VwColors.AlertRedBright else VwColors.GtiRed,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Column {
                Text(
                    text = "BATERÍA:",
                    color = VwColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = voltageText,
                    color = VwColors.PureWhite,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

/**
 * Sporty GTI Speedometer Dial (0–240 km/h) with animated glowing red needle,
 * digital speed readout, and live Instant Fuel Consumption (km/L) at the base.
 */
@Composable
private fun SpeedometerDial(
    speedKmh: Int,
    instantFuelKmL: Float,
    modifier: Modifier = Modifier
) {
    val fraction by animateFloatAsState(
        targetValue = (speedKmh / 240f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 160),
        label = "speed_dial_needle"
    )

    val instantText = if (instantFuelKmL > 0f) {
        String.format(Locale.US, "%.1f km/L", instantFuelKmL)
    } else {
        "--.- km/L"
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val diameter = size.minDimension
            val radius = diameter / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            val startAngle = 135f
            val sweepTotal = 270f

            // Subtle ambient glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        VwColors.CrimsonGlow.copy(alpha = 0.14f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = radius
                ),
                radius = radius,
                center = center
            )

            // Dark dial face + outer metallic bezel
            drawCircle(color = Color(0xFF0A0B0D), radius = radius * 0.94f, center = center)
            drawCircle(
                color = Color(0xFF6B7078),
                radius = radius * 0.94f,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )

            // Ticks & numerals every 20 km/h (0..240)
            val paint = android.graphics.Paint().apply {
                isAntiAlias = true
                textAlign = android.graphics.Paint.Align.CENTER
                textSize = diameter * 0.060f
                color = android.graphics.Color.WHITE
            }

            val totalSteps = 24 // every 10 km/h
            for (step in 0..totalSteps) {
                val frac = step / totalSteps.toFloat()
                val angleDeg = startAngle + frac * sweepTotal
                val rad = angleDeg * (PI / 180.0)
                val isMajor = step % 2 == 0

                val outerR = radius * 0.90f
                val innerR = radius * if (isMajor) 0.80f else 0.85f
                drawLine(
                    color = VwColors.PureWhite.copy(alpha = if (isMajor) 0.95f else 0.5f),
                    start = Offset(center.x + (innerR * cos(rad)).toFloat(), center.y + (innerR * sin(rad)).toFloat()),
                    end = Offset(center.x + (outerR * cos(rad)).toFloat(), center.y + (outerR * sin(rad)).toFloat()),
                    strokeWidth = if (isMajor) 2.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round
                )

                if (isMajor) {
                    val kmValue = step * 10
                    val textR = radius * 0.67f
                    val tx = center.x + (textR * cos(rad)).toFloat()
                    val ty = center.y + (textR * sin(rad)).toFloat() + (paint.textSize * 0.35f)
                    drawContext.canvas.nativeCanvas.drawText(kmValue.toString(), tx, ty, paint)
                }
            }

            // Inner metallic ring
            val innerRingR = radius * 0.48f
            drawCircle(
                color = Color(0xFF3A3E45),
                radius = innerRingR,
                center = center,
                style = Stroke(width = 1.6.dp.toPx())
            )

            // Glowing Red GTI Speed Needle
            val needleAngleRad = (startAngle + sweepTotal * fraction) * (PI / 180.0)
            val needleStartR = innerRingR * 0.72f
            val needleEndR = radius * 0.88f
            val nStart = Offset(
                center.x + (needleStartR * cos(needleAngleRad)).toFloat(),
                center.y + (needleStartR * sin(needleAngleRad)).toFloat()
            )
            val nEnd = Offset(
                center.x + (needleEndR * cos(needleAngleRad)).toFloat(),
                center.y + (needleEndR * sin(needleAngleRad)).toFloat()
            )
            drawLine(
                color = VwColors.GtiRed.copy(alpha = 0.35f),
                start = nStart,
                end = nEnd,
                strokeWidth = 8.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawLine(
                color = VwColors.AlertRedBright,
                start = nStart,
                end = nEnd,
                strokeWidth = 3.2.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        // Center Digital Speed Readout
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = speedKmh.toString(),
                color = VwColors.PureWhite,
                fontSize = 54.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = (-1.5).sp,
                lineHeight = 52.sp
            )
            Text(
                text = "km/h",
                color = VwColors.TextSecondary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal
            )
        }

        // Base of Dial: Live Instant Fuel Consumption (km/L)
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Eco,
                contentDescription = "Consumo instantáneo",
                tint = VwColors.OkGreen,
                modifier = Modifier.size(19.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Column {
                Text(
                    text = "INSTANTÁNEO:",
                    color = VwColors.TextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = instantText,
                    color = VwColors.PureWhite,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

/**
 * Segmented red fuel bar with crisp white vertical indicator needle matching reference screenshot.
 */
@Composable
private fun SegmentedFuelBar(
    progress: Float,
    modifier: Modifier = Modifier
) {
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 250),
        label = "fuel_bar_anim"
    )

    Canvas(modifier = modifier) {
        val segments = 18
        val gap = 3.dp.toPx()
        val segWidth = (size.width - gap * (segments - 1)) / segments
        val barH = 7.dp.toPx()
        val topY = (size.height - barH) / 2f
        val filledCount = (animated * segments).roundToInt()

        for (i in 0 until segments) {
            val leftX = i * (segWidth + gap)
            drawRoundRect(
                color = if (i < filledCount) VwColors.GtiRed else Color(0xFF282B30),
                topLeft = Offset(leftX, topY),
                size = Size(segWidth, barH),
                cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx())
            )
        }

        val markerX = (size.width * animated).coerceIn(2.dp.toPx(), size.width - 2.dp.toPx())
        drawLine(
            color = VwColors.PureWhite,
            start = Offset(markerX, 0f),
            end = Offset(markerX, size.height),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

/**
 * Continuous red coolant/oil temperature bar with white vertical needle marker.
 */
@Composable
private fun ClusterTempBar(
    progress: Float,
    modifier: Modifier = Modifier
) {
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 250),
        label = "temp_bar_anim"
    )

    Canvas(modifier = modifier) {
        val barH = 7.dp.toPx()
        val topY = (size.height - barH) / 2f
        val r = CornerRadius(3.dp.toPx(), 3.dp.toPx())

        drawRoundRect(
            color = Color(0xFF282B30),
            topLeft = Offset(0f, topY),
            size = Size(size.width, barH),
            cornerRadius = r
        )

        val fillW = (size.width * animated).coerceAtLeast(if (animated > 0f) 4f else 0f)
        if (fillW > 0f) {
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    listOf(Color(0xFF7A0008), VwColors.GtiRed, VwColors.AlertRedBright)
                ),
                topLeft = Offset(0f, topY),
                size = Size(fillW, barH),
                cornerRadius = r
            )
        }

        val markerX = (size.width * animated).coerceIn(2.dp.toPx(), size.width - 2.dp.toPx())
        drawLine(
            color = VwColors.PureWhite,
            start = Offset(markerX, 0f),
            end = Offset(markerX, size.height),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}
