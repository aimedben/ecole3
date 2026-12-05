package com.example.security

import com.example.data.local.entity.StudentEntity
import com.example.data.repository.CanteenRepository

/**
 * Coordinates explicit parental/student biometric consent before enrollment or recognition,
 * and allows clean revocation & cryptographic vector deletion at any time.
 */
class ConsentManager(
    private val repository: CanteenRepository
) {
    fun canUseBiometrics(student: StudentEntity, requireConsent: Boolean): Boolean {
        if (!student.isActive) return false
        return !requireConsent || student.biometricConsent
    }

    suspend fun grantConsent(student: StudentEntity): StudentEntity {
        val updated = student.copy(biometricConsent = true)
        repository.upsertStudent(updated)
        return updated
    }

    suspend fun withdrawConsentAndDeleteVector(student: StudentEntity): StudentEntity {
        val updated = student.copy(
            biometricConsent = false,
            encryptedFaceEmbedding = null,
            embeddingModelVersion = null,
            embeddingDimension = 0,
            faceEnrolledAt = null
        )
        repository.upsertStudent(updated)
        return updated
    }

    suspend fun purgeAllBiometricTemplates(): Int =
        repository.purgeAllBiometricVectors()
}
