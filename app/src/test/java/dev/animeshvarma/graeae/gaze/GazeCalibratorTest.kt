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
    fun `real Pixel 9 17-point Standard calibration succeeds with relaxed hard gates`() {
        fun realPoint(
            tL: Float, vL: Float, tR: Float, vR: Float,
            yaw: Float, pitch: Float, fx: Float, fy: Float, scale: Float,
            x: Float, y: Float, zone: CalibrationZone, weight: Float
        ) = CalibrationPoint(
            GazeSample(
                gx = (tL + tR) / 2f, gy = (vL + vR) / 2f,
                tLeft = tL, vLeft = vL, tRight = tR, vRight = vR,
                pose = HeadPose(yawDeg = yaw, pitchDeg = pitch),
                face = FaceMetrics(fx, fy, scale)
            ),
            x, y, weight, zone
        )
        // Actual 23 Dec Pixel 9 capture that failed the old strict slice gates.
        val points = listOf(
            realPoint(0.5511f, -0.0463f, 0.4574f, -0.0401f, -2.1f, -7.9f, 0.473f, 0.649f, 0.760f, 540f, 1094f, CalibrationZone.CENTRE, 1.5f),
            realPoint(0.5491f, -0.0706f, 0.4743f, -0.0627f, -2.3f, -10.5f, 0.477f, 0.638f, 0.758f, 60f, 70f, CalibrationZone.EDGE, 1f),
            realPoint(0.5431f, -0.0725f, 0.4520f, -0.0652f, -3.9f, -11.7f, 0.467f, 0.630f, 0.749f, 540f, 55f, CalibrationZone.EDGE, 1f),
            realPoint(0.5207f, -0.0768f, 0.4229f, -0.0696f, -3.4f, -11.4f, 0.469f, 0.629f, 0.752f, 1020f, 70f, CalibrationZone.EDGE, 1f),
            realPoint(0.5274f, -0.0694f, 0.4274f, -0.0653f, -3.5f, -10.0f, 0.477f, 0.634f, 0.753f, 1036f, 547f, CalibrationZone.EDGE, 1f),
            realPoint(0.5312f, -0.0514f, 0.4358f, -0.0488f, -3.5f, -9.1f, 0.469f, 0.639f, 0.758f, 1036f, 1094f, CalibrationZone.EDGE, 1f),
            realPoint(0.5319f, -0.0388f, 0.4399f, -0.0351f, -3.5f, -9.1f, 0.466f, 0.643f, 0.760f, 1036f, 1641f, CalibrationZone.EDGE, 1f),
            realPoint(0.5333f, -0.0340f, 0.4567f, -0.0313f, -3.8f, -10.7f, 0.475f, 0.640f, 0.755f, 1020f, 2118f, CalibrationZone.EDGE, 1f),
            realPoint(0.5528f, -0.0338f, 0.4808f, -0.0313f, -4.1f, -12.2f, 0.475f, 0.636f, 0.748f, 540f, 2133f, CalibrationZone.EDGE, 1f),
            realPoint(0.5662f, -0.0347f, 0.5063f, -0.0318f, -4.2f, -13.8f, 0.479f, 0.634f, 0.739f, 60f, 2118f, CalibrationZone.EDGE, 1f),
            realPoint(0.5725f, -0.0384f, 0.5100f, -0.0353f, -4.2f, -13.8f, 0.477f, 0.635f, 0.740f, 44f, 1641f, CalibrationZone.EDGE, 1f),
            realPoint(0.5776f, -0.0448f, 0.5045f, -0.0412f, -3.7f, -13.2f, 0.476f, 0.634f, 0.741f, 44f, 1094f, CalibrationZone.EDGE, 1f),
            realPoint(0.5705f, -0.0578f, 0.5077f, -0.0539f, -3.7f, -13.1f, 0.476f, 0.631f, 0.743f, 44f, 547f, CalibrationZone.EDGE, 1f),
            realPoint(0.5556f, -0.0578f, 0.4813f, -0.0545f, -3.6f, -13.1f, 0.479f, 0.632f, 0.742f, 324f, 656f, CalibrationZone.INNER, 1.25f),
            realPoint(0.5400f, -0.0560f, 0.4578f, -0.0537f, -3.6f, -12.9f, 0.480f, 0.632f, 0.743f, 756f, 656f, CalibrationZone.INNER, 1.25f),
            realPoint(0.5432f, -0.0418f, 0.4693f, -0.0383f, -3.8f, -13.3f, 0.486f, 0.636f, 0.741f, 756f, 1532f, CalibrationZone.INNER, 1.25f),
            realPoint(0.5624f, -0.0411f, 0.4927f, -0.0364f, -3.8f, -13.3f, 0.487f, 0.635f, 0.740f, 324f, 1532f, CalibrationZone.INNER, 1.25f)
        )
        val result = GazeCalibrator.solve(points, width, height, CalibrationTier.IRIS4_POSE)
        assertTrue("expected real capture to pass, got $result", result is CalibrationResult.Success)
        val cal = (result as CalibrationResult.Success).calibration
        assertTrue("diagnostics=${cal.diagnostics}", cal.diagnostics.contains("tier=iris4"))
        assertTrue("edge=${cal.edgeResidualPx}", cal.edgeResidualPx < GazeCalibrator.EDGE_LOO_LIMIT_FRACTION * width)
        assertTrue("centre=${cal.centreResidualPx}", cal.centreResidualPx < GazeCalibrator.CENTRE_LOO_LIMIT_FRACTION * width)
        assertTrue("diagnostics=${cal.diagnostics}", cal.diagnostics.contains("softWarnings="))
    }

    @Test
    fun `detailed 25-point preset enables squares tier and standard does not`() {
        val points = ArrayList<CalibrationPoint>()
        val xs = listOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f).map { it * width }
        val ys = listOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f).map { it * height }
        for (row in 0 until 5) for (col in 0 until 5) {
            val gx = 0.75f - 0.5f * col / 4f
            val gy = 0.30f + 0.4f * row / 4f
            val tx = trueX(gx) + 700f * (gy - 0.5f) * (gy - 0.5f)
            val ty = trueY(gy) + 500f * (gx - 0.5f) * (gx - 0.5f)
            val zone = when {
                row == 2 && col == 2 -> CalibrationZone.CENTRE
                row == 0 || row == 4 || col == 0 || col == 4 -> CalibrationZone.EDGE
                else -> CalibrationZone.INNER
            }
            val weight = when (zone) {
                CalibrationZone.CENTRE -> 1.5f
                CalibrationZone.INNER -> 1.25f
                else -> 1f
            }
            points += CalibrationPoint(sampleFor(gx, gy), tx, ty, weight, zone)
        }
        val detailed = GazeCalibrator.solve(points, width, height, CalibrationTier.IRIS4_POSE_SQUARES)
        assertTrue("detailed should succeed: $detailed", detailed is CalibrationResult.Success)
        val detailedCal = (detailed as CalibrationResult.Success).calibration
        assertTrue("diagnostics=${detailedCal.diagnostics}", detailedCal.diagnostics.contains("squares4"))

        val standard = GazeCalibrator.solve(points, width, height, CalibrationTier.IRIS4_POSE)
        assertTrue("standard should succeed: $standard", standard is CalibrationResult.Success)
        val standardCal = (standard as CalibrationResult.Success).calibration
        assertTrue("standard must not use squares: ${standardCal.diagnostics}", !standardCal.diagnostics.contains("squares4"))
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

    @Test
    fun `fast five-point iris4 linear solve succeeds and maps the corners`() {
        val features = listOf(
            0.5f to 0.5f,
            0.75f to 0.3f, 0.25f to 0.3f,
            0.25f to 0.7f, 0.75f to 0.7f
        )
        val targets = features.map { (gx, gy) -> trueX(gx) to trueY(gy) }
        val points = features.indices.map { i ->
            CalibrationPoint(
                sampleFor(features[i].first, features[i].second),
                targets[i].first,
                targets[i].second
            )
        }
        val result = GazeCalibrator.solve(points, width, height, CalibrationTier.IRIS4)
        assertTrue("fast solve failed: $result", result is CalibrationResult.Success)
        val cal = (result as CalibrationResult.Success).calibration
        assertTrue("diagnostics=${cal.diagnostics}", cal.diagnostics.contains("tier=iris4"))
        assertTrue("diagnostics=${cal.diagnostics}", cal.activeFeatureCount <= 4)
        for ((gx, gy) in listOf(0.3f to 0.4f, 0.7f to 0.6f, 0.5f to 0.5f)) {
            val (mx, my) = cal.map(sampleFor(gx, gy))
            assertEquals("x diag=${cal.diagnostics}", trueX(gx), mx, 90f)
            assertEquals("y diag=${cal.diagnostics}", trueY(gy), my, 160f)
        }
        // Five points are only accepted by the iris4 tier; other tiers still need 9.
        assertTrue(GazeCalibrator.solve(points, width, height, CalibrationTier.IRIS4_POSE) is CalibrationResult.Failure)
        assertTrue(
            GazeCalibrator.solve(points, width, height, CalibrationTier.IRIS4_POSE_SQUARES) is CalibrationResult.Failure
        )
    }
}
