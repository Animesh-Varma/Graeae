package dev.animeshvarma.graeae

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.animeshvarma.graeae.gaze.CalibrationPreset
import dev.animeshvarma.graeae.gaze.GazeState
import dev.animeshvarma.graeae.model.GraeaeUiState
import dev.animeshvarma.graeae.model.TrackingModel
import dev.animeshvarma.graeae.overlay.GazeOverlayService
import dev.animeshvarma.graeae.overlay.OverlayRuntimeState
import dev.animeshvarma.graeae.overlay.OverlaySettings
import dev.animeshvarma.graeae.overlay.OverlaySettingsStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private data class ScreenGeometry(
    val widthPx: Float,
    val heightPx: Float,
    val edgeInsetX: Float,
    val edgeInsetY: Float,
    val cornerOffsetPx: Float,
    val contentOriginX: Float,
    val contentOriginY: Float
)

class GraeaeViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application
    private val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(
        GraeaeUiState(
            trackingModel = loadTrackingModel(),
            calibrationPreset = loadCalibrationPreset()
        )
    )
    val uiState: StateFlow<GraeaeUiState> = _uiState.asStateFlow()

    private val _calibrationProgress = MutableStateFlow(0f)
    val calibrationProgress: StateFlow<Float> = _calibrationProgress.asStateFlow()

    private val _overlaySettings = MutableStateFlow(OverlaySettings.DEFAULTS.normalize())
    val overlaySettings: StateFlow<OverlaySettings> = _overlaySettings.asStateFlow()

    private val _overlayState = MutableStateFlow(OverlayRuntimeState())
    val overlayState: StateFlow<OverlayRuntimeState> = _overlayState.asStateFlow()

    private var service: GazeOverlayService? = null
    private var collectingJobs: Job? = null
    private var pendingGeometry: ScreenGeometry? = null
    private var pendingOverlayEnable: Boolean? = null
    private val pendingActions = ArrayDeque<(GazeOverlayService) -> Unit>()
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = (binder as? GazeOverlayService.LocalBinder)?.service() ?: return
            service = s
            bound = true
            collectingJobs?.cancel()
            collectingJobs = viewModelScope.launch {
                launch {
                    s.state.collect { state -> apply(state) }
                }
                launch {
                    s.calibrationProgress.collect { progress -> _calibrationProgress.value = progress }
                }
                launch {
                    s.overlayState.collect { state -> _overlayState.value = state }
                }
            }
            s.setCalibrationPreset(_uiState.value.calibrationPreset)
            pendingGeometry?.let { g ->
                s.setScreenGeometry(
                    g.widthPx, g.heightPx, g.edgeInsetX, g.edgeInsetY, g.cornerOffsetPx,
                    g.contentOriginX, g.contentOriginY
                )
            }
            pendingOverlayEnable?.let { enable ->
                s.setOverlayEnabled(enable)
                pendingOverlayEnable = null
            }
            while (pendingActions.isNotEmpty()) pendingActions.removeFirst().invoke(s)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            collectingJobs?.cancel()
            collectingJobs = null
            service = null
            bound = false
        }
    }

    init {
        OverlaySettingsStore.ensureInit(app)
        _overlaySettings.value = OverlaySettingsStore.current()
        viewModelScope.launch {
            OverlaySettingsStore.settings.collect { settings -> _overlaySettings.value = settings }
        }
        bindService()
    }

    private fun bindService() {
        if (bound) return
        val intent = android.content.Intent(app, GazeOverlayService::class.java)
        app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    fun setScreenDimensions(
        width: Float,
        height: Float,
        edgeInsetX: Float = -1f,
        edgeInsetY: Float = -1f,
        cornerOffsetPx: Float = -1f,
        contentOriginX: Float = 0f,
        contentOriginY: Float = 0f
    ) {
        val geometry = ScreenGeometry(
            width, height, edgeInsetX, edgeInsetY, cornerOffsetPx, contentOriginX, contentOriginY
        )
        pendingGeometry = geometry
        service?.setScreenGeometry(
            geometry.widthPx, geometry.heightPx, geometry.edgeInsetX, geometry.edgeInsetY,
            geometry.cornerOffsetPx, geometry.contentOriginX, geometry.contentOriginY
        )
    }

    private fun loadTrackingModel(): TrackingModel {
        val saved = prefs.getString(KEY_TRACKING_MODEL, null)
        return TrackingModel.entries.firstOrNull { it.name == saved } ?: TrackingModel.IRIS_LANDMARKS
    }

    private fun loadCalibrationPreset(): CalibrationPreset {
        val saved = prefs.getString(KEY_CALIBRATION_PRESET, null)
        return CalibrationPreset.entries.firstOrNull { it.name == saved } ?: CalibrationPreset.DEFAULT
    }

    fun setCalibrationPreset(preset: CalibrationPreset) {
        if (_uiState.value.calibrationPreset == preset) return
        prefs.edit().putString(KEY_CALIBRATION_PRESET, preset.name).apply()
        _calibrationProgress.value = 0f
        _uiState.value = _uiState.value.copy(
            status = dev.animeshvarma.graeae.model.TrackingStatus.IDLE,
            gazeX = null,
            gazeY = null,
            logMessage = "${preset.label} calibration (${preset.pointCount} points) selected — ready to calibrate.",
            calibrationError = null,
            calibrationHint = null,
            calibrationPreset = preset
        )
        val s = service
        if (s != null) s.setCalibrationPreset(preset) else pendingActions.addLast { it.setCalibrationPreset(preset) }
    }

    fun setTrackingModel(model: TrackingModel) {
        if (_uiState.value.trackingModel == model) return
        prefs.edit().putString(KEY_TRACKING_MODEL, model.name).apply()
        service?.stopTracking()
        _calibrationProgress.value = 0f
        _uiState.value = _uiState.value.copy(
            status = dev.animeshvarma.graeae.model.TrackingStatus.IDLE,
            gazeX = null,
            gazeY = null,
            logMessage = "${model.label} selected — ready to calibrate.",
            calibrationError = null,
            calibrationHint = null,
            trackingModel = model
        )
    }

    fun startCalibration() {
        val model = _uiState.value.trackingModel
        ContextCompat.startForegroundService(app, GazeOverlayService.startIntent(app, model))
    }

    fun retryCalibration() {
        val s = service
        if (s != null) s.retryCalibration() else pendingActions.addLast { it.retryCalibration() }
    }

    fun recalibrate() {
        val s = service
        if (s != null) s.recalibrate() else pendingActions.addLast { it.recalibrate() }
    }

    fun stopTracking() {
        val s = service
        if (s != null) s.stopTracking() else runCatching {
            app.startService(GazeOverlayService.stopIntent(app))
        }
    }

    fun onTap(screenX: Float, screenY: Float) {
        val s = service
        if (s != null) s.onTap(screenX, screenY) else pendingActions.addLast { it.onTap(screenX, screenY) }
    }

    fun updateOverlaySettings(settings: OverlaySettings) {
        OverlaySettingsStore.set(app, settings)
    }

    fun setOverlayEnabled(enabled: Boolean) {
        OverlaySettingsStore.update(app) { it.copy(enabled = enabled) }
        val s = service
        if (s == null) {
            pendingOverlayEnable = enabled
            return
        }
        s.setOverlayEnabled(enabled)
    }

    fun startBlurOverlay(resultCode: Int, data: android.content.Intent?) {
        OverlaySettingsStore.update(app) { it.copy(enabled = true) }
        val s = service
        if (s == null) {
            pendingActions.addLast { it.startBlurOverlay(resultCode, data) }
        } else {
            s.startBlurOverlay(resultCode, data)
        }
    }

    fun refreshOverlayState() {
        val s = service
        if (s != null) {
            // Re-evaluate permission: re-enabling an enabled overlay ensures
            // the overlay permission state is fresh after returning from settings.
            if (_overlayState.value.enabled) s.setOverlayEnabled(true)
        }
    }

    private fun apply(state: GazeState) {
        val overlay = _uiState.value
        _uiState.value = GraeaeUiState(
            status = state.status,
            calibrationStep = state.calibrationStep,
            gazeX = state.pointerX,
            gazeY = state.pointerY,
            pointerConfidence = state.pointerConfidence,
            pointerPredicted = state.pointerPredicted,
            logMessage = state.message,
            calibrationError = state.calibrationError,
            calibrationHint = state.calibrationHint,
            trackingModel = overlay.trackingModel,
            calibrationPreset = overlay.calibrationPreset
        )
        _calibrationProgress.value = state.progress
    }

    override fun onCleared() {
        collectingJobs?.cancel()
        if (bound) {
            runCatching { app.unbindService(connection) }
            bound = false
        }
        super.onCleared()
    }

    private companion object {
        const val PREFS_NAME = "graeae_prefs"
        const val KEY_TRACKING_MODEL = "tracking_model"
        const val KEY_CALIBRATION_PRESET = "calibration_preset"
    }
}
