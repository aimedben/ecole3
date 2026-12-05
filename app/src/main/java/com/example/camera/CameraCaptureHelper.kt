package com.example.camera

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import com.example.face.QualityIssue
import com.example.face.ScannerState
import com.example.metrics.LatencyStage
import com.example.metrics.PerformanceMetricsTracker
import com.example.vision.FaceRecognitionEngine
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import kotlin.coroutines.resume

sealed interface CaptureAndExtractOutcome {
    data class Success(val descriptor: FloatArray) : CaptureAndExtractOutcome
    data class RetryRequired(val state: ScannerState, val issue: QualityIssue) : CaptureAndExtractOutcome
    data class Error(val reason: String) : CaptureAndExtractOutcome
}

/**
 * Captures a real in-memory high-resolution photo via CameraX ImageCapture,
 * re-verifies facial quality directly on the decoded Bitmap ROI (not raw JPEG planes),
 * extracts the biometric embedding, and seamlessly falls back to an already-verified
 * stabilized live-frame descriptor if still-shutter latency or motion degrades the shot.
 */
object CameraCaptureHelper {

    suspend fun captureAndExtractDescriptor(
        imageCapture: ImageCapture,
        executor: Executor,
        engine: FaceRecognitionEngine,
        metricsTracker: PerformanceMetricsTracker,
        fallbackDescriptor: FloatArray? = null,
        timeoutMs: Long = 1150L,
        allowAnyPoseAngle: Boolean = false
    ): CaptureAndExtractOutcome {
        val capturedProxy = withTimeoutOrNull(timeoutMs) {
            awaitImageProxy(imageCapture, executor)
        }
        if (capturedProxy == null) {
            if (fallbackDescriptor != null) {
                return CaptureAndExtractOutcome.Success(fallbackDescriptor)
            }
            return CaptureAndExtractOutcome.RetryRequired(
                state = ScannerState.STABILIZING,
                issue = QualityIssue.UNSTABLE
            )
        }

        var uprightBitmap: Bitmap? = null
        return try {
            val rotation = capturedProxy.imageInfo.rotationDegrees
            val rawBitmap = capturedProxy.toBitmap()
            uprightBitmap = if (rotation != 0) {
                engine.rotateBitmap(rawBitmap, rotation).also {
                    if (it !== rawBitmap) rawBitmap.recycle()
                }
            } else {
                rawBitmap
            }
            capturedProxy.close()

            val bitmap = uprightBitmap ?: return fallbackOrError(fallbackDescriptor, "Bitmap invalide")
            val faces = engine.detectFaces(bitmap)
            val faceRoi = faces.firstOrNull()?.boundingBox?.let { b ->
                RectF(
                    (b.left.toFloat() / bitmap.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                    (b.top.toFloat() / bitmap.height.coerceAtLeast(1)).coerceIn(0f, 1f),
                    (b.right.toFloat() / bitmap.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                    (b.bottom.toFloat() / bitmap.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                )
            }
            val signal = runCatching {
                CameraFrameMetrics.analyzeBitmapSignal(bitmap, faceRoi)
            }.getOrNull()

            val evaluation = if (allowAnyPoseAngle) {
                engine.evaluatePoseStep(
                    faces = faces,
                    imageWidth = bitmap.width,
                    imageHeight = bitmap.height,
                    targetStep = com.example.face.EnrollmentPoseStep.FRONT,
                    mirrorX = true,
                    signalMetrics = signal,
                    candidateSteps = com.example.face.EnrollmentPoseStep.entries.toSet()
                )
            } else {
                engine.evaluateQuality(
                    faces = faces,
                    imageWidth = bitmap.width,
                    imageHeight = bitmap.height,
                    signalMetrics = signal,
                    requireAllLandmarks = false
                )
            }
            if (!evaluation.isAcceptable || faces.size != 1) {
                if (fallbackDescriptor != null) {
                    return CaptureAndExtractOutcome.Success(fallbackDescriptor)
                }
                return CaptureAndExtractOutcome.RetryRequired(
                    state = evaluation.state,
                    issue = evaluation.issue
                )
            }

            val descriptor = metricsTracker.measure(LatencyStage.EMBEDDING_EXTRACTION) {
                engine.extractFaceDescriptor(bitmap, faces.first())
            }
            CaptureAndExtractOutcome.Success(descriptor)
        } catch (t: Throwable) {
            fallbackOrError(fallbackDescriptor, t.localizedMessage ?: "Erreur d'analyse")
        } finally {
            runCatching { capturedProxy.close() }
            runCatching { uprightBitmap?.recycle() }
        }
    }

    private fun fallbackOrError(fallbackDescriptor: FloatArray?, reason: String): CaptureAndExtractOutcome {
        return if (fallbackDescriptor != null) {
            CaptureAndExtractOutcome.Success(fallbackDescriptor)
        } else {
            CaptureAndExtractOutcome.Error(reason)
        }
    }

    private suspend fun awaitImageProxy(
        imageCapture: ImageCapture,
        executor: Executor
    ): ImageProxy? = suspendCancellableCoroutine { cont ->
        imageCapture.takePicture(
            executor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    if (cont.isActive) {
                        cont.resume(image)
                    } else {
                        image.close()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }
            }
        )
    }
}
