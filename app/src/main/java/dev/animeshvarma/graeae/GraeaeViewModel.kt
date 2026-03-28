package dev.animeshvarma.graeae

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import dev.animeshvarma.graeae.model.CalibrationStep
import dev.animeshvarma.graeae.model.GraeaeUiState
import dev.animeshvarma.graeae.model.TrackingStatus
import dev.animeshvarma.graeae.util.SmoothingFilter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

class GraeaeViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(GraeaeUiState())
    val uiState: StateFlow<GraeaeUiState> = _uiState.asStateFlow()

    private val _calibrationProgress = MutableStateFlow(0f)
    val calibrationProgress: StateFlow<Float> = _calibrationProgress.asStateFlow()

    // High smoothing for neural blendshapes
    private val smoothingFilter = SmoothingFilter(alpha = 0.12f)
    private var screenWidth = 1080f
    private var screenHeight = 2400f

    // Explicit Corner Vectors
    private var tlX = 0f; private var tlY = 0f
    private var trX = 0f; private var trY = 0f
    private var brX = 0f; private var brY = 0f
    private var blX = 0f; private var blY = 0f

    private val framesToDiscard = 10
    private val framesToCapture = 30
    private var frameCounter = 0
    private var sumGazeX = 0f
    private var sumGazeY = 0f

    fun onPermissionResult(isGranted: Boolean) {
        _uiState.update { it.copy(isCameraPermissionGranted = isGranted) }
    }

    fun setScreenDimensions(width: Float, height: Float) {
        screenWidth = width
        screenHeight = height
    }

    fun initializeModel() {
        frameCounter = 0; sumGazeX = 0f; sumGazeY = 0f; _calibrationProgress.value = 0f
        _uiState.update {
            it.copy(
                status = TrackingStatus.CALIBRATING,
                calibrationStep = CalibrationStep.TOP_LEFT,
                logMessage = "Initiating Neural Blendshapes. Look at the dot."
            )
        }
    }

    fun stopTracking() {
        _uiState.update { it.copy(status = TrackingStatus.IDLE, gazeX = -100f, gazeY = -100f) }
    }

    fun processMLCoordinates(gazeX: Float, gazeY: Float) {
        if (_uiState.value.status == TrackingStatus.CALIBRATING) {
            handleAutoCalibration(gazeX, gazeY)
            return
        }

        if (_uiState.value.status != TrackingStatus.TRACKING) return

        // 1. Calculate Average Bounds from Calibration
        val leftBoundX = (tlX + blX) / 2f
        val rightBoundX = (trX + brX) / 2f
        val topBoundY = (tlY + trY) / 2f
        val bottomBoundY = (blY + brY) / 2f

        val rangeX = rightBoundX - leftBoundX
        val rangeY = bottomBoundY - topBoundY

        // Failsafe against bad calibration/division by zero
        if (abs(rangeX) < 0.01f || abs(rangeY) < 0.01f) {
            Log.e("GraeaeMath", "Bad calibration: range too small")
            return
        }

        // 2. Normalize Neural Gaze (0.0 to 1.0)
        val normalizedX = (gazeX - leftBoundX) / rangeX
        val normalizedY = (gazeY - topBoundY) / rangeY

        // 3. Apply a reach multiplier (1.2x) so you don't have to strain your eyes to hit the absolute screen edge
        val reachMultiplier = 1.2f
        val centeredNormX = (normalizedX - 0.5f) * reachMultiplier + 0.5f
        val centeredNormY = (normalizedY - 0.5f) * reachMultiplier + 0.5f

        val targetX = centeredNormX * screenWidth
        val targetY = centeredNormY * screenHeight

        // 4. Clamp & Smooth
        val clampedX = targetX.coerceIn(0f, screenWidth)
        val clampedY = targetY.coerceIn(0f, screenHeight)

        val (smoothX, smoothY) = smoothingFilter.filter(clampedX, clampedY)
        _uiState.update { it.copy(gazeX = smoothX, gazeY = smoothY) }
    }

    private fun handleAutoCalibration(gazeX: Float, gazeY: Float) {
        frameCounter++
        if (frameCounter <= framesToDiscard) return

        val captureIndex = frameCounter - framesToDiscard
        sumGazeX += gazeX
        sumGazeY += gazeY
        _calibrationProgress.value = captureIndex.toFloat() / framesToCapture.toFloat()

        if (captureIndex >= framesToCapture) {
            val avgX = sumGazeX / framesToCapture
            val avgY = sumGazeY / framesToCapture

            when (_uiState.value.calibrationStep) {
                CalibrationStep.TOP_LEFT -> { tlX = avgX; tlY = avgY }
                CalibrationStep.TOP_RIGHT -> { trX = avgX; trY = avgY }
                CalibrationStep.BOTTOM_RIGHT -> { brX = avgX; brY = avgY }
                CalibrationStep.BOTTOM_LEFT -> { blX = avgX; blY = avgY }
                else -> {}
            }
            advanceCalibrationStep()
        }
    }

    private fun advanceCalibrationStep() {
        val nextStep = when (_uiState.value.calibrationStep) {
            CalibrationStep.TOP_LEFT -> CalibrationStep.TOP_RIGHT
            CalibrationStep.TOP_RIGHT -> CalibrationStep.BOTTOM_RIGHT
            CalibrationStep.BOTTOM_RIGHT -> CalibrationStep.BOTTOM_LEFT
            CalibrationStep.BOTTOM_LEFT -> CalibrationStep.CENTER
            CalibrationStep.CENTER -> CalibrationStep.DONE
            CalibrationStep.DONE -> CalibrationStep.DONE
        }

        frameCounter = 0; sumGazeX = 0f; sumGazeY = 0f; _calibrationProgress.value = 0f

        if (nextStep == CalibrationStep.DONE) {
            _uiState.update {
                it.copy(status = TrackingStatus.TRACKING, calibrationStep = CalibrationStep.DONE, logMessage = "Blendshapes Locked. Active.")
            }
            smoothingFilter.reset()
        } else {
            _uiState.update { it.copy(calibrationStep = nextStep) }
        }
    }
}
