package com.example.vision

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import com.example.data.local.entity.StudentEntity
import com.example.data.security.BiometricCryptoManager
import com.example.face.EnrollmentPoseStep
import com.example.face.FaceDetectorManager
import com.example.face.FaceGeometryInput
import com.example.face.FaceMatcher
import com.example.face.FaceQualityAnalyzer
import com.example.face.FaceQualityEvaluation
import com.example.face.FrameSignalMetrics
import com.example.face.MatchDecision
import com.example.face.QualityIssue
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

data class FaceMatchResult(
    val student: StudentEntity,
    val confidence: Float
)

enum class FaceQualityStatus(val message: String, val isAcceptable: Boolean) {
    NO_FACE("Placez votre visage dans le cadre", false),
    MULTIPLE_FACES("Un seul élève doit être devant la caméra", false),
    TOO_SMALL("Rapprochez légèrement votre visage", false),
    OFF_CENTER("Centrez votre visage dans l'ovale", false),
    BAD_POSE("Regardez bien droit vers la caméra", false),
    MISSING_LANDMARKS("Éclairage insuffisant ou visage masqué", false),
    READY("Qualité optimale — Prêt pour capture", true)
}

data class FaceQualityAssessment(
    val status: FaceQualityStatus,
    val face: Face? = null
)

/**
 * Pluggable local facial embedding interface.
 * Allows swapping the current encrypted 52-D geometric+luminance descriptor with an embedded
 * TensorFlow Lite (e.g. MobileFaceNet) model without changing CameraX, Matcher, or UI layers.
 */
interface FaceEmbeddingModel {
    val modelVersion: String
    val embeddingDimension: Int
    fun extractDescriptor(bitmap: Bitmap, face: Face): FloatArray
}

class GeometricLuminanceEmbeddingModel : FaceEmbeddingModel {
    override val modelVersion: String = FaceRecognitionEngine.MODEL_VERSION
    override val embeddingDimension: Int = FaceRecognitionEngine.EMBEDDING_DIMENSION

    override fun extractDescriptor(bitmap: Bitmap, face: Face): FloatArray {
        val features = FloatArray(embeddingDimension)

        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
        val nose = face.getLandmark(FaceLandmark.NOSE_BASE)?.position
        val mouthLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
        val mouthRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
        val mouthBottom = face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position
        val leftCheek = face.getLandmark(FaceLandmark.LEFT_CHEEK)?.position
        val rightCheek = face.getLandmark(FaceLandmark.RIGHT_CHEEK)?.position

        val box = face.boundingBox
        val boxW = box.width().coerceAtLeast(1).toFloat()
        val boxH = box.height().coerceAtLeast(1).toFloat()
        val eyeDist = if (leftEye != null && rightEye != null) {
            hypot(rightEye.x - leftEye.x, rightEye.y - leftEye.y).coerceAtLeast(1f)
        } else {
            boxW * 0.42f
        }

        val geoWeight = 1.6f
        features[0] = (eyeDist / boxW) * geoWeight
        features[1] = (boxW / boxH) * geoWeight
        if (leftEye != null && nose != null) {
            features[2] = (hypot(nose.x - leftEye.x, nose.y - leftEye.y) / eyeDist) * geoWeight
            features[3] = (abs(nose.y - leftEye.y) / boxH) * geoWeight
        }
        if (rightEye != null && nose != null) {
            features[4] = (hypot(nose.x - rightEye.x, nose.y - rightEye.y) / eyeDist) * geoWeight
        }
        if (mouthLeft != null && mouthRight != null) {
            val mouthWidth = hypot(mouthRight.x - mouthLeft.x, mouthRight.y - mouthLeft.y)
            features[5] = (mouthWidth / eyeDist) * geoWeight
            features[6] = (mouthWidth / boxW) * geoWeight
        }
        if (nose != null && mouthBottom != null) {
            features[7] = (hypot(mouthBottom.x - nose.x, mouthBottom.y - nose.y) / eyeDist) * geoWeight
            features[8] = (abs(mouthBottom.y - nose.y) / boxH) * geoWeight
        }
        if (leftEye != null && mouthLeft != null) {
            features[9] = (hypot(mouthLeft.x - leftEye.x, mouthLeft.y - leftEye.y) / eyeDist) * geoWeight
        }
        if (rightEye != null && mouthRight != null) {
            features[10] = (hypot(mouthRight.x - rightEye.x, mouthRight.y - rightEye.y) / eyeDist) * geoWeight
        }
        if (leftCheek != null && rightCheek != null) {
            val cheekWidth = hypot(rightCheek.x - leftCheek.x, rightCheek.y - leftCheek.y)
            features[11] = (cheekWidth / eyeDist) * geoWeight
            features[12] = (cheekWidth / boxW) * geoWeight
        }
        if (leftEye != null && rightEye != null && mouthBottom != null) {
            val midEyeX = (leftEye.x + rightEye.x) / 2f
            val midEyeY = (leftEye.y + rightEye.y) / 2f
            features[13] = (hypot(mouthBottom.x - midEyeX, mouthBottom.y - midEyeY) / eyeDist) * geoWeight
        }
        if (leftCheek != null && nose != null) {
            features[14] = (hypot(nose.x - leftCheek.x, nose.y - leftCheek.y) / eyeDist) * geoWeight
        }
        if (rightCheek != null && nose != null) {
            features[15] = (hypot(nose.x - rightCheek.x, nose.y - rightCheek.y) / eyeDist) * geoWeight
        }

        val patch = extractNormalizedLuminanceGrid(bitmap, box, 6)
        for (i in patch.indices) {
            features[16 + i] = patch[i]
        }

        return l2Normalize(features)
    }

