package dev.animeshvarma.graeae.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Experimental MediaProjection capture loop for Blur mode (Android 14+ single-
 * app capture recommended). Frames stay in memory only; every frame is copied
 * to a Bitmap and delivered on the main thread. Handles projection stop,
 * resize, visibility and constant-black (FLAG_SECURE) detection.
 */
class BlurCapture(
    private val context: Context,
    private val resultCode: Int,
    private val data: Intent,
    private val listener: Listener
) {
    interface Listener {
        fun onFrame(frame: Bitmap)
        fun onVisibilityChanged(visible: Boolean)
        fun onStopped(reason: String)
        fun onProtectedContent()
        fun onError(message: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureThread = HandlerThread("GraeaeCapture").apply { start() }
    private val captureHandler = Handler(captureThread.looper)
    private val busy = AtomicBoolean(false)
    private val projectionManager =
        context.getSystemService(MediaProjectionManager::class.java)

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var lastFrameMs = 0L
    private var blackFrames = 0
    private var protectedReported = false
    private var released = false
    private var started = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (released) return
            mainHandler.post {
                if (!released) listener.onStopped("Screen capture stopped")
            }
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (released) return
            mainHandler.post {
                if (!released && width > 0 && height > 0) resize(width, height)
            }
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            if (released) return
            mainHandler.post {
                if (!released) listener.onVisibilityChanged(isVisible)
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        try {
            val metrics = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            } else {
                val dm = context.resources.displayMetrics
                android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels)
            }
            captureWidth = metrics.width()
            captureHeight = metrics.height()
            val mp = projectionManager.getMediaProjection(resultCode, data)
            if (mp == null) {
                listener.onError("Screen capture permission was not granted")
                return
            }
            projection = mp
            // Callback must be registered before createVirtualDisplay (API 34+).
            mp.registerCallback(projectionCallback, mainHandler)
            val r = createReader(captureWidth, captureHeight)
            reader = r
            virtualDisplay = mp.createVirtualDisplay(
                "GraeaeBlur",
                captureWidth,
                captureHeight,
                context.resources.configuration.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface,
                null,
                captureHandler
            )
            if (virtualDisplay == null) {
                listener.onError("Could not start screen capture")
                stop()
            }
        } catch (e: Exception) {
            listener.onError(e.message ?: "Screen capture failed")
            stop()
        }
    }

    private fun createReader(width: Int, height: Int): ImageReader {
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ ir -> onImageAvailable(ir) }, captureHandler)
        return r
    }

    private fun resize(width: Int, height: Int) {
        if (released) return
        try {
            captureWidth = width
            captureHeight = height
            val old = reader
            val newReader = createReader(width, height)
            virtualDisplay?.resize(width, height, context.resources.configuration.densityDpi)
            virtualDisplay?.surface = newReader.surface
            reader = newReader
            old?.close()
        } catch (_: Exception) {
            // Keep the old surface if resize fails.
        }
    }

    private fun onImageAvailable(imageReader: ImageReader) {
        val image = imageReader.acquireLatestImage() ?: return
        try {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastFrameMs < MIN_FRAME_INTERVAL_MS) return
            if (!busy.compareAndSet(false, true)) return
            lastFrameMs = now
            val bitmap = imageToBitmap(image) ?: return
            if (isMostlyBlack(bitmap)) {
                blackFrames++
                if (blackFrames >= BLACK_FRAME_LIMIT && !protectedReported) {
                    protectedReported = true
                    mainHandler.post { if (!released) listener.onProtectedContent() }
                }
            } else {
                blackFrames = 0
            }
            mainHandler.post {
                if (!released) listener.onFrame(bitmap) else bitmap.recycle()
            }
        } catch (_: Exception) {
            // Drop the frame.
        } finally {
            image.close()
            busy.set(false)
        }
    }

    private fun imageToBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val paddedWidth = image.width + if (pixelStride > 0) rowPadding / pixelStride else 0
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        if (paddedWidth == image.width) return padded
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        return cropped
    }

    /** Sample a 5x5 grid; treat a frame as black/protected if every sample is near black. */
    private fun isMostlyBlack(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true
        var checked = 0
        var sumLuma = 0L
        for (gy in 0 until 5) {
            for (gx in 0 until 5) {
                val x = ((gx + 0.5f) * w / 5f).toInt().coerceIn(0, w - 1)
                val y = ((gy + 0.5f) * h / 5f).toInt().coerceIn(0, h - 1)
                val p = bitmap.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                sumLuma += r + g + b
                checked++
            }
        }
        return checked > 0 && sumLuma <= 16L * checked
    }

    fun stop() {
        if (released) return
        released = true
        runCatching { projection?.unregisterCallback(projectionCallback) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { reader?.close() }
        reader = null
        runCatching { projection?.stop() }
        projection = null
        captureThread.quitSafely()
    }

    companion object {
        private const val MIN_FRAME_INTERVAL_MS = 33L
        private const val BLACK_FRAME_LIMIT = 15
    }
}
