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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
 * Left Column (55% width) Vehicle Status Card:
 * - Top center: Large crisp digital speedometer ("60 km/h")
 * - Center: 2D VW Gol Sedan red render (R.drawable.gol_sedan_red) with live red door-open overlays
 * - Bottom row: RPM progress bar (left) | Digital Odometer (center) | Coolant Temp progress bar (right)
 */
@Composable
fun VehicleCard(
    telemetry: CarTelemetryState,
    modifier: Modifier = Modifier
) {
    val numberFormat = NumberFormat.getIntegerInstance(Locale.US)
    val odometerText = "${numberFormat.format(telemetry.totalMileageKm.toLong())} ${telemetry.totalMileageUnit}"

    MibPanel(
        modifier = modifier,
        borderColor = if (telemetry.anyDoorOpen) VwColors.GtiRed else VwColors.MetallicBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Center: Digital Speedometer
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = telemetry.speedKmh.toString(),
                        color = VwColors.PureWhite,
                        fontSize = 74.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-2).sp,
                        lineHeight = 72.sp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "km/h",
                        color = VwColors.TextSecondary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                }

                // Thin GTI red accent line beneath speedometer
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .height(2.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, VwColors.GtiRed, Color.Transparent)
                            )
                        )
                )

                // Door alert pill if any door/trunk is open
                if (telemetry.anyDoorOpen) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(VwColors.GtiRed.copy(alpha = 0.2f))
                            .border(1.dp, VwColors.GtiRed, RoundedCornerShape(4.dp))
                            .padding(horizontal = 10.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = buildOpenDoorSummary(telemetry),
                            color = VwColors.AlertRedBright,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.0.sp
                        )
                    }
                }
            }

            // Center: 2D Red VW Gol Sedan + Real-Time Door Indicators
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                // Subtle dark automotive stage glow under car
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawOval(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                VwColors.GtiRed.copy(alpha = if (telemetry.anyDoorOpen) 0.22f else 0.10f),
                                Color.Transparent
                            ),
                            center = Offset(size.width / 2f, size.height / 2f),
                            radius = size.minDimension * 0.62f
                        ),
                        topLeft = Offset(size.width * 0.16f, size.height * 0.08f),
                        size = Size(size.width * 0.68f, size.height * 0.84f)
                    )
                }

                // Aspect-locked container so door overlays align precisely with R.drawable.gol_sedan_red
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .aspectRatio(320f / 620f),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.gol_sedan_red),
                        contentDescription = "VW Gol Sedán Rojo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )

                    DoorOverlayIndicators(
                        leftFrontOpen = telemetry.leftFrontDoorOpen,
                        rightFrontOpen = telemetry.rightFrontDoorOpen,
                        leftRearOpen = telemetry.leftRearDoorOpen,
                        rightRearOpen = telemetry.rightRearDoorOpen,
                        backDoorOpen = telemetry.backDoorOpen,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Bottom Row: RPM Bar (Left) | Odometer (Center) | Coolant Temp Bar (Right)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Left: RPM Bar
                val rpmFraction = (telemetry.engineRpm / 7000f).coerceIn(0f, 1f)
                val rpmColor = if (telemetry.engineRpm >= 5800) VwColors.AlertRedBright else VwColors.GtiRed
                TelemetryBarGauge(
                    label = "RPM",
                    valueText = "${telemetry.engineRpm}",
                    progress = rpmFraction,
                    barColor = rpmColor,
                    modifier = Modifier.weight(1f)
                )

                // Center: Digital Odometer
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(VwColors.DeepBlack.copy(alpha = 0.7f))
                        .border(1.dp, VwColors.MetallicBorder, RoundedCornerShape(4.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = if (telemetry.isUsingOdometerFallback) "ODÓMETRO (EST.)" else "ODÓMETRO",
                        color = VwColors.TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.2.sp
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = odometerText,
                        color = VwColors.PureWhite,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    )
                }

                // Right: Coolant Temperature Bar (50°C .. 130°C)
                val tempFraction = ((telemetry.waterTempC - 50f) / 80f).coerceIn(0f, 1f)
                val tempColor = when {
                    telemetry.waterTempC >= 105 -> VwColors.AlertRedBright
                    telemetry.waterTempC < 65 -> VwColors.CoolBlue
                    else -> VwColors.GtiRed
                }
                TelemetryBarGauge(
                    label = "TEMP. AGUA",
                    valueText = "${telemetry.waterTempC}${telemetry.waterTempUnit}",
                    progress = tempFraction,
                    barColor = tempColor,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun TelemetryBarGauge(
    label: String,
    valueText: String,
    progress: Float,
    barColor: Color,
    modifier: Modifier = Modifier
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 220),
        label = "gauge_progress"
    )

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                color = VwColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp
            )
            Text(
                text = valueText,
                color = VwColors.PureWhite,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
        ) {
            val radius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            // Track
            drawRoundRect(
                color = VwColors.MetallicBorder,
                size = size,
                cornerRadius = radius
            )
            // Filled progress
            val fillWidth = (size.width * animatedProgress).coerceAtLeast(if (animatedProgress > 0f) 4f else 0f)
            if (fillWidth > 0f) {
                drawRoundRect(
                    color = barColor,
                    size = Size(fillWidth, size.height),
                    cornerRadius = radius
                )
            }
        }
    }
}