    private fun extractNormalizedLuminanceGrid(bitmap: Bitmap, rawBox: Rect, gridSize: Int): FloatArray {
        val left = rawBox.left.coerceIn(0, bitmap.width - 1)
        val top = rawBox.top.coerceIn(0, bitmap.height - 1)
        val right = rawBox.right.coerceIn(left + 1, bitmap.width)
        val bottom = rawBox.bottom.coerceIn(top + 1, bitmap.height)
        val cropped = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        val tiny = Bitmap.createScaledBitmap(cropped, gridSize, gridSize, true)
        if (cropped !== bitmap) cropped.recycle()

        val vals = FloatArray(gridSize * gridSize)
        var sum = 0f
        for (y in 0 until gridSize) {
            for (x in 0 until gridSize) {
                val pixel = tiny.getPixel(x, y)
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                val idx = y * gridSize + x
                vals[idx] = lum
                sum += lum
            }
        }
        tiny.recycle()

        val mean = sum / vals.size
        var variance = 0f
        for (i in vals.indices) {
            val d = vals[i] - mean
            vals[i] = d
            variance += d * d
        }
        val std = sqrt((variance / vals.size).coerceAtLeast(1e-5f))
        for (i in vals.indices) {
            vals[i] = vals[i] / std
        }
        return vals
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0f
        for (v in vec) sumSq += v * v
        val norm = sqrt(sumSq).coerceAtLeast(1e-6f)
        return FloatArray(vec.size) { i -> vec[i] / norm }
    }
}

/**
 * Coordinates the separate biometric stages without conflating ML Kit detection with identity matching:
 * - [detectorManager]: Google ML Kit Face Detection & Barcode Scanning
 * - [qualityAnalyzer]: Pose, distance, lighting, blur, landmarks & passive anti-spoof verification
 * - [embeddingModel]: Local 52-D biometric descriptor extractor (pluggable for future TFLite model)
 * - [matcher]: In-memory cached AES-GCM template matcher
 */
