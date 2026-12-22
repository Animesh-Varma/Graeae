package dev.animeshvarma.graeae

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.animeshvarma.graeae.gaze.GazeSample
import dev.animeshvarma.graeae.gaze.GazeSession
import dev.animeshvarma.graeae.gaze.GazeState
import dev.animeshvarma.graeae.model.GraeaeUiState
import dev.animeshvarma.graeae.model.TrackingModel
import dev.animeshvarma.graeae.model.TrackingStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class GraeaeViewModel(application: Application) : AndroidViewModel(application) {

    private val session = GazeSession()
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Monotonic clock shared with the session; overridable in tests. */
    internal var clock: () -> Long = { SystemClock.uptimeMillis() }

    private val _uiState = MutableStateFlow(
        GraeaeUiState(trackingModel = loadTrackingModel())
    )
    val uiState: StateFlow<GraeaeUiState> = _uiState.asStateFlow()

    private val _calibrationProgress = MutableStateFlow(0f)
    val calibrationProgress: StateFlow<Float> = _calibrationProgress.asStateFlow()

    private var ticker: Job? = null

    fun setScreenDimensions(
        width: Float,
        height: Float,
        edgeInsetX: Float = -1f,
        edgeInsetY: Float = -1f,
        cornerOffsetPx: Float = -1f
    ) {
        if (session.setScreenSize(width, height, edgeInsetX, edgeInsetY, cornerOffsetPx)) {
            // The calibration was fitted for the old geometry.
            stopTicker()
            apply(session.state)
        }
    }

    private fun loadTrackingModel(): TrackingModel {
        val saved = prefs.getString(KEY_TRACKING_MODEL, null)
        return TrackingModel.entries.firstOrNull { it.name == saved } ?: TrackingModel.IRIS_LANDMARKS
    }

    fun setTrackingModel(model: TrackingModel) {
        if (_uiState.value.trackingModel == model) return
        prefs.edit().putString(KEY_TRACKING_MODEL, model.name).apply()
        stopTicker()
        val stopped = session.stop()
        apply(stopped)
        _uiState.value = _uiState.value.copy(
            trackingModel = model,
            logMessage = "${model.label} selected — ready to calibrate."
        )
    }

    fun startCalibration() {
        apply(session.start())
        startTicker()
    }

    fun retryCalibration() {
        apply(session.retryCalibration())
        startTicker()
    }

    fun recalibrate() {
        apply(session.recalibrate())
        startTicker()
    }

    fun stopTracking() {
        stopTicker()
        apply(session.stop())
    }

    fun onCameraReady() {
        apply(session.onCameraReady())
    }

    fun onGazeSample(sample: GazeSample?) {
        apply(session.onSample(sample, clock()))
    }

    fun onTap(screenX: Float, screenY: Float) {
        apply(session.onTap(screenX, screenY, clock()))
    }

    fun onEngineError(message: String) {
        stopTicker()
        apply(session.fail(message))
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                delay(TICK_MS)
                val status = _uiState.value.status
                if (status == TrackingStatus.CALIBRATING ||
                    status == TrackingStatus.TRACKING ||
                    status == TrackingStatus.FACE_LOST
                ) {
                    apply(session.onTick(clock()))
                }
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    private fun apply(state: GazeState) {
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
            trackingModel = _uiState.value.trackingModel
        )
        _calibrationProgress.value = state.progress
    }

    override fun onCleared() {
        stopTicker()
        super.onCleared()
    }

    private companion object {
        // Display-rate ticker for glide/coast between MediaPipe samples.
        const val TICK_MS = 16L
        const val PREFS_NAME = "graeae_prefs"
        const val KEY_TRACKING_MODEL = "tracking_model"
    }
}
