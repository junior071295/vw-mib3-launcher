package com.vw.mib3.launcher.ui.components

import androidx.compose.animation.core.EaseInOutSine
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
import androidx.compose.material.icons.filled.DeviceThermostat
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vw.mib3.launcher.R
import com.vw.mib3.launcher.data.can.CarTelemetryState
import com.vw.mib3.launcher.ui.theme.VwColors
import java.text.NumberFormat
import java.util.Locale

/**
 * Left Column (55% width) Vehicle Card matching the VW MIB3 / GTI reference design:
 * - Top center: Large clean live digital speedometer (`telemetry.speedKmh`)
 * - Center: Studio 3/4 red VW Gol Sedan (`R.drawable.gol_sedan_red`) over a glossy dark
 *   perspective tile floor with red accent lines, plus live pulsing red door-open overlays.
 * - Bottom telemetry strip framed by the angular red GTI divider:
 *   Left: RPM (0–8000) with red bar & white needle | Center: Speed + live Odometer |
 *   Right: Coolant Temp (50–130°C) with icon, hot-zone bar & white needle.
 */
@Composable
fun VehicleCard(
    telemetry: CarTelemetryState,
    modifier: Modifier = Modifier
) {
    val numberFormat = NumberFormat.getIntegerInstance(Locale.US)
    val odometerText = "${numberFormat.format(telemetry.odometerKm.toLong())} ${telemetry.odometerUnit}"

    MibPanel(
        modifier = modifier,
        backgroundColor = Color(0xEB090909),
        borderColor = if (telemetry.anyDoorOpen) VwColors.GtiRed else VwColors.MetallicBorder
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Glossy perspective dark tile showroom floor + subtle red laser lines
            ShowroomPerspectiveFloor(
                anyDoorOpen = telemetry.anyDoorOpen,
                modifier = Modifier.fillMaxSize()
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 18.dp, bottom = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top Center: Clean Digital Speedometer (live state.speedKmh)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = telemetry.speedKmh.toString(),
                            color = VwColors.PureWhite,
                            fontSize = 68.sp,
                            fontWeight = FontWeight.Normal,
                            letterSpacing = (-1.5).sp,
                            lineHeight = 66.sp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "km/h",
                            color = VwColors.TextSecondary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Light,
                            modifier = Modifier.padding(bottom = 10.dp)
                        )
                    }

                    if (telemetry.anyDoorOpen) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(VwColors.GtiRed.copy(alpha = 0.24f))
                                .border(1.dp, VwColors.AlertRedBright, RoundedCornerShape(4.dp))
                                .padding(horizontal = 12.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = buildOpenDoorSummary(telemetry),
                                color = VwColors.PureWhite,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.0.sp
                            )
                        }
                    }
                }

                // Center: Red VW Gol Sedan render + live pulsing door indicators
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.gol_sedan_red),
                        contentDescription = "VW Gol Sedán Rojo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth(0.84f)
                            .padding(bottom = 10.dp)
                    )

                    if (telemetry.anyDoorOpen) {
                        ThreeQuarterDoorIndicators(
                            leftFrontOpen = telemetry.leftFrontDoorOpen,
                            rightFrontOpen = telemetry.rightFrontDoorOpen,
                            leftRearOpen = telemetry.leftRearDoorOpen,
                            rightRearOpen = telemetry.rightRearDoorOpen,
                            backDoorOpen = telemetry.backDoorOpen,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                // Angular GTI Red Divider + Bottom 3-Column Live Telemetry Strip
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                ) {
                    // Angular red trapezoid/chevron divider line matching reference mockup
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(20.dp)
                            .align(Alignment.TopCenter)
                    ) {
                        val w = size.width
                        val yTop = 2.dp.toPx()
                        val yLow = 14.dp.toPx()
                        val path = Path().apply {
                            moveTo(0f, yTop)
                            lineTo(w * 0.28f, yTop)
                            lineTo(w * 0.34f, yLow)
                            lineTo(w * 0.66f, yLow)
                            lineTo(w * 0.72f, yTop)
                            lineTo(w, yTop)
                        }
                        drawPath(
                            path = path,
                            color = VwColors.GtiRed.copy(alpha = 0.28f),
                            style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                        )
                        drawPath(
                            path = path,
                            color = VwColors.GtiRed.copy(alpha = 0.90f),
                            style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 18.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        // Left: RPM (0..8000) with red progress bar and white needle marker
                        val rpmFraction = (telemetry.rpm / 8000f).coerceIn(0f, 1f)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "RPM ${telemetry.rpm}",
                                color = VwColors.PureWhite,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Normal,
                                letterSpacing = 0.4.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            GtiNeedleBar(
                                progress = rpmFraction,
                                fillFromLeft = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(14.dp)
                            )
                        }

                        // Center: Live Digital Odometer (no duplicate speed readout)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.weight(1.1f)
                        ) {
                            Text(
                                text = "ODÓMETRO",
                                color = VwColors.TextMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 1.4.sp
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = odometerText,
                                color = VwColors.PureWhite,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = 0.6.sp
                            )
                        }

                        // Right: Coolant Temp (50..130°C) + red icon + bar with hot end zone & white needle
                        val tempFraction = if (telemetry.coolantTempC <= 0) {
                            0f
                        } else {
                            ((telemetry.coolantTempC - 50f) / 80f).coerceIn(0f, 1f)
                        }
                        val tempDisplay = if (telemetry.coolantTempC > 0) {
                            "${telemetry.coolantTempC}${telemetry.coolantTempUnit}"
                        } else {
                            "--°C"
                        }
                        Column(
                            horizontalAlignment = Alignment.End,
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.End
                            ) {
                                Text(
                                    text = tempDisplay,
                                    color = if (telemetry.coolantTempC >= 105) {
                                        VwColors.AlertRedBright
                                    } else {
                                        VwColors.PureWhite
                                    },
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Normal
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.Default.DeviceThermostat,
                                    contentDescription = "Temperatura refrigerante",
                                    tint = VwColors.GtiRed,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            GtiNeedleBar(
                                progress = tempFraction,
                                fillFromLeft = false,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Glossy dark perspective showroom floor with red perspective guide lines matching the Home reference.
 */
@Composable
private fun ShowroomPerspectiveFloor(
    anyDoorOpen: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val horizonY = h * 0.48f
        val floorBottomY = h * 0.84f

        // Dark reflective gradient on floor region
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(
                    Color.Transparent,
                    Color(0xFF14161A).copy(alpha = 0.72f),
                    Color(0xFF0A0B0D).copy(alpha = 0.94f),
                    Color(0xFF080808)
                ),
                startY = horizonY,
                endY = h
            ),
            topLeft = Offset(0f, horizonY),
            size = Size(w, h - horizonY)
        )

        // Subtle crimson floor reflection beneath the red car
        drawOval(
            brush = Brush.radialGradient(
                colors = listOf(
                    VwColors.GtiRed.copy(alpha = if (anyDoorOpen) 0.30f else 0.16f),
                    Color.Transparent
                ),
                center = Offset(w * 0.50f, h * 0.68f),
                radius = w * 0.42f
            ),
            topLeft = Offset(w * 0.08f, h * 0.50f),
            size = Size(w * 0.84f, h * 0.34f)
        )

        // Perspective grid lines converging slightly toward upper center
        val vanishX = w * 0.50f
        val vanishY = h * 0.30f
        val gridColor = Color(0xFF282B30).copy(alpha = 0.65f)

        // Horizontal tile lines with perspective compression
        val rowFractions = listOf(0.52f, 0.57f, 0.64f, 0.73f, 0.82f)
        rowFractions.forEachIndexed { idx, frac ->
            val y = h * frac
            val stroke = if (idx == 2) 1.4.dp.toPx() else 1.dp.toPx()
            val color = if (idx == 2) VwColors.GtiRed.copy(alpha = 0.42f) else gridColor
            drawLine(
                color = color,
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = stroke
            )
        }

        // Perspective longitudinal floor lines
        val bottomAnchors = listOf(-0.35f, 0.05f, 0.32f, 0.58f, 0.84f, 1.25f)
        bottomAnchors.forEachIndexed { idx, anchor ->
            val bx = w * anchor
            // Intersect segment from (vanishX, vanishY) to (bx, floorBottomY) at horizonY
            val t = (horizonY - vanishY) / (floorBottomY - vanishY)
            val topX = vanishX + (bx - vanishX) * t
            val isRedAccent = (idx == 1 || idx == 4)
            drawLine(
                color = if (isRedAccent) VwColors.GtiRed.copy(alpha = 0.62f) else gridColor,
                start = Offset(topX, horizonY),
                end = Offset(bx, floorBottomY),
                strokeWidth = if (isRedAccent) 1.8.dp.toPx() else 1.dp.toPx()
            )
        }
    }
}

/**
 * Horizontal GTI telemetry gauge with red glow bar and crisp white vertical needle marker.
 * - fillFromLeft = true (RPM): fills from left to current needle in glowing GTI red.
 * - fillFromLeft = false (Coolant Temp): dark track with hot red zone on the right + white needle.
 */
@Composable
private fun GtiNeedleBar(
    progress: Float,
    fillFromLeft: Boolean,
    modifier: Modifier = Modifier
) {
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 200),
        label = "gti_needle_progress"
    )

    Canvas(modifier = modifier) {
        val barHeight = 6.dp.toPx()
        val barTop = (size.height - barHeight) / 2f
        val r = CornerRadius(3.dp.toPx(), 3.dp.toPx())

        // Base dark metallic track
        drawRoundRect(
            color = Color(0xFF24262A),
            topLeft = Offset(0f, barTop),
            size = Size(size.width, barHeight),
            cornerRadius = r
        )

        if (fillFromLeft) {
            val fillW = (size.width * animated).coerceAtLeast(if (animated > 0f) 4f else 0f)
            if (fillW > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        listOf(Color(0xFF8E000A), VwColors.GtiRed, Color(0xFFFF3B47))
                    ),
                    topLeft = Offset(0f, barTop),
                    size = Size(fillW, barHeight),
                    cornerRadius = r
                )
            }
        } else {
            // Coolant bar: warm red zone on the right third (matching reference mockup)
            val hotStart = size.width * 0.62f
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, VwColors.GtiRed.copy(alpha = 0.85f), VwColors.AlertRedBright),
                    startX = hotStart,
                    endX = size.width
                ),
                topLeft = Offset(hotStart, barTop),
                size = Size(size.width - hotStart, barHeight),
                cornerRadius = r
            )
        }

        // Crisp white vertical needle marker
        val markerX = (size.width * animated).coerceIn(2.dp.toPx(), size.width - 2.dp.toPx())
        drawLine(
            color = VwColors.PureWhite,
            start = Offset(markerX, 0f),
            end = Offset(markerX, size.height),
            strokeWidth = 2.2.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

/**
 * Bright pulsing red door/trunk open markers aligned over the 3/4 front-left VW Gol Sedan render.
 */
@Composable
private fun ThreeQuarterDoorIndicators(
    leftFrontOpen: Boolean,
    rightFrontOpen: Boolean,
    leftRearOpen: Boolean,
    rightRearOpen: Boolean,
    backDoorOpen: Boolean,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "home_door_pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 600, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        ),
        label = "home_door_pulse_alpha"
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val brightRed = VwColors.AlertRedBright.copy(alpha = pulseAlpha)
        val glowRed = VwColors.GtiRed.copy(alpha = 0.35f * pulseAlpha)

        fun drawDoorBeacon(nx: Float, ny: Float) {
            val center = Offset(w * nx, h * ny)
            drawCircle(color = glowRed, radius = 24.dp.toPx(), center = center)
            drawCircle(color = brightRed, radius = 10.dp.toPx(), center = center, style = Stroke(width = 2.5.dp.toPx()))
            drawCircle(color = VwColors.PureWhite.copy(alpha = pulseAlpha), radius = 3.5.dp.toPx(), center = center)
        }

        // Driver door (front-left visible door on 3/4 view)
        if (leftFrontOpen) drawDoorBeacon(0.62f, 0.56f)
        // Passenger door (far right-front side)
        if (rightFrontOpen) drawDoorBeacon(0.32f, 0.44f)
        // Rear-left door (visible rear side door)
        if (leftRearOpen) drawDoorBeacon(0.75f, 0.51f)
        // Rear-right door (far rear side)
        if (rightRearOpen) drawDoorBeacon(0.46f, 0.36f)
        // Trunk / Back door (rear deck)
        if (backDoorOpen) drawDoorBeacon(0.84f, 0.43f)
    }
}

private fun buildOpenDoorSummary(telemetry: CarTelemetryState): String {
    val openList = buildList {
        if (telemetry.leftFrontDoorOpen) add("PILOTO")
        if (telemetry.rightFrontDoorOpen) add("COPILOTO")
        if (telemetry.leftRearDoorOpen) add("TRAS. IZQ")
        if (telemetry.rightRearDoorOpen) add("TRAS. DER")
        if (telemetry.backDoorOpen) add("CAJUELA")
    }
    return "PUERTA ABIERTA: ${openList.joinToString(" • ")}"
}