class FaceRecognitionEngine(
    val cryptoManager: BiometricCryptoManager = BiometricCryptoManager(),
    val detectorManager: FaceDetectorManager = FaceDetectorManager(),
    val qualityAnalyzer: FaceQualityAnalyzer = FaceQualityAnalyzer(),
    private val embeddingModel: FaceEmbeddingModel = GeometricLuminanceEmbeddingModel()
) {
    val matcher = FaceMatcher(
        cryptoManager = cryptoManager,
        modelVersion = embeddingModel.modelVersion,
        embeddingDimension = embeddingModel.embeddingDimension
    )

    val faceDetector: FaceDetector
        get() = detectorManager.accurateDetector

    val liveFaceDetector: FaceDetector
        get() = detectorManager.liveDetector

    val barcodeScanner: BarcodeScanner
        get() = detectorManager.barcodeScanner

    suspend fun detectFaces(bitmap: Bitmap): List<Face> {
        val image = InputImage.fromBitmap(bitmap, 0)
        return detectorManager.detectAccurate(image)
    }

    fun evaluateQuality(
        faces: List<Face>,
        imageWidth: Int,
        imageHeight: Int,
        signalMetrics: FrameSignalMetrics? = null,
        requireAllLandmarks: Boolean = true
    ): FaceQualityEvaluation {
        val inputs: List<FaceGeometryInput> = faces.map { face ->
            FaceQualityAnalyzer.fromMlKitFace(face, imageWidth, imageHeight)
        }
        return qualityAnalyzer.evaluate(
            faces = inputs,
            signal = signalMetrics,
            requireAllLandmarks = requireAllLandmarks
        )
    }

    fun evaluatePoseStep(
        faces: List<Face>,
        imageWidth: Int,
        imageHeight: Int,
        targetStep: EnrollmentPoseStep,
        mirrorX: Boolean,
        signalMetrics: FrameSignalMetrics? = null,
        candidateSteps: Set<EnrollmentPoseStep> = setOf(targetStep)
    ): FaceQualityEvaluation {
        val inputs: List<FaceGeometryInput> = faces.map { face ->
            FaceQualityAnalyzer.fromMlKitFace(face, imageWidth, imageHeight)
        }
        return qualityAnalyzer.evaluatePoseStep(
            faces = inputs,
            targetStep = targetStep,
            mirrorX = mirrorX,
            signal = signalMetrics,
            candidateSteps = candidateSteps
        )
    }

    /**
     * Fuses multi-angle descriptors (FRONT + LEFT + RIGHT) into a single
     * L2-normalized 52-D biometric template compatible with [MODEL_VERSION].
     * Front pose carries 50% weight for frontal landmark precision while left/right side
     * poses (25% each) harden matching against real-world head turn and lighting shifts.
     */
    fun fuseMultiAngleDescriptors(descriptors: Map<EnrollmentPoseStep, FloatArray>): FloatArray {
        require(descriptors.isNotEmpty()) { "At least one face descriptor is required" }
        val dim = embeddingModel.embeddingDimension
        val acc = FloatArray(dim)
        var totalWeight = 0f

        descriptors.forEach { (step, vec) ->
            if (vec.size == dim) {
                val weight = when (step) {
                    EnrollmentPoseStep.FRONT -> 0.50f
                    EnrollmentPoseStep.LEFT, EnrollmentPoseStep.RIGHT -> 0.25f
                }
                for (i in 0 until dim) {
                    acc[i] += vec[i] * weight
                }
                totalWeight += weight
            }
        }

        if (totalWeight <= 0f) {
            return descriptors.values.first()
        }

        var sumSq = 0f
        for (i in 0 until dim) {
            acc[i] /= totalWeight
            sumSq += acc[i] * acc[i]
        }
        val norm = sqrt(sumSq).coerceAtLeast(1e-6f)
        return FloatArray(dim) { i -> acc[i] / norm }
    }

    fun assessFaceQuality(
        faces: List<Face>,
        imageWidth: Int,
        imageHeight: Int
    ): FaceQualityAssessment {
        val eval = evaluateQuality(faces, imageWidth, imageHeight, signalMetrics = null)
        val legacyStatus = when (eval.issue) {
            QualityIssue.NO_FACE -> FaceQualityStatus.NO_FACE
            QualityIssue.MULTIPLE_FACES -> FaceQualityStatus.MULTIPLE_FACES
            QualityIssue.TOO_FAR, QualityIssue.TOO_CLOSE -> FaceQualityStatus.TOO_SMALL
            QualityIssue.OFF_CENTER -> FaceQualityStatus.OFF_CENTER
            QualityIssue.LOOK_STRAIGHT, QualityIssue.PITCH_HEAD, QualityIssue.TILT_HEAD,
            QualityIssue.POSE_TURN_LEFT, QualityIssue.POSE_TURN_RIGHT -> FaceQualityStatus.BAD_POSE
            QualityIssue.OCCLUDED_LANDMARKS, QualityIssue.LOW_LIGHT, QualityIssue.BLURRY,
            QualityIssue.SPOOF_SUSPECTED -> FaceQualityStatus.MISSING_LANDMARKS
            QualityIssue.NONE, QualityIssue.UNSTABLE -> FaceQualityStatus.READY
        }
        return FaceQualityAssessment(legacyStatus, faces.firstOrNull())
    }

    fun extractEncryptedEmbedding(bitmap: Bitmap, face: Face): String {
        val descriptor = extractFaceDescriptor(bitmap, face)
        return cryptoManager.encryptEmbedding(descriptor)
    }

    fun extractFaceDescriptor(bitmap: Bitmap, face: Face): FloatArray =
        embeddingModel.extractDescriptor(bitmap, face)

    fun warmUpCache(students: List<StudentEntity>, requireConsent: Boolean = true) {
        matcher.warmUp(students, requireConsent)
    }

    fun invalidateStudentCache(studentId: Int) {
        matcher.invalidateStudent(studentId)
    }

    fun invalidateAllCache() {
        matcher.invalidateAll()
    }

    fun matchWithDecision(
        probe: FloatArray,
        students: List<StudentEntity>,
        threshold: Float,
        requireConsent: Boolean = true
    ): MatchDecision = matcher.match(
        probe = probe,
        students = students,
        threshold = threshold,
        requireConsent = requireConsent
    )

    fun findBestMatch(
        probe: FloatArray,
        students: List<StudentEntity>,
        threshold: Float,
        requireConsent: Boolean = true
    ): FaceMatchResult? {
        return when (val decision = matchWithDecision(probe, students, threshold, requireConsent)) {
            is MatchDecision.Matched -> FaceMatchResult(decision.student, decision.confidence)
            is MatchDecision.Uncertain, is MatchDecision.Unknown -> null
        }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float =
        FaceMatcher.cosineSimilarity(a, b)

    fun rotateBitmap(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    fun close() {
        detectorManager.close()
        matcher.invalidateAll()
    }

    companion object {
        const val MODEL_VERSION = "horizon-face-v1"
        const val EMBEDDING_DIMENSION = 52
    }
}
