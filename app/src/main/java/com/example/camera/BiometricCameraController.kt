package com.example.camera

import android.content.Context
import android.util.Size as AndroidSize
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.metrics.LatencyStage
import com.example.metrics.PerformanceMetricsTracker
import java.util.concurrent.Executor

data class BoundCameraHandles(
    val provider: ProcessCameraProvider,
    val imageCapture: ImageCapture,
    val usingFrontCamera: Boolean
)

/**
 * Manages CameraX Preview + ImageAnalysis + ImageCapture binding and records camera init latency.
 */
object BiometricCameraController {

    fun bind(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        executor: Executor,
        analyzer: ImageAnalysis.Analyzer,
        preferFrontCamera: Boolean,
        highResolution: Boolean,
        metricsTracker: PerformanceMetricsTracker,
        onBound: (BoundCameraHandles) -> Unit,
        onNoCamera: () -> Unit,
        onError: (Throwable) -> Unit
    ) {
        val bindStartMs = System.currentTimeMillis()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val cameraProvider = future.get()
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }

                val targetSize = if (highResolution) AndroidSize(960, 540) else AndroidSize(640, 360)
                val resolutionSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            targetSize,
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .apply { setAnalyzer(executor, analyzer) }

                val imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(resolutionSelector)
                    .build()

                val useFront = preferFrontCamera &&
                    cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                val selector = when {
                    useFront -> CameraSelector.DEFAULT_FRONT_CAMERA
                    cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ->
                        CameraSelector.DEFAULT_BACK_CAMERA
                    else -> null
                }

                if (selector == null) {
                    onNoCamera()
                    return@addListener
                }

                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    imageAnalysis,
                    imageCapture
                )

                val initMs = (System.currentTimeMillis() - bindStartMs).coerceAtLeast(1L)
                metricsTracker.recordDuration(LatencyStage.CAMERA_INIT, initMs)

                onBound(
                    BoundCameraHandles(
                        provider = cameraProvider,
                        imageCapture = imageCapture,
                        usingFrontCamera = useFront
                    )
                )
            } catch (t: Throwable) {
                onError(t)
            }
        }, ContextCompat.getMainExecutor(context))
    }
}
