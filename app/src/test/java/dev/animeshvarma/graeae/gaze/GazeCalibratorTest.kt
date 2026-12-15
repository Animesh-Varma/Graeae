package dev.animeshvarma.graeae.gaze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GazeCalibratorTest {

    // Screen 1080x2400, 10% inset targets, unmirrored front camera:
    // image-right gx is the user's left, so screen x falls as gx rises.
    private val width = 1080f
    private val height = 2400f

    private fun trueX(gx: Float): Float = -1728f * gx + 1404f
    private fun trueY(gy: Float): Float = 4800f * gy - 1200f

    private fun synthetic(
        tl: Pair<Float, Float> = 0.75f to 0.30f,
        tr: Pair<Float, Float> = 0.25f to 0.30f,
        br: Pair<Float, Float> = 0.25f to 0.70f,
        bl: Pair<Float, Float> = 0.75f to 0.70f,
        centre: Pair<Float, Float> = 0.50f to 0.50f
    ): List<CalibrationPoint> {
        val targets = listOf(
            0.1f * width to 0.1f * height,
            0.9f * width to 0.1f * height,
            0.9f * width to 0.9f * height,
            0.1f * width to 0.9f * height,
            0.5f * width to 0.5f * height
        )
        val features = listOf(tl, tr, br, bl, centre)
        return features.mapIndexed { i, (gx, gy) ->
            CalibrationPoint(gx, gy, targets[i].first, targets[i].second)
        }
    }

    private fun success(points: List<CalibrationPoint>): GazeCalibration {
        val result = GazeCalibrator.solve(points, width, height)
        assertTrue("expected success, got $result", result is CalibrationResult.Success)
        return (result as CalibrationResult.Success).calibration
    }

    @Test
    fun `synthetic five-point data recovers the known affine`() {
        val calibration = success(synthetic())

        assertTrue("centre residual ${calibration.centreResidualPx}", calibration.centreResidualPx < 2.0)
        assertTrue("max residual ${calibration.maxResidualPx}", calibration.maxResidualPx < 2.0)

        val probes = listOf(0.6f to 0.4f, 0.5f to 0.5f, 0.3f to 0.65f, 0.75f to 0.3f)
        for ((gx, gy) in probes) {
            val (mx, my) = calibration.map(gx, gy)
            assertEquals(trueX(gx), mx, 2f)
            assertEquals(trueY(gy), my, 2f)
        }
    }

    @Test
    fun `rotated and sheared affine recovers the cross terms`() {
        // px depends on gy (bx) and py depends on gx (ay): only the centre point pins these down.
        fun px(gx: Float, gy: Float) = -1500f * gx + 350f * gy + 1150f
        fun py(gx: Float, gy: Float) = -500f * gx + 5200f * gy - 1350f
        val features = listOf(
            0.75f to 0.30f, // top-left
            0.25f to 0.30f, // top-right
            0.25f to 0.70f, // bottom-right
            0.75f to 0.70f, // bottom-left
            0.50f to 0.50f  // centre
        )
        val points = features.map { (gx, gy) -> CalibrationPoint(gx, gy, px(gx, gy), py(gx, gy)) }
        val calibration = success(points)

        for ((gx, gy) in listOf(0.6f to 0.4f, 0.3f to 0.65f, 0.5f to 0.5f, 0.7f to 0.55f)) {
            val (mx, my) = calibration.map(gx, gy)
            assertEquals(px(gx, gy), mx, 2f)
            assertEquals(py(gx, gy), my, 2f)
        }
    }

    @Test
    fun `small feature noise is tolerated`() {
        val noisy = synthetic().mapIndexed { i, p ->
            val dx = if (i % 2 == 0) 0.01f else -0.01f
            val dy = if (i % 3 == 0) -0.008f else 0.008f
            p.copy(gx = p.gx + dx, gy = p.gy + dy)
        }
        val calibration = success(noisy)
        val (mx, my) = calibration.map(0.5f, 0.5f)
        assertEquals(540f, mx, 60f)
        assertEquals(1200f, my, 60f)
    }

    @Test
    fun `mirrored horizontal features still calibrate to the same targets`() {
        // Swap the horizontal features: the live front buffer may be mirrored, so the
        // fitted x slope is positive. The affine was fitted to the real screen targets,
        // so it is valid and must not be rejected.
        val mirrored = synthetic(tl = 0.25f to 0.30f, tr = 0.75f to 0.30f, br = 0.75f to 0.70f, bl = 0.25f to 0.70f)
        val calibration = success(mirrored)
        val (tlX, tlY) = calibration.map(0.25f, 0.30f)
        assertEquals(108f, tlX, 2f)
        assertEquals(240f, tlY, 2f)
        val (trX, _) = calibration.map(0.75f, 0.30f)
        assertEquals(972f, trX, 2f)
    }

    @Test
    fun `vertically inverted features also calibrate when residuals fit`() {
        val invertedY = synthetic(tl = 0.75f to 0.70f, tr = 0.25f to 0.70f, br = 0.25f to 0.30f, bl = 0.75f to 0.30f)
        val calibration = success(invertedY)
        assertEquals(240f, calibration.map(0.75f, 0.70f).second, 2f)
        assertEquals(2160f, calibration.map(0.75f, 0.30f).second, 2f)
    }

    @Test
    fun `failure diagnostics carry the fitted coefficients and residuals`() {
        val bad = synthetic().mapIndexed { i, p -> if (i == 4) p.copy(screenX = p.screenX + 200f) else p }
        val result = GazeCalibrator.solve(bad, width, height)
        assertTrue(result is CalibrationResult.Failure)
        val diagnostics = (result as CalibrationResult.Failure).diagnostics
        assertTrue("diagnostics=$diagnostics", diagnostics.contains("coeffX=") && diagnostics.contains("centreResidual="))
    }

    @Test
    fun `too little eye movement is rejected`() {
        val flat = synthetic(tl = 0.50f to 0.50f, tr = 0.502f to 0.50f, br = 0.502f to 0.502f, bl = 0.50f to 0.502f)
        val result = GazeCalibrator.solve(flat, width, height)
        assertTrue(result is CalibrationResult.Failure)
        assertTrue((result as CalibrationResult.Failure).reason.contains("eye movement"))
    }

    @Test
    fun `centre outlier is rejected by the residual check`() {
        val bad = synthetic().mapIndexed { i, p ->
            if (i == 4) p.copy(screenX = p.screenX + 200f) else p
        }
        val result = GazeCalibrator.solve(bad, width, height)
        assertTrue(result is CalibrationResult.Failure)
        assertTrue((result as CalibrationResult.Failure).reason.contains("centre"))
    }

    @Test
    fun `fewer than five points are rejected`() {
        val result = GazeCalibrator.solve(synthetic().take(4), width, height)
        assertTrue(result is CalibrationResult.Failure)
    }

    @Test
    fun `horizontal sign moves the pointer the user's way`() {
        val calibration = success(synthetic())
        // At the top-left target the user looks to their left: image-right, larger gx, smaller screen x.
        val (leftX, _) = calibration.map(0.75f, 0.30f)
        val (rightX, _) = calibration.map(0.25f, 0.30f)
        assertTrue("left=$leftX right=$rightX", leftX < rightX)
        assertTrue(abs(leftX - 108f) < 3f)
        assertTrue(abs(rightX - 972f) < 3f)
    }

    @Test
    fun `vertical sign moves the pointer the user's way`() {
        val calibration = success(synthetic())
        val (_, topY) = calibration.map(0.5f, 0.30f)
        val (_, bottomY) = calibration.map(0.5f, 0.70f)
        assertTrue("top=$topY bottom=$bottomY", topY < bottomY)
    }
}
