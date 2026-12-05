package com.example.face

import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Pure face detection wrapper over Google ML Kit Face Detection & Barcode Scanning.
 * Never performs identity recognition: keeps detection strictly decoupled from matching.
 * Uses FAST mode + face tracking for smooth 30fps live CameraX analysis, and ACCURATE mode
 * only on captured stills or enrollment frames.
 */
class FaceDetectorManager {

    private val liveOptions = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
        .setMinFaceSize(0.15f)
        .enableTracking()
        .build()

    private val accurateOptions = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
        .setMinFaceSize(0.15f)
        .build()

    val liveDetector: FaceDetector by lazy {
        FaceDetection.getClient(liveOptions)
    }

    val accurateDetector: FaceDetector by lazy {
        FaceDetection.getClient(accurateOptions)
    }

    val barcodeScanner: BarcodeScanner by lazy {
        BarcodeScanning.getClient()
    }

    suspend fun detectAccurate(image: InputImage): List<Face> =
        processWith(accurateDetector, image)

    suspend fun detectLive(image: InputImage): List<Face> =
        processWith(liveDetector, image)

    private suspend fun processWith(detector: FaceDetector, image: InputImage): List<Face> =
        suspendCancellableCoroutine { cont ->
            detector.process(image)
                .addOnSuccessListener { faces ->
                    if (cont.isActive) cont.resume(faces)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        }

    fun close() {
        runCatching { liveDetector.close() }
        runCatching { accurateDetector.close() }
        runCatching { barcodeScanner.close() }
    }
}
