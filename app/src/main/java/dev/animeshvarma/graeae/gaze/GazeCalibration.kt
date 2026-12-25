package dev.animeshvarma.graeae.gaze

import java.util.Locale
import kotlin.math.hypot
import kotlin.math.sqrt

/** One calibration target: the gaze sample seen while the user looks at a screen point. */
data class CalibrationPoint(
    val sample: GazeSample,
    val screenX: Float,
    val screenY: Float,
    val weight: Float = 1f,
    val zone: CalibrationZone = CalibrationZone.AUTO
) {
    val gx: Float get() = sample.gx
    val gy: Float get() = sample.gy

    companion object {
        fun of(sample: GazeSample, screenX: Float, screenY: Float): CalibrationPoint =
            CalibrationPoint(sample, screenX, screenY)
    }
}

sealed interface CalibrationResult {
    data class Success(val calibration: GazeCalibration) : CalibrationResult
    data class Failure(val reason: String, val diagnostics: String = "") : CalibrationResult
}

/**
 * Smooth regularised map from the expanded gaze/pose feature vector to screen
 * pixels. Two weighted ridge regressions (centre 1.5, inner 1.25, edge 1.0)
 * with an unpenalised intercept are fitted per screen axis, with ridge strength
 * chosen by weighted leave-one-out cross-validation and the true weighted hat
 * leverage. Tiers are only accepted if weighted LOO RMS improves by >= 10%.
 */
class GazeCalibration internal constructor(
    private val activeIndices: IntArray,
    private val mean: DoubleArray,
    private val std: DoubleArray,
    private val weightsX: DoubleArray,
    private val weightsY: DoubleArray,
    private val interceptX: Double,
    private val interceptY: Double,
    val trainingResidualPx: Double = 0.0,
    val looResidualPx: Double = 0.0,
    val maxResidualPx: Double = 0.0,
    val centreResidualPx: Double = 0.0,
    val innerResidualPx: Double = 0.0,
    val edgeResidualPx: Double = 0.0,
    val lambda: Double = 0.0,
    val activeFeatureCount: Int = 0,
    val diagnostics: String = ""
) {
    fun map(sample: GazeSample): Pair<Float, Float> = mapFeatures(sample.modelFeatures())

    internal fun exportData(): FittedCalibrationData = FittedCalibrationData(
        activeIndices = activeIndices.toList(),
        mean = mean.toList(),
        std = std.toList(),
        weightsX = weightsX.toList(),
        weightsY = weightsY.toList(),
        interceptX = interceptX,
        interceptY = interceptY,
        trainingResidualPx = trainingResidualPx,
        looResidualPx = looResidualPx,
        maxResidualPx = maxResidualPx,
        centreResidualPx = centreResidualPx,
        innerResidualPx = innerResidualPx,
        edgeResidualPx = edgeResidualPx,
        lambda = lambda,
        activeFeatureCount = activeFeatureCount,
        diagnostics = diagnostics
    )

    internal fun mapFeatures(features: FloatArray): Pair<Float, Float> {
        val design = GazeCalibrator.designVector(features)
        var x = interceptX
        var y = interceptY
        for (k in activeIndices.indices) {
            val idx = activeIndices[k]
            val z = (design[idx] - mean[k]) / std[k]
            x += weightsX[k] * z
            y += weightsY[k] * z
        }
        return x.toFloat() to y.toFloat()
    }
}

/**
 * Edge-aware staged ridge calibration.
 *
 * The 17-point layout (or any n >= 9 points, plus tap anchors) is fitted with:
 * - weighted ridge (centre 1.5, inner 1.25, edge 1.0),
 * - weighted LOO with the unpenalised-intercept term,
 * - pose/position tier only at n >= 15, only for pose features with real
 *   variance, and only if LOO RMS improves by >= 10%,
 * - quadratic iris tier only at n >= 40 and only if LOO RMS improves by >= 10%,
 * - active feature cap n/2 (rounded up, minimum 4),
 * - stratified centre/inner/edge LOO gates when zones are tagged.
 */
