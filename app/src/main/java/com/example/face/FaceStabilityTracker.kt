package com.example.face

import kotlin.math.abs

data class StabilityUpdate(
    val state: ScannerState,
    val issue: QualityIssue,
    val progress: Float,
    val shouldTriggerCapture: Boolean
)

/**
 * Verifies consecutive-frame spatial and angular stability before triggering automatic capture.
 * Enforces cooldown and single-trigger lock to eliminate accidental or repeated captures.
 */
class FaceStabilityTracker(
    private val requiredStableFrames: Int = 4,
    private val maxCenterDelta: Float = 0.055f,
    private val maxScaleDelta: Float = 0.065f,
    private val maxAngleDeltaDeg: Float = 7.5f,
    private val captureCooldownMs: Long = 2600L
) {
    private var previousGeometry: FaceGeometryInput? = null
    private var stableStreak: Int = 0
    private var capturePending: Boolean = false
    private var lastTriggerEpochMs: Long = 0L
    private var stabilizationStartedEpochMs: Long = 0L

    fun onQualityEvaluated(
        evaluation: FaceQualityEvaluation,
        nowMs: Long
    ): StabilityUpdate {
        if (!evaluation.isAcceptable || evaluation.geometry == null) {
            previousGeometry = null
            stableStreak = 0
            stabilizationStartedEpochMs = 0L
            return StabilityUpdate(
                state = evaluation.state,
                issue = evaluation.issue,
                progress = 0f,
                shouldTriggerCapture = false
            )
        }

        if (capturePending) {
            return StabilityUpdate(
                state = ScannerState.CAPTURING,
                issue = QualityIssue.NONE,
                progress = 1f,
                shouldTriggerCapture = false
            )
        }

        val current = evaluation.geometry
        val prev = previousGeometry

        val isSameTrack = prev != null &&
            (current.trackingId == null || prev.trackingId == null || current.trackingId == prev.trackingId)

        val isSpatiallyStable = prev != null && isSameTrack &&
            abs(current.centerX - prev.centerX) <= maxCenterDelta &&
            abs(current.centerY - prev.centerY) <= maxCenterDelta &&
            abs(current.widthRatio - prev.widthRatio) <= maxScaleDelta &&
            abs(current.heightRatio - prev.heightRatio) <= maxScaleDelta &&
            abs(current.yaw - prev.yaw) <= maxAngleDeltaDeg &&
            abs(current.pitch - prev.pitch) <= maxAngleDeltaDeg &&
            abs(current.roll - prev.roll) <= maxAngleDeltaDeg

        previousGeometry = current

        if (prev == null) {
            stableStreak = 1
            stabilizationStartedEpochMs = nowMs
        } else if (!isSpatiallyStable) {
            stableStreak = 1
            stabilizationStartedEpochMs = nowMs
            return StabilityUpdate(
                state = ScannerState.STABILIZING,
                issue = QualityIssue.UNSTABLE,
                progress = (1f / requiredStableFrames).coerceIn(0.15f, 0.4f),
                shouldTriggerCapture = false
            )
        } else {
            stableStreak = (stableStreak + 1).coerceAtMost(requiredStableFrames)
            if (stabilizationStartedEpochMs == 0L) {
                stabilizationStartedEpochMs = nowMs
            }
        }

        val progress = (stableStreak.toFloat() / requiredStableFrames.coerceAtLeast(1)).coerceIn(0f, 1f)
        if (stableStreak < requiredStableFrames) {
            return StabilityUpdate(
                state = ScannerState.STABILIZING,
                issue = QualityIssue.NONE,
                progress = progress,
                shouldTriggerCapture = false
            )
        }

        if (lastTriggerEpochMs > 0L && (nowMs - lastTriggerEpochMs) < captureCooldownMs) {
            return StabilityUpdate(
                state = ScannerState.STABILIZING,
                issue = QualityIssue.NONE,
                progress = 0.95f,
                shouldTriggerCapture = false
            )
        }

        capturePending = true
        lastTriggerEpochMs = nowMs
        return StabilityUpdate(
            state = ScannerState.READY,
            issue = QualityIssue.NONE,
            progress = 1f,
            shouldTriggerCapture = true
        )
    }

    fun consumeStabilizationDurationMs(nowMs: Long): Long {
        val started = stabilizationStartedEpochMs
        stabilizationStartedEpochMs = 0L
        return if (started > 0L) (nowMs - started).coerceAtLeast(0L) else 0L
    }

    fun completeCaptureCycle() {
        capturePending = false
        stableStreak = 0
        previousGeometry = null
        stabilizationStartedEpochMs = 0L
    }

    fun reset(clearCooldown: Boolean = false) {
        capturePending = false
        stableStreak = 0
        previousGeometry = null
        stabilizationStartedEpochMs = 0L
        if (clearCooldown) {
            lastTriggerEpochMs = 0L
        }
    }
}
