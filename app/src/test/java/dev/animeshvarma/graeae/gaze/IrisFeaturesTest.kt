package dev.animeshvarma.graeae.gaze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IrisFeaturesTest {

    private fun face(
        rightIris: NormalizedPoint = NormalizedPoint(0.35f, 0.50f),
        leftIris: NormalizedPoint = NormalizedPoint(0.65f, 0.50f),
        lids: Float = 0.03f
    ): MutableList<NormalizedPoint> {
        val points = MutableList(478) { NormalizedPoint(0f, 0f) }
        // Subject's right eye (image-left): corners on the line y = 0.50
        points[33] = NormalizedPoint(0.30f, 0.50f)
        points[133] = NormalizedPoint(0.40f, 0.50f)
        points[159] = NormalizedPoint(0.35f, 0.50f - lids)
        points[145] = NormalizedPoint(0.35f, 0.50f + lids)
        points[468] = rightIris
        // Subject's left eye (image-right)
        points[362] = NormalizedPoint(0.60f, 0.50f)
        points[263] = NormalizedPoint(0.70f, 0.50f)
        points[386] = NormalizedPoint(0.65f, 0.50f - lids)
        points[374] = NormalizedPoint(0.65f, 0.50f + lids)
        points[473] = leftIris
        return points
    }

    @Test
    fun `centred irises on the corner line give the midpoint and zero vertical offset`() {
        val sample = IrisFeatures.extract(face())!!
        assertEquals(0.5f, sample.gx, 0.01f)
        assertEquals(0f, sample.gy, 0.01f)
        assertTrue(sample.eyesOpen)
    }

    @Test
    fun `moving both irises toward image-right raises gx`() {
        val sample = IrisFeatures.extract(
            face(
                rightIris = NormalizedPoint(0.38f, 0.50f),
                leftIris = NormalizedPoint(0.68f, 0.50f)
            )
        )!!
        assertEquals(0.8f, sample.gx, 0.02f)
        assertEquals(0f, sample.gy, 0.02f)
    }

    @Test
    fun `iris below the corner line is positive and above is negative`() {
        val down = IrisFeatures.extract(
            face(
                rightIris = NormalizedPoint(0.35f, 0.53f),
                leftIris = NormalizedPoint(0.65f, 0.53f)
            )
        )!!
        assertEquals(0.3f, down.gy, 0.02f)

        val up = IrisFeatures.extract(
            face(
                rightIris = NormalizedPoint(0.35f, 0.47f),
                leftIris = NormalizedPoint(0.65f, 0.47f)
            )
        )!!
        assertEquals(-0.3f, up.gy, 0.02f)
    }

    @Test
    fun `eyelid movement does not change the vertical feature`() {
        val relaxed = IrisFeatures.extract(
            face(
                rightIris = NormalizedPoint(0.35f, 0.52f),
                leftIris = NormalizedPoint(0.65f, 0.52f),
                lids = 0.04f
            )
        )!!
        val squinting = IrisFeatures.extract(
            face(
                rightIris = NormalizedPoint(0.35f, 0.52f),
                leftIris = NormalizedPoint(0.65f, 0.52f),
                lids = 0.005f
            )
        )!!
        assertEquals(relaxed.gy, squinting.gy, 0.0001f)
        assertEquals(relaxed.gx, squinting.gx, 0.0001f)
    }

    @Test
    fun `both eyes are averaged`() {
        val sample = IrisFeatures.extract(
            face(
                rightIris = NormalizedPoint(0.36f, 0.50f), // fraction 0.6
                leftIris = NormalizedPoint(0.68f, 0.50f) // fraction 0.8
            )
        )!!
        assertEquals(0.7f, sample.gx, 0.02f)
    }

    @Test
    fun `a rolled corner line keeps the perpendicular sign`() {
        // Right eye corners tilt down toward image-right; iris below the line.
        val points = face()
        points[33] = NormalizedPoint(0.30f, 0.49f)
        points[133] = NormalizedPoint(0.40f, 0.51f)
        points[468] = NormalizedPoint(0.35f, 0.54f)
        val sample = IrisFeatures.extract(points)!!
        assertTrue("gy=${sample.gy}", sample.gy > 0f)
    }

    @Test
    fun `eye blendshapes gate openness`() {
        val closed = IrisFeatures.extract(
            face(),
            blendshapes = mapOf("eyeBlinkLeft" to 0.9f, "eyeBlinkRight" to 0.8f)
        )!!
        assertFalse(closed.eyesOpen)

        val open = IrisFeatures.extract(
            face(),
            blendshapes = mapOf("eyeBlinkLeft" to 0.1f, "eyeBlinkRight" to 0.1f)
        )!!
        assertTrue(open.eyesOpen)
    }

    @Test
    fun `missing or degenerate landmarks yield null`() {
        assertNull(IrisFeatures.extract(List(100) { NormalizedPoint(0.5f, 0.5f) }))

        val degenerate = face()
        degenerate[133] = degenerate[33]
        degenerate[263] = degenerate[362]
        assertNull(IrisFeatures.extract(degenerate))
    }

    @Test
    fun `one degenerate eye falls back to the other`() {
        val points = face(leftIris = NormalizedPoint(0.68f, 0.50f))
        points[133] = points[33] // right eye has no width
        val sample = IrisFeatures.extract(points)
        assertNotNull(sample)
        assertEquals(0.8f, sample!!.gx, 0.02f)
    }
}
