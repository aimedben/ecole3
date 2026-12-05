package com.example.face

import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.abs

data class FaceGeometryInput(
    val normalizedLeft: Float,
    val normalizedTop: Float,
    val normalizedRight: Float,
    val normalizedBottom: Float,
    val yaw: Float,
    val pitch: Float,
    val roll: Float,
    val hasLeftEye: Boolean,
    val hasRightEye: Boolean,
    val hasNose: Boolean,
    val hasMouth: Boolean,
    val trackingId: Int? = null,
    /**
     * Normalized horizontal nose shift relative to face center in upright sensor coordinates
     * (positive = toward image right, negative = toward image left).
     */
    val normalizedNoseOffsetX: Float? = null
) {
    val widthRatio: Float get() = (normalizedRight - normalizedLeft).coerceAtLeast(0f)
    val heightRatio: Float get() = (normalizedBottom - normalizedTop).coerceAtLeast(0f)
    val centerX: Float get() = (normalizedLeft + normalizedRight) * 0.5f
    val centerY: Float get() = (normalizedTop + normalizedBottom) * 0.5f
    val visibleLandmarkCount: Int
        get() = listOf(hasLeftEye, hasRightEye, hasNose, hasMouth).count { it }
}

data class FrameSignalMetrics(
    val meanLuma: Float,
    val lumaStdDev: Float,
    val sharpnessScore: Float
)

data class FaceQualityEvaluation(
    val state: ScannerState,
    val issue: QualityIssue,
    val isAcceptable: Boolean,
    val geometry: FaceGeometryInput? = null,
    val matchedPoseStep: EnrollmentPoseStep? = null
)

/**
 * Evaluates capture-readiness quality criteria before allowing auto-capture:
 * single face, framing/centering, min & max distance, yaw/pitch/roll orientation,
 * core landmark visibility, ambient luminance, front-camera-calibrated blur/sharpness,
 * passive texture check, and 3-position guided pose matching (FRONT, LEFT, RIGHT).
 */
