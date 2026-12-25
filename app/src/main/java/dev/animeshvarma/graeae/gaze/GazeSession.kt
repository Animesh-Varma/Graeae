package dev.animeshvarma.graeae.gaze

import android.util.Log
import java.util.Locale
import dev.animeshvarma.graeae.model.CalibrationStep
import dev.animeshvarma.graeae.model.TrackingStatus
import kotlin.math.exp
import kotlin.math.hypot

/** Everything the UI needs after a calibration or tracking update. */
data class GazeState(
    val status: TrackingStatus = TrackingStatus.IDLE,
    val calibrationStep: CalibrationStep = CalibrationStep.FIRST,
    val progress: Float = 0f,
    val pointerX: Float? = null,
    val pointerY: Float? = null,
    /** 1.0 while tracking, falls to 0.5 while coasting/holding, 0 when lost. */
    val pointerConfidence: Float = 1f,
    val pointerPredicted: Boolean = false,
    val message: String = "Ready to calibrate.",
    val calibrationError: String? = null,
    val calibrationHint: String? = null,
    /** Monotonic revision bumped when a calibration/anchor update is ready to persist. */
    val profileRevision: Int = 0
)

/**
 * Pure tracking state machine: 17-point edge-rich calibration collection,
 * weighted ridge solve, tap-anchor online refit, One Euro smoothing with
 * display-rate glide, short damped coasting on loss, blink-hold and
 * validity/dropout gating. No Android dependencies beyond logging, so every
 * transition is unit-testable.
 *
 * Timestamps are milliseconds on any monotonic clock (the ViewModel passes
 * `SystemClock.uptimeMillis()`).
 */
