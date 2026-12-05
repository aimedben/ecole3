package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FaceRetouchingNatural
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.face.EnrollmentPoseStep
import com.example.face.NormalizedPoint
import com.example.face.ScannerState
import com.example.face.ScannerUiSnapshot
import com.example.ui.i18n.LocalHorizonStrings
import com.example.ui.i18n.localizedMessage
import kotlin.math.cos
import kotlin.math.sin

private val MidnightDeep = Color(0xFF060E1F)
private val MidnightNavy = Color(0xFF0B1A33)
private val HoloCyan = Color(0xFF00E5FF)
private val HoloTurquoise = Color(0xFF2DD4BF)
private val HoloEmerald = Color(0xFF10B981)
private val HoloAmber = Color(0xFFFBBF24)
private val HoloCoral = Color(0xFFFF5A5F)

@Composable
fun BiometricHolographicOverlay(
    snapshot: ScannerUiSnapshot,
    showStatusPill: Boolean = true,
    modifier: Modifier = Modifier
) {
    val strings = LocalHorizonStrings.current
    val state = snapshot.state
    val primaryFace = snapshot.faces.firstOrNull()

    val targetAccent = when (state) {
        ScannerState.NO_FACE -> HoloCyan
        ScannerState.MULTIPLE_FACES, ScannerState.UNKNOWN, ScannerState.ERROR -> HoloCoral
        ScannerState.ALIGNING -> HoloAmber
        ScannerState.STABILIZING -> HoloTurquoise
        ScannerState.READY, ScannerState.CAPTURING, ScannerState.RECOGNIZING -> HoloCyan
        ScannerState.SUCCESS -> HoloEmerald
    }
    val accentColor by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = tween(durationMillis = 220),
        label = "holoAccentColor"
    )

    val animatedProgress by animateFloatAsState(
        targetValue = when (state) {
            ScannerState.READY, ScannerState.CAPTURING, ScannerState.RECOGNIZING, ScannerState.SUCCESS -> 1f
            ScannerState.STABILIZING -> snapshot.stabilizationProgress.coerceIn(0f, 1f)
            else -> 0f
        },
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "stabilizationRing"
    )

    // Smoothly interpolate tracked face rectangle so corner brackets follow cleanly at 60 FPS
    val targetLeft by animateFloatAsState(
        targetValue = primaryFace?.left ?: 0.23f,
        animationSpec = spring(stiffness = 380f),
        label = "faceLeft"
    )
    val targetTop by animateFloatAsState(
        targetValue = primaryFace?.top ?: 0.16f,
        animationSpec = spring(stiffness = 380f),
        label = "faceTop"
    )
    val targetRight by animateFloatAsState(
        targetValue = primaryFace?.right ?: 0.77f,
        animationSpec = spring(stiffness = 380f),
        label = "faceRight"
    )
    val targetBottom by animateFloatAsState(
        targetValue = primaryFace?.bottom ?: 0.84f,
        animationSpec = spring(stiffness = 380f),
        label = "faceBottom"
    )

    val successCheckProgress by animateFloatAsState(
        targetValue = if (state == ScannerState.SUCCESS) 1f else 0f,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "successCheckProgress"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "biometricHoloLoop")
    val laserPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1650, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "laserSweep"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.5f
            val ringRadius = minOf(w, h) * 0.38f

            // Subtle midnight-blue holographic outer vignette (transparent over face center)
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.Transparent,
                        MidnightNavy.copy(alpha = 0.28f),
                        MidnightDeep.copy(alpha = 0.68f)
                    ),
                    center = Offset(cx, cy),
                    radius = ringRadius * 1.65f
                )
            )

            // Outer calibrated biometric reticle ring + tick marks
            drawCircle(
                color = accentColor.copy(alpha = 0.24f),
                radius = ringRadius,
                center = Offset(cx, cy),
                style = Stroke(
                    width = 1.6.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
                )
            )
            for (deg in 0 until 360 step 15) {
                val rad = Math.toRadians(deg.toDouble())
                val innerR = ringRadius * if (deg % 45 == 0) 0.94f else 0.97f
                val outerR = ringRadius * 1.01f
                drawLine(
                    color = accentColor.copy(alpha = if (deg % 45 == 0) 0.60f else 0.26f),
                    start = Offset(
                        cx + (cos(rad) * innerR).toFloat(),
                        cy + (sin(rad) * innerR).toFloat()
                    ),
                    end = Offset(
                        cx + (cos(rad) * outerR).toFloat(),
                        cy + (sin(rad) * outerR).toFloat()
                    ),
                    strokeWidth = if (deg % 45 == 0) 2.2.dp.toPx() else 1.2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Animated circular stabilization progress arc (or 3-position Face-ID ring: FRONT, LEFT, RIGHT)
            val activePose = snapshot.activePoseStep
            if (activePose != null) {
                val sectorRadius = ringRadius * 1.09f
                val poseSectors = listOf(
                    EnrollmentPoseStep.FRONT to Pair(228f, 84f),
                    EnrollmentPoseStep.RIGHT to Pair(-35f, 78f),
                    EnrollmentPoseStep.LEFT to Pair(137f, 78f)
                )
                poseSectors.forEach { (step, angles) ->
                    val (startDeg, sweepDeg) = angles
                    val isDone = step in snapshot.completedPoseSteps
                    val isActive = step == activePose
                    val arcColor = when {
                        isDone -> HoloEmerald.copy(alpha = 0.95f)
                        isActive -> HoloCyan.copy(alpha = (0.55f + pulseAlpha * 0.45f).coerceIn(0f, 1f))
                        else -> HoloCyan.copy(alpha = 0.18f)
                    }
                    val arcStroke = when {
                        isDone -> 5.2.dp.toPx()
                        isActive -> 5.6.dp.toPx()
                        else -> 3.0.dp.toPx()
                    }
                    drawArc(
                        color = arcColor,
                        startAngle = startDeg,
                        sweepAngle = sweepDeg,
                        useCenter = false,
                        topLeft = Offset(cx - sectorRadius, cy - sectorRadius),
                        size = Size(sectorRadius * 2f, sectorRadius * 2f),
                        style = Stroke(width = arcStroke, cap = StrokeCap.Round)
                    )
                }

                // Animated directional chevron guiding head turn on LEFT / RIGHT steps
                if (activePose != EnrollmentPoseStep.FRONT) {
                    val bounce = (pulseAlpha - 0.6f) * 14.dp.toPx()
                    val chevronCenter = when (activePose) {
                        EnrollmentPoseStep.LEFT -> Offset(cx - ringRadius * 1.24f - bounce, cy)
                        EnrollmentPoseStep.RIGHT -> Offset(cx + ringRadius * 1.24f + bounce, cy)
                        EnrollmentPoseStep.FRONT -> Offset(cx, cy)
                    }
                    val chevSize = 11.dp.toPx()
                    val chevPath = Path().apply {
                        when (activePose) {
                            EnrollmentPoseStep.LEFT -> {
                                moveTo(chevronCenter.x + chevSize * 0.5f, chevronCenter.y - chevSize)
                                lineTo(chevronCenter.x - chevSize * 0.6f, chevronCenter.y)
                                lineTo(chevronCenter.x + chevSize * 0.5f, chevronCenter.y + chevSize)
                            }
                            EnrollmentPoseStep.RIGHT -> {
                                moveTo(chevronCenter.x - chevSize * 0.5f, chevronCenter.y - chevSize)
                                lineTo(chevronCenter.x + chevSize * 0.6f, chevronCenter.y)
                                lineTo(chevronCenter.x - chevSize * 0.5f, chevronCenter.y + chevSize)
                            }
                            EnrollmentPoseStep.FRONT -> Unit
                        }
                    }
                    drawPath(
                        path = chevPath,
                        color = HoloCyan,
                        style = Stroke(width = 3.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }

            if (animatedProgress > 0.01f) {
                drawArc(
                    color = accentColor.copy(alpha = 0.92f),
                    startAngle = -90f,
                    sweepAngle = 360f * animatedProgress,
                    useCenter = false,
                    topLeft = Offset(cx - ringRadius, cy - ringRadius),
                    size = Size(ringRadius * 2f, ringRadius * 2f),
                    style = Stroke(width = 4.2.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Holographic inner facial guide oval
            val guideW = ringRadius * 1.32f
            val guideH = ringRadius * 1.64f
            val guideLeft = cx - guideW * 0.5f
            val guideTop = cy - guideH * 0.5f
            val guideColor = when {
                EnrollmentPoseStep.FRONT in snapshot.completedPoseSteps && activePose != null ->
                    HoloEmerald.copy(alpha = 0.62f)
                else -> accentColor.copy(alpha = if (state == ScannerState.NO_FACE) pulseAlpha * 0.55f else 0.48f)
            }
            drawRoundRect(
                color = guideColor,
                topLeft = Offset(guideLeft, guideTop),
                size = Size(guideW, guideH),
                cornerRadius = CornerRadius(guideW * 0.5f, guideW * 0.5f),
                style = Stroke(width = 2.dp.toPx())
            )

            // Dynamic glowing corner brackets following detected face (or guide frame when idle)
            val boxLeft = (if (primaryFace != null) targetLeft * w else guideLeft).coerceIn(10f, w - 20f)
            val boxTop = (if (primaryFace != null) targetTop * h else guideTop).coerceIn(10f, h - 20f)
            val boxRight = (if (primaryFace != null) targetRight * w else (guideLeft + guideW)).coerceIn(boxLeft + 24f, w - 10f)
            val boxBottom = (if (primaryFace != null) targetBottom * h else (guideTop + guideH)).coerceIn(boxTop + 24f, h - 10f)
            val bracketLen = minOf(boxRight - boxLeft, boxBottom - boxTop) * 0.24f
            val bracketStroke = 3.8.dp.toPx()

            // Glow halo + sharp bracket strokes
            for (pass in 0..1) {
                val col = if (pass == 0) accentColor.copy(alpha = 0.25f) else accentColor
                val sw = if (pass == 0) bracketStroke * 2.4f else bracketStroke
                // Top-left
                drawLine(col, Offset(boxLeft, boxTop + bracketLen), Offset(boxLeft, boxTop), sw, StrokeCap.Round)
                drawLine(col, Offset(boxLeft, boxTop), Offset(boxLeft + bracketLen, boxTop), sw, StrokeCap.Round)
                // Top-right
                drawLine(col, Offset(boxRight - bracketLen, boxTop), Offset(boxRight, boxTop), sw, StrokeCap.Round)
                drawLine(col, Offset(boxRight, boxTop), Offset(boxRight, boxTop + bracketLen), sw, StrokeCap.Round)
                // Bottom-left
                drawLine(col, Offset(boxLeft, boxBottom - bracketLen), Offset(boxLeft, boxBottom), sw, StrokeCap.Round)
                drawLine(col, Offset(boxLeft, boxBottom), Offset(boxLeft + bracketLen, boxBottom), sw, StrokeCap.Round)
                // Bottom-right
                drawLine(col, Offset(boxRight - bracketLen, boxBottom), Offset(boxRight, boxBottom), sw, StrokeCap.Round)
                drawLine(col, Offset(boxRight, boxBottom), Offset(boxRight, boxBottom - bracketLen), sw, StrokeCap.Round)
            }

            // Secondary face outlines (if multiple faces detected)
            if (snapshot.faces.size > 1) {
                snapshot.faces.drop(1).forEach { extra ->
                    drawRect(
                        color = HoloCoral.copy(alpha = 0.8f),
                        topLeft = Offset(extra.left * w, extra.top * h),
                        size = Size(extra.width * w, extra.height * h),
                        style = Stroke(width = 2.4.dp.toPx())
                    )
                }
            }

            // Facial landmark nodes + subtle geometric mesh (eyes, nose, mouth)
            primaryFace?.landmarks?.let { lm ->
                fun toPx(p: NormalizedPoint): Offset = Offset(p.x * w, p.y * h)
                val leftEye = lm.leftEye?.let(::toPx)
                val rightEye = lm.rightEye?.let(::toPx)
                val nose = lm.nose?.let(::toPx)
                val mouthL = lm.mouthLeft?.let(::toPx)
                val mouthR = lm.mouthRight?.let(::toPx)
                val mouthB = lm.mouthBottom?.let(::toPx)

                val linkColor = accentColor.copy(alpha = 0.45f)
                val linkStroke = 1.4.dp.toPx()
                if (leftEye != null && rightEye != null) drawLine(linkColor, leftEye, rightEye, linkStroke)
                if (leftEye != null && nose != null) drawLine(linkColor, leftEye, nose, linkStroke)
                if (rightEye != null && nose != null) drawLine(linkColor, rightEye, nose, linkStroke)
                if (mouthL != null && mouthR != null) drawLine(linkColor, mouthL, mouthR, linkStroke)
                if (nose != null && mouthB != null) drawLine(linkColor, nose, mouthB, linkStroke)
                if (mouthL != null && mouthB != null) drawLine(linkColor, mouthL, mouthB, linkStroke)
                if (mouthR != null && mouthB != null) drawLine(linkColor, mouthR, mouthB, linkStroke)

                listOfNotNull(leftEye, rightEye, nose, mouthL, mouthR, mouthB).forEach { node ->
                    drawCircle(color = accentColor.copy(alpha = 0.28f), radius = 6.dp.toPx(), center = node)
                    drawCircle(color = Color.White.copy(alpha = 0.92f), radius = 2.6.dp.toPx(), center = node)
                }
            }

            // Animated horizontal holographic laser sweep during active tracking / recognition
            val showLaser = state in setOf(
                ScannerState.ALIGNING,
                ScannerState.STABILIZING,
                ScannerState.READY,
                ScannerState.CAPTURING,
                ScannerState.RECOGNIZING
            )
            if (showLaser) {
                val sweepY = boxTop + (boxBottom - boxTop) * laserPhase
                val trailH = (boxBottom - boxTop) * 0.16f
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            accentColor.copy(alpha = 0.26f),
                            accentColor.copy(alpha = 0.70f)
                        ),
                        startY = sweepY - trailH,
                        endY = sweepY
                    ),
                    topLeft = Offset(boxLeft, (sweepY - trailH).coerceAtLeast(boxTop)),
                    size = Size(boxRight - boxLeft, trailH.coerceAtMost(sweepY - boxTop).coerceAtLeast(1f))
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.92f),
                    start = Offset(boxLeft, sweepY),
                    end = Offset(boxRight, sweepY),
                    strokeWidth = 2.2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Luminous burst & animated checkmark on SUCCESS
            if (successCheckProgress > 0.02f) {
                drawCircle(
                    color = HoloEmerald.copy(alpha = 0.24f * successCheckProgress),
                    radius = ringRadius * 0.62f,
                    center = Offset(cx, cy)
                )
                drawCircle(
                    color = HoloEmerald.copy(alpha = 0.92f),
                    radius = ringRadius * 0.34f,
                    center = Offset(cx, cy)
                )
                val r = ringRadius * 0.18f
                val p1 = Offset(cx - r * 0.85f, cy + r * 0.05f)
                val p2 = Offset(cx - r * 0.15f, cy + r * 0.72f)
                val p3 = Offset(cx + r * 0.95f, cy - r * 0.58f)
                val path = Path().apply {
                    moveTo(p1.x, p1.y)
                    val firstLeg = (successCheckProgress * 2f).coerceIn(0f, 1f)
                    lineTo(
                        p1.x + (p2.x - p1.x) * firstLeg,
                        p1.y + (p2.y - p1.y) * firstLeg
                    )
                    if (successCheckProgress > 0.5f) {
                        val secondLeg = ((successCheckProgress - 0.5f) * 2f).coerceIn(0f, 1f)
                        lineTo(
                            p2.x + (p3.x - p2.x) * secondLeg,
                            p2.y + (p3.y - p2.y) * secondLeg
                        )
                    }
                }
                drawPath(
                    path = path,
                    color = Color.White,
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }

        if (showStatusPill) {
            val statusIcon = when (state) {
                ScannerState.MULTIPLE_FACES -> Icons.Rounded.Groups
                ScannerState.ERROR, ScannerState.UNKNOWN -> Icons.Rounded.ErrorOutline
                ScannerState.SUCCESS -> Icons.Rounded.Check
                else -> Icons.Rounded.FaceRetouchingNatural
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = MidnightDeep.copy(alpha = 0.84f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .border(1.dp, accentColor.copy(alpha = 0.55f), RoundedCornerShape(50))
                    .testTag("scanner_state_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(accentColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = state.localizedMessage(strings, snapshot.qualityIssue),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (state == ScannerState.STABILIZING && animatedProgress > 0.05f) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${(animatedProgress * 100).toInt()}%",
                            color = accentColor,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }
    }
}
