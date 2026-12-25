package dev.animeshvarma.graeae.overlay

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import dev.animeshvarma.graeae.R
import dev.animeshvarma.graeae.gaze.CalibrationPreset
import dev.animeshvarma.graeae.gaze.CalibrationProfile
import dev.animeshvarma.graeae.gaze.CalibrationProfileStore
import dev.animeshvarma.graeae.gaze.CalibrationSnapshot
import dev.animeshvarma.graeae.gaze.GazeSession
import dev.animeshvarma.graeae.gaze.GazeState
import dev.animeshvarma.graeae.ml.GazeTrackerEngine
import dev.animeshvarma.graeae.model.TrackingModel
import dev.animeshvarma.graeae.model.TrackingStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Runtime status of the overlay window, surfaced to the settings/tracking UI. */
data class OverlayRuntimeState(
    val enabled: Boolean = false,
    val visible: Boolean = false,
    val error: String? = null
)

/**
 * Single foreground service owning gaze tracking, the calibration session and
 * the TYPE_APPLICATION_OVERLAY window (Loupe 22 Dec memo). FGS types:
 * camera|specialUse for Show/Dim; camera|mediaProjection|specialUse while
 * experimental Blur capture is active.
 */
class GazeOverlayService : Service(), BlurCapture.Listener {

