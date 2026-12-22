package dev.animeshvarma.graeae.gaze

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * One Euro filter (Casiez, Roussel, Vogel, CHI 2012) on 2-D screen coordinates,
 * tuned per Loupe's 22 Dec memo:
 *  - the speed term has a noise floor ([vFloor], in normalised screen units per
 *    second) so landmark jitter at rest does not open the cutoff;
 *  - a raw-step saccade gate jumps to [fastCutoff] for [fastHoldMs] so the
 *    derivative's lag does not delay a deliberate saccade;
 *  - dt is clamped to 8..100 ms and gaps > 250 ms reset the filter;
 *  - speed/cutoff are defined in units of `minDimPx` (u = px / minDim).
 *
 * Timestamps are milliseconds on a monotonic clock. The output is not clamped;
 * the session clamps to the screen after filtering so the filter does not
 * stick at an edge.
 */
class OneEuroFilter(
    private val minCutoff: Double = 0.35,
    private val betaPerUnit: Double = 6.0,
    private val dCutoff: Double = 0.8,
    private val vFloor: Double = 0.10,
    private val fastCutoff: Double = 8.0,
    private val fastOnStep: Double = 0.025,
    private val fastHoldMs: Long = 130L,
    private val minDimPx: Float = 1080f
) {
    private var initialised = false
    private var prevTimeMs = 0L
    private var xHat = 0.0
    private var yHat = 0.0
    private var dxHat = 0.0
    private var dyHat = 0.0
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var fastUntilMs = 0L

    fun reset() {
        initialised = false
        prevTimeMs = 0L
        xHat = 0.0
        yHat = 0.0
        dxHat = 0.0
        dyHat = 0.0
        lastRawX = 0f
        lastRawY = 0f
        fastUntilMs = 0L
    }

    /** Current low-passed velocity estimate in pixels per second. */
    fun velocity(): Pair<Float, Float> = dxHat.toFloat() to dyHat.toFloat()

    fun filter(x: Float, y: Float, timestampMs: Long): Pair<Float, Float> {
        if (!initialised || timestampMs <= prevTimeMs) {
            initialise(x, y, timestampMs)
            return x to y
        }
        val gapMs = timestampMs - prevTimeMs
        if (gapMs > GAP_RESET_MS) {
            reset()
            initialise(x, y, timestampMs)
            return x to y
        }
        val dtSec = gapMs.toDouble().coerceIn(DT_MIN_MS, DT_MAX_MS) / 1000.0
        prevTimeMs = timestampMs

        val rawStepPx = hypot((x - lastRawX).toDouble(), (y - lastRawY).toDouble())
        if (rawStepPx > fastOnStep * minDimPx) {
            fastUntilMs = timestampMs + fastHoldMs
        }
        lastRawX = x
        lastRawY = y

        val rawDx = (x - xHat) / dtSec
        val rawDy = (y - yHat) / dtSec
        val dAlpha = alpha(dCutoff, dtSec)
        dxHat += dAlpha * (rawDx - dxHat)
        dyHat += dAlpha * (rawDy - dyHat)

        val speedPx = hypot(dxHat, dyHat)
        val speedU = speedPx / minDimPx
        val cutoff = if (timestampMs < fastUntilMs) {
            fastCutoff
        } else {
            minCutoff + betaPerUnit * max(0.0, speedU - vFloor)
        }
        val a = alpha(cutoff, dtSec)
        xHat += a * (x - xHat)
        yHat += a * (y - yHat)
        return xHat.toFloat() to yHat.toFloat()
    }

    private fun initialise(x: Float, y: Float, timestampMs: Long) {
        initialised = true
        prevTimeMs = timestampMs
        xHat = x.toDouble()
        yHat = y.toDouble()
        dxHat = 0.0
        dyHat = 0.0
        lastRawX = x
        lastRawY = y
        fastUntilMs = 0L
    }

    private fun alpha(cutoff: Double, dt: Double): Double {
        val tau = 1.0 / (2.0 * PI * cutoff)
        return 1.0 / (1.0 + tau / dt)
    }

    internal companion object {
        const val DT_MIN_MS = 8.0
        const val DT_MAX_MS = 100.0
        const val GAP_RESET_MS = 250L
    }
}
