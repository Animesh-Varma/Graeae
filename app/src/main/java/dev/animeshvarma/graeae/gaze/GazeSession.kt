package dev.animeshvarma.graeae.gaze

import android.util.Log
import java.util.Locale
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
    val calibrationError: String? = null,
    val calibrationHint: String? = null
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
    private val discardPerPoint: Int = 8,
    private val capturePerPoint: Int = 30,
    private val maxCaptureSpread: Float = 0.03f,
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
    private val capturedGx = ArrayList<Float>(64)
    private val capturedGy = ArrayList<Float>(64)
    private val reacquireX = ArrayList<Float>(8)
    private val reacquireY = ArrayList<Float>(8)
    private val recentGx = ArrayDeque<Float>(3)
    private val recentGy = ArrayDeque<Float>(3)
    private var holdHintActive = false
    private var lastValidMs = 0L
    private var lastCalibrationValidMs = -1L

    var state: GazeState = GazeState()
        private set

    /**
     * Updates the screen size. Returns true when it changed mid-session; the
     * calibration was fitted for the old size, so the session resets to idle.
     */
    fun setScreenSize(widthPx: Float, heightPx: Float): Boolean {
        if (widthPx <= 0f || heightPx <= 0f) return false
        if (widthPx == screenWidthPx && heightPx == screenHeightPx) return false
        screenWidthPx = widthPx
        screenHeightPx = heightPx
        val wasActive = state.status != TrackingStatus.IDLE && state.status != TrackingStatus.ERROR
        if (wasActive) {
            calibration = null
            calibrationPoints.clear()
            resetReacquisition()
            resetPointCounters()
            holdHintActive = false
            state = GazeState(message = "Screen changed — calibrate again.")
        }
        return wasActive
    }

    /** Begins a session: the camera is starting, nothing is asked of the user yet. */
    fun start(): GazeState {
        calibrationPoints.clear()
        calibration = null
        filter.reset()
        resetReacquisition()
        resetPointCounters()
        holdHintActive = false
        lastValidMs = 0L
        lastCalibrationValidMs = -1L
        state = GazeState(
            status = TrackingStatus.INITIALIZING,
            calibrationStep = CalibrationStep.TOP_LEFT,
            progress = 0f,
            message = "Starting camera…"
        )
        return state
    }

    /** Called by the engine once the camera is bound and frames are flowing. */
    fun onCameraReady(): GazeState {
        if (state.status != TrackingStatus.INITIALIZING) return state
        state = state.copy(
            status = TrackingStatus.CALIBRATING,
            calibrationStep = CalibrationStep.TOP_LEFT,
            progress = 0f,
            message = "Keep your head still and hold the phone steady — move only your eyes to the dot."
        )
        return state
    }

    fun stop(): GazeState {
        calibration = null
        calibrationPoints.clear()
        filter.reset()
        resetReacquisition()
        resetPointCounters()
        holdHintActive = false
        state = GazeState()
        return state
    }

    /**
     * Clears a failed calibration and starts the points again. Samples are
     * ignored while [GazeState.calibrationError] is set, so the reason stays
     * visible until the user asks for another attempt.
     */
    fun retryCalibration(): GazeState {
        if (state.status != TrackingStatus.CALIBRATING || state.calibrationError == null) return state
        calibration = null
        calibrationPoints.clear()
        resetPointCounters()
        holdHintActive = false
        lastCalibrationValidMs = -1L
        state = GazeState(
            status = TrackingStatus.CALIBRATING,
            calibrationStep = CalibrationStep.TOP_LEFT,
            progress = 0f,
            message = "Keep your head still and hold the phone steady — move only your eyes to the dot."
        )
        return state
    }

    /**
     * Re-runs the five-point calibration while the camera is already streaming.
     * Used from the tracking screen to remove accumulated drift without
     * stopping/restarting the engine.
     */
    fun recalibrate(): GazeState {
        if (state.status != TrackingStatus.TRACKING && state.status != TrackingStatus.FACE_LOST) return state
        calibration = null
        calibrationPoints.clear()
        filter.reset()
        resetReacquisition()
        resetPointCounters()
        holdHintActive = false
        lastValidMs = 0L
        lastCalibrationValidMs = -1L
        state = GazeState(
            status = TrackingStatus.CALIBRATING,
            calibrationStep = CalibrationStep.TOP_LEFT,
            progress = 0f,
            message = "Recalibrating — keep your head still and move only your eyes to the dot."
        )
        return state
    }

    fun fail(message: String): GazeState {
        state = GazeState(status = TrackingStatus.ERROR, message = message)
        return state
    }

    /** Called with one analysed frame, or null when no face was found. */
    fun onSample(sample: GazeSample?, nowMs: Long): GazeState {
        return when (state.status) {
            TrackingStatus.CALIBRATING -> onCalibrationSample(sample, nowMs)
            TrackingStatus.TRACKING, TrackingStatus.FACE_LOST -> onTrackingSample(sample, nowMs)
            else -> state
        }
    }

    /** Called periodically while tracking so face-loss/stale holds expire without a new frame. */
    fun onTick(nowMs: Long): GazeState {
        val gap = nowMs - lastValidMs
        when (state.status) {
            TrackingStatus.CALIBRATING -> {
                if (lastCalibrationValidMs < 0L) lastCalibrationValidMs = nowMs
                if (nowMs - lastCalibrationValidMs >= HINT_MS && state.calibrationHint == null && !holdHintActive) {
                    state = state.copy(calibrationHint = NO_FACE_HINT)
                }
            }
            TrackingStatus.TRACKING -> if (gap > holdMs) {
                resetReacquisition()
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    message = FACE_LOST_MESSAGE
                )
            }
            TrackingStatus.FACE_LOST -> if (gap > staleMs && !state.message.contains("no camera frames")) {
                state = state.copy(message = "Tracking paused — no camera frames.")
            }
            else -> Unit
        }
        return state
    }

    private fun onCalibrationSample(sample: GazeSample?, nowMs: Long): GazeState {
        if (sample == null || !sample.eyesOpen) {
            if (lastCalibrationValidMs < 0L) lastCalibrationValidMs = nowMs
            if (nowMs - lastCalibrationValidMs >= HINT_MS) {
                val hint = if (sample == null) {
                    NO_FACE_HINT
                } else {
                    "Eyes closed — look at the dot."
                }
                if (state.calibrationHint != hint) state = state.copy(calibrationHint = hint)
            }
            return state
        }
        if (state.calibrationError != null) return state
        lastCalibrationValidMs = nowMs
        if (state.calibrationHint != null && !holdHintActive) state = state.copy(calibrationHint = null)

        if (discarded < discardPerPoint) {
            discarded++
            return state
        }
        capturedGx += sample.gx
        capturedGy += sample.gy
        captured++
        val progress = captured.toFloat() / capturePerPoint.toFloat()
        state = state.copy(progress = progress.coerceIn(0f, 1f))
        if (captured < capturePerPoint) return state

        val step = state.calibrationStep
        val (avgGx, spreadGx) = trimmedMean(capturedGx)
        val (avgGy, spreadGy) = trimmedMean(capturedGy)
        val sampleCount = capturedGx.size
        val pointLog = String.format(
            Locale.US,
            "Calibration point %s: gx=%.4f gy=%.4f samples=%d spreadGx=%.4f spreadGy=%.4f",
            step.name, avgGx, avgGy, sampleCount, spreadGx, spreadGy
        )
        if (spreadGx > maxCaptureSpread || spreadGy > maxCaptureSpread) {
            // The gaze moved within the capture window; take this point again
            // instead of fitting a corrupted sample.
            Log.i("GraeaeML", "$pointLog -> unstable, recapturing")
            resetPointCounters()
            holdHintActive = true
            state = state.copy(
                progress = 0f,
                calibrationHint = HOLD_HINT
            )
            return state
        }
        Log.i("GraeaeML", pointLog)
        holdHintActive = false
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
            message = "Keep your head still and hold the phone steady — move only your eyes to the dot.",
            calibrationError = null,
            calibrationHint = null
        )
        return state
    }


    private fun finishCalibration(nowMs: Long): GazeState {
        val result = GazeCalibrator.solve(calibrationPoints, screenWidthPx, screenHeightPx)
        val pointsLog = calibrationPoints.joinToString(prefix = "[", postfix = "]") {
            String.format(Locale.US, "(gx=%.4f,gy=%.4f->x=%.0f,y=%.0f)", it.gx, it.gy, it.screenX, it.screenY)
        }
        return when (result) {
            is CalibrationResult.Success -> {
                calibration = result.calibration
                filter.reset()
                lastValidMs = nowMs
                Log.i("GraeaeML", "Calibration ok: ${result.calibration.diagnostics}; points=$pointsLog")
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
                Log.w(
                    "GraeaeML",
                    "Calibration failed: ${result.reason}; ${result.diagnostics}; points=$pointsLog"
                )
                state = GazeState(
                    status = TrackingStatus.CALIBRATING,
                    calibrationStep = CalibrationStep.TOP_LEFT,
                    progress = 0f,
                    message = "Calibration looks off: ${result.reason}. Tap Retry calibration.",
                    calibrationError = result.reason
                )
                state
            }
        }
    }

    private fun onTrackingSample(sample: GazeSample?, nowMs: Long): GazeState {
        val cal = calibration ?: return state

        if (sample == null) {
            if (state.status == TrackingStatus.FACE_LOST) {
                reacquireX.clear()
                reacquireY.clear()
                recentGx.clear()
                recentGy.clear()
                return state
            }
            if (nowMs - lastValidMs > holdMs) {
                resetReacquisition()
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    message = FACE_LOST_MESSAGE
                )
            }
            return state
        }

        if (!sample.eyesOpen) {
            if (state.status == TrackingStatus.FACE_LOST) {
                reacquireX.clear()
                reacquireY.clear()
                recentGx.clear()
                recentGy.clear()
            }
            if (nowMs - lastValidMs > eyesClosedHoldMs) {
                if (state.status != TrackingStatus.FACE_LOST) resetReacquisition()
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    message = "Eyes not visible — look at the screen."
                )
            }
            return state
        }

        if (state.status == TrackingStatus.FACE_LOST) {
            // Reacquisition tests raw samples so an old median window cannot
            // mask a wild burst or a genuine return to a different point.
            val (rawX, rawY) = cal.map(sample.gx, sample.gy)
            val clampedX = rawX.coerceIn(0f, screenWidthPx)
            val clampedY = rawY.coerceIn(0f, screenHeightPx)
            // Reacquire deliberately: the first frames after the face returns can
            // carry stale/wild landmarks. Keep the pointer hidden until several
            // consecutive stable samples agree, then restart the filter there.
            lastValidMs = nowMs
            reacquireX += clampedX
            reacquireY += clampedY
            if (reacquireX.size < REACQUIRE_SAMPLES) {
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    message = REACQUIRING_MESSAGE
                )
                return state
            }
            // Strict full-window range here: an outlier frame must block
            // reacquisition, unlike calibration where trimming helps steady-capture.
            val avgX = reacquireX.sumOf { it.toDouble() }.toFloat() / reacquireX.size
            val avgY = reacquireY.sumOf { it.toDouble() }.toFloat() / reacquireY.size
            val spreadX = (reacquireX.maxOrNull() ?: 0f) - (reacquireX.minOrNull() ?: 0f)
            val spreadY = (reacquireY.maxOrNull() ?: 0f) - (reacquireY.minOrNull() ?: 0f)
            if (spreadX <= screenWidthPx * REACQUIRE_MAX_SPREAD_FRACTION &&
                spreadY <= screenHeightPx * REACQUIRE_MAX_SPREAD_FRACTION
            ) {
                resetReacquisition()
                filter.reset()
                val (filteredX, filteredY) = filter.filter(avgX, avgY, nowMs)
                Log.i("GraeaeML", "Gaze reacquired at (${avgX.toInt()}, ${avgY.toInt()})")
                state = state.copy(
                    status = TrackingStatus.TRACKING,
                    pointerX = filteredX.coerceIn(0f, screenWidthPx),
                    pointerY = filteredY.coerceIn(0f, screenHeightPx),
                    message = "Tracking active."
                )
            } else {
                // Still jumping: drop the window and wait for another stable run.
                resetReacquisition()
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    message = REACQUIRING_MESSAGE
                )
            }
            return state
        }

        // Median-of-3 on raw features strips single-frame landmark spikes
        // before the piecewise map can amplify them at the screen edges.
        recentGx.addLast(sample.gx)
        recentGy.addLast(sample.gy)
        while (recentGx.size > 3) recentGx.removeFirst()
        while (recentGy.size > 3) recentGy.removeFirst()
        val (fx, fy) = medianFeature(recentGx, recentGy)
        val (rawX, rawY) = cal.map(fx, fy)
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

    internal companion object {
        const val HINT_MS = 1_500L
        const val REACQUIRE_SAMPLES = 5
        const val REACQUIRE_MAX_SPREAD_FRACTION = 0.12f
        const val FACE_LOST_MESSAGE = "Face not found — hold the phone at arm's length in even light."
        const val REACQUIRING_MESSAGE = "Face found — hold still while tracking resumes."
        const val NO_FACE_HINT = "No face detected — hold the phone at arm's length in even light."
        const val HOLD_HINT = "Hold still — keep looking at the dot."

        /** Trimmed mean (20% cut from each tail) and the remaining spread per axis. */
        fun trimmedMean(values: List<Float>): Pair<Float, Float> {
            if (values.isEmpty()) return 0f to 0f
            val sorted = values.sorted()
            val trim = (sorted.size * 20 / 100).coerceAtMost((sorted.size - 1) / 2)
            val kept = sorted.subList(trim, sorted.size - trim)
            var sum = 0.0
            for (v in kept) sum += v
            return (sum / kept.size).toFloat() to (kept.last() - kept.first())
        }
    }

    private fun resetPointCounters() {
        discarded = 0
        captured = 0
        capturedGx.clear()
        capturedGy.clear()
    }

    private fun resetReacquisition() {
        reacquireX.clear()
        reacquireY.clear()
        recentGx.clear()
        recentGy.clear()
        filter.reset()
    }

    private fun medianFeature(
        xs: ArrayDeque<Float>,
        ys: ArrayDeque<Float>
    ): Pair<Float, Float> {
        fun median(values: Collection<Float>): Float {
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
        }
        return median(xs) to median(ys)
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
