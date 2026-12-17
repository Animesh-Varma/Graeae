package dev.animeshvarma.graeae.gaze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlendshapeFeaturesTest {

    private fun baseScores() = mapOf(
        "eyeLookInLeft" to 0.5f,
        "eyeLookOutLeft" to 0.5f,
        "eyeLookUpLeft" to 0.5f,
        "eyeLookDownLeft" to 0.5f,
        "eyeLookInRight" to 0.5f,
        "eyeLookOutRight" to 0.5f,
        "eyeLookUpRight" to 0.5f,
        "eyeLookDownRight" to 0.5f,
        "eyeBlinkLeft" to 0.1f,
        "eyeBlinkRight" to 0.1f
    )

    @Test
    fun `neutral scores produce zero gaze vector with eyes open`() {
        val sample = BlendshapeFeatures.extract(baseScores())
        assertNotNull(sample)
        assertEquals(0f, sample!!.gx, 0.0001f)
        assertEquals(0f, sample.gy, 0.0001f)
        assertTrue(sample.eyesOpen)
    }

    @Test
    fun `look-in and look-up move the vector positively`() {
        // Looking to one side turns one eye inward and the other outward.
        val scores = baseScores() + mapOf(
            "eyeLookInLeft" to 0.9f,
            "eyeLookOutRight" to 0.9f,
            "eyeLookUpLeft" to 0.8f,
            "eyeLookUpRight" to 0.8f
        )
        val sample = BlendshapeFeatures.extract(scores)!!
        assertTrue(sample.gx > 0f)
        assertTrue(sample.gy > 0f)
    }

    @Test
    fun `look-out and look-down move the vector negatively`() {
        val scores = baseScores() + mapOf(
            "eyeLookOutLeft" to 0.9f,
            "eyeLookInRight" to 0.9f,
            "eyeLookDownLeft" to 0.8f,
            "eyeLookDownRight" to 0.8f
        )
        val sample = BlendshapeFeatures.extract(scores)!!
        assertTrue(sample.gx < 0f)
        assertTrue(sample.gy < 0f)
    }

    @Test
    fun `blink scores close the eyes`() {
        val scores = baseScores() + mapOf("eyeBlinkLeft" to 0.8f, "eyeBlinkRight" to 0.8f)
        val sample = BlendshapeFeatures.extract(scores)!!
        assertFalse(sample.eyesOpen)
    }

    @Test
    fun `missing blendshapes return null so the session can report no face`() {
        assertNull(BlendshapeFeatures.extract(null))
        assertNull(BlendshapeFeatures.extract(emptyMap()))
    }
}
