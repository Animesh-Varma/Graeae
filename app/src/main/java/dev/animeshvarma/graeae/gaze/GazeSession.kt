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
 * Pure tracking state machine: nine-point calibration collection, ridge
 * regression solve, tap-anchor online refit, mapping, One Euro filtering and
 * validity/dropout gating. No Android dependencies beyond logging, so every
 * transition is unit-testable.
 *
 * Timestamps are milliseconds on any monotonic clock (the ViewModel passes
 * `SystemClock.uptimeMillis()`).
 */
class GazeSession(
    screenWidthPx: Float = 1080f,
    screenHeightPx: Float = 2400f,
    private val discardPerPoint: Int = 8,
    private val capturePerPoint: Int = 30,
    private val maxCaptureSpread: Float = 0.015f,
    private val holdMs: Long = 300L,
    private val staleMs: Long = 500L,
    private val eyesClosedHoldMs: Long = 500L
) {
    private data class TimedSample(val timeMs: Long, val sample: GazeSample)

    var screenWidthPx: Float = screenWidthPx
    var screenHeightPx: Float = screenHeightPx

    private val filter = OneEuroFilter()
    private val calibrationPoints = mutableListOf<CalibrationPoint>()
    private val anchorPoints = mutableListOf<CalibrationPoint>()
    private var calibration: GazeCalibration? = null

    private var discarded = 0
    private var captured = 0
    private val capturedSamples = ArrayList<GazeSample>(64)
    private val reacquireX = ArrayList<Float>(8)
    private val reacquireY = ArrayList<Float>(8)
    private val recentSamples = ArrayDeque<GazeSample>(3)
    private val trackingHistory = ArrayDeque<TimedSample>(32)
    private var holdHintActive = false
    private var lastValidMs = 0L
    private var lastCalibrationValidMs = -1L
    private var feedbackMessage: String? = null
    private var feedbackUntilMs = 0L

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
            clearCalibration()
            resetReacquisition()
            resetPointCounters()
            holdHintActive = false
            state = GazeState(message = "Screen changed — calibrate again.")
        }
        return wasActive
    }

    /** Begins a session: the camera is starting, nothing is asked of the user yet. */
    fun start(): GazeState {
        clearCalibration()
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
            message = CALIBRATION_MESSAGE
        )
        return state
    }

    fun stop(): GazeState {
        clearCalibration()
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
        clearCalibration()
        resetPointCounters()
        holdHintActive = false
        lastCalibrationValidMs = -1L
        state = GazeState(
            status = TrackingStatus.CALIBRATING,
            calibrationStep = CalibrationStep.TOP_LEFT,
            progress = 0f,
            message = CALIBRATION_MESSAGE
        )
        return state
    }

    /**
     * Re-runs the nine-point calibration while the camera is already streaming.
     * Manual fallback; ordinary posture drift is handled by tap anchors.
     */
    fun recalibrate(): GazeState {
        if (state.status != TrackingStatus.TRACKING && state.status != TrackingStatus.FACE_LOST) return state
        clearCalibration()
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
            message = RECALIBRATE_MESSAGE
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

    /**
     * Tap = anchor: the user taps where they are actually looking on the
     * tracking screen. Features from the ~0.5 s before the tap are added as a
     * calibration sample and the ridge map is refitted, absorbing posture drift
     * without a full recalibration. Erratic taps are ignored.
     */
    fun onTap(screenX: Float, screenY: Float, nowMs: Long): GazeState {
        if (state.status != TrackingStatus.TRACKING) return state
        val cal = calibration ?: return state
        val cutoff = nowMs - TAP_WINDOW_MS
        val window = trackingHistory.filter { it.timeMs in cutoff..nowMs }
        if (window.size < TAP_MIN_SAMPLES) {
            return rejectTap("Tap ignored — no steady recent gaze; try again.", nowMs)
        }
        // Use only the newest stable suffix of the window. A tap follows a
        // saccade: the older part of the 0.5 s window often still contains
        // the previous fixation, which would make the whole window look
        // unstable.
        var suffixStart = window.size - TAP_MIN_SAMPLES
        var spread = spreadOf(window.subList(suffixStart, window.size))
        while (suffixStart > 0) {
            val trial = spreadOf(window.subList(suffixStart - 1, window.size))
            if (trial > TAP_MAX_SPREAD) break
            suffixStart--
            spread = trial
        }
        val stable = window.subList(suffixStart, window.size)
        if (stable.size < TAP_MIN_SAMPLES || spread > TAP_MAX_SPREAD) {
            Log.i(
                "GraeaeML",
                String.format(Locale.US, "Anchor ignored: unstable gaze before tap (spread=%.4f)", spread)
            )
            return rejectTap("Tap ignored — gaze moved before the tap; try again.", nowMs)
        }
        val vectors = stable.map { it.sample.captureVector() }
        val avgVector = FloatArray(GazeSample.CAPTURE_VECTOR_SIZE)
        for (dim in 0 until GazeSample.CAPTURE_VECTOR_SIZE) {
            val values = List(vectors.size) { vectors[it][dim] }
            val (mean, _) = trimmedMean(values)
            avgVector[dim] = mean
        }
        val sample = GazeSample.fromCaptureVector(avgVector, eyesOpen = true)
        val tapX = screenX.coerceIn(0f, screenWidthPx)
        val tapY = screenY.coerceIn(0f, screenHeightPx)
        val (estX, estY) = cal.map(sample)
        val diagonal = kotlin.math.hypot(screenWidthPx, screenHeightPx)
        val error = kotlin.math.hypot(estX - tapX, estY - tapY)
        val limit = TAP_MAX_RESIDUAL_FRACTION * diagonal
        if (error > limit) {
            Log.i(
                "GraeaeML",
                String.format(
                    Locale.US,
                    "Anchor ignored: tap (%.0f,%.0f) is %.0fpx from estimate (%.0f,%.0f), limit %.0fpx",
                    tapX, tapY, error, estX, estY, limit
                )
            )
            return rejectTap("Tap ignored — too far from the pointer (${error.toInt()} px).", nowMs)
        }
        val candidate = ArrayList<CalibrationPoint>(anchorPoints.size + 1)
        candidate.addAll(anchorPoints)
        candidate.add(CalibrationPoint(sample, tapX, tapY))
        while (candidate.size > MAX_ANCHORS) candidate.removeAt(0)
        val all = calibrationPoints + candidate
        return when (val result = GazeCalibrator.solve(all, screenWidthPx, screenHeightPx)) {
            is CalibrationResult.Success -> {
                calibration = result.calibration
                anchorPoints.clear()
                anchorPoints.addAll(candidate)
                filter.reset()
                recentSamples.clear()
                Log.i(
                    "GraeaeML",
                    String.format(
                        Locale.US,
                        "Anchor #%d accepted: tap=(%.0f,%.0f) estimate=(%.0f,%.0f) err=%.1fpx samples=%d; %s",
                        anchorPoints.size, tapX, tapY, estX, estY, error, stable.size,
                        result.calibration.diagnostics
                    )
                )
                return acceptTap("Tracking active — drift anchor saved (${anchorPoints.size}).", nowMs)
            }
            is CalibrationResult.Failure -> {
                Log.w("GraeaeML", "Anchor rejected by refit: ${result.reason}; ${result.diagnostics}")
                return rejectTap("Tap ignored — calibration refit failed.", nowMs)
            }
        }
    }

    private fun spreadOf(samples: List<TimedSample>): Float {
        if (samples.size < 2) return 0f
        val vectors = samples.map { it.sample.captureVector() }
        var maxSpread = 0f
        for (dim in 0..5) {
            val values = List(vectors.size) { vectors[it][dim] }
            val (_, spread) = trimmedMean(values)
            if (spread > maxSpread) maxSpread = spread
        }
        return maxSpread
    }

    private fun rejectTap(message: String, nowMs: Long): GazeState {
        setFeedback(message, nowMs)
        state = state.copy(message = message)
        return state
    }

    private fun acceptTap(message: String, nowMs: Long): GazeState {
        setFeedback(message, nowMs)
        state = state.copy(message = message)
        return state
    }

    private fun setFeedback(message: String, nowMs: Long) {
        feedbackMessage = message
        feedbackUntilMs = nowMs + TAP_FEEDBACK_MS
    }

    private fun clearFeedback() {
        feedbackMessage = null
        feedbackUntilMs = 0L
    }

    private fun trackingMessage(nowMs: Long): String =
        if (feedbackMessage != null && nowMs < feedbackUntilMs) feedbackMessage!! else "Tracking active."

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
        capturedSamples += sample
        captured++
        val progress = captured.toFloat() / capturePerPoint.toFloat()
        state = state.copy(progress = progress.coerceIn(0f, 1f))
        if (captured < capturePerPoint) return state

        val step = state.calibrationStep
        val vectors = capturedSamples.map { it.captureVector() }
        val avgVector = FloatArray(GazeSample.CAPTURE_VECTOR_SIZE)
        var spreadGx = 0f
        var spreadGy = 0f
        var maxSpread = 0f
        for (dim in 0 until GazeSample.CAPTURE_VECTOR_SIZE) {
            val values = List(vectors.size) { vectors[it][dim] }
            val (mean, spread) = trimmedMean(values)
            avgVector[dim] = mean
            if (dim == 0) spreadGx = spread
            if (dim == 1) spreadGy = spread
            if (dim <= 5) maxSpread = maxOf(maxSpread, spread)
        }
        val sampleCount = vectors.size
        val pointLog = String.format(
            Locale.US,
            "Calibration point %s: gx=%.4f gy=%.4f tL=%.4f vL=%.4f tR=%.4f vR=%.4f " +
                "yaw=%.1f pitch=%.1f faceX=%.3f faceY=%.3f scale=%.3f " +
                "samples=%d spreadGx=%.4f spreadGy=%.4f maxSpread=%.4f",
            step.name, avgVector[0], avgVector[1], avgVector[2], avgVector[3],
            avgVector[4], avgVector[5], avgVector[6], avgVector[7],
            avgVector[12], avgVector[13], avgVector[14],
            sampleCount, spreadGx, spreadGy, maxSpread
        )
        if (maxSpread > maxCaptureSpread) {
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
            val averaged = GazeSample.fromCaptureVector(avgVector, eyesOpen = true)
            calibrationPoints += CalibrationPoint(averaged, target.first, target.second)
        }
        val next = nextStep(step)
        resetPointCounters()

        if (next == CalibrationStep.DONE) {
            return finishCalibration(nowMs)
        }
        state = state.copy(
            calibrationStep = next,
            progress = 0f,
            message = CALIBRATION_MESSAGE,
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
                anchorPoints.clear()
                clearFeedback()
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
                anchorPoints.clear()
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
                clearTrackingBuffers()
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
                clearTrackingBuffers()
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
            val (rawX, rawY) = cal.map(sample)
            val clampedX = rawX.coerceIn(0f, screenWidthPx)
            val clampedY = rawY.coerceIn(0f, screenHeightPx)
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
            val avgX = reacquireX.sumOf { it.toDouble() }.toFloat() / reacquireX.size
            val avgY = reacquireY.sumOf { it.toDouble() }.toFloat() / reacquireY.size
            val spreadX = (reacquireX.maxOrNull() ?: 0f) - (reacquireX.minOrNull() ?: 0f)
            val spreadY = (reacquireY.maxOrNull() ?: 0f) - (reacquireY.minOrNull() ?: 0f)
            if (spreadX <= screenWidthPx * REACQUIRE_MAX_SPREAD_FRACTION &&
                spreadY <= screenHeightPx * REACQUIRE_MAX_SPREAD_FRACTION
            ) {
                resetReacquisition()
                filter.reset()
                filter.filter(avgX, avgY, nowMs)
                addHistory(nowMs, sample)
                Log.i("GraeaeML", "Gaze reacquired at (${avgX.toInt()}, ${avgY.toInt()})")
                state = state.copy(
                    status = TrackingStatus.TRACKING,
                    pointerX = avgX.coerceIn(0f, screenWidthPx),
                    pointerY = avgY.coerceIn(0f, screenHeightPx),
                    message = trackingMessage(nowMs)
                )
            } else {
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

        // Median-of-3 on the full feature vector strips single-frame landmark
        // spikes before the map can amplify them.
        recentSamples.addLast(sample)
        while (recentSamples.size > 3) recentSamples.removeFirst()
        val median = medianSample(recentSamples)
        val (rawX, rawY) = cal.map(median)
        val clampedX = rawX.coerceIn(0f, screenWidthPx)
        val clampedY = rawY.coerceIn(0f, screenHeightPx)
        val (filteredX, filteredY) = filter.filter(clampedX, clampedY, nowMs)
        lastValidMs = nowMs
        addHistory(nowMs, sample)
        state = state.copy(
            status = TrackingStatus.TRACKING,
            pointerX = filteredX.coerceIn(0f, screenWidthPx),
            pointerY = filteredY.coerceIn(0f, screenHeightPx),
            message = trackingMessage(nowMs)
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
        const val CALIBRATION_MESSAGE =
            "Hold the phone comfortably and steady — look at each dot until the ring fills."
        const val RECALIBRATE_MESSAGE =
            "Recalibrating — hold steady and look at each dot until the ring fills."

        const val TAP_WINDOW_MS = 500L
        const val TAP_HISTORY_KEEP_MS = 2_000L
        const val TAP_MIN_SAMPLES = 3
        const val TAP_MAX_SPREAD = 0.05f
        const val TAP_MAX_RESIDUAL_FRACTION = 0.15f // of the screen diagonal
        const val TAP_FEEDBACK_MS = 1_500L
        const val MAX_ANCHORS = 40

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

    private fun clearCalibration() {
        calibration = null
        calibrationPoints.clear()
        anchorPoints.clear()
        clearFeedback()
    }

    private fun resetPointCounters() {
        discarded = 0
        captured = 0
        capturedSamples.clear()
    }

    private fun clearTrackingBuffers() {
        reacquireX.clear()
        reacquireY.clear()
        recentSamples.clear()
        trackingHistory.clear()
    }

    private fun resetReacquisition() {
        clearTrackingBuffers()
        filter.reset()
    }

    private fun addHistory(nowMs: Long, sample: GazeSample) {
        trackingHistory.addLast(TimedSample(nowMs, sample))
        while (trackingHistory.isNotEmpty() &&
            (trackingHistory.first().timeMs < nowMs - TAP_HISTORY_KEEP_MS || trackingHistory.size > 30)
        ) {
            trackingHistory.removeFirst()
        }
    }

    private fun medianSample(samples: Collection<GazeSample>): GazeSample {
        val vectors = samples.map { it.captureVector() }
        val out = FloatArray(GazeSample.CAPTURE_VECTOR_SIZE)
        for (dim in out.indices) {
            val sorted = vectors.map { it[dim] }.sorted()
            val mid = sorted.size / 2
            out[dim] = if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
        }
        return GazeSample.fromCaptureVector(out, eyesOpen = true)
    }

    private fun targetFor(step: CalibrationStep): Pair<Float, Float>? = when (step) {
        CalibrationStep.TOP_LEFT -> 0.1f * screenWidthPx to 0.1f * screenHeightPx
        CalibrationStep.TOP_CENTRE -> 0.5f * screenWidthPx to 0.1f * screenHeightPx
        CalibrationStep.TOP_RIGHT -> 0.9f * screenWidthPx to 0.1f * screenHeightPx
        CalibrationStep.MIDDLE_LEFT -> 0.1f * screenWidthPx to 0.5f * screenHeightPx
        CalibrationStep.CENTRE -> 0.5f * screenWidthPx to 0.5f * screenHeightPx
        CalibrationStep.MIDDLE_RIGHT -> 0.9f * screenWidthPx to 0.5f * screenHeightPx
        CalibrationStep.BOTTOM_LEFT -> 0.1f * screenWidthPx to 0.9f * screenHeightPx
        CalibrationStep.BOTTOM_CENTRE -> 0.5f * screenWidthPx to 0.9f * screenHeightPx
        CalibrationStep.BOTTOM_RIGHT -> 0.9f * screenWidthPx to 0.9f * screenHeightPx
        CalibrationStep.DONE -> null
    }

    private fun nextStep(step: CalibrationStep): CalibrationStep = when (step) {
        CalibrationStep.TOP_LEFT -> CalibrationStep.TOP_CENTRE
        CalibrationStep.TOP_CENTRE -> CalibrationStep.TOP_RIGHT
        CalibrationStep.TOP_RIGHT -> CalibrationStep.MIDDLE_LEFT
        CalibrationStep.MIDDLE_LEFT -> CalibrationStep.CENTRE
        CalibrationStep.CENTRE -> CalibrationStep.MIDDLE_RIGHT
        CalibrationStep.MIDDLE_RIGHT -> CalibrationStep.BOTTOM_LEFT
        CalibrationStep.BOTTOM_LEFT -> CalibrationStep.BOTTOM_CENTRE
        CalibrationStep.BOTTOM_CENTRE -> CalibrationStep.BOTTOM_RIGHT
        CalibrationStep.BOTTOM_RIGHT -> CalibrationStep.DONE
        CalibrationStep.DONE -> CalibrationStep.DONE
    }
}
