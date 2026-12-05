package com.example.face

enum class ScannerState {
    NO_FACE,
    MULTIPLE_FACES,
    ALIGNING,
    STABILIZING,
    READY,
    CAPTURING,
    RECOGNIZING,
    SUCCESS,
    UNKNOWN,
    ERROR
}

enum class EnrollmentPoseStep {
    FRONT,
    LEFT,
    RIGHT
}

enum class QualityIssue {
    NONE,
    NO_FACE,
    MULTIPLE_FACES,
    TOO_FAR,
    TOO_CLOSE,
    OFF_CENTER,
    LOOK_STRAIGHT,
    TILT_HEAD,
    PITCH_HEAD,
    POSE_TURN_LEFT,
    POSE_TURN_RIGHT,
    LOW_LIGHT,
    BLURRY,
    OCCLUDED_LANDMARKS,
    SPOOF_SUSPECTED,
    UNSTABLE
}

data class NormalizedPoint(
    val x: Float,
    val y: Float
)

data class FacialLandmarksUi(
    val leftEye: NormalizedPoint? = null,
    val rightEye: NormalizedPoint? = null,
    val nose: NormalizedPoint? = null,
    val mouthLeft: NormalizedPoint? = null,
    val mouthRight: NormalizedPoint? = null,
    val mouthBottom: NormalizedPoint? = null
)

data class TrackedFaceUi(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val isAligned: Boolean,
    val landmarks: FacialLandmarksUi? = null
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

data class ScannerUiSnapshot(
    val state: ScannerState = ScannerState.NO_FACE,
    val qualityIssue: QualityIssue = QualityIssue.NO_FACE,
    val stabilizationProgress: Float = 0f,
    val faces: List<TrackedFaceUi> = emptyList(),
    val lumaAverage: Float = 0f,
    val sharpnessScore: Float = 0f,
    val errorMessage: String? = null,
    val lastLatencyMs: Long = 0L,
    val confidenceScore: Float? = null,
    val activePoseStep: EnrollmentPoseStep? = null,
    val completedPoseSteps: Set<EnrollmentPoseStep> = emptySet()
)
