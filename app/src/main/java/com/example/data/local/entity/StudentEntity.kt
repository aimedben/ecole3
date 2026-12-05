package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
@Entity(tableName = "students")
data class StudentEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val studentUid: String = UUID.randomUUID().toString(),
    val firstName: String = "",
    val lastName: String = "",
    val fullName: String = "",
    val className: String,
    val gender: String = "F", // "F" or "M" for French grammar ("Présente" / "Présent")
    val isActive: Boolean = true,
    val avatarColorHex: Long = 0xFF5E4CE6,
    val profilePhotoUri: String? = null,
    val badgeCode: String,
    val encryptedFaceEmbedding: String? = null,
    val embeddingModelVersion: String? = null,
    val embeddingDimension: Int = 0,
    val faceEnrolledAt: Long? = null,
    val biometricConsent: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
) {
    val hasEnrolledFace: Boolean
        get() = !encryptedFaceEmbedding.isNullOrBlank() && embeddingDimension > 0

    val resolvedFirstName: String
        get() = firstName.trim().ifEmpty { splitFullName(fullName).first }

    val resolvedLastName: String
        get() = lastName.trim().ifEmpty { splitFullName(fullName).second }

    val displayFullName: String
        get() = composeFullName(resolvedFirstName, resolvedLastName, fullName)

    /** Canonical student Reference ID (`studentUid` — e.g. national 16-digit رقم التعريف or custom ID). */
    val referenceId: String
        get() = studentUid.trim()

    companion object {
        fun isOfficialNumericId(raw: String): Boolean =
            normalizeReferenceId(raw).matches(Regex("^\\d{16}$"))

        /**
         * Generates a 16-digit numeric student ID matching the official school format
         * (e.g. `1001506390000300` for boys, `1101506250209700` for girls).
         */
        fun generateNumericReferenceId(
            gender: String = "F",
            existingIds: Set<String> = emptySet(),
            seedIndex: Int = 1
        ): String {
            val prefix = if (gender.equals("M", ignoreCase = true)) "10" else "11"
            var seq = seedIndex.coerceAtLeast(1)
            while (seq < 99999) {
                val candidate = "${prefix}0150625${seq.toString().padStart(5, '0')}00"
                if (candidate !in existingIds) return candidate
                seq++
            }
            val fallbackTail = (System.currentTimeMillis() % 1_000_000_000_000L).toString().padStart(12, '0')
            return "${prefix}01$fallbackTail"
        }

        fun normalizeReferenceId(raw: String): String =
            raw.trim().replace(Regex("\\s+"), "")

        fun sanitizeReferenceFileKey(referenceId: String): String =
            normalizeReferenceId(referenceId)
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
                .take(80)
                .ifBlank { "unknown_student" }

        fun composeFullName(
            firstName: String,
            lastName: String,
            fallbackFullName: String = ""
        ): String {
            val combined = listOf(firstName.trim(), lastName.trim())
                .filter { it.isNotEmpty() }
                .joinToString(" ")
            return combined.ifEmpty { fallbackFullName.trim() }
        }

        fun splitFullName(fullName: String): Pair<String, String> {
            val cleaned = fullName.trim().replace(Regex("\\s+"), " ")
            if (cleaned.isEmpty()) return "" to ""
            val spaceIdx = cleaned.indexOf(' ')
            return if (spaceIdx > 0) {
                cleaned.substring(0, spaceIdx).trim() to cleaned.substring(spaceIdx + 1).trim()
            } else {
                cleaned to ""
            }
        }
    }
}
