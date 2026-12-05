package com.example.attendance

import com.example.data.local.entity.AttendanceEntity
import com.example.data.local.entity.StudentEntity
import com.example.data.repository.CanteenRepository
import com.example.data.repository.CheckInOutcome
import com.example.metrics.LatencyStage
import com.example.metrics.PerformanceMetricsTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Local-first attendance coordinator:
 * 1. Guards against accidental rapid duplicate bursts in RAM before hitting SQLite.
 * 2. Persists immediately into Room WAL database (< 5ms) and records LOCAL_PERSISTENCE telemetry.
 * 3. Triggers non-blocking asynchronous background sync without delaying UI confirmation.
 */
class AttendanceManager(
    private val repository: CanteenRepository,
    private val metricsTracker: PerformanceMetricsTracker,
    private val syncWorker: AttendanceSyncWorker,
    private val duplicateBurstWindowMs: Long = 2_500L
) {
    private data class CachedBurstRecord(
        val dateKey: String,
        val record: AttendanceEntity,
        val recordedAtMs: Long
    )

    private val recentStudentRecords = ConcurrentHashMap<Int, CachedBurstRecord>()

    suspend fun recordCheckIn(
        student: StudentEntity,
        method: String,
        dateKey: String = CanteenRepository.currentDateKey(),
        eventType: String = AttendanceEntity.EVENT_TYPE_ENTRY,
        nowMs: Long = System.currentTimeMillis()
    ): CheckInOutcome {
        val cached = recentStudentRecords[student.id]
        if (cached != null &&
            cached.dateKey == dateKey &&
            (nowMs - cached.recordedAtMs) < duplicateBurstWindowMs
        ) {
            return CheckInOutcome.AlreadyCheckedIn(student, cached.record)
        }

        val outcome = metricsTracker.measureSuspend(LatencyStage.LOCAL_PERSISTENCE) {
            withContext(Dispatchers.IO) {
                repository.performCheckIn(
                    student = student,
                    method = method,
                    dateKey = dateKey,
                    eventType = eventType
                )
            }
        }

        when (outcome) {
            is CheckInOutcome.Accepted -> {
                recentStudentRecords[student.id] = CachedBurstRecord(dateKey, outcome.record, nowMs)
                syncWorker.triggerImmediateFlush()
            }
            is CheckInOutcome.AlreadyCheckedIn -> {
                recentStudentRecords[student.id] = CachedBurstRecord(dateKey, outcome.existingRecord, nowMs)
            }
            CheckInOutcome.Unknown -> Unit
        }

        return outcome
    }

    fun clearStudentBurst(studentId: Int) {
        recentStudentRecords.remove(studentId)
    }

    fun clearBurstCache() {
        recentStudentRecords.clear()
    }
}
