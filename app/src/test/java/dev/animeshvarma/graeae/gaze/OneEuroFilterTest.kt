package dev.animeshvarma.graeae.gaze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OneEuroFilterTest {

    @Test
    fun `first sample passes through and constant input stays put`() {
        val filter = OneEuroFilter()
        val first = filter.filter(100f, 200f, 0L)
        assertEquals(100f, first.first, 0.001f)
        assertEquals(200f, first.second, 0.001f)

        var last = first
        for (i in 1..30) last = filter.filter(100f, 200f, i * 33L)
        assertEquals(100f, last.first, 0.01f)
        assertEquals(200f, last.second, 0.01f)
    }

    @Test
    fun `jitter at rest is attenuated`() {
        val filter = OneEuroFilter()
        var minOut = Float.MAX_VALUE
        var maxOut = -Float.MAX_VALUE
        for (i in 0 until 100) {
            val raw = if (i % 2 == 0) 90f else 110f
            val (out, _) = filter.filter(raw, 100f, i * 33L)
            // Ignore the first 80 frames of convergence.
            if (i >= 80) {
                if (out < minOut) minOut = out
                if (out > maxOut) maxOut = out
            }
        }
        // Input swings 20px peak-to-peak; the filtered pointer must swing much less.
        assertTrue("output range ${maxOut - minOut}", maxOut - minOut < 8f)
    }

    @Test
    fun `a step is followed quickly`() {
        val filter = OneEuroFilter()
        var t = 0L
        filter.filter(0f, 0f, t)
        for (i in 1..10) filter.filter(0f, 0f, (i * 33L).also { t = it })
        val (afterStep, _) = filter.filter(600f, 0f, t + 33L)
        assertTrue("only moved $afterStep", afterStep > 300f)
    }

    @Test
    fun `beta makes the filter speed-adaptive above the noise floor`() {
        fun step(beta: Double): Float {
            // Disable the raw-step fast-path so only beta differs.
            val filter = OneEuroFilter(betaPerUnit = beta, fastOnStep = 10.0)
            var t = 0L
            filter.filter(0f, 0f, t)
            for (i in 1..10) filter.filter(0f, 0f, (i * 33L).also { t = it })
            return filter.filter(200f, 0f, t + 33L).first
        }
        val slow = step(beta = 0.0)
        val fast = step(beta = 20.0)
        assertTrue("beta=0 moved $slow, beta=20 moved $fast", fast > slow)
    }

    @Test
    fun `saccade fast-path opens the cutoff immediately for a large raw step`() {
        fun step(fastOnStep: Double): Float {
            val filter = OneEuroFilter(fastOnStep = fastOnStep)
            var t = 0L
            filter.filter(0f, 0f, t)
            for (i in 1..10) filter.filter(0f, 0f, (i * 33L).also { t = it })
            return filter.filter(200f, 0f, t + 33L).first
        }
        val gated = step(fastOnStep = 0.025)
        val ungated = step(fastOnStep = 10.0)
        assertTrue("gated=$gated ungated=$ungated", gated > ungated)
    }

    @Test
    fun `gap longer than 250ms resets the filter`() {
        val filter = OneEuroFilter()
        filter.filter(0f, 0f, 0L)
        filter.filter(500f, 500f, 33L)
        val (x, y) = filter.filter(900f, 400f, 1_000L)
        assertEquals(900f, x, 0.001f)
        assertEquals(400f, y, 0.001f)
    }

    @Test
    fun `small steady jitter is smoothed to sub-pixel motion`() {
        val filter = OneEuroFilter()
        var minOut = Float.MAX_VALUE
        var maxOut = -Float.MAX_VALUE
        for (i in 0 until 120) {
            val raw = if (i % 2 == 0) 496f else 504f // 8px peak-to-peak jitter
            val (out, _) = filter.filter(raw, 500f, i * 33L)
            if (i >= 90) {
                if (out < minOut) minOut = out
                if (out > maxOut) maxOut = out
            }
        }
        assertTrue("output range ${maxOut - minOut}", maxOut - minOut < 1.5f)
    }

    @Test
    fun `reset restores pass-through behaviour`() {
        val filter = OneEuroFilter()
        filter.filter(0f, 0f, 0L)
        filter.filter(500f, 500f, 33L)
        filter.reset()
        val (x, y) = filter.filter(42f, 43f, 66L)
        assertEquals(42f, x, 0.001f)
        assertEquals(43f, y, 0.001f)
    }
}
