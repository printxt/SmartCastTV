package com.smartcast.tvreceiver.video

import android.graphics.Bitmap
import android.graphics.Matrix
import com.smartcast.tvreceiver.model.BlackBarBounds
import com.smartcast.tvreceiver.model.CropMode
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Analyzes downscaled video frames to detect uniform dark letterbox (top/bottom)
 * and pillarbox (left/right) bars, applies temporal smoothing + debounce to prevent
 * jitter, and computes a TextureView Matrix to crop and play fullscreen.
 */
class BlackBarDetector(
    private val darkLumaThreshold: Float = 22f,
    private val maxRowStdDev: Float = 10f,
    private val maxBrightPixelFraction: Float = 0.015f,
    private val brightPixelThreshold: Float = 48f,
    private val maxScanFraction: Float = 0.32f,
    private val minActiveFraction: Float = 0.45f,
    private val requiredStableSamples: Int = 3,
    private val smoothingAlpha: Float = 0.35f,
    private val hysteresisEpsilon: Float = 0.02f
) {
    private var appliedBounds: BlackBarBounds = BlackBarBounds.NONE
    private var smoothedBounds: BlackBarBounds = BlackBarBounds.NONE
    private var candidateBounds: BlackBarBounds? = null
    private var stableCount: Int = 0

    fun reset() {
        appliedBounds = BlackBarBounds.NONE
        smoothedBounds = BlackBarBounds.NONE
        candidateBounds = null
        stableCount = 0
    }

    fun getCurrentBounds(): BlackBarBounds = appliedBounds

    /**
     * Samples a Bitmap (recommended downscaled to ~160x90) and returns the
     * stabilized, temporally smoothed BlackBarBounds to apply.
     */
    fun analyzeBitmap(bitmap: Bitmap): BlackBarBounds {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 16 || h < 16) return appliedBounds

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val raw = detectRawBounds(pixels, w, h)
        return updateTemporalFilter(raw)
    }

    /**
     * Pure pixel-array detector (easily unit-testable without Android framework Bitmaps).
     */
    fun detectRawBounds(argbPixels: IntArray, width: Int, height: Int): BlackBarBounds {
        val maxY = (height * maxScanFraction).toInt().coerceAtLeast(1)
        val maxX = (width * maxScanFraction).toInt().coerceAtLeast(1)

        var top = 0
        while (top < maxY && isUniformDarkRow(argbPixels, width, top)) top++

        var bottom = 0
        while (bottom < maxY && isUniformDarkRow(argbPixels, width, height - 1 - bottom)) bottom++

        var left = 0
        while (left < maxX && isUniformDarkCol(argbPixels, width, height, left)) left++

        var right = 0
        while (right < maxX && isUniformDarkCol(argbPixels, width, height, width - 1 - right)) right++

        // Safety guard: never crop active content below minActiveFraction
        val activeH = (height - top - bottom).toFloat() / height.toFloat()
        val activeW = (width - left - right).toFloat() / width.toFloat()
        if (activeH < minActiveFraction) {
            top = 0
            bottom = 0
        }
        if (activeW < minActiveFraction) {
            left = 0
            right = 0
        }

        val topRatio = top.toFloat() / height.toFloat()
        val bottomRatio = bottom.toFloat() / height.toFloat()
        val leftRatio = left.toFloat() / width.toFloat()
        val rightRatio = right.toFloat() / width.toFloat()

        // Slight inward safety trim avoids 1-pixel fringe artifact while staying inside bars
        return BlackBarBounds(
            topRatio = if (topRatio >= 0.025f) topRatio else 0f,
            bottomRatio = if (bottomRatio >= 0.025f) bottomRatio else 0f,
            leftRatio = if (leftRatio >= 0.025f) leftRatio else 0f,
            rightRatio = if (rightRatio >= 0.025f) rightRatio else 0f,
            confidence = 1f
        )
    }

    private fun updateTemporalFilter(raw: BlackBarBounds): BlackBarBounds {
        val cand = candidateBounds
        if (cand != null && raw.isCloseTo(cand, hysteresisEpsilon)) {
            stableCount++
        } else {
            candidateBounds = raw
            stableCount = 1
        }

        if (stableCount >= requiredStableSamples) {
            smoothedBounds = BlackBarBounds(
                topRatio = lerp(smoothedBounds.topRatio, raw.topRatio, smoothingAlpha),
                bottomRatio = lerp(smoothedBounds.bottomRatio, raw.bottomRatio, smoothingAlpha),
                leftRatio = lerp(smoothedBounds.leftRatio, raw.leftRatio, smoothingAlpha),
                rightRatio = lerp(smoothedBounds.rightRatio, raw.rightRatio, smoothingAlpha),
                confidence = 1f
            )
            if (!smoothedBounds.isCloseTo(appliedBounds, hysteresisEpsilon * 0.6f)) {
                appliedBounds = smoothedBounds
            } else if (!raw.hasSignificantBars() && appliedBounds.hasSignificantBars()) {
                // Smoothly snap back to 0 when bars disappear
                appliedBounds = BlackBarBounds.NONE
                smoothedBounds = BlackBarBounds.NONE
            }
        }
        return appliedBounds
    }

    private fun isUniformDarkRow(pixels: IntArray, width: Int, y: Int): Boolean {
        val offset = y * width
        var sum = 0.0
        var sumSq = 0.0
        var brightCount = 0
        for (x in 0 until width) {
            val luma = pixelLuma(pixels[offset + x])
            sum += luma
            sumSq += luma * luma
            if (luma > brightPixelThreshold) brightCount++
        }
        val mean = sum / width
        val variance = (sumSq / width - mean * mean).coerceAtLeast(0.0)
        val stdDev = sqrt(variance)
        val brightFraction = brightCount.toFloat() / width.toFloat()
        return mean <= darkLumaThreshold && stdDev <= maxRowStdDev && brightFraction <= maxBrightPixelFraction
    }

    private fun isUniformDarkCol(pixels: IntArray, width: Int, height: Int, x: Int): Boolean {
        var sum = 0.0
        var sumSq = 0.0
        var brightCount = 0
        for (y in 0 until height) {
            val luma = pixelLuma(pixels[y * width + x])
            sum += luma
            sumSq += luma * luma
            if (luma > brightPixelThreshold) brightCount++
        }
        val mean = sum / height
        val variance = (sumSq / height - mean * mean).coerceAtLeast(0.0)
        val stdDev = sqrt(variance)
        val brightFraction = brightCount.toFloat() / height.toFloat()
        return mean <= darkLumaThreshold && stdDev <= maxRowStdDev && brightFraction <= maxBrightPixelFraction
    }

    private fun pixelLuma(argb: Int): Float {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    private fun lerp(from: Float, to: Float, alpha: Float): Float = from + (to - from) * alpha

    companion object {
        /**
         * Computes a TextureView transform Matrix that crops detected black bars
         * and scales the active content region to fill the TV viewport cleanly.
         */
        fun computeCropMatrix(
            viewWidth: Float,
            viewHeight: Float,
            bounds: BlackBarBounds,
            cropMode: CropMode
        ): Matrix {
            val matrix = Matrix()
            if (viewWidth <= 0f || viewHeight <= 0f) return matrix

            return when (cropMode) {
                CropMode.ORIGINAL -> matrix
                CropMode.FILL_CROP -> {
                    val scale = 1.15f
                    matrix.setScale(scale, scale, viewWidth / 2f, viewHeight / 2f)
                    matrix
                }
                CropMode.AUTO -> {
                    if (!bounds.hasSignificantBars()) return matrix
                    val activeW = bounds.activeWidthRatio
                    val activeH = bounds.activeHeightRatio

                    // Uniform scale to ensure the detected active rectangle fills the entire viewport
                    val scaleX = 1f / activeW
                    val scaleY = 1f / activeH
                    val uniformScale = max(scaleX, scaleY).coerceIn(1f, 2.2f)

                    // Center of the active region inside normalized [0..1] space
                    val activeCenterX = (bounds.leftRatio + (1f - bounds.rightRatio)) * 0.5f * viewWidth
                    val activeCenterY = (bounds.topRatio + (1f - bounds.bottomRatio)) * 0.5f * viewHeight

                    matrix.postTranslate(viewWidth / 2f - activeCenterX, viewHeight / 2f - activeCenterY)
                    matrix.postScale(uniformScale, uniformScale, viewWidth / 2f, viewHeight / 2f)
                    matrix
                }
            }
        }
    }
}