    inner class LocalBinder : Binder() {
        fun service(): GazeOverlayService = this@GazeOverlayService
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lifecycleOwner = ServiceLifecycleOwner()
    private lateinit var session: GazeSession
    private lateinit var engine: GazeTrackerEngine
    private lateinit var overlay: OverlayWindowController

    private val _state = MutableStateFlow(GazeState())
    val state: StateFlow<GazeState> = _state.asStateFlow()
    private val _calibrationProgress = MutableStateFlow(0f)
    val calibrationProgress: StateFlow<Float> = _calibrationProgress.asStateFlow()
    private val _overlayState = MutableStateFlow(OverlayRuntimeState())
    val overlayState: StateFlow<OverlayRuntimeState> = _overlayState.asStateFlow()

    private var trackingModel = TrackingModel.IRIS_LANDMARKS
    private var tickerJob: Job? = null
    private var settingsJob: Job? = null
    private var foregroundTypes = 0
    private var resumedActivities = 0
    private var overlayError: String? = null
    private var geometry = OverlayGeometry()
    private var overlaySettings = OverlaySettings.DEFAULTS.normalize()
    private var capture: BlurCapture? = null
    private var captureActive = false
    private var displayListener: DisplayManager.DisplayListener? = null
    private var lastSavedProfileRevision = -1

    private val activityCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) {
            resumedActivities++
            overlay.setActivityForeground(true)
            publishOverlayState()
        }
        override fun onActivityPaused(activity: Activity) {
            resumedActivities = (resumedActivities - 1).coerceAtLeast(0)
            if (resumedActivities == 0) {
                overlay.setActivityForeground(false)
                publishOverlayState()
            }
        }
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                stopTrackingInternal(stopSelf = true)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        session = GazeSession()
        engine = GazeTrackerEngine(this)
        overlay = OverlayWindowController(this)
        OverlaySettingsStore.ensureInit(this)
        overlaySettings = OverlaySettingsStore.current()
        overlay.setSettings(overlaySettings)
        lifecycleOwner.onCreate()
        createNotificationChannel()
        application.registerActivityLifecycleCallbacks(activityCallbacks)
        ContextCompat.registerReceiver(
            this, screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        settingsJob = scope.launch {
            OverlaySettingsStore.settings.collect { s -> applySettings(s) }
        }
        registerDisplayListener()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                ensureForeground(includeProjection = false)
                val requested = intent.getStringExtra(EXTRA_MODEL)
                val model = TrackingModel.entries.firstOrNull { it.name == requested } ?: trackingModel
                val requestedPreset = intent.getStringExtra(EXTRA_PRESET)
                    ?.let { name -> CalibrationPreset.entries.firstOrNull { it.name == name } }
                if (requestedPreset != null && requestedPreset != session.currentPreset) {
                    val stored = CalibrationProfileStore.load(this)
                    if (stored != null && stored.calibrationPreset != requestedPreset) {
                        CalibrationProfileStore.clear(this)
                    }
                    session.setCalibrationPreset(requestedPreset)
                }
                startTracking(model)
            }
            ACTION_STOP_OVERLAY -> setOverlayEnabled(false)
            ACTION_STOP -> stopTrackingInternal(stopSelf = true)
        }
        return START_NOT_STICKY
    }

    fun setScreenGeometry(
        widthPx: Float,
        heightPx: Float,
        edgeInsetX: Float,
        edgeInsetY: Float,
        cornerOffsetPx: Float,
        contentOriginX: Float,
        contentOriginY: Float
    ) {
        val changed = session.setScreenSize(
            widthPx, heightPx, edgeInsetX, edgeInsetY, cornerOffsetPx
        )
        updateGeometry(contentOriginX, contentOriginY, widthPx, heightPx)
        invalidateProfileIfGeometryMismatch()
        if (changed) publish(session.state)
    }

    private fun invalidateProfileIfGeometryMismatch() {
        val stored = CalibrationProfileStore.load(this) ?: return
        if (!stored.matchesGeometry(session.currentGeometry)) {
            CalibrationProfileStore.clear(this)
        }
    }

    private fun updateGeometry(
        contentOriginX: Float,
        contentOriginY: Float,
        contentWidthPx: Float = geometry.contentWidthPx,
        contentHeightPx: Float = geometry.contentHeightPx
    ) {
        val metrics = resources.displayMetrics
        val display: Rect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            wm.maximumWindowMetrics.bounds
        } else {
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        geometry = OverlayGeometry(
            contentOriginX = contentOriginX,
            contentOriginY = contentOriginY,
            contentWidthPx = contentWidthPx,
            contentHeightPx = contentHeightPx,
            displayWidthPx = display.width().toFloat(),
            displayHeightPx = display.height().toFloat(),
            density = metrics.density
        )
        overlay.setGeometry(geometry)
    }

    private fun registerDisplayListener() {
        val dm = getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                val metrics = resources.displayMetrics
                val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
                } else {
                    Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
                }
                geometry = geometry.copy(
                    displayWidthPx = r.width().toFloat(),
                    displayHeightPx = r.height().toFloat(),
                    density = metrics.density
                )
                overlay.setGeometry(geometry)
            }
        }
        displayListener = listener
        runCatching { dm.registerDisplayListener(listener, null) }
    }

    fun setCalibrationPreset(preset: CalibrationPreset) {
        val stored = CalibrationProfileStore.load(this)
        if (stored != null && stored.calibrationPreset != preset) {
            CalibrationProfileStore.clear(this)
        }
        publish(session.setCalibrationPreset(preset))
    }

    fun retryCalibration() {
        publish(session.retryCalibration())
    }

    fun recalibrate() {
        CalibrationProfileStore.clear(this)
        publish(session.recalibrate())
    }

    fun onTap(screenX: Float, screenY: Float) {
        publish(session.onTap(screenX, screenY, SystemClock.uptimeMillis()))
    }

    fun stopTracking() {
        stopTrackingInternal(stopSelf = true)
    }

    fun updateOverlaySettings(settings: OverlaySettings) {
        OverlaySettingsStore.set(this, settings)
    }

    private fun blurSupported(): Boolean =
        Build.VERSION.SDK_INT >= OverlaySettings.BLUR_MIN_API

    private fun blurFallbackLabel(settings: OverlaySettings): String =
        if (settings.touchPassThrough) "dark scrim" else settings.blurFallback.label

    private fun blurNeedsConsentMessage(settings: OverlaySettings): String =
        if (!blurSupported()) {
            "Blur needs Android 14+ — using ${blurFallbackLabel(settings)}"
        } else {
            "Screen capture consent needed for Blur — using ${blurFallbackLabel(settings)}"
        }

    private fun desiredFallbackMode(settings: OverlaySettings, captureActive: Boolean): OverlayMode? = when {
        !settings.requestsBlur() -> null
        captureActive && blurSupported() -> null
        else -> fallbackFor(settings)
    }

    /** Enable/disable the plain Show/Dim/Pass-through overlay (Blur uses startBlurOverlay). */
    fun setOverlayEnabled(enable: Boolean): Boolean {
        if (enable) {
            if (!canDrawOverlays()) {
                return failOverlayEnable("Overlay permission not granted")
            }
            val requestsBlur = overlaySettings.requestsBlur()
            if (requestsBlur && !captureActive) {
                // Consent was not provided in this flow; fall back to the dark
                // scrim/fallback and tell the user instead of starting mediaProjection FGS.
                overlayError = blurNeedsConsentMessage(overlaySettings)
            } else {
                overlayError = null
            }
            val ok = overlay.setEnabled(true)
            if (!ok) return failOverlayEnable(overlay.lastError ?: "Overlay permission not granted")
            overlay.setFallbackMode(desiredFallbackMode(overlaySettings, captureActive))
            if (requestsBlur && !captureActive) {
                overlayError = blurNeedsConsentMessage(overlaySettings)
            }
        } else {
            stopCapture(notifyFallback = false)
            overlay.setEnabled(false)
            overlay.setFallbackMode(null)
            overlayError = null
        }
        publish(_state.value)
        publishOverlayState()
        updateNotification()
        return true
    }

    private fun canDrawOverlays(): Boolean =
        android.provider.Settings.canDrawOverlays(this)

    private fun failOverlayEnable(message: String): Boolean {
        overlayError = message
        _overlayState.value = OverlayRuntimeState(enabled = false, visible = false, error = message)
        updateNotification()
        return false
    }

    /** Start experimental Blur capture after MediaProjection consent (API 34+). */
    fun startBlurOverlay(resultCode: Int, data: Intent?): Boolean {
        if (!blurSupported()) {
            overlayError = blurNeedsConsentMessage(overlaySettings)
            if (!canDrawOverlays()) return failOverlayEnable("Overlay permission not granted")
            val ok = overlay.setEnabled(true)
            if (ok) overlay.setFallbackMode(fallbackFor(overlaySettings))
            publishOverlayState()
            return ok
        }
        if (data == null) {
            overlayError = "Screen capture consent was not granted"
            publishOverlayState()
            return false
        }
        if (!canDrawOverlays()) {
            return failOverlayEnable("Overlay permission not granted")
        }
        if (!overlay.setEnabled(true)) {
            return failOverlayEnable(overlay.lastError ?: "Overlay window could not be added")
        }
        stopCapture(notifyFallback = false)
        ensureForeground(includeProjection = true)
        overlayError = null
        // Keep the fallback (dark scrim / Show / Dim) visible until the first
        // captured frame arrives so the screen never flashes black.
        overlay.setFallbackMode(desiredFallbackMode(overlaySettings, captureActive = false))
        try {
            val c = BlurCapture(this, resultCode, data, this)
            capture = c
            captureActive = true
            c.start()
        } catch (e: Exception) {
            handleCaptureFailure(e.message ?: "Screen capture failed")
        }
        publishOverlayState()
        updateNotification()
        return true
    }

    private fun fallbackFor(settings: OverlaySettings): OverlayMode =
        if (settings.touchPassThrough) OverlayMode.SHOW else settings.blurFallbackMode()

    private fun stopCapture(notifyFallback: Boolean) {
        capture?.stop()
        capture = null
        captureActive = false
        overlay.setCaptureVisible(true)
        overlay.setCaptureFrame(null)
        if (overlay.isEnabled()) {
            overlay.setFallbackMode(desiredFallbackMode(overlaySettings, captureActive = false))
        }
        if (notifyFallback && overlaySettings.requestsBlur()) {
            overlayError = "Screen capture stopped — using ${blurFallbackLabel(overlaySettings)}"
        }
        if (foregroundTypes != 0 && capture == null) {
            // Remove mediaProjection type by re-promoting with camera|specialUse.
            ensureForeground(includeProjection = false)
        }
        publishOverlayState()
        updateNotification()
    }

    private fun handleCaptureFailure(message: String) {
        capture?.stop()
        capture = null
        captureActive = false
        overlay.setCaptureVisible(true)
        overlay.setCaptureFrame(null)
        overlay.setFallbackMode(fallbackFor(overlaySettings))
        overlayError = "$message — using ${blurFallbackLabel(overlaySettings)}"
        if (foregroundTypes != 0) ensureForeground(includeProjection = false)
        publishOverlayState()
        updateNotification()
    }

    override fun onFrame(frame: Bitmap) {
        if (!captureActive || !overlaySettings.wantsBlurBackdrop(blurSupported()) || !overlay.isEnabled()) {
            frame.recycle()
            return
        }
        overlay.setFallbackMode(null)
        overlay.setCaptureFrame(frame)
    }

    override fun onVisibilityChanged(visible: Boolean) {
        overlay.setCaptureVisible(visible)
    }

    override fun onStopped(reason: String) {
        capture = null
        captureActive = false
        overlay.setCaptureFrame(null)
        overlay.setFallbackMode(fallbackFor(overlaySettings))
        overlayError = "$reason — using ${blurFallbackLabel(overlaySettings)}"
        if (foregroundTypes != 0) ensureForeground(includeProjection = false)
        publishOverlayState()
        updateNotification()
    }

    override fun onProtectedContent() {
        handleCaptureFailure("Protected content cannot be captured")
    }

    override fun onError(message: String) {
        handleCaptureFailure(message)
    }

    private fun applySettings(settings: OverlaySettings) {
        overlaySettings = settings.normalize()
        overlay.setSettings(overlaySettings)
        val wantsBlur = overlaySettings.wantsBlurBackdrop(blurSupported())
        if (captureActive && !wantsBlur) {
            stopCapture(notifyFallback = false)
            overlayError = null
        }
        if (overlay.isEnabled()) {
            overlay.setFallbackMode(desiredFallbackMode(overlaySettings, captureActive))
            if (overlaySettings.requestsBlur() && !captureActive) {
                overlayError = blurNeedsConsentMessage(overlaySettings)
            } else if (!overlaySettings.requestsBlur()) {
                overlayError = null
            } else if (captureActive) {
                overlayError = null
            }
        }
        publishOverlayState()
        updateNotification()
    }

    private fun startTracking(model: TrackingModel) {
        val current = session.state.status
        if (current == TrackingStatus.CALIBRATING ||
            current == TrackingStatus.TRACKING ||
            current == TrackingStatus.FACE_LOST ||
            current == TrackingStatus.INITIALIZING
        ) {
            if (model == trackingModel) return
        }
        stopTicker()
        engine.stop()
        trackingModel = model
        lifecycleOwner.onStart()
        val restored = loadRestorableSnapshot(model)
        publish(session.start(restored))
        startTicker()
        engine.start(
            lifecycleOwner = lifecycleOwner,
            trackingModel = model,
            onSample = { sample -> publish(session.onSample(sample, SystemClock.uptimeMillis())) },
            onReady = { publish(session.onCameraReady(SystemClock.uptimeMillis())) },
            onError = { message ->
                stopTicker()
                publish(session.fail(message))
                updateNotification()
            }
        )
        updateNotification()
    }

    private fun loadRestorableSnapshot(model: TrackingModel): CalibrationSnapshot? {
        val stored = CalibrationProfileStore.load(this) ?: return null
        val matches = stored.matches(
            trackingModel = model,
            calibrationPreset = session.currentPreset,
            geometry = session.currentGeometry
        )
        if (!matches || !stored.isValid()) {
            CalibrationProfileStore.clear(this)
            return null
        }
        return stored.snapshot
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val status = session.state.status
                if (status == TrackingStatus.CALIBRATING ||
                    status == TrackingStatus.TRACKING ||
                    status == TrackingStatus.FACE_LOST
                ) {
                    publish(session.onTick(SystemClock.uptimeMillis()))
                }
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun persistProfileIfNeeded(state: GazeState) {
        if (state.profileRevision <= 0 || state.profileRevision == lastSavedProfileRevision) return
        val snapshot = session.exportSnapshot() ?: return
        val profile = CalibrationProfile(
            trackingModel = trackingModel,
            calibrationPreset = session.currentPreset,
            widthPx = session.currentGeometry.widthPx,
            heightPx = session.currentGeometry.heightPx,
            edgeInsetX = session.currentGeometry.insetX,
            edgeInsetY = session.currentGeometry.insetY,
            cornerOffsetPx = session.currentGeometry.cornerOffsetPx,
            snapshot = snapshot
        )
        if (CalibrationProfileStore.save(this, profile)) {
            lastSavedProfileRevision = state.profileRevision
        }
    }

    private fun publish(state: GazeState) {
        persistProfileIfNeeded(state)
        _state.value = state
        _calibrationProgress.value = state.progress
        val now = SystemClock.uptimeMillis()
        overlay.updateGaze(
            TrackedPointer(state.status, state.pointerX, state.pointerY, state.pointerPredicted, now)
        )
        publishOverlayState()
    }

    private fun publishOverlayState() {
        _overlayState.value = OverlayRuntimeState(
            enabled = overlay.isEnabled(),
            visible = overlay.isVisible(),
            error = overlayError
        )
    }

    private fun stopTrackingInternal(stopSelf: Boolean) {
        stopCapture(notifyFallback = false)
        overlay.setEnabled(false)
        overlay.setFallbackMode(null)
        overlayError = null
        stopTicker()
        engine.stop()
        val stopped = session.stop()
        _state.value = stopped
        _calibrationProgress.value = 0f
        overlay.updateGaze(TrackedPointer(stopped.status, null, null, false, SystemClock.uptimeMillis()))
        publishOverlayState()
        if (foregroundTypes != 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundTypes = 0
        }
        lifecycleOwner.onBackground()
        if (stopSelf) stopSelf()
    }

    private fun ensureForeground(includeProjection: Boolean) {
        lifecycleOwner.onStart()
        val desired: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                if (includeProjection) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                }
            }
            types
        } else {
            0
        }
        if (foregroundTypes == desired && desired != 0) return
        val notification = buildNotification()
        if (desired != 0) {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, desired)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        foregroundTypes = desired
    }

    private fun updateNotification() {
        if (foregroundTypes == 0) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val overlayOn = overlay.isEnabled()
        val stopAction = if (overlayOn) ACTION_STOP_OVERLAY else ACTION_STOP
        val stopLabel = if (overlayOn) "Stop overlay" else "Stop tracking"
        val stopIntent = Intent(this, GazeOverlayService::class.java).setAction(stopAction)
        val stopPending = PendingIntent.getService(
            this, if (overlayOn) 1 else 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = when {
            overlayOn && overlaySettings.touchPassThrough && captureActive -> "Gaze blur pass-through active"
            overlayOn && overlaySettings.touchPassThrough -> "Gaze pass-through overlay active"
            overlayOn && overlaySettings.mode == OverlayMode.BLUR -> "Gaze blur overlay active"
            overlayOn -> "Gaze ${overlaySettings.mode.label} overlay active"
            else -> "Gaze tracking active"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_graeae_notification)
            .setContentTitle("Graeae")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, stopLabel, stopPending)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Graeae tracking",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps camera gaze tracking and the overlay running."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        stopTicker()
        settingsJob?.cancel()
        runCatching { capture?.stop() }
        capture = null
        runCatching { engine.stop() }
        runCatching { overlay.remove() }
        runCatching { application.unregisterActivityLifecycleCallbacks(activityCallbacks) }
        runCatching { unregisterReceiver(screenOffReceiver) }
        displayListener?.let { l ->
            runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(l) }
        }
        lifecycleOwner.forceDestroy()
        scope.cancel()
        super.onDestroy()
    }

    private class ServiceLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry

        fun onCreate() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }

        fun onStart() {
            if (registry.currentState == Lifecycle.State.CREATED ||
                registry.currentState == Lifecycle.State.INITIALIZED
            ) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            }
            if (registry.currentState == Lifecycle.State.STARTED) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }

        fun onBackground() {
            if (registry.currentState == Lifecycle.State.RESUMED) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
        }

        fun forceDestroy() {
            val state = registry.currentState
            if (state == Lifecycle.State.RESUMED) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (registry.currentState == Lifecycle.State.STARTED) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
            if (registry.currentState != Lifecycle.State.DESTROYED) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            }
        }
    }

    companion object {
        const val ACTION_START = "dev.animeshvarma.graeae.action.START_TRACKING"
        const val ACTION_STOP = "dev.animeshvarma.graeae.action.STOP_TRACKING"
        const val ACTION_STOP_OVERLAY = "dev.animeshvarma.graeae.action.STOP_OVERLAY"
        const val EXTRA_MODEL = "tracking_model"
        const val EXTRA_PRESET = "calibration_preset"
        private const val CHANNEL_ID = "graeae_tracking"
        private const val NOTIF_ID = 1001
        private const val TICK_MS = 16L

        fun startIntent(
            context: Context,
            model: TrackingModel,
            preset: CalibrationPreset = CalibrationPreset.DEFAULT
        ): Intent =
            Intent(context, GazeOverlayService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_MODEL, model.name)
                .putExtra(EXTRA_PRESET, preset.name)

        fun stopIntent(context: Context): Intent =
            Intent(context, GazeOverlayService::class.java).setAction(ACTION_STOP)
    }
}
