package com.example.data.local

import android.content.Context
import com.example.data.local.entity.StudentEntity
import com.example.vision.FaceRecognitionEngine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

@Serializable
data class ExportedVectorRecord(
    val referenceId: String,
    val studentId: Int = 0,
    val firstName: String = "",
    val lastName: String = "",
    val fullName: String = "",
    val className: String = "",
    val badgeCode: String = "",
    val biometricConsent: Boolean = true,
    val modelVersion: String = FaceRecognitionEngine.MODEL_VERSION,
    val embeddingDimension: Int = FaceRecognitionEngine.EMBEDDING_DIMENSION,
    val vector: List<Float>,
    val faceEnrolledAt: Long? = null
)

@Serializable
data class VectorBundleFile(
    val format: String = VectorBundleStorage.BUNDLE_FORMAT,
    val schemaVersion: Int = 1,
    val modelVersion: String = FaceRecognitionEngine.MODEL_VERSION,
    val embeddingDimension: Int = FaceRecognitionEngine.EMBEDDING_DIMENSION,
    val exportedAtMillis: Long = System.currentTimeMillis(),
    val vectors: List<ExportedVectorRecord>
)

@Serializable
data class StoredPrivateStudentVector(
    val referenceId: String,
    val fullName: String,
    val className: String,
    val modelVersion: String,
    val embeddingDimension: Int,
    val encryptedFaceEmbedding: String,
    val faceEnrolledAt: Long
)

/**
 * Manages portable JSON vector files keyed by each student's Reference ID (`studentUid`)
 * as well as an encrypted on-device per-student directory (`filesDir/face_vectors/<refId>.ehvec`)
 * so every student's facial vector is backed up individually and attributed deterministically.
 */
object VectorBundleStorage {
    const val BUNDLE_FORMAT = "ECOLE_HORIZON_VECTORS_V1"
    const val VECTOR_STORE_DIR = "face_vectors"

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeStudentsToVectorJson(
        students: List<StudentEntity>,
        decryptVector: (String) -> FloatArray?
    ): String {
        val records = students.mapNotNull { stu ->
            val enc = stu.encryptedFaceEmbedding?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val floats = decryptVector(enc) ?: return@mapNotNull null
            if (floats.isEmpty()) return@mapNotNull null
            ExportedVectorRecord(
                referenceId = stu.referenceId,
                studentId = stu.id,
                firstName = stu.resolvedFirstName,
                lastName = stu.resolvedLastName,
                fullName = stu.displayFullName,
                className = stu.className,
                badgeCode = stu.badgeCode,
                biometricConsent = stu.biometricConsent,
                modelVersion = stu.embeddingModelVersion ?: FaceRecognitionEngine.MODEL_VERSION,
                embeddingDimension = floats.size,
                vector = floats.toList(),
                faceEnrolledAt = stu.faceEnrolledAt
            )
        }
        return json.encodeToString(VectorBundleFile(vectors = records))
    }

    fun encodeSingleStudentVectorJson(
        student: StudentEntity,
        vector: FloatArray
    ): String {
        val record = ExportedVectorRecord(
            referenceId = student.referenceId,
            studentId = student.id,
            firstName = student.resolvedFirstName,
            lastName = student.resolvedLastName,
            fullName = student.displayFullName,
            className = student.className,
            badgeCode = student.badgeCode,
            biometricConsent = student.biometricConsent,
            modelVersion = student.embeddingModelVersion ?: FaceRecognitionEngine.MODEL_VERSION,
            embeddingDimension = vector.size,
            vector = vector.toList(),
            faceEnrolledAt = student.faceEnrolledAt
        )
        return json.encodeToString(record)
    }