/**
 * Draws crisp pulsing bright-red door & trunk open arcs aligned with the VW Gol Sedan top-down view.
 */
@Composable
private fun DoorOverlayIndicators(
    leftFrontOpen: Boolean,
    rightFrontOpen: Boolean,
    leftRearOpen: Boolean,
    rightRearOpen: Boolean,
    backDoorOpen: Boolean,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "door_pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650, easing = EaseInOutSine),
            repeatMode = RepeatMode.Reverse
        ),
        label = "door_pulse_alpha"
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val brightRed = VwColors.AlertRedBright.copy(alpha = pulseAlpha)
        val fillRed = VwColors.GtiRed.copy(alpha = 0.34f * pulseAlpha)
        val strokePx = 4.dp.toPx()

        // Left Front Door (driver side, top-left swing out)
        if (leftFrontOpen) {
            val hinge = Offset(w * 0.23f, h * 0.34f)
            val edge = Offset(w * 0.01f, h * 0.49f)
            val bodyEnd = Offset(w * 0.23f, h * 0.53f)
            val doorPath = Path().apply {
                moveTo(hinge.x, hinge.y)
                lineTo(edge.x, edge.y)
                lineTo(bodyEnd.x, bodyEnd.y)
                close()
            }
            drawPath(doorPath, color = fillRed)
            drawLine(brightRed, start = hinge, end = edge, strokeWidth = strokePx, cap = StrokeCap.Round)
            drawCircle(brightRed, radius = 5.dp.toPx(), center = edge)
        }

        // Right Front Door (passenger side, top-right swing out)
        if (rightFrontOpen) {
            val hinge = Offset(w * 0.77f, h * 0.34f)
            val edge = Offset(w * 0.99f, h * 0.49f)
            val bodyEnd = Offset(w * 0.77f, h * 0.53f)
            val doorPath = Path().apply {
                moveTo(hinge.x, hinge.y)
                lineTo(edge.x, edge.y)
                lineTo(bodyEnd.x, bodyEnd.y)
                close()
            }
            drawPath(doorPath, color = fillRed)
            drawLine(brightRed, start = hinge, end = edge, strokeWidth = strokePx, cap = StrokeCap.Round)
            drawCircle(brightRed, radius = 5.dp.toPx(), center = edge)
        }

        // Left Rear Door
        if (leftRearOpen) {
            val hinge = Offset(w * 0.23f, h * 0.54f)
            val edge = Offset(w * 0.02f, h * 0.69f)
            val bodyEnd = Offset(w * 0.23f, h * 0.72f)
            val doorPath = Path().apply {
                moveTo(hinge.x, hinge.y)
                lineTo(edge.x, edge.y)
                lineTo(bodyEnd.x, bodyEnd.y)
                close()
            }
            drawPath(doorPath, color = fillRed)
            drawLine(brightRed, start = hinge, end = edge, strokeWidth = strokePx, cap = StrokeCap.Round)
            drawCircle(brightRed, radius = 5.dp.toPx(), center = edge)
        }

        // Right Rear Door
        if (rightRearOpen) {
            val hinge = Offset(w * 0.77f, h * 0.54f)
            val edge = Offset(w * 0.98f, h * 0.69f)
            val bodyEnd = Offset(w * 0.77f, h * 0.72f)
            val doorPath = Path().apply {
                moveTo(hinge.x, hinge.y)
                lineTo(edge.x, edge.y)
                lineTo(bodyEnd.x, bodyEnd.y)
                close()
            }
            drawPath(doorPath, color = fillRed)
            drawLine(brightRed, start = hinge, end = edge, strokeWidth = strokePx, cap = StrokeCap.Round)
            drawCircle(brightRed, radius = 5.dp.toPx(), center = edge)
        }

        // Back Door / Trunk (Cajuela)
        if (backDoorOpen) {
            val trunkRectTopLeft = Offset(w * 0.27f, h * 0.80f)
            val trunkRectSize = Size(w * 0.46f, h * 0.16f)
            drawRoundRect(
                color = fillRed,
                topLeft = trunkRectTopLeft,
                size = trunkRectSize,
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
            )
            drawRoundRect(
                color = brightRed,
                topLeft = trunkRectTopLeft,
                size = trunkRectSize,
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                style = Stroke(width = 3.dp.toPx())
            )
        }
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
    return "ABIERTO: ${openList.joinToString(" • ")}"
}