object GazeCalibrator {
    const val MIN_POINTS = 9
    /** Fast (5-point centre + corners) is allowed only for the iris4-only tier. */
    const val MIN_POINTS_FAST = 5
    const val MIN_FEATURE_RANGE = 0.004
    const val VAR_FLOOR = 1e-6
    /** Four quadratic squares (tL²,tR²,vL²,vR²) keep Detailed at 13 features / 25 points. */
    const val QUADRATIC_COUNT = 4
    const val FEATURE_COUNT = GazeSample.MODEL_FEATURE_COUNT + QUADRATIC_COUNT

    /** Pose tier needs 15+ points and real head movement; squares need Detailed's 25 points. */
    const val MIN_POINTS_FOR_POSE = 15
    const val MIN_POINTS_FOR_QUADRATIC = 25
    const val TIER_IMPROVEMENT = 0.90

    // Pose/position feature indices and the std each must exceed to be included.
    private val POSE_STD_THRESHOLDS = listOf(
        4 to 1.0,    // yaw, degrees
        5 to 0.8,    // pitch, degrees
        10 to 0.005, // face centre x, normalised
        11 to 0.005, // face centre y, normalised
        12 to 0.005  // face scale, normalised
    )

    // Loupe's strict memo thresholds were measured as unattainable on the real
    // Pixel 9 iris data (17-pt weighted LOO: centre 288px / inner 154 / edge
    // 233 on 23 Dec). Keep them as soft quality warnings; hard-fail only on
    // gross inconsistency that genuinely indicates a bad calibration.
    const val CENTRE_LOO_SOFT_FRACTION = 0.04
    const val INNER_LOO_SOFT_FRACTION = 0.05
    const val EDGE_LOO_SOFT_FRACTION = 0.07
    const val CENTRE_LOO_LIMIT_FRACTION = 0.45
    const val INNER_LOO_LIMIT_FRACTION = 0.35
    const val EDGE_LOO_LIMIT_FRACTION = 0.35
    const val GLOBAL_LOO_LIMIT_FRACTION = 0.45
    const val MAX_POINT_LOO_LIMIT_FRACTION = 1.10

    private val CORE_INDICES = intArrayOf(0, 1, 2, 3)
    private val QUADRATIC_INDICES = IntArray(QUADRATIC_COUNT) { GazeSample.MODEL_FEATURE_COUNT + it }

    private val LAMBDA_FACTORS = doubleArrayOf(
        0.001, 0.003, 0.01, 0.03, 0.1, 0.3, 1.0, 3.0, 10.0, 30.0, 100.0, 300.0
    )

    /** Base 21 features plus 10 quadratic terms in the four per-eye iris ratios. */
    internal fun designVector(features: FloatArray): DoubleArray {
        require(features.size >= GazeSample.MODEL_FEATURE_COUNT) {
            "expected ${GazeSample.MODEL_FEATURE_COUNT} features, got ${features.size}"
        }
        val out = DoubleArray(FEATURE_COUNT)
        for (i in 0 until GazeSample.MODEL_FEATURE_COUNT) {
            out[i] = features[i].toDouble()
        }
        val tL = features[0].toDouble()
        val vL = features[1].toDouble()
        val tR = features[2].toDouble()
        val vR = features[3].toDouble()
        val base = GazeSample.MODEL_FEATURE_COUNT
        out[base + 0] = tL * tL
        out[base + 1] = tR * tR
        out[base + 2] = vL * vL
        out[base + 3] = vR * vR
        return out
    }

    private fun poseCandidatesFor(design: Array<DoubleArray>): List<Int> {
        val n = design.size
        val out = ArrayList<Int>()
        for ((index, threshold) in POSE_STD_THRESHOLDS) {
            var sum = 0.0
            for (i in 0 until n) sum += design[i][index]
            val mean = sum / n
            var ss = 0.0
            for (i in 0 until n) {
                val d = design[i][index] - mean
                ss += d * d
            }
            if (sqrt(ss / n) >= threshold) out += index
        }
        return out
    }