class GazeSession(
    screenWidthPx: Float = 1080f,
    screenHeightPx: Float = 2400f,
    edgeInsetX: Float = -1f,
    edgeInsetY: Float = -1f,
    cornerOffsetPx: Float = -1f,
    calibrationPreset: CalibrationPreset = CalibrationPreset.DEFAULT,
    private val discardPerPoint: Int = 8,
    private val capturePerPoint: Int = 30,
    private val maxCaptureSpread: Float = 0.02f,
    private val holdMs: Long = 300L,
    private val staleMs: Long = 500L,
    private val eyesClosedHoldMs: Long = 500L
) {
    private data class TimedSample(val timeMs: Long, val sample: GazeSample)
    private data class TimedPosition(val timeMs: Long, val x: Float, val y: Float)

    var screenWidthPx: Float = screenWidthPx
    var screenHeightPx: Float = screenHeightPx
    private var geometry: CalibrationGeometry = resolveGeometry(
        screenWidthPx, screenHeightPx, edgeInsetX, edgeInsetY, cornerOffsetPx
    )
    private var calibrationPreset: CalibrationPreset = calibrationPreset

    private var filter = OneEuroFilter(minDimPx = minOf(screenWidthPx, screenHeightPx))
    private val calibrationPoints = mutableListOf<CalibrationPoint>()
    private val anchorPoints = mutableListOf<CalibrationPoint>()
    private var calibration: GazeCalibration? = null
    private var restoredPending = false
    private var profileRevision = 0

    private var discarded = 0
    private var captured = 0
    private val capturedSamples = ArrayList<GazeSample>(64)
    private val reacquireX = ArrayList<Float>(8)
    private val reacquireY = ArrayList<Float>(8)
    private val recentSamples = ArrayDeque<GazeSample>(MEDIAN_WINDOW)
    private val trackingHistory = ArrayDeque<TimedSample>(32)
    private val motionHistory = ArrayDeque<TimedPosition>(MOTION_SAMPLES)
    private var holdHintActive = false
    private var lastValidMs = 0L
    private var lastCalibrationValidMs = -1L
    private var feedbackMessage: String? = null
    private var feedbackUntilMs = 0L

    // Last filtered (clamped) position and time of the last valid sample.
    private var lastFilteredX = 0f
    private var lastFilteredY = 0f
    private var lastFilteredTimeMs = -1L
    private var coasting = false
    private var blinkHoldActive = false
    private var blinkHoldStartMs = 0L
    private var blinkAnchorX = 0f
    private var blinkAnchorY = 0f

    var state: GazeState = GazeState()
        private set

    /**
     * Updates the screen size / calibration geometry. Returns true when it
     * changed mid-session; the calibration was fitted for the old geometry, so
     * the session resets to idle.
     */
    fun setScreenSize(
        widthPx: Float,
        heightPx: Float,
        edgeInsetX: Float = -1f,
        edgeInsetY: Float = -1f,
        cornerOffsetPx: Float = -1f
    ): Boolean {
        if (widthPx <= 0f || heightPx <= 0f) return false
        val newGeometry = resolveGeometry(widthPx, heightPx, edgeInsetX, edgeInsetY, cornerOffsetPx)
        if (widthPx == screenWidthPx && heightPx == screenHeightPx && newGeometry == geometry) {
            return false
        }
        screenWidthPx = widthPx
        screenHeightPx = heightPx
        geometry = newGeometry
        filter = OneEuroFilter(minDimPx = minOf(widthPx, heightPx))
        val wasActive = state.status != TrackingStatus.IDLE && state.status != TrackingStatus.ERROR
        if (wasActive) {
            clearCalibration()
            resetReacquisition()
            resetPointCounters()
            holdHintActive = false
            restoredPending = false
            state = GazeState(message = "Screen changed — calibrate again.")
        }
        return wasActive
    }

    /** Changes the calibration detail preset, resetting any in-progress session. */
    fun setCalibrationPreset(preset: CalibrationPreset): GazeState {
        if (preset == calibrationPreset) return state
        calibrationPreset = preset
        clearCalibration()
        restoredPending = false
        filter.reset()
        resetReacquisition()
        resetPointCounters()
        holdHintActive = false
        lastValidMs = 0L
        lastCalibrationValidMs = -1L
        state = GazeState(
            status = TrackingStatus.IDLE,
            calibrationStep = preset.steps.first(),
            message = "${preset.label} calibration (${preset.pointCount} points) selected — ready to calibrate."
        )
        return state
    }

    /**
     * Begins a session. When [restored] is a valid saved calibration snapshot,
     * camera-ready skips the dots and resumes tracking immediately.
     */
    fun start(restored: CalibrationSnapshot? = null): GazeState {
        clearCalibration()
        filter.reset()
        resetReacquisition()
        resetPointCounters()
        holdHintActive = false
        lastValidMs = 0L
        lastCalibrationValidMs = -1L
        restoredPending = false
        if (restored != null && applySnapshot(restored)) {
            restoredPending = true
            profileRevision++
            state = GazeState(
                status = TrackingStatus.INITIALIZING,
                calibrationStep = CalibrationStep.DONE,
                progress = 0f,
                message = "Starting camera — saved calibration restored…",
                profileRevision = profileRevision
            )
            return state
        }
        state = GazeState(
            status = TrackingStatus.INITIALIZING,
            calibrationStep = calibrationPreset.steps.first(),
            progress = 0f,
            message = "Starting camera…"
        )
        return state
    }

    /** Called by the engine once the camera is bound and frames are flowing. */
    fun onCameraReady(nowMs: Long = -1L): GazeState {
        if (state.status != TrackingStatus.INITIALIZING) return state
        if (restoredPending && calibration != null) {
            restoredPending = false
            filter.reset()
            resetMotionState()
            clearFeedback()
            if (nowMs >= 0L) lastValidMs = nowMs
            state = GazeState(
                status = TrackingStatus.TRACKING,
                calibrationStep = CalibrationStep.DONE,
                progress = 0f,
                message = "Tracking active — saved calibration restored.",
                profileRevision = profileRevision
            )
            return state
        }
        state = state.copy(
            status = TrackingStatus.CALIBRATING,
            calibrationStep = calibrationPreset.steps.first(),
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
        restoredPending = false
        state = GazeState()
        return state
    }

    val currentPreset: CalibrationPreset get() = calibrationPreset
    val currentGeometry: CalibrationGeometry get() = geometry

    /** Exports the fitted map, base calibration points and accepted tap anchors. */
    fun exportSnapshot(): CalibrationSnapshot? {
        val cal = calibration ?: return null
        return CalibrationSnapshot(
            calibration = cal.exportData(),
            basePoints = calibrationPoints.map { StoredCalibrationPoint.from(it) },
            anchors = anchorPoints.map { StoredCalibrationPoint.from(it) }
        )
    }

    private fun applySnapshot(snapshot: CalibrationSnapshot): Boolean {
        if (!snapshot.isValid()) return false
        val cal = snapshot.calibration.toCalibration() ?: return false
        calibration = cal
        calibrationPoints.clear()
        calibrationPoints.addAll(snapshot.basePoints.map { it.toCalibrationPoint() })
        anchorPoints.clear()
        anchorPoints.addAll(snapshot.anchors.map { it.toCalibrationPoint() })
        return true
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
        restoredPending = false
        lastCalibrationValidMs = -1L
        state = GazeState(
            status = TrackingStatus.CALIBRATING,
            calibrationStep = calibrationPreset.steps.first(),
            progress = 0f,
            message = CALIBRATION_MESSAGE
        )
        return state
    }

    /**
     * Re-runs the grid calibration while the camera is already streaming.
     * Manual fallback; ordinary posture drift is handled by tap anchors.
     */
    fun recalibrate(): GazeState {
        if (state.status != TrackingStatus.TRACKING && state.status != TrackingStatus.FACE_LOST) return state
        clearCalibration()
        filter.reset()
        resetReacquisition()
        resetPointCounters()
        holdHintActive = false
        restoredPending = false
        lastValidMs = 0L
        lastCalibrationValidMs = -1L
        state = GazeState(
            status = TrackingStatus.CALIBRATING,
            calibrationStep = calibrationPreset.steps.first(),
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
        val diagonal = hypot(screenWidthPx, screenHeightPx)
        val error = hypot(estX - tapX, estY - tapY)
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
        candidate.add(CalibrationPoint(sample, tapX, tapY, weight = 1f, zone = CalibrationZone.AUTO))
        while (candidate.size > MAX_ANCHORS) candidate.removeAt(0)
        val all = calibrationPoints + candidate
        return when (val result = GazeCalibrator.solve(all, screenWidthPx, screenHeightPx, calibrationPreset.tier)) {
            is CalibrationResult.Success -> {
                val newCal = result.calibration
                val edgeLimit = GazeCalibrator.EDGE_LOO_LIMIT_FRACTION * minDim().toDouble()
                if (cal.edgeResidualPx > 0.0 &&
                    newCal.edgeResidualPx > edgeLimit &&
                    newCal.edgeResidualPx > cal.edgeResidualPx * ANCHOR_EDGE_WORSEN_LIMIT
                ) {
                    Log.i(
                        "GraeaeML",
                        String.format(
                            Locale.US,
                            "Anchor rejected: edge LOO worsened %.1fpx -> %.1fpx; %s",
                            cal.edgeResidualPx, newCal.edgeResidualPx, newCal.diagnostics
                        )
                    )
                    return rejectTap("Tap ignored — it made edge calibration worse.", nowMs)
                }
                calibration = newCal
                anchorPoints.clear()
                anchorPoints.addAll(candidate)
                filter.reset()
                recentSamples.clear()
                motionHistory.clear()
                resetMotionState()
                Log.i(
                    "GraeaeML",
                    String.format(
                        Locale.US,
                        "Anchor #%d accepted: tap=(%.0f,%.0f) estimate=(%.0f,%.0f) err=%.1fpx samples=%d; %s",
                        anchorPoints.size, tapX, tapY, estX, estY, error, stable.size,
                        newCal.diagnostics
                    )
                )
                profileRevision++
                state = state.copy(profileRevision = profileRevision)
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

    /** Called periodically at display rate while tracking so holds/coasts expire without a new frame. */
    fun onTick(nowMs: Long): GazeState {
        val gap = nowMs - lastValidMs
        when (state.status) {
            TrackingStatus.CALIBRATING -> {
                if (lastCalibrationValidMs < 0L) lastCalibrationValidMs = nowMs
                if (nowMs - lastCalibrationValidMs >= HINT_MS && state.calibrationHint == null && !holdHintActive) {
                    state = state.copy(calibrationHint = NO_FACE_HINT)
                }
            }
            TrackingStatus.TRACKING -> {
                val limit = if (blinkHoldActive) eyesClosedHoldMs else holdMs
                if (gap > limit) {
                    val message = if (blinkHoldActive) {
                        "Eyes not visible — look at the screen."
                    } else {
                        FACE_LOST_MESSAGE
                    }
                    resetReacquisition()
                    state = state.copy(
                        status = TrackingStatus.FACE_LOST,
                        pointerX = null,
                        pointerY = null,
                        pointerConfidence = 0f,
                        pointerPredicted = false,
                        message = message
                    )
                } else {
                    updateDisplayedPrediction(nowMs)
                }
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
            Log.i("GraeaeML", "$pointLog -> unstable, recapturing")
            resetPointCounters()
            holdHintActive = true
            state = state.copy(progress = 0f, calibrationHint = HOLD_HINT)
            return state
        }
        Log.i("GraeaeML", pointLog)
        holdHintActive = false
        val target = targetFor(step)
        if (target != null) {
            val averaged = GazeSample.fromCaptureVector(avgVector, eyesOpen = true)
            calibrationPoints += CalibrationPoint(
                sample = averaged,
                screenX = target.first,
                screenY = target.second,
                weight = CalibrationLayout.weight(step),
                zone = CalibrationLayout.zone(step)
            )
        }
        val next = nextStep(step)
        resetPointCounters()
        if (next == CalibrationStep.DONE) return finishCalibration(nowMs)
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
        val result = GazeCalibrator.solve(calibrationPoints, screenWidthPx, screenHeightPx, calibrationPreset.tier)
        val pointsLog = calibrationPoints.joinToString(prefix = "[", postfix = "]") {
            String.format(Locale.US, "(gx=%.4f,gy=%.4f->x=%.0f,y=%.0f)", it.gx, it.gy, it.screenX, it.screenY)
        }
        return when (result) {
            is CalibrationResult.Success -> {
                calibration = result.calibration
                anchorPoints.clear()
                clearFeedback()
                filter.reset()
                resetMotionState()
                lastValidMs = nowMs
                Log.i("GraeaeML", "Calibration ok: ${result.calibration.diagnostics}; points=$pointsLog")
                profileRevision++
                state = GazeState(
                    status = TrackingStatus.TRACKING,
                    calibrationStep = CalibrationStep.DONE,
                    progress = 0f,
                    message = "Tracking active.",
                    profileRevision = profileRevision
                )
                state
            }
            is CalibrationResult.Failure -> {
                calibration = null
                calibrationPoints.clear()
                anchorPoints.clear()
                filter.reset()
                resetMotionState()
                Log.w(
                    "GraeaeML",
                    "Calibration failed: ${result.reason}; ${result.diagnostics}; points=$pointsLog"
                )
                state = GazeState(
                    status = TrackingStatus.CALIBRATING,
                    calibrationStep = calibrationPreset.steps.first(),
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
            val gap = nowMs - lastValidMs
            if (gap > holdMs) {
                resetReacquisition()
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    pointerConfidence = 0f,
                    pointerPredicted = false,
                    message = FACE_LOST_MESSAGE
                )
            } else {
                if (state.pointerX != null && state.pointerY != null && lastFilteredTimeMs >= 0L) {
                    coasting = true
                }
                updateDisplayedPrediction(nowMs)
            }
            return state
        }

        if (!sample.eyesOpen) {
            if (state.status == TrackingStatus.FACE_LOST) {
                clearTrackingBuffers()
            }
            val gap = nowMs - lastValidMs
            if (gap > eyesClosedHoldMs) {
                if (state.status != TrackingStatus.FACE_LOST) resetReacquisition()
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    pointerConfidence = 0f,
                    pointerPredicted = false,
                    message = "Eyes not visible — look at the screen."
                )
                return state
            }
            if (state.status == TrackingStatus.TRACKING) {
                if (!blinkHoldActive) {
                    blinkHoldActive = true
                    blinkHoldStartMs = nowMs
                    blinkAnchorX = state.pointerX ?: lastFilteredX
                    blinkAnchorY = state.pointerY ?: lastFilteredY
                    // Hold at the current point and zero filter velocity so
                    // reopening does not creep from stale motion.
                    filter.reset()
                    filter.filter(blinkAnchorX, blinkAnchorY, nowMs)
                    lastFilteredX = blinkAnchorX
                    lastFilteredY = blinkAnchorY
                    lastFilteredTimeMs = nowMs
                    motionHistory.clear()
                    recentSamples.clear()
                }
                updateDisplayedPrediction(nowMs)
            }
            return state
        }

        if (state.status == TrackingStatus.FACE_LOST) {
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
                    pointerConfidence = 0f,
                    pointerPredicted = false,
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
                seedFiltered(avgX, avgY, nowMs)
                motionHistory.addLast(TimedPosition(nowMs, avgX, avgY))
                addHistory(nowMs, sample)
                Log.i("GraeaeML", "Gaze reacquired at (${avgX.toInt()}, ${avgY.toInt()})")
                state = state.copy(
                    status = TrackingStatus.TRACKING,
                    pointerX = avgX.coerceIn(0f, screenWidthPx),
                    pointerY = avgY.coerceIn(0f, screenHeightPx),
                    pointerConfidence = 1f,
                    pointerPredicted = false,
                    message = trackingMessage(nowMs)
                )
            } else {
                resetReacquisition()
                state = state.copy(
                    status = TrackingStatus.FACE_LOST,
                    pointerX = null,
                    pointerY = null,
                    pointerConfidence = 0f,
                    pointerPredicted = false,
                    message = REACQUIRING_MESSAGE
                )
            }
            return state
        }

        // Handle blink reopen and coasting resume before the normal path.
        val wasBlink = blinkHoldActive
        val wasCoasting = coasting
        val (rawMapX, rawMapY) = cal.map(sample)
        val rawMappedX = rawMapX.coerceIn(0f, screenWidthPx)
        val rawMappedY = rawMapY.coerceIn(0f, screenHeightPx)
        if (wasBlink) {
            blinkHoldActive = false
            val dist = hypot(rawMappedX - blinkAnchorX, rawMappedY - blinkAnchorY)
            if (dist > BLINK_SNAP_FRACTION * minDim()) {
                // Blink-saccade: snap to the new fixation, no path through the middle.
                filter.reset()
            }
        }
        if (wasCoasting) {
            coasting = false
            val predicted = coastedPosition(nowMs)
            val err = hypot(rawMappedX - predicted.first, rawMappedY - predicted.second)
            if (err > COAST_RESUME_SNAP_FRACTION * minDim()) {
                filter.reset()
            }
        }
        if (wasBlink || wasCoasting) recentSamples.clear()

        recentSamples.addLast(sample)
        while (recentSamples.size > MEDIAN_WINDOW) recentSamples.removeFirst()
        val median = medianSample(recentSamples)
        val (mappedX, mappedY) = cal.map(median)
        val (filteredX, filteredY) = filter.filter(mappedX, mappedY, nowMs)
        val outX = filteredX.coerceIn(0f, screenWidthPx)
        val outY = filteredY.coerceIn(0f, screenHeightPx)
        lastValidMs = nowMs
        lastFilteredX = outX
        lastFilteredY = outY
        lastFilteredTimeMs = nowMs
        addMotion(nowMs, mappedX.coerceIn(0f, screenWidthPx), mappedY.coerceIn(0f, screenHeightPx))
        addHistory(nowMs, sample)
        state = state.copy(
            status = TrackingStatus.TRACKING,
            pointerX = outX,
            pointerY = outY,
            pointerConfidence = 1f,
            pointerPredicted = false,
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
        const val ANCHOR_EDGE_WORSEN_LIMIT = 1.10

        const val MEDIAN_WINDOW = 3
        const val GLIDE_GRACE_MS = 50L
        const val GLIDE_MAX_MS = 33L
        const val V_FLOOR_FRACTION = 0.10
        const val COAST_HORIZON_MS = 160L
        const val COAST_TAU_MS = 100.0
        const val COAST_MAX_DISTANCE_FRACTION = 0.05
        const val COAST_RESUME_SNAP_FRACTION = 0.08
        const val BLINK_SNAP_FRACTION = 0.12
        const val BLINK_DIM_AFTER_MS = 150L
        const val MOTION_SAMPLES = 4
        const val VELOCITY_WINDOW_MS = 120L
        const val VELOCITY_MIN_DISPLACEMENT_FRACTION = 0.02
        const val VELOCITY_MAX_FRACTION = 3.0

        fun resolveGeometry(
            widthPx: Float,
            heightPx: Float,
            insetX: Float,
            insetY: Float,
            cornerOffsetPx: Float
        ): CalibrationGeometry {
            val def = CalibrationLayout.defaultGeometry(widthPx, heightPx)
            val minDim = minOf(widthPx, heightPx)
            val ix = (if (insetX > 0f) insetX else def.insetX).coerceAtMost(widthPx * 0.20f)
            val iy = (if (insetY > 0f) insetY else def.insetY).coerceAtMost(heightPx * 0.20f)
            val c = (if (cornerOffsetPx > 0f) cornerOffsetPx else def.cornerOffsetPx)
                .coerceAtMost(minDim * 0.05f)
            return CalibrationGeometry(widthPx, heightPx, ix, iy, c)
        }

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

    private fun minDim(): Float = minOf(screenWidthPx, screenHeightPx)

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
        motionHistory.clear()
        resetMotionState()
    }

    private fun resetMotionState() {
        lastFilteredX = 0f
        lastFilteredY = 0f
        lastFilteredTimeMs = -1L
        coasting = false
        blinkHoldActive = false
        blinkHoldStartMs = 0L
        blinkAnchorX = 0f
        blinkAnchorY = 0f
    }

    private fun seedFiltered(x: Float, y: Float, nowMs: Long) {
        resetMotionState()
        lastFilteredX = x
        lastFilteredY = y
        lastFilteredTimeMs = nowMs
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

    private fun addMotion(nowMs: Long, x: Float, y: Float) {
        motionHistory.addLast(TimedPosition(nowMs, x, y))
        while (motionHistory.size > MOTION_SAMPLES) motionHistory.removeFirst()
    }

    /** Least-squares slope over the last accepted samples within 120 ms. */
    private fun robustVelocity(): Pair<Float, Float> {
        if (motionHistory.size < 2) return 0f to 0f
        val last = motionHistory.last()
        val samples = motionHistory.filter { last.timeMs - it.timeMs <= VELOCITY_WINDOW_MS }
        if (samples.size < 2) return 0f to 0f
        val first = samples.first()
        val lastSample = samples.last()
        val displacement = hypot(
            (lastSample.x - first.x).toDouble(),
            (lastSample.y - first.y).toDouble()
        )
        if (displacement < VELOCITY_MIN_DISPLACEMENT_FRACTION * minDim()) return 0f to 0f
        val t0 = first.timeMs
        var meanT = 0.0
        var meanX = 0.0
        var meanY = 0.0
        for (s in samples) {
            meanT += (s.timeMs - t0).toDouble()
            meanX += s.x.toDouble()
            meanY += s.y.toDouble()
        }
        val count = samples.size.toDouble()
        meanT /= count
        meanX /= count
        meanY /= count
        var covT = 0.0
        var covX = 0.0
        var covY = 0.0
        for (s in samples) {
            val dt = (s.timeMs - t0) - meanT
            covT += dt * dt
            covX += dt * (s.x.toDouble() - meanX)
            covY += dt * (s.y.toDouble() - meanY)
        }
        if (covT <= 1e-9) return 0f to 0f
        var vx = (covX / covT * 1000.0).toFloat()
        var vy = (covY / covT * 1000.0).toFloat()
        if (!vx.isFinite() || !vy.isFinite()) return 0f to 0f
        val speed = hypot(vx.toDouble(), vy.toDouble())
        val maxSpeed = VELOCITY_MAX_FRACTION * minDim()
        if (speed > maxSpeed && speed > 0.0) {
            vx = (vx * maxSpeed / speed).toFloat()
            vy = (vy * maxSpeed / speed).toFloat()
        }
        return vx to vy
    }

    /** Damped constant-velocity coast displacement from the last valid point. */
    private fun coastedPosition(nowMs: Long): Pair<Float, Float> {
        val lastX = lastFilteredX
        val lastY = lastFilteredY
        if (lastFilteredTimeMs < 0L || nowMs <= lastValidMs) return lastX to lastY
        val elapsedMs = (nowMs - lastValidMs).coerceIn(0L, COAST_HORIZON_MS)
        if (elapsedMs <= 0L) return lastX to lastY
        val (vx, vy) = robustVelocity()
        if (vx == 0f && vy == 0f) return lastX to lastY
        val dtSec = elapsedMs / 1000.0
        val tauSec = COAST_TAU_MS / 1000.0
        val factor = tauSec * (1.0 - exp(-dtSec / tauSec))
        var dx = (vx * factor).toFloat()
        var dy = (vy * factor).toFloat()
        val maxDist = COAST_MAX_DISTANCE_FRACTION * minDim()
        val dist = hypot(dx.toDouble(), dy.toDouble())
        if (dist > maxDist && dist > 0.0) {
            val scale = (maxDist / dist).toFloat()
            dx *= scale
            dy *= scale
        }
        return (lastX + dx).coerceIn(0f, screenWidthPx) to
            (lastY + dy).coerceIn(0f, screenHeightPx)
    }

    /**
     * Ticker-driven display: glide between samples for at most one frame using
     * the filter's velocity when samples are on time; coast with the robust
     * slope when frames are missing; hold still during blink-hold.
     */
    private fun updateDisplayedPrediction(nowMs: Long) {
        if (state.status != TrackingStatus.TRACKING) return
        if (state.pointerX == null || state.pointerY == null || lastFilteredTimeMs < 0L) {
            // Before the first sample or right after a reset: never invent (0, 0).
            return
        }
        if (blinkHoldActive) {
            val elapsed = (nowMs - blinkHoldStartMs).coerceAtLeast(0L)
            val confidence = if (elapsed < BLINK_DIM_AFTER_MS) 1f else 0.5f
            val px = blinkAnchorX.coerceIn(0f, screenWidthPx)
            val py = blinkAnchorY.coerceIn(0f, screenHeightPx)
            if (state.pointerX != px || state.pointerY != py ||
                state.pointerConfidence != confidence || !state.pointerPredicted
            ) {
                state = state.copy(
                    pointerX = px,
                    pointerY = py,
                    pointerConfidence = confidence,
                    pointerPredicted = true
                )
            }
            return
        }
        val elapsed = (nowMs - lastValidMs).coerceAtLeast(0L)
        val pair: Pair<Float, Float>
        val confidence: Float
        val predicted: Boolean
        if (elapsed <= GLIDE_GRACE_MS && !coasting) {
            val (vx, vy) = filter.velocity()
            val speedU = hypot(vx.toDouble(), vy.toDouble()) / minDim()
            if (elapsed > 0L && speedU > V_FLOOR_FRACTION) {
                val dt = elapsed.coerceAtMost(GLIDE_MAX_MS) / 1000.0
                val gx = (lastFilteredX + vx * dt.toFloat()).coerceIn(0f, screenWidthPx)
                val gy = (lastFilteredY + vy * dt.toFloat()).coerceIn(0f, screenHeightPx)
                pair = gx to gy
                confidence = 1f
                predicted = true
            } else {
                pair = lastFilteredX.coerceIn(0f, screenWidthPx) to
                    lastFilteredY.coerceIn(0f, screenHeightPx)
                confidence = 1f
                predicted = false
            }
        } else {
            pair = coastedPosition(nowMs)
            val horizonElapsed = elapsed.coerceAtMost(COAST_HORIZON_MS)
            confidence = 1f - 0.5f * (horizonElapsed.toFloat() / COAST_HORIZON_MS.toFloat())
            predicted = true
            if (state.pointerX != null && state.pointerY != null && lastFilteredTimeMs >= 0L) {
                coasting = true
            }
        }
        if (state.pointerX != pair.first || state.pointerY != pair.second ||
            state.pointerConfidence != confidence || state.pointerPredicted != predicted
        ) {
            state = state.copy(
                pointerX = pair.first,
                pointerY = pair.second,
                pointerConfidence = confidence,
                pointerPredicted = predicted
            )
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

    /** Target for a calibration step in the edge-rich 17-point layout. */
    internal fun targetFor(step: CalibrationStep): Pair<Float, Float>? =
        CalibrationLayout.target(step, geometry)

    private fun nextStep(step: CalibrationStep): CalibrationStep {
        val steps = calibrationPreset.steps
        val idx = steps.indexOf(step)
        if (idx < 0 || idx + 1 >= steps.size) return CalibrationStep.DONE
        return steps[idx + 1]
    }
}
