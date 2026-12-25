package dev.animeshvarma.graeae.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import dev.animeshvarma.graeae.model.TrackingStatus

/** Immutable snapshot passed to the overlay controller on every publish. */
data class TrackedPointer(
    val status: TrackingStatus,
    val x: Float?,
    val y: Float?,
    val predicted: Boolean,
    val timeMs: Long
)

/**
 * Owns the TYPE_APPLICATION_OVERLAY window per Loupe's 22 Dec recipe:
 * window context, FLAG_NOT_FOCUSABLE/NOT_TOUCHABLE/HARDWARE_ACCELERATED,
 * fitInsetsTypes=0, cutout mode, window alpha for touch pass-through
 * (<= InputManager maximum obscuring opacity), keep-screen-on, fallback mode
 * override and capture frames. Hidden while Graeae's own UI is resumed.
 */
class OverlayWindowController(private val serviceContext: Context) {
    private val displayContext: Context = run {
        val dm = serviceContext.getSystemService(android.hardware.display.DisplayManager::class.java)
        val display = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        if (display != null) serviceContext.createDisplayContext(display) else serviceContext
    }
    private val windowContext: Context =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Service contexts have no display; createWindowContext requires a
            // display-associated context first (API 30+).
            displayContext.createWindowContext(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null
            )
        } else {
            displayContext
        }
    private val windowManager = windowContext.getSystemService(WindowManager::class.java)
    private val maxObscuringOpacity: Float =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                serviceContext.getSystemService(InputManager::class.java)
                    .maximumObscuringOpacityForTouch
            }.getOrElse { DEFAULT_MAX_OBSCURING_OPACITY }
        } else {
            1f // pass-through allowed at any alpha pre-Android 12
        }

    private var view: GazeOverlayView? = null
    private var added = false
    private var enabled = false
    private var activityForeground = true
    private var trackingVisible = false
    private var settings = OverlaySettings.DEFAULTS.normalize()
    private var geometry = OverlayGeometry()
    private var fallbackMode: OverlayMode? = null
    private var lastScreenX: Float? = null
    private var lastScreenY: Float? = null

    var lastError: String? = null
        private set

    fun setActivityForeground(foreground: Boolean) {
        activityForeground = foreground
        syncVisibility()
    }

    fun setGeometry(geometry: OverlayGeometry) {
        this.geometry = geometry
        view?.setGeometry(geometry)
    }

    fun setSettings(settings: OverlaySettings) {
        this.settings = settings.normalize()
        view?.setSettings(this.settings)
        if (added) syncWindowParams()
    }

    fun setEnabled(enable: Boolean): Boolean {
        lastError = null
        if (enable) {
            if (!Settings.canDrawOverlays(serviceContext)) {
                lastError = "Overlay permission not granted"
                enabled = false
                syncVisibility()
                return false
            }
            if (!ensureView()) {
                enabled = false
                syncVisibility()
                return false
            }
        }
        enabled = enable
        if (!enable) removeView()
        syncVisibility()
        return true
    }

    fun isEnabled(): Boolean = enabled

    fun isVisible(): Boolean = added && view?.visibility == View.VISIBLE

    /** Effective mode currently drawn (capture override or fallback). */
    fun effectiveMode(): OverlayMode = fallbackMode ?: when {
        settings.touchPassThrough && settings.passThroughBackdrop == PassThroughBackdrop.BLUR ->
            OverlayMode.BLUR
        settings.touchPassThrough -> OverlayMode.SHOW
        else -> settings.mode
    }

    fun setFallbackMode(mode: OverlayMode?) {
        fallbackMode = mode
        view?.setModeOverride(mode)
    }

    fun setCaptureFrame(frame: Bitmap?) {
        view?.setCaptureFrame(frame)
    }

    fun setCaptureVisible(visible: Boolean) {
        view?.setCaptureVisible(visible)
    }

    fun updateGaze(state: TrackedPointer) {
        trackingVisible = state.status == TrackingStatus.TRACKING ||
            state.status == TrackingStatus.FACE_LOST
        val allowMove = trackingVisible && state.x != null && state.y != null &&
            (settings.predictionEnabled || !state.predicted)
        if (allowMove) {
            val (sx, sy) = geometry.toScreen(state.x!!, state.y!!, settings)
            lastScreenX = sx
            lastScreenY = sy
            view?.setGazeScreen(sx, sy, state.timeMs)
        } else if (trackingVisible && lastScreenX != null && lastScreenY != null &&
            !state.predicted
        ) {
            view?.setGazeScreen(lastScreenX!!, lastScreenY!!, state.timeMs)
        }
        syncVisibility()
    }

    fun remove() {
        enabled = false
        view?.setCaptureFrame(null)
        removeView()
    }

    private fun ensureView(): Boolean {
        if (view == null) {
            view = GazeOverlayView(windowContext).apply {
                setSettings(settings)
                setGeometry(geometry)
                setModeOverride(fallbackMode)
            }
        }
        if (added) return true
        val params = buildParams()
        return try {
            windowManager.addView(view, params)
            added = true
            true
        } catch (e: Exception) {
            lastError = e.message ?: "Overlay window could not be added"
            view = null
            added = false
            false
        }
    }

    private fun buildParams(): WindowManager.LayoutParams {
        // Android 12+ DisplayPolicy clamps TYPE_APPLICATION_OVERLAY +
        // FLAG_NOT_TOUCHABLE windows with alpha > maxObscuringOpacity down to
        // 0.8 (to let touches pass). For the default opaque privacy shield we
        // therefore omit FLAG_NOT_TOUCHABLE so the window consumes touches and
        // stays fully opaque; touchPassThrough uses FLAG_NOT_TOUCHABLE + alpha
        // <= 0.8 as the "dim, let touches through" mode.
        val touchThrough = settings.touchPassThrough
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (touchThrough) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (settings.keepScreenOn) flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val desiredAlpha = if (touchThrough) {
            effectiveWindowAlpha(settings, maxObscuringOpacity)
        } else {
            1f
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "GraeaeOverlay"
            alpha = desiredAlpha
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun syncWindowParams() {
        val v = view ?: return
        val params = buildParams()
        runCatching { windowManager.updateViewLayout(v, params) }
    }

    private fun removeView() {
        val v = view
        if (added && v != null) {
            runCatching { windowManager.removeViewImmediate(v) }
        }
        view = null
        added = false
    }

    private fun syncVisibility() {
        val v = view ?: return
        val show = enabled && !activityForeground && trackingVisible
        v.visibility = if (show) View.VISIBLE else View.GONE
        if (show) v.invalidate()
    }

    internal companion object {
        const val DEFAULT_MAX_OBSCURING_OPACITY = 0.8f
    }
}
