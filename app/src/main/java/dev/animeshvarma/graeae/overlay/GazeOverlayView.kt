package dev.animeshvarma.graeae.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.View
import kotlin.math.abs

/**
 * Full-screen overlay view:
 * - SHOW/DIM: radial-gradient scrim with a feathered transparent circular hole
 *   at the gaze point (exact spotlight).
 * - BLUR: draws the captured frame blurred as the backdrop and the same frame
 *   unblurred inside a feathered circular clip (API 31+ RenderEffect; soft
 *   downsample fallback otherwise/software).
 * Optional pointer ring and crosshair are drawn on top.
 */
class GazeOverlayView(context: Context) : View(context) {

    private var settings = OverlaySettings.DEFAULTS.normalize()
    private var geometry = OverlayGeometry()
    private var modeOverride: OverlayMode? = null
    private var captureFrame: Bitmap? = null
    private var captureVisible = true

    private var smoothedX: Float? = null
    private var smoothedY: Float? = null
    private var lastUpdateMs = 0L
    private var blurNode: RenderNode? = null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        isDither = true
    }
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    fun setGeometry(geometry: OverlayGeometry) {
        this.geometry = geometry
        invalidate()
    }

    fun setSettings(settings: OverlaySettings) {
        this.settings = settings.normalize()
        invalidate()
    }

    /** Used to draw blurFallback SHOW/DIM when capture is unavailable/stopped. */
    fun setModeOverride(mode: OverlayMode?) {
        if (modeOverride != mode) {
            modeOverride = mode
            invalidate()
        }
    }

    fun setCaptureFrame(frame: Bitmap?) {
        val old = captureFrame
        captureFrame = frame
        if (old != null && old !== frame && !old.isRecycled) old.recycle()
        invalidate()
    }

    fun setCaptureVisible(visible: Boolean) {
        if (captureVisible != visible) {
            captureVisible = visible
            invalidate()
        }
    }

    fun clearSmoothing() {
        smoothedX = null
        smoothedY = null
    }

    /** Feed the target gaze hole position in full-screen overlay px. */
    fun setGazeScreen(screenX: Float, screenY: Float, nowMs: Long) {
        val dtMs = if (lastUpdateMs == 0L) 16L else (nowMs - lastUpdateMs).coerceIn(1L, 200L)
        val (mx, my) = geometry.smooth(smoothedX, smoothedY, screenX, screenY, settings, dtMs)
        val oldX = smoothedX
        val oldY = smoothedY
        smoothedX = mx
        smoothedY = my
        lastUpdateMs = nowMs
        if (oldX == null || oldY == null || abs(mx - oldX) > 0.05f || abs(my - oldY) > 0.05f) {
            invalidate()
        }
    }

    internal fun currentGazeScreen(): Pair<Float, Float>? {
        val x = smoothedX ?: return null
        val y = smoothedY ?: return null
        return x to y
    }

    internal fun effectiveMode(): OverlayMode = modeOverride ?: when {
        settings.touchPassThrough && settings.passThroughBackdrop == PassThroughBackdrop.BLUR ->
            OverlayMode.BLUR
        settings.touchPassThrough -> OverlayMode.SHOW
        else -> settings.mode
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = (smoothedX ?: (w / 2f)).coerceIn(0f, w)
        val cy = (smoothedY ?: (h / 2f)).coerceIn(0f, h)
        val radius = geometry.holeRadiusPx(w, h, settings)
        val stops = geometry.featherStops(settings)
        val mode = effectiveMode()

        when (mode) {
            OverlayMode.BLUR -> {
                val frame = captureFrame
                if (frame != null && !frame.isRecycled && captureVisible) {
                    if (settings.touchPassThrough) {
                        // Pass-through blur: keep the gaze hole transparent so
                        // the live app stays sharp there; the blurred backdrop
                        // is drawn at window alpha (<= 0.8, touches pass).
                        val layer = canvas.saveLayer(RectF(0f, 0f, w, h), null)
                        drawBlurredBackdrop(canvas, frame, w, h)
                        maskPaint.shader = RadialGradient(
                            cx, cy, radius.coerceAtLeast(1f),
                            intArrayOf(Color.WHITE, Color.WHITE, Color.TRANSPARENT),
                            stops,
                            Shader.TileMode.CLAMP
                        )
                        maskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                        canvas.drawRect(0f, 0f, w, h, maskPaint)
                        maskPaint.shader = null
                        maskPaint.xfermode = null
                        canvas.restoreToCount(layer)
                    } else {
                        drawBlurredBackdrop(canvas, frame, w, h)
                        drawSharpHole(canvas, frame, cx, cy, radius, stops, w, h)
                    }
                } else {
                    // Capture not ready / selected app hidden / protected:
                    // blank dark frame; service switches override to fallback
                    // when capture is unavailable or stopped.
                    fillPaint.shader = null
                    fillPaint.color = Color.BLACK
                    canvas.drawRect(0f, 0f, w, h, fillPaint)
                }
            }
            OverlayMode.SHOW, OverlayMode.DIM -> {
                // Pass-through dark scrim is drawn fully opaque in the view and
                // its transparency is controlled by window alpha (passThroughDim,
                // clamped <= 0.8 by Android 12+ for NOT_TOUCHABLE overlays).
                val dim = if (settings.touchPassThrough) 1f else settings.outsideDim.coerceIn(0f, 1f)
                val scrimAlpha = ((Color.alpha(settings.scrimColor) / 255f) * dim * 255f)
                    .toInt().coerceIn(0, 255)
                val outside = Color.argb(
                    scrimAlpha,
                    Color.red(settings.scrimColor),
                    Color.green(settings.scrimColor),
                    Color.blue(settings.scrimColor)
                )
                val innerStop = stops[1]
                val shader = RadialGradient(
                    cx, cy, radius.coerceAtLeast(1f),
                    intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, outside),
                    floatArrayOf(0f, innerStop, 1f),
                    Shader.TileMode.CLAMP
                )
                fillPaint.shader = shader
                canvas.drawRect(0f, 0f, w, h, fillPaint)
                fillPaint.shader = null
            }
        }

        if (settings.showPointer) {
            ringPaint.color = settings.pointerColor
            ringPaint.strokeWidth = 3f * geometry.density.coerceAtLeast(1f)
            canvas.drawCircle(cx, cy, settings.pointerRadiusDp * geometry.density, ringPaint)
        }
        if (settings.showCrosshair) {
            crossPaint.color = settings.pointerColor
            crossPaint.strokeWidth = 2f * geometry.density.coerceAtLeast(1f)
            val len = radius * 0.55f
            canvas.drawLine(cx - len, cy, cx + len, cy, crossPaint)
            canvas.drawLine(cx, cy - len, cx, cy + len, crossPaint)
        }
    }

    private fun drawBlurredBackdrop(canvas: Canvas, frame: Bitmap, w: Float, h: Float) {
        val r = settings.blurRadiusDp * geometry.density.coerceAtLeast(1f)
        if (r <= 0.1f) {
            canvas.drawBitmap(frame, null, RectF(0f, 0f, w, h), framePaint)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated) {
            val node = blurNode ?: RenderNode("GraeaeBlur").also { blurNode = it }
            node.setPosition(0, 0, width, height)
            val recording = node.beginRecording(width, height)
            recording.drawBitmap(frame, null, RectF(0f, 0f, w, h), framePaint)
            node.endRecording()
            node.setRenderEffect(
                RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP)
            )
            canvas.drawRenderNode(node)
        } else {
            // Downscale/upscale smear fallback (software or pre-API 31).
            val sw = (width / 8).coerceAtLeast(1)
            val sh = (height / 8).coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(frame, sw, sh, true)
            val filtered = framePaint
            canvas.drawBitmap(small, null, RectF(0f, 0f, w, h), filtered)
            small.recycle()
        }
    }

    private fun drawSharpHole(
        canvas: Canvas,
        frame: Bitmap,
        cx: Float,
        cy: Float,
        radius: Float,
        stops: FloatArray,
        w: Float,
        h: Float
    ) {
        if (radius <= 0.5f) return
        val layer = canvas.saveLayer(RectF(0f, 0f, w, h), null)
        canvas.drawBitmap(frame, null, RectF(0f, 0f, w, h), framePaint)
        maskPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(Color.WHITE, Color.WHITE, Color.TRANSPARENT),
            stops,
            Shader.TileMode.CLAMP
        )
        maskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        canvas.drawRect(0f, 0f, w, h, maskPaint)
        maskPaint.shader = null
        maskPaint.xfermode = null
        canvas.restoreToCount(layer)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        captureFrame?.let { if (!it.isRecycled) it.recycle() }
        captureFrame = null
    }
}
