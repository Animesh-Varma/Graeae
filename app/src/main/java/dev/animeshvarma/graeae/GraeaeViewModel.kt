package dev.animeshvarma.graeae

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.animeshvarma.graeae.gaze.GazeSample
import dev.animeshvarma.graeae.gaze.GazeSession
import dev.animeshvarma.graeae.gaze.GazeState
import dev.animeshvarma.graeae.model.GraeaeUiState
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

    /** Monotonic clock shared with the session; overridable in tests. */
    internal var clock: () -> Long = { SystemClock.uptimeMillis() }

    private val _uiState = MutableStateFlow(GraeaeUiState())
    val uiState: StateFlow<GraeaeUiState> = _uiState.asStateFlow()

    private val _calibrationProgress = MutableStateFlow(0f)
    val calibrationProgress: StateFlow<Float> = _calibrationProgress.asStateFlow()

    private var ticker: Job? = null

    fun onPermissionResult(isGranted: Boolean) {
        _uiState.update { it.copy(isCameraPermissionGranted = isGranted) }
    }

    fun setScreenDimensions(width: Float, height: Float) {
        session.setScreenSize(width, height)
    }

    fun startCalibration() {
        apply(session.start())
        startTicker()
    }

    fun stopTracking() {
        stopTicker()
        apply(session.stop())
    }

    fun onGazeSample(sample: GazeSample?) {
        apply(session.onSample(sample, clock()))
    }

    fun onEngineError(message: String) {
        stopTicker()
        apply(session.fail(message))
    }

    fun retry() {
        if (_uiState.value.isCameraPermissionGranted) startCalibration()
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                delay(TICK_MS)
                val status = _uiState.value.status
                if (status == TrackingStatus.TRACKING || status == TrackingStatus.FACE_LOST) {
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
            isCameraPermissionGranted = _uiState.value.isCameraPermissionGranted,
            logMessage = state.message,
            calibrationError = state.calibrationError
        )
        _calibrationProgress.value = state.progress
    }

    override fun onCleared() {
        stopTicker()
        super.onCleared()
    }

    private companion object {
        const val TICK_MS = 100L
    }
}
