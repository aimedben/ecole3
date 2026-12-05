package com.example.camera

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.RectF
import androidx.camera.core.ImageProxy
import com.example.face.FrameSignalMetrics
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Luminance & Laplacian sharpness analyzer for both live YUV frames and captured Bitmaps.
 * Safeguards against reading compressed JPEG planes as YUV Y-planes.
 */
object CameraFrameMetrics {

    fun analyzeYPlane(imageProxy: ImageProxy, normalizedRoi: RectF? = null): FrameSignalMetrics {
        if (imageProxy.format == ImageFormat.JPEG || imageProxy.planes.size < 3) {
            return FrameSignalMetrics(meanLuma = 128f, lumaStdDev = 24f, sharpnessScore = 30f)
        }
        val plane = imageProxy.planes.firstOrNull()
            ?: return FrameSignalMetrics(meanLuma = 128f, lumaStdDev = 24f, sharpnessScore = 30f)
        val width = imageProxy.width
        val height = imageProxy.height
        if (width < 12 || height < 12) {
            return FrameSignalMetrics(meanLuma = 128f, lumaStdDev = 24f, sharpnessScore = 30f)
        }
        val buffer = plane.buffer.duplicate().apply { rewind() }
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        if (pixelStride <= 0 || rowStride < width) {
            return FrameSignalMetrics(meanLuma = 128f, lumaStdDev = 24f, sharpnessScore = 30f)
        }
        return analyzeYBuffer(
            buffer = buffer,
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            normalizedRoi = normalizedRoi
        )
    }

    /**
     * Converts a normalized upright face bounding box back to raw sensor coordinates
     * so YUV luma/sharpness is sampled directly over the student's face.
     */
    fun uprightRoiToSensorRoi(uprightRoi: RectF, rotationDegrees: Int): RectF {
        val uL = uprightRoi.left.coerceIn(0f, 1f)
        val uT = uprightRoi.top.coerceIn(0f, 1f)
        val uR = uprightRoi.right.coerceIn(uL, 1f)
        val uB = uprightRoi.bottom.coerceIn(uT, 1f)
        return when (((rotationDegrees % 360) + 360) % 360) {
            90 -> RectF(uT, 1f - uR, uB, 1f - uL)
            180 -> RectF(1f - uR, 1f - uB, 1f - uL, 1f - uT)
            270 -> RectF(1f - uB, uL, 1f - uT, uR)
            else -> RectF(uL, uT, uR, uB)
        }
    }

    /**
     * Computes luminance, texture stdDev, and Laplacian sharpness directly on a decoded upright Bitmap.
     */
    fun analyzeBitmapSignal(bitmap: Bitmap, normalizedRoi: RectF? = null): FrameSignalMetrics {
        val width = bitmap.width
        val height = bitmap.height
        if (width < 12 || height < 12) {
            return FrameSignalMetrics(meanLuma = 128f, lumaStdDev = 24f, sharpnessScore = 30f)
        }

        val startX: Int
        val endX: Int
        val startY: Int
        val endY: Int
        if (normalizedRoi != null && normalizedRoi.width() > 0.08f && normalizedRoi.height() > 0.08f) {
            startX = (normalizedRoi.left * width).toInt().coerceIn(2, width - 4)
            endX = (normalizedRoi.right * width).toInt().coerceIn(startX + 2, width - 2)
            startY = (normalizedRoi.top * height).toInt().coerceIn(2, height - 4)
            endY = (normalizedRoi.bottom * height).toInt().coerceIn(startY + 2, height - 2)
        } else {
            startX = (width * 0.20f).toInt().coerceIn(2, width - 4)
            endX = (width * 0.80f).toInt().coerceIn(startX + 2, width - 2)
            startY = (height * 0.16f).toInt().coerceIn(2, height - 4)
            endY = (height * 0.84f).toInt().coerceIn(startY + 2, height - 2)
        }

        fun lumaAt(x: Int, y: Int): Int {
            val px = bitmap.getPixel(x, y)
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            return ((77 * r + 150 * g + 29 * b) shr 8)
        }

        val step = 4
        var sum = 0.0
        var sumSq = 0.0
        var lapSum = 0.0
        var count = 0

        var y = startY
        while (y < endY) {
            var x = startX
            while (x < endX) {
                val c = lumaAt(x, y)
                val l = lumaAt(x - 1, y)
                val r = lumaAt(x + 1, y)
                val u = lumaAt(x, y - 1)
                val d = lumaAt(x, y + 1)
                val lap = abs((4 * c) - l - r - u - d)
                sum += c
                sumSq += c * c.toDouble()
                lapSum += lap
                count++
                x += step
            }
            y += step
        }

        if (count == 0) {
            return FrameSignalMetrics(meanLuma = 128f, lumaStdDev = 24f, sharpnessScore = 30f)
        }
        val mean = (sum / count).toFloat()
        val variance = ((sumSq / count) - (mean * mean)).coerceAtLeast(0.0)
        return FrameSignalMetrics(
            meanLuma = mean,
            lumaStdDev = sqrt(variance).toFloat(),
            sharpnessScore = (lapSum / count).toFloat()
        )
    }

