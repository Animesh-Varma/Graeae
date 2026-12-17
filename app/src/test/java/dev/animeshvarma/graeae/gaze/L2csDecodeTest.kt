package dev.animeshvarma.graeae.gaze

import org.junit.Assert.assertEquals
import org.junit.Test

class L2csDecodeTest {

    @Test
    fun `bin 45 is zero degrees and bin 0 is minus 180`() {
        val zero = FloatArray(90).also { it[45] = 1f }
        assertEquals(0f, L2csDecode.decodeAngle(zero), 0.01f)
        val left = FloatArray(90).also { it[0] = 1f }
        assertEquals(-180f, L2csDecode.decodeAngle(left), 0.01f)
        val right = FloatArray(90).also { it[89] = 1f }
        assertEquals(176f, L2csDecode.decodeAngle(right), 0.01f)
    }

    @Test
    fun `peak between bins interpolates and unnormalised values are safe`() {
        val probs = FloatArray(90).also {
            it[60] = 0.5f
            it[61] = 0.5f
        }
        // bins 60/61 -> 60.5 * 4 - 180 = 62 degrees
        assertEquals(62f, L2csDecode.decodeAngle(probs), 0.01f)
        val scaled = FloatArray(90).also {
            it[60] = 5f
            it[61] = 5f
        }
        assertEquals(62f, L2csDecode.decodeAngle(scaled), 0.01f)
        assertEquals(0f, L2csDecode.decodeAngle(FloatArray(90)), 0.01f)
    }
}
