package com.example.face

import kotlin.math.abs

enum class AmbientMoodCue {
    LAUGHING,
    RESTLESS
}

data class AmbientFrameSample(
    val centerX: Float,
    val centerY: Float,
    val widthRatio: Float,
    val heightRatio: Float,
    val yaw: Float,
    val pitch: Float,
    val roll: Float,
    val smilingProbability: Float?,
    val isUnstable: Boolean,
    val trackingId: Int?,
    val timestampMs: Long
)

/**
 * Passive, zero-blocking behavioral analyzer driven by ML Kit face classification (`smilingProbability`)
 * and frame-to-frame pose/position instability.
 * - Never blocks face capture or recognition.
 * - Enforces a strict cooldown (default 7,000 ms, within 6–8 s) to prevent audio spam.
 */
class AmbientBehaviorAnalyzer(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val smileThreshold: Float = 0.72f,
    private val bigSmileThreshold: Float = 0.86f,
    private val requiredSmileFrames: Int = 3,
    private val requiredAgitatedFrames: Int = 4,
    private val movementCenterDelta: Float = 0.045f,
    private val movementAngleDeltaDeg: Float = 6.5f
) {
    private var previousSample: AmbientFrameSample? = null
    private var smileStreak: Int = 0
    private var agitatedStreak: Int = 0
    private var lastTriggerEpochMs: Long = 0L

    fun evaluate(sample: AmbientFrameSample?): AmbientMoodCue? {
        if (sample == null) {
            previousSample = null
            smileStreak = 0
            agitatedStreak = 0
            return null
        }

        val prev = previousSample
        val sameTrack = prev != null &&
            (sample.trackingId == null || prev.trackingId == null || sample.trackingId == prev.trackingId)

        if (!sameTrack) {
            smileStreak = 0
            agitatedStreak = 0
        }

        val inCooldown = lastTriggerEpochMs > 0L && (sample.timestampMs - lastTriggerEpochMs) < cooldownMs
        if (inCooldown) {
            previousSample = sample
            smileStreak = 0
            agitatedStreak = 0
            return null
        }

        val smileProb = sample.smilingProbability
        if (smileProb != null && smileProb >= smileThreshold) {
            smileStreak += if (smileProb >= bigSmileThreshold) 2 else 1
        } else {
            smileStreak = (smileStreak - 1).coerceAtLeast(0)
        }

        val hasRapidMotion = prev != null && sameTrack && (
            abs(sample.centerX - prev.centerX) > movementCenterDelta ||
                abs(sample.centerY - prev.centerY) > movementCenterDelta ||
                abs(sample.yaw - prev.yaw) > movementAngleDeltaDeg ||
                abs(sample.pitch - prev.pitch) > movementAngleDeltaDeg ||
                abs(sample.roll - prev.roll) > movementAngleDeltaDeg
            )

        if (sample.isUnstable || hasRapidMotion) {
            agitatedStreak += 1
        } else {
            agitatedStreak = (agitatedStreak - 1).coerceAtLeast(0)
        }

        previousSample = sample

        return when {
            smileStreak >= requiredSmileFrames -> {
                lastTriggerEpochMs = sample.timestampMs
                smileStreak = 0
                agitatedStreak = 0
                AmbientMoodCue.LAUGHING
            }
            agitatedStreak >= requiredAgitatedFrames -> {
                lastTriggerEpochMs = sample.timestampMs
                smileStreak = 0
                agitatedStreak = 0
                AmbientMoodCue.RESTLESS
            }
            else -> null
        }
    }

    fun reset(clearCooldown: Boolean = false) {
        previousSample = null
        smileStreak = 0
        agitatedStreak = 0
        if (clearCooldown) {
            lastTriggerEpochMs = 0L
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 7_000L
    }
}
