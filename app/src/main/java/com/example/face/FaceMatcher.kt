package com.example.face

import com.example.data.local.entity.StudentEntity
import com.example.data.security.BiometricCryptoManager
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

sealed interface MatchDecision {
    data class Matched(
        val student: StudentEntity,
        val confidence: Float,
        val marginOverRunnerUp: Float
    ) : MatchDecision

    data class Uncertain(
        val bestCandidate: StudentEntity,
        val confidence: Float,
        val margin: Float
    ) : MatchDecision

    data class Unknown(
        val highestScore: Float
    ) : MatchDecision
}

/**
 * Separates identity comparison from ML Kit detection.
 * Maintains an in-memory cache of AES-GCM-decrypted templates keyed by enrollment signature
 * so Android Keystore decryption happens at most once per enrolled student rather than on every scan.
 */
class FaceMatcher(
    private val cryptoManager: BiometricCryptoManager,
    private val modelVersion: String = DEFAULT_MODEL_VERSION,
    private val embeddingDimension: Int = DEFAULT_EMBEDDING_DIMENSION,
    private val minConfidenceMargin: Float = 0.02f
) {
    private data class CachedTemplate(
        val faceEnrolledAt: Long,
        val encryptedHash: Int,
        val encryptedLength: Int,
        val normalizedVector: FloatArray
    )

    private val decryptedCache = ConcurrentHashMap<Int, CachedTemplate>()

    fun warmUp(students: List<StudentEntity>, requireConsent: Boolean = true) {
        val activeIds = HashSet<Int>(students.size)
        for (student in students) {
            activeIds.add(student.id)
            if (!isEligibleForMatching(student, requireConsent)) {
                decryptedCache.remove(student.id)
                continue
            }
            resolveNormalizedVector(student)
        }
        decryptedCache.keys.retainAll(activeIds)
    }

    fun invalidateStudent(studentId: Int) {
        decryptedCache.remove(studentId)
    }

    fun invalidateAll() {
        decryptedCache.clear()
    }

    fun match(
        probe: FloatArray,
        students: List<StudentEntity>,
        threshold: Float,
        requireConsent: Boolean = true
    ): MatchDecision {
        if (probe.size != embeddingDimension) {
            return MatchDecision.Unknown(0f)
        }
        val normalizedProbe = normalizeUnitVector(probe) ?: return MatchDecision.Unknown(0f)

        var bestStudent: StudentEntity? = null
        var bestScore = -1f
        var secondBestScore = -1f

        for (i in students.indices) {
            val student = students[i]
            if (!isEligibleForMatching(student, requireConsent)) continue
            val enrolled = resolveNormalizedVector(student) ?: continue
            if (enrolled.size != embeddingDimension) continue

            val score = dotProductUnit(normalizedProbe, enrolled)
            if (score > bestScore) {
                secondBestScore = bestScore
                bestScore = score
                bestStudent = student
            } else if (score > secondBestScore) {
                secondBestScore = score
            }
        }

        val winner = bestStudent ?: return MatchDecision.Unknown(0f)
        if (bestScore < threshold) {
            return MatchDecision.Unknown(bestScore.coerceAtLeast(0f))
        }

        val margin = if (secondBestScore >= 0f) (bestScore - secondBestScore) else 1f
        val closeToThreshold = bestScore < (threshold + 0.08f)
        if (secondBestScore >= threshold && margin < minConfidenceMargin && closeToThreshold) {
            return MatchDecision.Uncertain(
                bestCandidate = winner,
                confidence = bestScore,
                margin = margin
            )
        }

        return MatchDecision.Matched(
            student = winner,
            confidence = bestScore,
            marginOverRunnerUp = margin
        )
    }

    private fun isEligibleForMatching(student: StudentEntity, requireConsent: Boolean): Boolean {
        if (!student.isActive) return false
        if (requireConsent && !student.biometricConsent) return false
        if (student.embeddingModelVersion != modelVersion || student.embeddingDimension != embeddingDimension) {
            return false
        }
        return !student.encryptedFaceEmbedding.isNullOrBlank()
    }

    private fun resolveNormalizedVector(student: StudentEntity): FloatArray? {
        val encrypted = student.encryptedFaceEmbedding ?: return null
        val enrolledAt = student.faceEnrolledAt ?: 0L
        val hash = encrypted.hashCode()
        val len = encrypted.length
        val cached = decryptedCache[student.id]
        if (cached != null &&
            cached.faceEnrolledAt == enrolledAt &&
            cached.encryptedHash == hash &&
            cached.encryptedLength == len
        ) {
            return cached.normalizedVector
        }
        val decrypted = cryptoManager.decryptEmbedding(encrypted) ?: return null
        if (decrypted.size != embeddingDimension) return null
        val normalized = normalizeUnitVector(decrypted) ?: return null
        decryptedCache[student.id] = CachedTemplate(
            faceEnrolledAt = enrolledAt,
            encryptedHash = hash,
            encryptedLength = len,
            normalizedVector = normalized
        )
        return normalized
    }

    companion object {
        const val DEFAULT_MODEL_VERSION = "horizon-face-v1"
        const val DEFAULT_EMBEDDING_DIMENSION = 52

        private fun normalizeUnitVector(vec: FloatArray): FloatArray? {
            if (vec.isEmpty()) return null
            var sumSq = 0f
            for (i in vec.indices) {
                val v = vec[i]
                sumSq += v * v
            }
            val norm = sqrt(sumSq)
            if (norm <= 1e-6f) return null
            return if (kotlin.math.abs(norm - 1f) < 1e-4f) {
                vec
            } else {
                FloatArray(vec.size) { i -> vec[i] / norm }
            }
        }

        private fun dotProductUnit(unitA: FloatArray, unitB: FloatArray): Float {
            var dot = 0f
            for (i in unitA.indices) {
                dot += unitA[i] * unitB[i]
            }
            return dot.coerceIn(-1f, 1f)
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size || a.isEmpty()) return 0f
            var dot = 0f
            var normA = 0f
            var normB = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
                normA += a[i] * a[i]
                normB += b[i] * b[i]
            }
            val denom = sqrt(normA) * sqrt(normB)
            return if (denom > 1e-6f) (dot / denom).coerceIn(-1f, 1f) else 0f
        }
    }
}
