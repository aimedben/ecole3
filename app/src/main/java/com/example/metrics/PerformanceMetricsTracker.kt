package com.example.metrics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.ceil

enum class LatencyStage {
    CAMERA_INIT,
    FIRST_DETECTION,
    STABILIZATION,
    EMBEDDING_EXTRACTION,
    IDENTITY_MATCHING,
    LOCAL_PERSISTENCE,
    BACKGROUND_SYNC,
    TOTAL_CHECKIN
}

data class StageLatencyStats(
    val stage: LatencyStage,
    val sampleCount: Int = 0,
    val lastMs: Long = 0L,
    val medianMs: Long = 0L,
    val p95Ms: Long = 0L,
    val minMs: Long = 0L,
    val maxMs: Long = 0L
)

data class PerformanceSnapshot(
    val stages: Map<LatencyStage, StageLatencyStats> = LatencyStage.entries.associateWith {
        StageLatencyStats(stage = it)
    },
    val lastUpdatedEpochMs: Long = 0L
) {
    fun statsFor(stage: LatencyStage): StageLatencyStats =
        stages[stage] ?: StageLatencyStats(stage = stage)
}

/**
 * Thread-safe sliding-window latency telemetry tracker.
 * Computes exact median (p50) and 95th percentile (p95) across all check-in pipeline stages
 * without logging any PII or biometric material.
 */
class PerformanceMetricsTracker(
    private val maxSamplesPerStage: Int = 120,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val buffers: Map<LatencyStage, ArrayDeque<Long>> =
        LatencyStage.entries.associateWith { ArrayDeque() }
    private val lastValues: MutableMap<LatencyStage, Long> =
        LatencyStage.entries.associateWith { 0L }.toMutableMap()

    private val _snapshot = MutableStateFlow(PerformanceSnapshot())
    val snapshot: StateFlow<PerformanceSnapshot> = _snapshot.asStateFlow()

    fun recordDuration(stage: LatencyStage, durationMs: Long) {
        val clamped = durationMs.coerceAtLeast(0L)
        val newSnapshot = synchronized(lock) {
            val queue = buffers.getValue(stage)
            if (queue.size >= maxSamplesPerStage) {
                queue.removeFirst()
            }
            queue.addLast(clamped)
            lastValues[stage] = clamped
            buildSnapshotLocked()
        }
        _snapshot.value = newSnapshot
    }

    inline fun <T> measure(stage: LatencyStage, block: () -> T): T {
        val startNs = System.nanoTime()
        return try {
            block()
        } finally {
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            recordDuration(stage, elapsedMs)
        }
    }

    suspend inline fun <T> measureSuspend(stage: LatencyStage, block: suspend () -> T): T {
        val startNs = System.nanoTime()
        return try {
            block()
        } finally {
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            recordDuration(stage, elapsedMs)
        }
    }

    fun currentSnapshot(): PerformanceSnapshot = _snapshot.value

    fun reset() {
        val cleared = synchronized(lock) {
            buffers.values.forEach { it.clear() }
            LatencyStage.entries.forEach { lastValues[it] = 0L }
            PerformanceSnapshot(lastUpdatedEpochMs = clockMs())
        }
        _snapshot.value = cleared
    }

    private fun buildSnapshotLocked(): PerformanceSnapshot {
        val statsMap = LatencyStage.entries.associateWith { stage ->
            val values = buffers.getValue(stage).toList()
            computeStats(stage = stage, samples = values, lastMs = lastValues[stage] ?: 0L)
        }
        return PerformanceSnapshot(
            stages = statsMap,
            lastUpdatedEpochMs = clockMs()
        )
    }

    companion object {
        fun computeStats(
            stage: LatencyStage,
            samples: List<Long>,
            lastMs: Long = samples.lastOrNull() ?: 0L
        ): StageLatencyStats {
            if (samples.isEmpty()) {
                return StageLatencyStats(stage = stage)
            }
            val sorted = samples.sorted()
            val median = percentileSorted(sorted, 0.50)
            val p95 = percentileSorted(sorted, 0.95)
            return StageLatencyStats(
                stage = stage,
                sampleCount = sorted.size,
                lastMs = lastMs,
                medianMs = median,
                p95Ms = p95,
                minMs = sorted.first(),
                maxMs = sorted.last()
            )
        }

        private fun percentileSorted(sorted: List<Long>, percentile: Double): Long {
            if (sorted.isEmpty()) return 0L
            if (sorted.size == 1) return sorted[0]
            val rank = ceil(percentile * sorted.size).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }
    }
}
