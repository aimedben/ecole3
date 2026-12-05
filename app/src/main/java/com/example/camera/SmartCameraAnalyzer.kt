package com.example.camera

import android.graphics.RectF
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.example.face.AmbientBehaviorAnalyzer
import com.example.face.AmbientFrameSample
import com.example.face.AmbientMoodCue
import com.example.face.EnrollmentPoseStep
import com.example.face.FaceQualityAnalyzer
import com.example.face.FaceStabilityTracker
import com.example.face.QualityIssue
import com.example.face.ScannerState
import com.example.face.ScannerUiSnapshot
import com.example.face.StabilityUpdate
import com.example.face.TrackedFaceUi
import com.example.metrics.LatencyStage
import com.example.metrics.PerformanceMetricsTracker
import com.example.vision.FaceRecognitionEngine
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class CapturedLiveFaceResult(
    val descriptor: FloatArray,
    val matchedPoseStep: EnrollmentPoseStep?
)

/**
 * High-speed real-time CameraX ImageAnalysis analyzer:
 * - Evaluates luminance & sharpness directly on the detected face ROI (never blank background walls)
 * - Executes all ML Kit callbacks, YUV checks, and descriptor extraction strictly OFF the main thread
 * - Supports both fast Check-In mode and 3-position Multi-Angle Enrollment mode (FRONT, LEFT, RIGHT)
 * - Extracts verified descriptors directly from the stabilized live YUV frame with zero shutter lag
 */
