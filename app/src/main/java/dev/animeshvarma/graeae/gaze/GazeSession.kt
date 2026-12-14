package dev.animeshvarma.graeae.gaze

import dev.animeshvarma.graeae.model.CalibrationStep
import dev.animeshvarma.graeae.model.TrackingStatus

/** Everything the UI needs after a calibration or tracking update. */
data class GazeState(
    val status: TrackingStatus = TrackingStatus.IDLE,
    val calibrationStep: CalibrationStep = CalibrationStep.TOP_LEFT,
    val progress: Float = 0f,
    val pointerX: Float? = null,
    val pointerY: Float? = null,
    val message: String = "Ready to calibrate.",
    val calibrationError: String? = null
)

/**
 * Pure tracking state machine: calibration collection (5 points), affine
 * solve, mapping, One Euro filtering and validity/dropout gating. No Android
 * dependencies, so every transition is unit-testable.
 *
 * Timestamps are milliseconds on any monotonic clock (the ViewModel passes
 * `SystemClock.uptimeMillis()`).
 */
class GazeSession(
    screenWidthPx: Float = 1080f,
    screenHeightPx: Float = 2400f,
    private val discardPerPoint: Int = 10,
    private val capturePerPoint: Int = 30,
    private val holdMs: Long = 300L,
    private val staleMs: Long = 500L,
    private val eyesClosedHoldMs: Long = 500L
) {
    var screenWidthPx: Float = screenWidthPx
    var screenHeightPx: Float = screenHeightPx

    private val filter = OneEuroFilter()
    private val calibrationPoints = mutableListOf<CalibrationPoint>()
    private var calibration: GazeCalibration? = null

    private var discarded = 0
    private var captured = 0
    private var sumGx = 0f
    private var sumGy = 0f
    private var lastValidMs = 0L
    private var lastSampleMs = 0L

    var state: GazeState = GazeState()
        private set

    fun setScreenSize(widthPx: Float, heightPx: Float) {
        if (widthPx > 0f && heightPx > 0f) {
            screenWidthPx = widthPx
            screenHeightPx = heightPx
        }
    }

    fun start(): GazeState {
        calibrationPoints.clear()
        calibration = null
        filter.reset()
        resetPointCounters()
        lastValidMs = 0L
        lastSampleMs = 0L
        state = GazeState(
            status = TrackingStatus.CALIBRATING,
            calibrationStep = CalibrationStep.TOP_LEFT,
            progress = 0f,
            message = "Look at the dot and hold your gaze."
        )
        return state
    }

    fun stop(): GazeState {
        calibration = null
        calibrationPoints.clear()
        resetPointCounters()
        state = GazeState()
        return state
    }

    fun fail(message: String): GazeState {
        state = GazeState(status = TrackingStatus.ERROR, message = message)
        return state
    }

    /** Called with one analysed frame, or null when no face was found. */
    fun onSample(sample: GazeSample?, nowMs: Long): GazeState {
        lastSampleMs = nowMs
        return when (state.status) {
            TrackingStatus.CALIBRATING -> onCalibrationSample(sample, nowMs)
            TrackingStatus.TRACKING, TrackingStatus.FACE_LOST -> onTrackingSample(sample, nowMs)
            else -> state
        }
    }

    /** Called periodically while tracking so face-loss/stale holds expire without a new frame. */
    fun onTick(nowMs: Long): GazeState {
        if (state.status == TrackingStatus.TRACKING) {
            val gap = nowMs - lastValidMs
            if (gap > holdMs) {
                val message = if (gap > staleMs) {
                    "Tracking paused — no camera frames."
                } else {
                    "Face not found — hold the phone at arm's length in even light."
                }
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    message = message
                )
            }
        }
        return state
    }

    private fun onCalibrationSample(sample: GazeSample?, nowMs: Long): GazeState {
        if (sample == null || !sample.eyesOpen) return state

        if (discarded < discardPerPoint) {
            discarded++
            return state
        }
        sumGx += sample.gx
        sumGy += sample.gy
        captured++
        val progress = captured.toFloat() / capturePerPoint.toFloat()
        state = state.copy(progress = progress.coerceIn(0f, 1f))
        if (captured < capturePerPoint) return state

        val avgGx = sumGx / captured
        val avgGy = sumGy / captured
        val step = state.calibrationStep
        val target = targetFor(step)
        if (target != null) {
            calibrationPoints += CalibrationPoint(avgGx, avgGy, target.first, target.second)
        }
        val next = nextStep(step)
        resetPointCounters()

        if (next == CalibrationStep.DONE) {
            return finishCalibration(nowMs)
        }
        state = state.copy(
            calibrationStep = next,
            progress = 0f,
            message = "Look at the dot and hold your gaze."
        )
        return state
    }

    private fun finishCalibration(nowMs: Long): GazeState {
        val result = GazeCalibrator.solve(calibrationPoints, screenWidthPx, screenHeightPx)
        return when (result) {
            is CalibrationResult.Success -> {
                calibration = result.calibration
                filter.reset()
                lastValidMs = nowMs
                state = GazeState(
                    status = TrackingStatus.TRACKING,
                    calibrationStep = CalibrationStep.DONE,
                    progress = 0f,
                    message = "Tracking active."
                )
                state
            }
            is CalibrationResult.Failure -> {
                calibration = null
                calibrationPoints.clear()
                state = GazeState(
                    status = TrackingStatus.CALIBRATING,
                    calibrationStep = CalibrationStep.TOP_LEFT,
                    progress = 0f,
                    message = "Calibration looks off: ${result.reason}.",
                    calibrationError = result.reason
                )
                state
            }
        }
    }

    private fun onTrackingSample(sample: GazeSample?, nowMs: Long): GazeState {
        val cal = calibration ?: return state

        if (sample == null) {
            if (nowMs - lastValidMs > holdMs) {
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    message = "Face not found — hold the phone at arm's length in even light."
                )
            }
            return state
        }

        if (!sample.eyesOpen) {
            if (nowMs - lastValidMs > eyesClosedHoldMs) {
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    message = "Eyes not visible — look at the screen."
                )
            }
            return state
        }

        val (rawX, rawY) = cal.map(sample.gx, sample.gy)
        val clampedX = rawX.coerceIn(0f, screenWidthPx)
        val clampedY = rawY.coerceIn(0f, screenHeightPx)
        val (filteredX, filteredY) = filter.filter(clampedX, clampedY, nowMs)
        lastValidMs = nowMs
        state = state.copy(
            status = TrackingStatus.TRACKING,
            pointerX = filteredX.coerceIn(0f, screenWidthPx),
            pointerY = filteredY.coerceIn(0f, screenHeightPx),
            message = "Tracking active."
        )
        return state
    }

    private fun resetPointCounters() {
        discarded = 0
        captured = 0
        sumGx = 0f
        sumGy = 0f
    }

    private fun targetFor(step: CalibrationStep): Pair<Float, Float>? = when (step) {
        CalibrationStep.TOP_LEFT -> 0.1f * screenWidthPx to 0.1f * screenHeightPx
        CalibrationStep.TOP_RIGHT -> 0.9f * screenWidthPx to 0.1f * screenHeightPx
        CalibrationStep.BOTTOM_RIGHT -> 0.9f * screenWidthPx to 0.9f * screenHeightPx
        CalibrationStep.BOTTOM_LEFT -> 0.1f * screenWidthPx to 0.9f * screenHeightPx
        CalibrationStep.CENTER -> 0.5f * screenWidthPx to 0.5f * screenHeightPx
        CalibrationStep.DONE -> null
    }

    private fun nextStep(step: CalibrationStep): CalibrationStep = when (step) {
        CalibrationStep.TOP_LEFT -> CalibrationStep.TOP_RIGHT
        CalibrationStep.TOP_RIGHT -> CalibrationStep.BOTTOM_RIGHT
        CalibrationStep.BOTTOM_RIGHT -> CalibrationStep.BOTTOM_LEFT
        CalibrationStep.BOTTOM_LEFT -> CalibrationStep.CENTER
        CalibrationStep.CENTER -> CalibrationStep.DONE
        CalibrationStep.DONE -> CalibrationStep.DONE
    }
}