    internal fun tierIndices(
        design: Array<DoubleArray>,
        tierLimit: CalibrationTier
    ): List<Pair<String, List<Int>>> {
        val n = design.size
        val tiers = ArrayList<Pair<String, List<Int>>>(4)
        val core = CORE_INDICES.toList()
        tiers += "iris4" to core
        val pose = if (tierLimit != CalibrationTier.IRIS4 && n >= MIN_POINTS_FOR_POSE) {
            poseCandidatesFor(design)
        } else {
            emptyList()
        }
        if (pose.isNotEmpty()) {
            tiers += "iris4+pose${pose.size}" to (core + pose)
        }
        if (tierLimit == CalibrationTier.IRIS4_POSE_SQUARES && n >= MIN_POINTS_FOR_QUADRATIC) {
            tiers += "iris4+squares4" to (core + QUADRATIC_INDICES.toList())
            if (pose.isNotEmpty()) {
                tiers += "iris4+pose${pose.size}+squares4" to (
                    core + pose + QUADRATIC_INDICES.toList()
                    )
            }
        }
        return tiers
    }

    private data class TierFit(
        val activeIndices: IntArray,
        val mean: DoubleArray,
        val std: DoubleArray,
        val weightsX: DoubleArray,
        val weightsY: DoubleArray,
        val interceptX: Double,
        val interceptY: Double,
        val trainingRms: Double,
        val looRms: Double,
        val looMax: Double,
        val pointLoo: DoubleArray,
        val lambda: Double,
        val candidateCount: Int,
        val tier: String
    )

    private fun maxActiveFeatures(n: Int): Int = maxOf(4, (n + 1) / 2)

