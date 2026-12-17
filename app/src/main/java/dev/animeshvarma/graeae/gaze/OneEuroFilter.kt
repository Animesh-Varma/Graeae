package dev.animeshvarma.graeae.gaze

import kotlin.math.PI
import kotlin.math.abs

/**
 * One Euro filter (Casiez, Roussel, Vogel, CHI 2012) on 2-D screen coordinates.
 *
 * Low cutoff at rest keeps jitter down; the cutoff rises with the estimated
 * speed so fast saccades pass through. Timestamps are milliseconds on a
 * monotonic clock.
 */
class OneEuroFilter(
    private val minCutoff: Double = 0.35,
    private val beta: Double = 0.012,
    private val dCutoff: Double = 1.2
) {
    private var initialised = false
    private var prevTimeMs = 0L
    private var xHat = 0.0
    private var yHat = 0.0
    private var dxHat = 0.0
    private var dyHat = 0.0

    fun reset() {
        initialised = false
        prevTimeMs = 0L
        xHat = 0.0
        yHat = 0.0
        dxHat = 0.0
        dyHat = 0.0
    }

    fun filter(x: Float, y: Float, timestampMs: Long): Pair<Float, Float> {
        if (!initialised) {
            initialised = true
            prevTimeMs = timestampMs
            xHat = x.toDouble()
            yHat = y.toDouble()
            dxHat = 0.0
            dyHat = 0.0
            return x to y
        }
        val dt = (timestampMs - prevTimeMs).coerceAtLeast(1L) / 1000.0
        prevTimeMs = timestampMs

        val rawDx = (x - xHat) / dt
        val rawDy = (y - yHat) / dt
        val dAlpha = alpha(dCutoff, dt)
        dxHat = dAlpha * rawDx + (1 - dAlpha) * dxHat
        dyHat = dAlpha * rawDy + (1 - dAlpha) * dyHat

        val cutoffX = minCutoff + beta * abs(dxHat)
        val cutoffY = minCutoff + beta * abs(dyHat)
        val aX = alpha(cutoffX, dt)
        val aY = alpha(cutoffY, dt)
        xHat = aX * x + (1 - aX) * xHat
        yHat = aY * y + (1 - aY) * yHat
        return xHat.toFloat() to yHat.toFloat()
    }

    private fun alpha(cutoff: Double, dt: Double): Double {
        val tau = 1.0 / (2.0 * PI * cutoff)
        return 1.0 / (1.0 + tau / dt)
    }
}