class FaceQualityAnalyzer(
    private val config: QualityConfig = QualityConfig()
) {
    data class QualityConfig(
        val minWidthRatio: Float = 0.14f,
        val minHeightRatio: Float = 0.14f,
        val maxWidthRatio: Float = 0.84f,
        val maxHeightRatio: Float = 0.86f,
        val centerXMin: Float = 0.18f,
        val centerXMax: Float = 0.82f,
        val centerYMin: Float = 0.14f,
        val centerYMax: Float = 0.86f,
        val maxYawDeg: Float = 18f,
        val maxPitchDeg: Float = 17f,
        val maxRollDeg: Float = 15f,
        val minLuma: Float = 22f,
        val maxLuma: Float = 248f,
        val minSharpnessScore: Float = 4.8f,
        val sidePoseSharpnessScore: Float = 3.2f,
        val minTextureStdDev: Float = 3.0f
    )

    fun evaluate(
        faces: List<FaceGeometryInput>,
        signal: FrameSignalMetrics? = null,
        requireAllLandmarks: Boolean = true
    ): FaceQualityEvaluation {
        val baseError = evaluateSharedGates(
            faces = faces,
            signal = signal,
            centerXRange = config.centerXMin..config.centerXMax,
            centerYRange = config.centerYMin..config.centerYMax,
            sharpnessThreshold = config.minSharpnessScore
        )
        if (baseError != null) return baseError

        val face = faces.first()

        if (abs(face.yaw) > config.maxYawDeg) {
            return FaceQualityEvaluation(
                state = ScannerState.ALIGNING,
                issue = QualityIssue.LOOK_STRAIGHT,
                isAcceptable = false,
                geometry = face
            )
        }

        if (abs(face.pitch) > config.maxPitchDeg) {
            return FaceQualityEvaluation(
                state = ScannerState.ALIGNING,
                issue = QualityIssue.PITCH_HEAD,
                isAcceptable = false,
                geometry = face
            )
        }

        if (abs(face.roll) > config.maxRollDeg) {
            return FaceQualityEvaluation(
                state = ScannerState.ALIGNING,
                issue = QualityIssue.TILT_HEAD,
                isAcceptable = false,
                geometry = face
            )
        }

        val landmarksOk = if (requireAllLandmarks) {
            face.hasLeftEye && face.hasRightEye && face.hasNose && face.hasMouth
        } else {
            face.visibleLandmarkCount >= 2 && (face.hasLeftEye || face.hasRightEye)
        }
        if (!landmarksOk) {
            return FaceQualityEvaluation(
                state = ScannerState.ALIGNING,
                issue = QualityIssue.OCCLUDED_LANDMARKS,
                isAcceptable = false,
                geometry = face
            )
        }

        return FaceQualityEvaluation(
            state = ScannerState.STABILIZING,
            issue = QualityIssue.NONE,
            isAcceptable = true,
            geometry = face,
            matchedPoseStep = EnrollmentPoseStep.FRONT
        )
    }

    /**
     * Evaluates a single frame against a target [EnrollmentPoseStep] in the 3-position guided flow
     * (FRONT, LEFT, RIGHT). Supports [candidateSteps] so either remaining side angle is accepted
     * seamlessly without artificial stalls or false blur rejections on cheek/profile regions.
     */
    fun evaluatePoseStep(
        faces: List<FaceGeometryInput>,
        targetStep: EnrollmentPoseStep,
        mirrorX: Boolean,
        signal: FrameSignalMetrics? = null,
        candidateSteps: Set<EnrollmentPoseStep> = setOf(targetStep)
    ): FaceQualityEvaluation {
        val expectsSidePose = EnrollmentPoseStep.FRONT !in candidateSteps
        val sharpnessThreshold = if (expectsSidePose) {
            config.sidePoseSharpnessScore
        } else {
            config.minSharpnessScore
        }
        val baseError = evaluateSharedGates(
            faces = faces,
            signal = signal,
            centerXRange = 0.10f..0.90f,
            centerYRange = 0.10f..0.90f,
            sharpnessThreshold = sharpnessThreshold
        )
        if (baseError != null) return baseError

        val face = faces.first()

        if (abs(face.roll) > 24f) {
            return FaceQualityEvaluation(
                state = ScannerState.ALIGNING,
                issue = QualityIssue.TILT_HEAD,
                isAcceptable = false,
                geometry = face
            )
        }

        if (face.visibleLandmarkCount < 2) {
            return FaceQualityEvaluation(
                state = ScannerState.ALIGNING,
                issue = QualityIssue.OCCLUDED_LANDMARKS,
                isAcceptable = false,
                geometry = face
            )
        }

        val detectedPose = classifyCurrentPose(
            face = face,
            mirrorX = mirrorX,
            candidateSteps = candidateSteps
        )
        if (detectedPose != null && detectedPose in candidateSteps) {
            return FaceQualityEvaluation(
                state = ScannerState.STABILIZING,
                issue = QualityIssue.NONE,
                isAcceptable = true,
                geometry = face,
                matchedPoseStep = detectedPose
            )
        }

        val guidanceIssue = when (targetStep) {
            EnrollmentPoseStep.FRONT -> when {
                abs(face.yaw) > 14f -> QualityIssue.LOOK_STRAIGHT
                abs(face.pitch) > 18f -> QualityIssue.PITCH_HEAD
                else -> QualityIssue.LOOK_STRAIGHT
            }
            EnrollmentPoseStep.LEFT -> QualityIssue.POSE_TURN_LEFT
            EnrollmentPoseStep.RIGHT -> QualityIssue.POSE_TURN_RIGHT
        }

        return FaceQualityEvaluation(
            state = ScannerState.ALIGNING,
            issue = guidanceIssue,
            isAcceptable = false,
            geometry = face
        )
    }

    private fun classifyCurrentPose(
        face: FaceGeometryInput,
        mirrorX: Boolean,
        candidateSteps: Set<EnrollmentPoseStep>
    ): EnrollmentPoseStep? {
        val rawMirrorAwareYaw = if (mirrorX) -face.yaw else face.yaw
        val noseShiftDisplay = face.normalizedNoseOffsetX?.let { rawShift ->
            if (mirrorX) -rawShift else rawShift
        }
        val absYaw = abs(face.yaw)

        // Prioritize FRONT when expected and face looks straight enough
        if (EnrollmentPoseStep.FRONT in candidateSteps &&
            absYaw <= 14f &&
            abs(face.pitch) <= 18f
        ) {
            return EnrollmentPoseStep.FRONT
        }

        // Side turns (LEFT / RIGHT) with zero yaw deadzone when side angles are pending
        val minSideYaw = if (EnrollmentPoseStep.FRONT in candidateSteps) 14f else 10.5f
        if (absYaw in minSideYaw..60f && abs(face.pitch) <= 24f) {
            val isRightOnDisplay = if (noseShiftDisplay != null && abs(noseShiftDisplay) >= 0.028f) {
                noseShiftDisplay > 0f
            } else {
                rawMirrorAwareYaw > 0f
            }
            return if (isRightOnDisplay) EnrollmentPoseStep.RIGHT else EnrollmentPoseStep.LEFT
        }

        return null
    }

    private fun evaluateSharedGates(
        faces: List<FaceGeometryInput>,
        signal: FrameSignalMetrics?,
        centerXRange: ClosedFloatingPointRange<Float>,
        centerYRange: ClosedFloatingPointRange<Float>,
        sharpnessThreshold: Float
    ): FaceQualityEvaluation? {
        if (faces.isEmpty()) {
            return FaceQualityEvaluation(
                state = ScannerState.NO_FACE,
                issue = QualityIssue.NO_FACE,
                isAcceptable = false
            )
        }
        if (faces.size > 1) {
            return FaceQualityEvaluation(
                state = ScannerState.MULTIPLE_FACES,
                issue = QualityIssue.MULTIPLE_FACES,
                isAcceptable = false
            )
        }

        val face = faces.first()

        if (signal != null) {
            if (signal.meanLuma < config.minLuma || signal.meanLuma > config.maxLuma) {
                return FaceQualityEvaluation(
                    state = ScannerState.ALIGNING,
                    issue = QualityIssue.LOW_LIGHT,
                    isAcceptable = false,
                    geometry = face
                )
            }
            if (signal.sharpnessScore < sharpnessThreshold) {
                return FaceQualityEvaluation(
                    state = ScannerState.ALIGNING,
                    issue = QualityIssue.BLURRY,
                    isAcceptable = false,
                    geometry = face
                )
            }
            if (signal.lumaStdDev < config.minTextureStdDev) {
                return FaceQualityEvaluation(
                    state = ScannerState.ALIGNING,
                    issue = QualityIssue.SPOOF_SUSPECTED,
                    isAcceptable = false,
                    geometry = face
                )
            }
        }

        if (face.widthRatio < config.minWidthRatio || face.heightRatio < config.minHeightRatio) {
            return FaceQualityEvaluation(
                state = ScannerState.ALIGNING,
                issue = QualityIssue.TOO_FAR,
                isAcceptable = false,
                geometry = face
            )
        }

        if (face.widthRatio > config.maxWidthRatio || face.heightRatio > config.maxHeightRatio) {
            return FaceQualityEvaluation(
                state = ScannerState.ALIGNING,
                issue = QualityIssue.TOO_CLOSE,
                isAcceptable = false,
                geometry = face
            )
        }

        if (face.centerX !in centerXRange || face.centerY !in centerYRange) {
            return FaceQualityEvaluation(
                state = ScannerState.ALIGNING,
                issue = QualityIssue.OFF_CENTER,
                isAcceptable = false,
                geometry = face
            )
        }

        return null
    }

    companion object {
        fun fromMlKitFace(
            face: Face,
            imageWidth: Int,
            imageHeight: Int
        ): FaceGeometryInput {
            val w = imageWidth.coerceAtLeast(1).toFloat()
            val h = imageHeight.coerceAtLeast(1).toFloat()
            val box = face.boundingBox
            val normLeft = (box.left / w).coerceIn(0f, 1f)
            val normRight = (box.right / w).coerceIn(0f, 1f)
            val normWidth = (normRight - normLeft).coerceAtLeast(0.01f)
            val boxCenterX = (normLeft + normRight) * 0.5f
            val nosePos = face.getLandmark(FaceLandmark.NOSE_BASE)?.position
            val noseOffsetX = nosePos?.let { p ->
                val normNoseX = (p.x / w).coerceIn(0f, 1f)
                (normNoseX - boxCenterX) / normWidth
            }
            return FaceGeometryInput(
                normalizedLeft = normLeft,
                normalizedTop = (box.top / h).coerceIn(0f, 1f),
                normalizedRight = normRight,
                normalizedBottom = (box.bottom / h).coerceIn(0f, 1f),
                yaw = face.headEulerAngleY,
                pitch = face.headEulerAngleX,
                roll = face.headEulerAngleZ,
                hasLeftEye = face.getLandmark(FaceLandmark.LEFT_EYE) != null,
                hasRightEye = face.getLandmark(FaceLandmark.RIGHT_EYE) != null,
                hasNose = nosePos != null,
                hasMouth = face.getLandmark(FaceLandmark.MOUTH_BOTTOM) != null,
                trackingId = face.trackingId,
                normalizedNoseOffsetX = noseOffsetX
            )
        }

        fun toUiLandmarks(
            face: Face,
            imageWidth: Int,
            imageHeight: Int,
            mirrorX: Boolean
        ): FacialLandmarksUi {
            val w = imageWidth.coerceAtLeast(1).toFloat()
            val h = imageHeight.coerceAtLeast(1).toFloat()
            fun pt(type: Int): NormalizedPoint? {
                val p = face.getLandmark(type)?.position ?: return null
                val nx = (p.x / w).coerceIn(0f, 1f)
                val ny = (p.y / h).coerceIn(0f, 1f)
                return NormalizedPoint(
                    x = if (mirrorX) 1f - nx else nx,
                    y = ny
                )
            }
            return FacialLandmarksUi(
                leftEye = pt(FaceLandmark.LEFT_EYE),
                rightEye = pt(FaceLandmark.RIGHT_EYE),
                nose = pt(FaceLandmark.NOSE_BASE),
                mouthLeft = pt(FaceLandmark.MOUTH_LEFT),
                mouthRight = pt(FaceLandmark.MOUTH_RIGHT),
                mouthBottom = pt(FaceLandmark.MOUTH_BOTTOM)
            )
        }
    }
}
