package com.smartcast.tvreceiver.video

import android.os.Handler
import android.os.Looper
import android.view.TextureView
import com.smartcast.tvreceiver.model.BlackBarBounds
import com.smartcast.tvreceiver.model.CropMode

/**
 * Periodically samples rendered frames from a TextureView, runs BlackBarDetector,
 * and applies smooth fullscreen crop Matrix transforms while exposing live metrics.
 */
class FrameCropController(
    private val textureView: TextureView,
    private val onBoundsUpdated: (BlackBarBounds, CropMode) -> Unit
) {
    private val detector = BlackBarDetector()
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var cropMode: CropMode = CropMode.AUTO

    private val sampleRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            sampleAndApply()
            handler.postDelayed(this, SAMPLE_INTERVAL_MS)
        }
    }

    fun getCropMode(): CropMode = cropMode

    fun setCropMode(mode: CropMode) {
        cropMode = mode
        if (mode != CropMode.AUTO) {
            detector.reset()
        }
        applyTransform(detector.getCurrentBounds())
        onBoundsUpdated(detector.getCurrentBounds(), cropMode)
    }

    fun cycleCropMode(): CropMode {
        val next = when (cropMode) {
            CropMode.AUTO -> CropMode.FILL_CROP
            CropMode.FILL_CROP -> CropMode.ORIGINAL
            CropMode.ORIGINAL -> CropMode.AUTO
        }
        setCropMode(next)
        return next
    }

    fun start() {
        if (running) return
        running = true
        detector.reset()
        handler.postDelayed(sampleRunnable, INITIAL_DELAY_MS)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(sampleRunnable)
        detector.reset()
        textureView.setTransform(null)
    }

    private fun sampleAndApply() {
        if (!textureView.isAvailable || textureView.width <= 0 || textureView.height <= 0) return

        if (cropMode != CropMode.AUTO) {
            applyTransform(BlackBarBounds.NONE)
            return
        }

        val bitmap = try {
            textureView.getBitmap(SAMPLE_WIDTH, SAMPLE_HEIGHT)
        } catch (_: Exception) {
            null
        } ?: return

        val bounds = try {
            detector.analyzeBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
        applyTransform(bounds)
        onBoundsUpdated(bounds, cropMode)
    }

    private fun applyTransform(bounds: BlackBarBounds) {
        val matrix = BlackBarDetector.computeCropMatrix(
            viewWidth = textureView.width.toFloat(),
            viewHeight = textureView.height.toFloat(),
            bounds = bounds,
            cropMode = cropMode
        )
        textureView.setTransform(matrix)
    }

    companion object {
        private const val SAMPLE_WIDTH = 160
        private const val SAMPLE_HEIGHT = 90
        private const val INITIAL_DELAY_MS = 250L
        private const val SAMPLE_INTERVAL_MS = 350L
    }
}