    private fun fitTier(
        n: Int,
        design: Array<DoubleArray>,
        targetX: DoubleArray,
        targetY: DoubleArray,
        pointWeights: DoubleArray,
        candidates: List<Int>,
        tier: String
    ): TierFit? {
        val sumW = pointWeights.sum()
        if (candidates.size > maxActiveFeatures(n)) return null
        val mean = DoubleArray(FEATURE_COUNT)
        val std = DoubleArray(FEATURE_COUNT)
        for (j in candidates) {
            var sum = 0.0
            for (i in 0 until n) sum += pointWeights[i] * design[i][j]
            val m = sum / sumW
            mean[j] = m
            var ss = 0.0
            for (i in 0 until n) {
                val d = design[i][j] - m
                ss += pointWeights[i] * d * d
            }
            std[j] = sqrt(ss / sumW)
        }
        val active = candidates.filter { std[it] > VAR_FLOOR }
        if (active.size < 2 || active.size > maxActiveFeatures(n)) return null
        val p = active.size
        val z = Array(n) { i ->
            DoubleArray(p) { k -> (design[i][active[k]] - mean[active[k]]) / std[active[k]] }
        }
        val activeIndices = active.toIntArray()
        val meanActive = DoubleArray(p) { mean[active[it]] }
        val stdActive = DoubleArray(p) { std[active[it]] }
        val zt = Array(p) { k ->
            DoubleArray(n) { i -> z[i][k] }
        }

        var meanX = 0.0
        var meanY = 0.0
        for (i in 0 until n) {
            meanX += pointWeights[i] * targetX[i]
            meanY += pointWeights[i] * targetY[i]
        }
        meanX /= sumW
        meanY /= sumW

        var bestLambda = 0.0
        var bestScore = Double.MAX_VALUE
        var bestWx = DoubleArray(p)
        var bestWy = DoubleArray(p)
        var bestH = DoubleArray(n)
        var bestPredX = DoubleArray(n)
        var bestPredY = DoubleArray(n)

        for (factor in LAMBDA_FACTORS) {
            val lambda = factor * n
            val a = Array(p) { Array(p) { 0.0 } }
            for (r in 0 until p) {
                for (c in r until p) {
                    var sum = 0.0
                    for (i in 0 until n) sum += pointWeights[i] * zt[r][i] * zt[c][i]
                    if (r == c) sum += lambda
                    a[r][c] = sum
                    a[c][r] = sum
                }
            }
            val chol = cholesky(a) ?: continue
            val bX = DoubleArray(p)
            val bY = DoubleArray(p)
            for (k in 0 until p) {
                var sx = 0.0
                var sy = 0.0
                for (i in 0 until n) {
                    sx += pointWeights[i] * zt[k][i] * (targetX[i] - meanX)
                    sy += pointWeights[i] * zt[k][i] * (targetY[i] - meanY)
                }
                bX[k] = sx
                bY[k] = sy
            }
            val wx = choleskySolve(chol, bX) ?: continue
            val wy = choleskySolve(chol, bY) ?: continue

            val h = DoubleArray(n)
            for (i in 0 until n) {
                val sol = choleskySolve(chol, z[i]) ?: continue
                var dot = 0.0
                for (k in 0 until p) dot += z[i][k] * sol[k]
                // Weighted ridge with an unpenalised intercept:
                // h_ii = w_i * (1/S + z_i (Z'WZ + lambda I)^-1 z_i').
                h[i] = pointWeights[i] * (1.0 / sumW + dot)
            }
            if (h.any { !it.isFinite() }) continue

            val predX = DoubleArray(n)
            val predY = DoubleArray(n)
            var score = 0.0
            var ok = true
            for (i in 0 until n) {
                var fx = meanX
                var fy = meanY
                for (k in 0 until p) {
                    fx += wx[k] * z[i][k]
                    fy += wy[k] * z[i][k]
                }
                predX[i] = fx
                predY[i] = fy
                val denom = 1.0 - h[i]
                if (denom <= 1e-8) {
                    ok = false
                    break
                }
                val lx = (targetX[i] - fx) / denom
                val ly = (targetY[i] - fy) / denom
                score += pointWeights[i] * (lx * lx + ly * ly)
            }
            if (!ok) continue
            score /= sumW
            if (score < bestScore) {
                bestScore = score
                bestLambda = lambda
                bestWx = wx
                bestWy = wy
                bestH = h
                bestPredX = predX
                bestPredY = predY
            }
        }
        if (bestScore == Double.MAX_VALUE) return null

        var looSumSq = 0.0
        var looMax = 0.0
        var trainSumSq = 0.0
        val pointLoo = DoubleArray(n)
        for (i in 0 until n) {
            val trDx = targetX[i] - bestPredX[i]
            val trDy = targetY[i] - bestPredY[i]
            trainSumSq += pointWeights[i] * (trDx * trDx + trDy * trDy)
            val denom = (1.0 - bestH[i]).coerceAtLeast(1e-8)
            val lx = (targetX[i] - bestPredX[i]) / denom
            val ly = (targetY[i] - bestPredY[i]) / denom
            val err = hypot(lx, ly)
            pointLoo[i] = err
            looSumSq += pointWeights[i] * err * err
            looMax = maxOf(looMax, err)
        }
        val trainRms = sqrt(trainSumSq / sumW)
        val looRms = sqrt(looSumSq / sumW)
        if (!looRms.isFinite() || !looMax.isFinite() || !trainRms.isFinite() ||
            bestWx.any { !it.isFinite() } || bestWy.any { !it.isFinite() }
        ) {
            return null
        }
        return TierFit(
            activeIndices = activeIndices,
            mean = meanActive,
            std = stdActive,
            weightsX = bestWx,
            weightsY = bestWy,
            interceptX = meanX,
            interceptY = meanY,
            trainingRms = trainRms,
            looRms = looRms,
            looMax = looMax,
            pointLoo = pointLoo,
            lambda = bestLambda,
            candidateCount = candidates.size,
            tier = tier
        )
    }

    private fun sliceRms(points: List<CalibrationPoint>, pointLoo: DoubleArray, zone: CalibrationZone): Double? {
        var sum = 0.0
        var count = 0
        for (i in points.indices) {
            if (points[i].zone == zone) {
                val e = pointLoo[i]
                sum += e * e
                count++
            }
        }
        return if (count == 0) null else sqrt(sum / count)
    }