    fun analyzeYByteArray(
        luma: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int = width,
        pixelStride: Int = 1,
        normalizedRoi: RectF? = null
    ): FrameSignalMetrics {
        if (width < 12 || height < 12 || luma.isEmpty()) {
            return FrameSignalMetrics(meanLuma = 128f, lumaStdDev = 24f, sharpnessScore = 30f)
        }
        return analyzeYBuffer(
            buffer = ByteBuffer.wrap(luma),
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            normalizedRoi = normalizedRoi
        )
    }

    private fun analyzeYBuffer(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        normalizedRoi: RectF?
    ): FrameSignalMetrics {
        val startX: Int
        val endX: Int
        val startY: Int
        val endY: Int
        if (normalizedRoi != null && normalizedRoi.width() > 0.08f && normalizedRoi.height() > 0.08f) {
            startX = (normalizedRoi.left * width).toInt().coerceIn(2, width - 4)
            endX = (normalizedRoi.right * width).toInt().coerceIn(startX + 2, width - 2)
            startY = (normalizedRoi.top * height).toInt().coerceIn(2, height - 4)
            endY = (normalizedRoi.bottom * height).toInt().coerceIn(startY + 2, height - 2)
        } else {
            startX = (width * 0.22f).toInt().coerceIn(2, width - 4)
            endX = (width * 0.78f).toInt().coerceIn(startX + 2, width - 2)
            startY = (height * 0.18f).toInt().coerceIn(2, height - 4)
            endY = (height * 0.82f).toInt().coerceIn(startY + 2, height - 2)
        }

        val step = 4
        val cap = buffer.limit()
        var sum = 0.0
        var sumSq = 0.0
        var lapSum = 0.0
        var count = 0

        var y = startY
        while (y < endY) {
            val rowOffset = y * rowStride
            val rowAbove = (y - 1) * rowStride
            val rowBelow = (y + 1) * rowStride
            var x = startX
            while (x < endX) {
                val idx = rowOffset + x * pixelStride
                val leftIdx = rowOffset + (x - 1) * pixelStride
                val rightIdx = rowOffset + (x + 1) * pixelStride
                val upIdx = rowAbove + x * pixelStride
                val downIdx = rowBelow + x * pixelStride
                if (idx >= 0 && downIdx < cap && leftIdx >= 0 && rightIdx < cap && upIdx >= 0) {
                    val c = buffer.get(idx).toInt() and 0xFF
                    val l = buffer.get(leftIdx).toInt() and 0xFF
                    val r = buffer.get(rightIdx).toInt() and 0xFF
                    val u = buffer.get(upIdx).toInt() and 0xFF
                    val d = buffer.get(downIdx).toInt() and 0xFF
                    val lap = abs((4 * c) - l - r - u - d)
                    sum += c
                    sumSq += c * c.toDouble()
                    lapSum += lap
                    count++
                }
                x += step
            }
            y += step
        }

        if (count == 0) {
            return FrameSignalMetrics(meanLuma = 128f, lumaStdDev = 24f, sharpnessScore = 30f)
        }

        val mean = (sum / count).toFloat()
        val variance = ((sumSq / count) - (mean * mean)).coerceAtLeast(0.0)
        val stdDev = sqrt(variance).toFloat()
        val sharpness = (lapSum / count).toFloat()
        return FrameSignalMetrics(
            meanLuma = mean,
            lumaStdDev = stdDev,
            sharpnessScore = sharpness
        )
    }
}