class SmartCameraAnalyzer(
    private val engine: FaceRecognitionEngine,
    private val metricsTracker: PerformanceMetricsTracker,
    private val isAutoMode: () -> Boolean,
    private val isQrEnabled: () -> Boolean,
    private val isMirrorFront: () -> Boolean,
    private val canAcceptAnalysis: () -> Boolean,
    private val isAmbientVoiceEnabled: () -> Boolean = { false },
    private val getTargetPoseStep: () -> EnrollmentPoseStep? = { null },
    private val getCandidatePoseSteps: () -> Set<EnrollmentPoseStep> = { emptySet() },
    private val getCompletedPoseSteps: () -> Set<EnrollmentPoseStep> = { emptySet() },
    requiredStableFrames: Int = 2,
    captureCooldownMs: Long = 600L,
    maxCenterDelta: Float = 0.065f,
    maxScaleDelta: Float = 0.075f,
    maxAngleDeltaDeg: Float = 9.5f,
    ambientCooldownMs: Long = AmbientBehaviorAnalyzer.DEFAULT_COOLDOWN_MS,
    private val callbackExecutor: Executor = defaultWorkerExecutor,
    private val onSnapshotUpdated: (ScannerUiSnapshot) -> Unit,
    private val onFaceReadyForCapture: (CapturedLiveFaceResult) -> Unit,
    private val onQrBadgeScanned: (String) -> Unit,
    private val onAmbientCueDetected: (AmbientMoodCue) -> Unit = {}
) : ImageAnalysis.Analyzer {

    private val isMlBusy = AtomicBoolean(false)
    private val stabilityTracker = FaceStabilityTracker(
        requiredStableFrames = requiredStableFrames,
        maxCenterDelta = maxCenterDelta,
        maxScaleDelta = maxScaleDelta,
        maxAngleDeltaDeg = maxAngleDeltaDeg,
        captureCooldownMs = captureCooldownMs
    )
    private val ambientAnalyzer = AmbientBehaviorAnalyzer(cooldownMs = ambientCooldownMs)
    private var lastAnalysisEpochMs = 0L
    private var lastQrEpochMs = 0L
    private var sessionStartMs = 0L
    private var firstFaceDetectedRecorded = false

    fun markSessionStarted() {
        sessionStartMs = System.currentTimeMillis()
        firstFaceDetectedRecorded = false
        stabilityTracker.reset(clearCooldown = false)
        ambientAnalyzer.reset(clearCooldown = false)
    }

    fun markCaptureCycleFinished() {
        stabilityTracker.completeCaptureCycle()
        ambientAnalyzer.reset(clearCooldown = false)
    }

    fun resetTracker(clearCooldown: Boolean = false) {
        stabilityTracker.reset(clearCooldown = clearCooldown)
        ambientAnalyzer.reset(clearCooldown = clearCooldown)
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    override fun analyze(imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (!canAcceptAnalysis() ||
            (now - lastAnalysisEpochMs < ANALYSIS_INTERVAL_MS) ||
            !isMlBusy.compareAndSet(false, true)
        ) {
            imageProxy.close()
            return
        }

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            isMlBusy.set(false)
            return
        }

        lastAnalysisEpochMs = now
        if (sessionStartMs == 0L) {
            sessionStartMs = now
        }

        val rotation = imageProxy.imageInfo.rotationDegrees
        val uprightWidth = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
        val uprightHeight = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height

        val inputImage = try {
            InputImage.fromMediaImage(mediaImage, rotation)
        } catch (_: Throwable) {
            imageProxy.close()
            isMlBusy.set(false)
            return
        }

        engine.liveFaceDetector.process(inputImage)
            .addOnSuccessListener(callbackExecutor) { faces ->
                val checkNow = System.currentTimeMillis()
                if (faces.isNotEmpty() && !firstFaceDetectedRecorded && sessionStartMs > 0L) {
                    firstFaceDetectedRecorded = true
                    metricsTracker.recordDuration(
                        LatencyStage.FIRST_DETECTION,
                        checkNow - sessionStartMs
                    )
                }

                val mirror = isMirrorFront()
                val primaryUprightRoi = faces.firstOrNull()?.boundingBox?.let { b ->
                    RectF(
                        (b.left / uprightWidth.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                        (b.top / uprightHeight.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                        (b.right / uprightWidth.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                        (b.bottom / uprightHeight.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                    )
                }
                val sensorRoi = primaryUprightRoi?.let {
                    CameraFrameMetrics.uprightRoiToSensorRoi(it, rotation)
                }
                val signalMetrics = if (faces.isNotEmpty()) {
                    runCatching { CameraFrameMetrics.analyzeYPlane(imageProxy, sensorRoi) }.getOrNull()
                } else {
                    null
                }

                val activeTargetStep = getTargetPoseStep()
                val completedSteps = getCompletedPoseSteps()
                val evaluation = if (activeTargetStep != null) {
                    val candidates = getCandidatePoseSteps().ifEmpty { setOf(activeTargetStep) }
                    engine.evaluatePoseStep(
                        faces = faces,
                        imageWidth = uprightWidth,
                        imageHeight = uprightHeight,
                        targetStep = activeTargetStep,
                        mirrorX = mirror,
                        signalMetrics = signalMetrics,
                        candidateSteps = candidates
                    )
                } else {
                    engine.evaluateQuality(
                        faces = faces,
                        imageWidth = uprightWidth,
                        imageHeight = uprightHeight,
                        signalMetrics = signalMetrics,
                        requireAllLandmarks = false
                    )
                }

                val trackedFaces = faces.map { face ->
                    val b = face.boundingBox
                    val rawLeft = (b.left / uprightWidth.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                    val rawRight = (b.right / uprightWidth.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                    val left = if (mirror) 1f - rawRight else rawLeft
                    val right = if (mirror) 1f - rawLeft else rawRight
                    val top = (b.top / uprightHeight.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                    val bottom = (b.bottom / uprightHeight.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                    TrackedFaceUi(
                        left = left,
                        top = top,
                        right = right,
                        bottom = bottom,
                        isAligned = evaluation.isAcceptable && faces.size == 1,
                        landmarks = FaceQualityAnalyzer.toUiLandmarks(
                            face = face,
                            imageWidth = uprightWidth,
                            imageHeight = uprightHeight,
                            mirrorX = mirror
                        )
                    )
                }

                val stability = if (isAutoMode()) {
                    stabilityTracker.onQualityEvaluated(evaluation, checkNow)
                } else {
                    val manualState = if (evaluation.isAcceptable) ScannerState.READY else evaluation.state
                    val manualProgress = if (evaluation.isAcceptable) 1f else 0f
                    StabilityUpdate(
                        state = manualState,
                        issue = evaluation.issue,
                        progress = manualProgress,
                        shouldTriggerCapture = false
                    )
                }

                onSnapshotUpdated(
                    ScannerUiSnapshot(
                        state = stability.state,
                        qualityIssue = stability.issue,
                        stabilizationProgress = stability.progress,
                        faces = trackedFaces,
                        lumaAverage = signalMetrics?.meanLuma ?: 0f,
                        sharpnessScore = signalMetrics?.sharpnessScore ?: 0f,
                        activePoseStep = activeTargetStep,
                        completedPoseSteps = completedSteps
                    )
                )

                if (activeTargetStep == null &&
                    isAmbientVoiceEnabled() &&
                    !stability.shouldTriggerCapture &&
                    stability.state != ScannerState.CAPTURING &&
                    faces.size == 1
                ) {
                    val primaryFace = faces.first()
                    val geom = evaluation.geometry ?: FaceQualityAnalyzer.fromMlKitFace(
                        face = primaryFace,
                        imageWidth = uprightWidth,
                        imageHeight = uprightHeight
                    )
                    val smileProb = primaryFace.smilingProbability
                        ?.takeIf { it in 0f..1f }
                    val ambientCue = ambientAnalyzer.evaluate(
                        AmbientFrameSample(
                            centerX = geom.centerX,
                            centerY = geom.centerY,
                            widthRatio = geom.widthRatio,
                            heightRatio = geom.heightRatio,
                            yaw = geom.yaw,
                            pitch = geom.pitch,
                            roll = geom.roll,
                            smilingProbability = smileProb,
                            isUnstable = stability.issue == QualityIssue.UNSTABLE,
                            trackingId = geom.trackingId,
                            timestampMs = checkNow
                        )
                    )
                    if (ambientCue != null) {
                        onAmbientCueDetected(ambientCue)
                    }
                } else {
                    ambientAnalyzer.evaluate(null)
                }

                if (stability.shouldTriggerCapture && faces.size == 1) {
                    val liveDescriptor = extractDescriptorFromProxy(
                        imageProxy = imageProxy,
                        rotation = rotation,
                        face = faces.first()
                    )
                    if (liveDescriptor != null) {
                        val stabMs = stabilityTracker.consumeStabilizationDurationMs(checkNow)
                        if (stabMs > 0L) {
                            metricsTracker.recordDuration(LatencyStage.STABILIZATION, stabMs)
                        }
                        onFaceReadyForCapture(
                            CapturedLiveFaceResult(
                                descriptor = liveDescriptor,
                                matchedPoseStep = evaluation.matchedPoseStep ?: activeTargetStep
                            )
                        )
                    } else {
                        stabilityTracker.completeCaptureCycle()
                    }
                    imageProxy.close()
                    isMlBusy.set(false)
                    return@addOnSuccessListener
                }

                if (isQrEnabled() &&
                    faces.isEmpty() &&
                    (checkNow - lastQrEpochMs >= QR_CHECK_INTERVAL_MS)
                ) {
                    lastQrEpochMs = checkNow
                    engine.barcodeScanner.process(inputImage)
                        .addOnSuccessListener(callbackExecutor) { barcodes ->
                            val match = barcodes.firstOrNull { barcode ->
                                val raw = barcode.rawValue.orEmpty().trim()
                                raw.startsWith("HORIZON-", ignoreCase = true) ||
                                    raw.matches(Regex("^\\d{8,20}$"))
                            }
                            match?.rawValue?.trim()?.let(onQrBadgeScanned)
                        }
                        .addOnCompleteListener(callbackExecutor) {
                            imageProxy.close()
                            isMlBusy.set(false)
                        }
                } else {
                    imageProxy.close()
                    isMlBusy.set(false)
                }
            }
            .addOnFailureListener(callbackExecutor) { err ->
                imageProxy.close()
                isMlBusy.set(false)
                onSnapshotUpdated(
                    ScannerUiSnapshot(
                        state = ScannerState.ERROR,
                        qualityIssue = QualityIssue.NONE,
                        errorMessage = err.localizedMessage,
                        activePoseStep = getTargetPoseStep(),
                        completedPoseSteps = getCompletedPoseSteps()
                    )
                )
            }
    }

    private fun extractDescriptorFromProxy(
        imageProxy: ImageProxy,
        rotation: Int,
        face: Face
    ): FloatArray? {
        return runCatching {
            val rawBitmap = imageProxy.toBitmap()
            val uprightBitmap = if (rotation != 0) {
                engine.rotateBitmap(rawBitmap, rotation).also {
                    if (it !== rawBitmap) rawBitmap.recycle()
                }
            } else {
                rawBitmap
            }
            try {
                metricsTracker.measure(LatencyStage.EMBEDDING_EXTRACTION) {
                    engine.extractFaceDescriptor(uprightBitmap, face)
                }
            } finally {
                if (!uprightBitmap.isRecycled) uprightBitmap.recycle()
            }
        }.getOrNull()
    }

    companion object {
        private const val ANALYSIS_INTERVAL_MS = 45L
        private const val QR_CHECK_INTERVAL_MS = 220L

        private val defaultWorkerExecutor: Executor by lazy {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "horizon-mlkit-callback").apply { isDaemon = true }
            }
        }
    }
}