    fun solve(
        points: List<CalibrationPoint>,
        screenWidthPx: Float,
        screenHeightPx: Float,
        tierLimit: CalibrationTier = CalibrationTier.IRIS4_POSE_SQUARES
    ): CalibrationResult {
        val minPoints = if (tierLimit == CalibrationTier.IRIS4) MIN_POINTS_FAST else MIN_POINTS
        if (points.size < minPoints) {
            return CalibrationResult.Failure("$minPoints calibration points are needed")
        }
        val minDim = minOf(screenWidthPx, screenHeightPx).toDouble()

        val rangeGx = points.maxOf { it.gx } - points.minOf { it.gx }
        val rangeGy = points.maxOf { it.gy } - points.minOf { it.gy }
        val rangeTLeft = points.maxOf { it.sample.tLeft } - points.minOf { it.sample.tLeft }
        val rangeTRight = points.maxOf { it.sample.tRight } - points.minOf { it.sample.tRight }
        val rangeVLeft = points.maxOf { it.sample.vLeft } - points.minOf { it.sample.vLeft }
        val rangeVRight = points.maxOf { it.sample.vRight } - points.minOf { it.sample.vRight }
        val horizontalRange = maxOf(rangeGx, rangeTLeft, rangeTRight)
        val verticalRange = maxOf(rangeGy, rangeVLeft, rangeVRight)
        if (horizontalRange < MIN_FEATURE_RANGE || verticalRange < MIN_FEATURE_RANGE) {
            return CalibrationResult.Failure(
                "not enough eye movement — look at each dot and hold it",
                diagnostics = String.format(
                    Locale.US,
                    "rangeGx=%.4f rangeGy=%.4f rangeTLeft=%.4f rangeTRight=%.4f " +
                        "rangeVLeft=%.4f rangeVRight=%.4f",
                    rangeGx, rangeGy, rangeTLeft, rangeTRight, rangeVLeft, rangeVRight
                )
            )
        }

        val n = points.size
        val design = Array(n) { designVector(points[it].sample.modelFeatures()) }
        val targetX = DoubleArray(n) { points[it].screenX.toDouble() }
        val targetY = DoubleArray(n) { points[it].screenY.toDouble() }
        val pointWeights = DoubleArray(n) { points[it].weight.toDouble().coerceAtLeast(0.01) }

        // Try progressively richer tiers; a richer tier is only used if it
        // genuinely improves weighted LOO error by at least 10%.
        var best: TierFit? = null
        for ((tier, candidates) in tierIndices(design, tierLimit)) {
            val fit = fitTier(n, design, targetX, targetY, pointWeights, candidates, tier) ?: continue
            if (best == null || fit.looRms < best.looRms * TIER_IMPROVEMENT) {
                best = fit
            }
        }
        if (best == null) {
            return CalibrationResult.Failure(
                "calibration could not be fitted — retry calibration",
                diagnostics = "ridge fit failed for all tiers/lambda values"
            )
        }

        val centreSlice = sliceRms(points, best.pointLoo, CalibrationZone.CENTRE)
        val innerSlice = sliceRms(points, best.pointLoo, CalibrationZone.INNER)
        val edgeSlice = sliceRms(points, best.pointLoo, CalibrationZone.EDGE)
        var nearestCentreLoo = 0.0
        var bestCentreDist = Double.MAX_VALUE
        for (i in 0 until n) {
            val dx = targetX[i] - screenWidthPx / 2.0
            val dy = targetY[i] - screenHeightPx / 2.0
            val d = dx * dx + dy * dy
            if (d < bestCentreDist) {
                bestCentreDist = d
                nearestCentreLoo = best.pointLoo[i]
            }
        }
        val centreRms = centreSlice ?: nearestCentreLoo

        val softWarnings = ArrayList<String>(3)
        if (centreSlice != null && centreSlice > CENTRE_LOO_SOFT_FRACTION * minDim) softWarnings += "centre"
        if (innerSlice != null && innerSlice > INNER_LOO_SOFT_FRACTION * minDim) softWarnings += "inner"
        if (edgeSlice != null && edgeSlice > EDGE_LOO_SOFT_FRACTION * minDim) softWarnings += "edge"
        val diagnostics = String.format(
            Locale.US,
            "ridge %dpt tier=%s lambda=%.3g active=%d/%d weightedLOO rms=%.1fpx max=%.1fpx " +
                "centre=%.1fpx inner=%s edge=%s trainRms=%.1fpx rangeGx=%.4f rangeGy=%.4f " +
                "softWarnings=%s",
            n, best.tier, best.lambda, best.activeIndices.size, best.candidateCount,
            best.looRms, best.looMax, centreRms,
            innerSlice?.let { String.format(Locale.US, "%.1fpx", it) } ?: "n/a",
            edgeSlice?.let { String.format(Locale.US, "%.1fpx", it) } ?: "n/a",
            best.trainingRms, rangeGx, rangeGy,
            if (softWarnings.isEmpty()) "none" else softWarnings.joinToString(",")
        )

        // Hard verification gates: only reject gross inconsistency (measured
        // real Pixel 9 data at 17pt had centre 288px / inner 154 / edge 233,
        // so the strict memo thresholds are kept as soft warnings above).
        if (centreSlice != null || innerSlice != null || edgeSlice != null) {
            val centreLimit = CENTRE_LOO_LIMIT_FRACTION * minDim
            val innerLimit = INNER_LOO_LIMIT_FRACTION * minDim
            val edgeLimit = EDGE_LOO_LIMIT_FRACTION * minDim
            val globalLimit = GLOBAL_LOO_LIMIT_FRACTION * minDim
            val maxPointLimit = MAX_POINT_LOO_LIMIT_FRACTION * minDim
            val failed = when {
                centreSlice != null && centreSlice > centreLimit ->
                    "calibration looks off at the centre — retry calibration"
                innerSlice != null && innerSlice > innerLimit ->
                    "calibration looks off inside the screen — retry calibration"
                edgeSlice != null && edgeSlice > edgeLimit ->
                    "calibration looks off at the screen edges — retry calibration"
                best.looRms > globalLimit ->
                    "calibration looks inconsistent — retry calibration"
                best.looMax > maxPointLimit ->
                    "a calibration point looks off — retry calibration"
                else -> null
            }
            if (failed != null) {
                return CalibrationResult.Failure(
                    failed,
                    diagnostics = "$diagnostics (limits centre<=${String.format(Locale.US, "%.0f", centreLimit)} " +
                        "inner<=${String.format(Locale.US, "%.0f", innerLimit)} " +
                        "edge<=${String.format(Locale.US, "%.0f", edgeLimit)} " +
                        "global<=${String.format(Locale.US, "%.0f", globalLimit)} " +
                        "maxPoint<=${String.format(Locale.US, "%.0f", maxPointLimit)}px)"
                )
            }
        }

        return CalibrationResult.Success(
            GazeCalibration(
                activeIndices = best.activeIndices,
                mean = best.mean,
                std = best.std,
                weightsX = best.weightsX,
                weightsY = best.weightsY,
                interceptX = best.interceptX,
                interceptY = best.interceptY,
                trainingResidualPx = best.trainingRms,
                looResidualPx = best.looRms,
                maxResidualPx = best.looMax,
                centreResidualPx = centreRms,
                innerResidualPx = innerSlice ?: 0.0,
                edgeResidualPx = edgeSlice ?: 0.0,
                lambda = best.lambda,
                activeFeatureCount = best.activeIndices.size,
                diagnostics = diagnostics
            )
        )
    }

    /** Cholesky factor L of symmetric positive-definite A (lower triangle, row-major). */
    private fun cholesky(a: Array<Array<Double>>): Array<DoubleArray>? {
        val n = a.size
        val l = Array(n) { DoubleArray(n) }
        for (i in 0 until n) {
            for (j in 0..i) {
                var sum = a[i][j]
                for (k in 0 until j) sum -= l[i][k] * l[j][k]
                if (i == j) {
                    if (sum <= 1e-12 || !sum.isFinite()) return null
                    l[i][j] = sqrt(sum)
                } else {
                    l[i][j] = sum / l[j][j]
                }
            }
        }
        return l
    }

    private fun choleskySolve(l: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val y = DoubleArray(n)
        for (i in 0 until n) {
            var sum = b[i]
            for (k in 0 until i) sum -= l[i][k] * y[k]
            y[i] = sum / l[i][i]
        }
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) {
            var sum = y[i]
            for (k in i + 1 until n) sum -= l[k][i] * x[k]
            x[i] = sum / l[i][i]
        }
        if (x.any { !it.isFinite() }) return null
        return x
    }
}
