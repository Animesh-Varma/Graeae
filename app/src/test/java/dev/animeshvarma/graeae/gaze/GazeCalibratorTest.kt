package dev.animeshvarma.graeae.gaze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class GazeCalibratorTest {

    // Screen 1080x2400, 10/50/90% 3x3 targets, unmirrored front camera:
    // image-right gx is the user's left, so screen x falls as gx rises.
    private val width = 1080f
    private val height = 2400f

    private fun trueX(gx: Float): Float = -1728f * gx + 1404f
    private fun trueY(gy: Float): Float = 4800f * gy - 1200f

    private val gridTargets: List<Pair<Float, Float>> = buildList {
        val xs = listOf(0.1f, 0.5f, 0.9f).map { it * width }
        val ys = listOf(0.1f, 0.5f, 0.9f).map { it * height }
        for (y in ys) for (x in xs) add(x to y)
    }

    private val gridFeatures: List<Pair<Float, Float>> = listOf(
        0.75f to 0.30f, 0.50f to 0.30f, 0.25f to 0.30f,
        0.75f to 0.50f, 0.50f to 0.50f, 0.25f to 0.50f,
        0.75f to 0.70f, 0.50f to 0.70f, 0.25f to 0.70f
    )

    private fun sampleFor(
        gx: Float,
        gy: Float,
        pose: HeadPose = HeadPose.NONE,
        face: FaceMetrics = FaceMetrics.NONE
    ): GazeSample = GazeSample(
        gx = gx,
        gy = gy,
        tLeft = gx,
        vLeft = gy,
        tRight = gx,
        vRight = gy,
        pose = pose,
        face = face
    )

    private fun synthetic(
        features: List<Pair<Float, Float>> = gridFeatures,
        targets: List<Pair<Float, Float>> = gridTargets
    ): List<CalibrationPoint> = features.indices.map { i ->
        CalibrationPoint(
            sampleFor(features[i].first, features[i].second),
            targets[i].first,
            targets[i].second
        )
    }

    private fun success(points: List<CalibrationPoint>): GazeCalibration {
        val result = GazeCalibrator.solve(points, width, height)
        assertTrue("expected success, got $result", result is CalibrationResult.Success)
        return (result as CalibrationResult.Success).calibration
    }

    @Test
    fun `nine-point ridge calibration maps the grid and reports leave-one-out error`() {
        val calibration = success(synthetic())

        val probes = listOf(
            0.75f to 0.30f, 0.50f to 0.30f, 0.25f to 0.30f,
            0.75f to 0.50f, 0.50f to 0.50f, 0.25f to 0.50f,
            0.75f to 0.70f, 0.50f to 0.70f, 0.25f to 0.70f
        )
        for ((gx, gy) in probes) {
            val (mx, my) = calibration.map(sampleFor(gx, gy))
            assertEquals(trueX(gx), mx, 30f)
            assertEquals(trueY(gy), my, 30f)
        }
        assertTrue("loo=${calibration.looResidualPx}", calibration.looResidualPx < 120.0)
        assertTrue("max=${calibration.maxResidualPx}", calibration.maxResidualPx < 300.0)
        assertTrue("diagnostics=${calibration.diagnostics}", calibration.diagnostics.contains("ridge"))
        assertTrue("diagnostics=${calibration.diagnostics}", calibration.diagnostics.contains("LOO"))
    }

    @Test
    fun `affine-sampled data is reproduced between the calibration points`() {
        val calibration = success(synthetic())

        val probes = listOf(0.6f to 0.4f, 0.5f to 0.5f, 0.3f to 0.65f, 0.75f to 0.3f, 0.2f to 0.42f)
        for ((gx, gy) in probes) {
            val (mx, my) = calibration.map(sampleFor(gx, gy))
            assertEquals(trueX(gx), mx, 35f)
            assertEquals(trueY(gy), my, 35f)
        }
    }

    @Test
    fun `rotated and sheared affine recovers cross terms`() {
        fun px(gx: Float, gy: Float) = -1500f * gx + 350f * gy + 1150f
        fun py(gx: Float, gy: Float) = -500f * gx + 5200f * gy - 1350f
        val points = gridFeatures.map { (gx, gy) ->
            CalibrationPoint(sampleFor(gx, gy), px(gx, gy), py(gx, gy))
        }
        val calibration = success(points)
        for ((gx, gy) in listOf(0.6f to 0.4f, 0.3f to 0.65f, 0.5f to 0.5f, 0.7f to 0.55f, 0.35f to 0.35f)) {
            val (mx, my) = calibration.map(sampleFor(gx, gy))
            assertEquals(px(gx, gy), mx, 35f)
            assertEquals(py(gx, gy), my, 35f)
        }
    }

    @Test
    fun `small feature noise keeps the centre near the middle`() {
        val noisy = synthetic().mapIndexed { i, p ->
            val dx = if (i % 2 == 0) 0.01f else -0.01f
            val dy = if (i % 3 == 0) -0.008f else 0.008f
            p.copy(
                sample = sampleFor(p.gx + dx, p.gy + dy)
            )
        }
        val calibration = success(noisy)
        val (mx, my) = calibration.map(sampleFor(0.5f, 0.5f))
        assertEquals(540f, mx, 120f)
        assertEquals(1200f, my, 180f)
    }

    @Test
    fun `map is smooth across the old triangle edges`() {
        val calibration = success(synthetic())
        val (ax, ay) = calibration.map(sampleFor(0.375f - 0.001f, 0.40f))
        val (bx, by) = calibration.map(sampleFor(0.375f + 0.001f, 0.40f))
        assertTrue("adjacent features jumped by ${hypot(ax - bx, ay - by)}px", hypot(ax - bx, ay - by) < 5f)
    }

    @Test
    fun `points outside the calibrated grid stay finite and continue outward`() {
        val calibration = success(synthetic())
        val (insideX, insideY) = calibration.map(sampleFor(0.26f, 0.31f))
        val (outsideX, outsideY) = calibration.map(sampleFor(0.20f, 0.28f))
        assertTrue("outside=($outsideX,$outsideY) inside=($insideX,$insideY)", outsideX > insideX)
        assertTrue(outsideX.isFinite() && outsideY.isFinite())
    }

    @Test
    fun `head pose is learned once anchors supply enough samples and compensates posture change`() {
        // The true screen point depends on iris position plus head yaw:
        // x = -1728*t + 1404 + 20*yaw. Pose terms stay disabled at the base 9
        // points and switch on once at least 15 samples exist; here 18 points
        // (9 base + 9 anchors) with independent yaw variation pin yaw down.
        val yawPattern = listOf(
            -6f, 2f, 6f,
            5f, -3f, -5f,
            -4f, 4f, 1f
        )
        val points = gridFeatures.mapIndexed { i, (gx, gy) ->
            val baseYaw = yawPattern[i]
            listOf(baseYaw, -baseYaw).map { yaw ->
                val pose = HeadPose(yawDeg = yaw, pitchDeg = (i % 3 - 1) * 2f)
                val x = trueX(gx) + 20f * yaw
                CalibrationPoint(sampleFor(gx, gy, pose = pose), x, trueY(gy))
            }
        }.flatten()
        assertEquals(18, points.size)
        val calibration = success(points)
        assertTrue(
            "expected pose tier in diagnostics: ${calibration.diagnostics}",
            calibration.diagnostics.contains("pose")
        )

        // Same iris position, two different head yaws: predictions must differ
        // in the direction the calibration learned.
        val (xNeg, _) = calibration.map(sampleFor(0.5f, 0.5f, pose = HeadPose(yawDeg = -5f)))
        val (xPos, _) = calibration.map(sampleFor(0.5f, 0.5f, pose = HeadPose(yawDeg = 5f)))
        assertTrue("expected yaw compensation, xNeg=$xNeg xPos=$xPos", abs(xPos - xNeg) > 20f)
    }

    @Test
    fun `pose and other noisy features cannot move the base nine-point map`() {
        // Regression for d83e4ef: with only 9 samples, pose/eye-look/face
        // variation must not get coefficients that throw the pointer off.
        val noisy = gridFeatures.mapIndexed { i, (gx, gy) ->
            val pose = HeadPose(
                yawDeg = (i * 7 % 11 - 5) * 1.5f,
                pitchDeg = (i * 5 % 9 - 4) * 1.2f,
                rollDeg = (i % 3 - 1) * 0.8f
            )
            val face = FaceMetrics(0.4f + i * 0.01f, 0.5f - i * 0.01f, 0.6f + i * 0.005f)
            val look = List(8) { k -> 0.05f * ((i + k) % 5) }
            CalibrationPoint(
                sampleFor(gx, gy, pose = pose, face = face).copy(eyeLook = look),
                gridTargets[i].first,
                gridTargets[i].second
            )
        }
        val calibration = success(noisy)
        assertTrue(
            "base 9-point tier should be iris-only: ${calibration.diagnostics}",
            calibration.diagnostics.contains("tier=iris4")
        )
        // Huge pose/eye-look shifts at the centre must not move the prediction.
        val wild = sampleFor(0.5f, 0.5f, pose = HeadPose(yawDeg = 25f, pitchDeg = -20f))
            .copy(eyeLook = List(8) { 0.9f }, face = FaceMetrics(0.9f, 0.1f, 0.9f))
        val (mx, my) = calibration.map(wild)
        assertEquals(540f, mx, 60f)
        assertEquals(1200f, my, 180f)
    }

    @Test
    fun `mirrored horizontal features still calibrate to the same targets`() {
        val mirroredFeatures = gridFeatures.map { (gx, gy) -> (1f - gx) to gy }
        val calibration = success(synthetic(features = mirroredFeatures))
        val (tlX, tlY) = calibration.map(sampleFor(0.25f, 0.30f))
        assertEquals(108f, tlX, 35f)
        assertEquals(240f, tlY, 35f)
        val (trX, _) = calibration.map(sampleFor(0.75f, 0.30f))
        assertEquals(972f, trX, 35f)
    }

    @Test
    fun `vertically inverted features also calibrate`() {
        val invertedFeatures = gridFeatures.map { (gx, gy) -> gx to (1f - gy) }
        val calibration = success(synthetic(features = invertedFeatures))
        assertEquals(240f, calibration.map(sampleFor(0.75f, 0.70f)).second, 35f)
        assertEquals(2160f, calibration.map(sampleFor(0.75f, 0.30f)).second, 35f)
    }

    @Test
    fun `failure diagnostics describe the geometry`() {
        val flat = gridFeatures.map { (gx, gy) -> (gx * 0.001f + 0.5f) to (gy * 0.001f + 0.5f) }
        val result = GazeCalibrator.solve(synthetic(features = flat), width, height)
        assertTrue(result is CalibrationResult.Failure)
        val diagnostics = (result as CalibrationResult.Failure).diagnostics
        assertTrue("diagnostics=$diagnostics", diagnostics.contains("rangeGx="))
    }

    @Test
    fun `too little eye movement is rejected`() {
        val flatFeatures = gridFeatures.map { (gx, gy) -> (0.5f + gx * 0.002f) to (0.5f + gy * 0.002f) }
        val result = GazeCalibrator.solve(synthetic(features = flatFeatures), width, height)
        assertTrue(result is CalibrationResult.Failure)
        assertTrue((result as CalibrationResult.Failure).reason.contains("eye movement"))
    }

    @Test
    fun `fewer than nine points are rejected`() {
        val result = GazeCalibrator.solve(synthetic().take(8), width, height)
        assertTrue(result is CalibrationResult.Failure)
        assertTrue((result as CalibrationResult.Failure).reason.contains("9"))
    }

    @Test
    fun `collapsed feature geometry is rejected as degenerate`() {
        val flatFeatures = List(9) { 0.5f to 0.5f }
        val result = GazeCalibrator.solve(synthetic(features = flatFeatures), width, height)
        assertTrue(result is CalibrationResult.Failure)
    }

    @Test
    fun `zoned grid passes slice gates and logs centre inner and edge LOO`() {
        val zoned = synthetic().mapIndexed { i, p ->
            val zone = when (i) {
                4 -> CalibrationZone.CENTRE
                1, 3, 5, 7 -> CalibrationZone.INNER
                else -> CalibrationZone.EDGE
            }
            p.copy(
                weight = when (zone) {
                    CalibrationZone.CENTRE -> 1.5f
                    CalibrationZone.INNER -> 1.25f
                    else -> 1.0f
                },
                zone = zone
            )
        }
        val calibration = success(zoned)
        val diag = calibration.diagnostics
        assertTrue("diagnostics=$diag", diag.contains("inner=") && diag.contains("edge="))
        assertTrue("edge=${calibration.edgeResidualPx}", calibration.edgeResidualPx > 0.0)
    }

    @Test
    fun `noisy perimeter samples fail the edge slice gate`() {
        val noisyEdges = synthetic().mapIndexed { i, p ->
            val isEdge = i == 0 || i == 2 || i == 6 || i == 8
            val zone = if (i == 4) CalibrationZone.CENTRE else if (isEdge) CalibrationZone.EDGE else CalibrationZone.INNER
            // Non-affine per-corner noise so a linear map cannot absorb it.
            val noise = when (i) {
                0 -> 0.12f to 0.10f
                2 -> -0.06f to 0.04f
                6 -> 0.07f to -0.11f
                8 -> -0.04f to -0.06f
                else -> 0f to 0f
            }
            val dx = noise.first
            val dy = noise.second
            p.copy(
                sample = sampleFor(p.gx + dx, p.gy + dy),
                weight = if (zone == CalibrationZone.CENTRE) 1.5f else if (zone == CalibrationZone.INNER) 1.25f else 1f,
                zone = zone
            )
        }
        val result = GazeCalibrator.solve(noisyEdges, width, height)
        assertTrue("expected slice gate failure, got $result", result is CalibrationResult.Failure)
        val failure = result as CalibrationResult.Failure
        assertTrue("reason=${failure.reason}", failure.reason.contains("looks off"))
        assertTrue("diagnostics=${failure.diagnostics}", failure.diagnostics.contains("edge="))
    }

    @Test
    fun `pose tier is not selected when head pose does not vary`() {
        // 18 points with constant pose: the pose tier must stay inactive.
        val doubled = gridFeatures.flatMap { (gx, gy) ->
            listOf(
                CalibrationPoint(sampleFor(gx, gy), trueX(gx), trueY(gy)),
                CalibrationPoint(sampleFor(gx, gy), trueX(gx), trueY(gy))
            )
        }
        val calibration = success(doubled)
        assertTrue(
            "expected iris-only tier: ${calibration.diagnostics}",
            calibration.diagnostics.contains("tier=iris4") && !calibration.diagnostics.contains("pose")
        )
    }

    @Test
    fun `horizontal and vertical signs move the pointer the user's way`() {
        val calibration = success(synthetic())
        val (leftX, _) = calibration.map(sampleFor(0.75f, 0.30f))
        val (rightX, _) = calibration.map(sampleFor(0.25f, 0.30f))
        assertTrue("left=$leftX right=$rightX", leftX < rightX)
        val (_, topY) = calibration.map(sampleFor(0.5f, 0.30f))
        val (_, bottomY) = calibration.map(sampleFor(0.5f, 0.70f))
        assertTrue("top=$topY bottom=$bottomY", topY < bottomY)
    }
}
