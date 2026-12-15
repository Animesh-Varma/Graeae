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
    fun `calibration passes exactly through all five points`() {
        val points = synthetic()
        val calibration = success(points)

        assertEquals(0.0, calibration.centreResidualPx, 0.0)
        assertEquals(0.0, calibration.maxResidualPx, 0.0)

        val targets = listOf(
            108f to 240f, 972f to 240f, 972f to 2160f, 108f to 2160f, 540f to 1200f
        )
        val features = listOf(
            0.75f to 0.30f, 0.25f to 0.30f, 0.25f to 0.70f, 0.75f to 0.70f, 0.50f to 0.50f
        )
        for (i in features.indices) {
            val (mx, my) = calibration.map(features[i].first, features[i].second)
            assertEquals(targets[i].first, mx, 0.5f)
            assertEquals(targets[i].second, my, 0.5f)
        }
    }

    @Test
    fun `affine-sampled data is reproduced between the calibration points`() {
        val calibration = success(synthetic())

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
    fun `small feature noise keeps the centre near the middle`() {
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
    fun `live-like nonlinear warp maps each point to its own target`() {
        // The Pixel 9 shape that broke the global affine: row spans differ and the
        // centre is off the corner prediction, but every point maps to its target.
        val points = listOf(
            CalibrationPoint(0.5324f, -0.0540f, 108f, 219f),
            CalibrationPoint(0.4971f, -0.0558f, 972f, 219f),
            CalibrationPoint(0.5031f, -0.0298f, 972f, 1969f),
            CalibrationPoint(0.5270f, -0.0298f, 108f, 1969f),
            CalibrationPoint(0.5198f, -0.0468f, 540f, 1094f)
        )
        val calibration = success(points)
        for (p in points) {
            val (mx, my) = calibration.map(p.gx, p.gy)
            assertEquals(p.screenX, mx, 0.5f)
            assertEquals(p.screenY, my, 0.5f)
        }
    }

    @Test
    fun `map is continuous across shared triangle edges`() {
        val calibration = success(synthetic())
        // Shared edge between the top triangle and the right triangle runs from
        // TR (0.25,0.30) to the centre (0.5,0.5); probe just either side of its middle.
        val edgeMidX = 0.375f
        val edgeMidY = 0.40f
        val (ax, ay) = calibration.map(edgeMidX - 0.001f, edgeMidY)
        val (bx, by) = calibration.map(edgeMidX + 0.001f, edgeMidY)
        assertEquals(ax, bx, 5f)
        assertEquals(ay, by, 5f)
    }

    @Test
    fun `points outside the quad extrapolate from the nearest triangle`() {
        val calibration = success(synthetic())
        val (insideX, insideY) = calibration.map(0.26f, 0.31f)
        val (outsideX, outsideY) = calibration.map(0.20f, 0.28f)
        // Same triangle, same direction: extrapolation continues outward, sanely bounded.
        assertTrue("outside=($outsideX,$outsideY) inside=($insideX,$insideY)", outsideX > insideX)
        assertTrue(outsideX < 972f + 500f && outsideY < 240f + 500f)
        assertTrue(outsideX.isFinite() && outsideY.isFinite())
    }

    @Test
    fun `centre outside the corner quad is rejected`() {
        val bad = synthetic(centre = 0.05f to 0.05f)
        val result = GazeCalibrator.solve(bad, width, height)
        assertTrue(result is CalibrationResult.Failure)
        assertTrue((result as CalibrationResult.Failure).reason.contains("outside"))
    }

    @Test
    fun `collapsed corners are rejected as degenerate`() {
        val degenerate = synthetic(
            tl = 0.5f to 0.5f, tr = 0.5f to 0.5f,
            br = 0.25f to 0.70f, bl = 0.75f to 0.70f
        )
        val result = GazeCalibrator.solve(degenerate, width, height)
        assertTrue(result is CalibrationResult.Failure)
        assertTrue((result as CalibrationResult.Failure).reason.contains("Degenerate") ||
            (result as CalibrationResult.Failure).reason.contains("outside"))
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
    fun `failure diagnostics describe the geometry`() {
        val bad = synthetic(centre = 0.05f to 0.05f)
        val result = GazeCalibrator.solve(bad, width, height)
        assertTrue(result is CalibrationResult.Failure)
        val diagnostics = (result as CalibrationResult.Failure).diagnostics
        assertTrue("diagnostics=$diagnostics", diagnostics.contains("centre="))
    }

    @Test
    fun `success diagnostics describe the exact fit`() {
        val diagnostics = success(synthetic()).diagnostics
        assertTrue("diagnostics=$diagnostics", diagnostics.contains("exact fit") && diagnostics.contains("centreInsideQuad=true"))
    }

    @Test
    fun `too little eye movement is rejected`() {
        val flat = synthetic(tl = 0.50f to 0.50f, tr = 0.502f to 0.50f, br = 0.502f to 0.502f, bl = 0.50f to 0.502f)
        val result = GazeCalibrator.solve(flat, width, height)
        assertTrue(result is CalibrationResult.Failure)
        assertTrue((result as CalibrationResult.Failure).reason.contains("eye movement"))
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
