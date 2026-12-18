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
    fun `per-eye ratios are kept separately before averaging`() {
        val sample = IrisFeatures.extract(
            face(
                rightIris = NormalizedPoint(0.36f, 0.50f), // tRight = 0.6
                leftIris = NormalizedPoint(0.68f, 0.50f) // tLeft = 0.8
            )
        )!!
        assertEquals(0.8f, sample.tLeft, 0.01f)
        assertEquals(0.6f, sample.tRight, 0.01f)
        assertEquals(0.7f, sample.gx, 0.01f)
    }

    @Test
    fun `pose face metrics and eye-look scores are carried through`() {
        val pose = HeadPose(yawDeg = 3.5f, pitchDeg = -2f, rollDeg = 1f, tx = 1f, ty = 2f, tz = 30f)
        val scores = mapOf(
            "eyeBlinkLeft" to 0.1f,
            "eyeBlinkRight" to 0.1f,
            "eyeLookInLeft" to 0.2f,
            "eyeLookOutLeft" to 0.3f,
            "eyeLookUpLeft" to 0.4f,
            "eyeLookDownLeft" to 0.5f,
            "eyeLookInRight" to 0.6f,
            "eyeLookOutRight" to 0.7f,
            "eyeLookUpRight" to 0.8f,
            "eyeLookDownRight" to 0.9f
        )
        val sample = IrisFeatures.extract(face(), scores, pose)!!
        assertEquals(pose, sample.pose)
        assertEquals(8, sample.eyeLook.size)
        assertEquals(0.2f, sample.eyeLook[0], 0.0001f)
        assertEquals(0.9f, sample.eyeLook[7], 0.0001f)
        val metrics = IrisFeatures.faceMetrics(face())
        assertEquals(metrics, sample.face)
        // The synthetic fixture's other landmarks sit at (0,0), so the full
        // bounding box spans x 0..0.7; check the helper on explicit points.
        val explicit = IrisFeatures.faceMetrics(
            listOf(NormalizedPoint(0.4f, 0.2f), NormalizedPoint(0.6f, 0.8f))
        )
        assertEquals(0.5f, explicit.centreX, 0.001f)
        assertEquals(0.5f, explicit.centreY, 0.001f)
        assertEquals(kotlin.math.hypot(0.2f, 0.6f), explicit.scale, 0.001f)
    }

    @Test
    fun `face pose decodes both row-major and column-major matrices`() {
        // Translation only: yaw/pitch/roll zero.
        val rowMajor = floatArrayOf(
            1f, 0f, 0f, 4f,
            0f, 1f, 0f, 5f,
            0f, 0f, 1f, 30f,
            0f, 0f, 0f, 1f
        )
        val rowPose = FacePose.fromMatrix(rowMajor)
        assertEquals(4f, rowPose.tx, 0.001f)
        assertEquals(5f, rowPose.ty, 0.001f)
        assertEquals(30f, rowPose.tz, 0.001f)
        assertEquals(0f, rowPose.yawDeg, 0.001f)

        // Same transform stored column-major (translation in the last column).
        val columnMajor = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            4f, 5f, 30f, 1f
        )
        val colPose = FacePose.fromMatrix(columnMajor)
        assertEquals(4f, colPose.tx, 0.001f)
        assertEquals(5f, colPose.ty, 0.001f)
        assertEquals(30f, colPose.tz, 0.001f)

        // A 15-degree yaw about the vertical axis produces a non-zero angle.
        val angle = Math.toRadians(15.0)
        val c = kotlin.math.cos(angle).toFloat()
        val s = kotlin.math.sin(angle).toFloat()
        val rotated = floatArrayOf(
            c, 0f, s, 0f,
            0f, 1f, 0f, 0f,
            -s, 0f, c, 0f,
            0f, 0f, 0f, 1f
        )
        val rotatedPose = FacePose.fromMatrix(rotated)
        assertEquals(15f, kotlin.math.abs(rotatedPose.yawDeg), 0.5f)
        assertEquals(HeadPose.NONE, FacePose.fromMatrix(null))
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
