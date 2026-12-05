package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
@Entity(
    tableName = "attendance_records",
    indices = [
        Index(value = ["dateKey"]),
        Index(value = ["studentId", "dateKey"]),
        Index(value = ["eventUid"], unique = true),
        Index(value = ["syncStatus"])
    ]
)
data class AttendanceEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val studentId: Int,
    val studentName: String,
    val className: String,
    val gender: String = "F",
    val dateKey: String, // yyyy-MM-dd
    val timestampMillis: Long,
    val timeFormatted: String, // HH:mm
    val method: String = "FACIAL", // FACIAL, QR_BADGE, MANUEL
    val status: String = "PRESENT", // PRESENT
    val eventType: String = EVENT_TYPE_ENTRY, // IN / OUT
    val eventUid: String = UUID.randomUUID().toString(),
    val syncStatus: String = SYNC_STATUS_PENDING, // PENDING / SYNCED / FAILED
    val syncAttempts: Int = 0
) {
    companion object {
        const val EVENT_TYPE_ENTRY = "IN"
        const val EVENT_TYPE_EXIT = "OUT"
        const val SYNC_STATUS_PENDING = "PENDING"
        const val SYNC_STATUS_SYNCED = "SYNCED"
        const val SYNC_STATUS_FAILED = "FAILED"
    }
}