    fun parseVectorJson(rawText: String): ParsedFacesDb? {
        val trimmed = rawText.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null

        val rawRecords: List<ExportedVectorRecord> = runCatching {
            when {
                trimmed.startsWith("[") -> json.decodeFromString<List<ExportedVectorRecord>>(trimmed)
                trimmed.contains("\"vectors\"") -> json.decodeFromString<VectorBundleFile>(trimmed).vectors
                else -> listOf(json.decodeFromString<ExportedVectorRecord>(trimmed))
            }
        }.getOrNull() ?: return null

        val decoded = ArrayList<DecodedFaceVectorRecord>(rawRecords.size)
        var skipped = 0

        for (rec in rawRecords) {
            val floats = rec.vector.toFloatArray()
            val dimOk = floats.size == FaceRecognitionEngine.EMBEDDING_DIMENSION &&
                floats.all { it.isFinite() }
            if (!dimOk) {
                skipped++
                continue
            }
            val refId = StudentEntity.normalizeReferenceId(rec.referenceId)
            val split = StudentEntity.splitFullName(rec.fullName)
            val first = rec.firstName.trim().ifEmpty { split.first }
            val last = rec.lastName.trim().ifEmpty { split.second }
            decoded.add(
                DecodedFaceVectorRecord(
                    studentUid = refId,
                    studentId = rec.studentId,
                    firstName = first,
                    lastName = last,
                    fullName = StudentEntity.composeFullName(first, last, rec.fullName),
                    className = rec.className,
                    badgeCode = rec.badgeCode.ifBlank { refId },
                    biometricConsent = rec.biometricConsent,
                    modelVersion = FaceRecognitionEngine.MODEL_VERSION,
                    embeddingDimension = floats.size,
                    vector = floats,
                    faceEnrolledAt = rec.faceEnrolledAt
                )
            )
        }

        if (decoded.isEmpty() && skipped == 0) return null
        return ParsedFacesDb(vectors = decoded, skippedIncompatibleCount = skipped)
    }

    fun saveEncryptedPerStudentVector(context: Context, student: StudentEntity) {
        val enc = student.encryptedFaceEmbedding?.takeIf { it.isNotBlank() } ?: return
        val dir = File(context.filesDir, VECTOR_STORE_DIR).apply { mkdirs() }
        val fileKey = StudentEntity.sanitizeReferenceFileKey(student.referenceId)
        val payload = StoredPrivateStudentVector(
            referenceId = student.referenceId,
            fullName = student.displayFullName,
            className = student.className,
            modelVersion = student.embeddingModelVersion ?: FaceRecognitionEngine.MODEL_VERSION,
            embeddingDimension = student.embeddingDimension,
            encryptedFaceEmbedding = enc,
            faceEnrolledAt = student.faceEnrolledAt ?: System.currentTimeMillis()
        )
        runCatching {
            File(dir, "$fileKey.ehvec").writeText(json.encodeToString(payload))
        }
    }

    fun deleteEncryptedPerStudentVector(context: Context, referenceId: String) {
        val dir = File(context.filesDir, VECTOR_STORE_DIR)
        if (!dir.exists()) return
        val fileKey = StudentEntity.sanitizeReferenceFileKey(referenceId)
        runCatching {
            File(dir, "$fileKey.ehvec").delete()
        }
    }

    fun purgeAllEncryptedPerStudentVectors(context: Context) {
        val dir = File(context.filesDir, VECTOR_STORE_DIR)
        runCatching {
            if (dir.exists()) dir.deleteRecursively()
        }
    }

    fun syncAllPerStudentVectors(context: Context, students: List<StudentEntity>) {
        val dir = File(context.filesDir, VECTOR_STORE_DIR).apply { mkdirs() }
        val expectedFiles = HashSet<String>()
        for (stu in students) {
            if (stu.hasEnrolledFace) {
                val fileKey = "${StudentEntity.sanitizeReferenceFileKey(stu.referenceId)}.ehvec"
                expectedFiles.add(fileKey)
                saveEncryptedPerStudentVector(context, stu)
            }
        }
        dir.listFiles()?.forEach { existing ->
            if (existing.name !in expectedFiles) {
                runCatching { existing.delete() }
            }
        }
    }

    fun normalizeMatchKey(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
}
