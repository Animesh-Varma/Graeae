package dev.animeshvarma.graeae.gaze

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** One calibration target: the gaze sample seen while the user looks at a screen point. */
data class CalibrationPoint(
    val sample: GazeSample,
    val screenX: Float,
    val screenY: Float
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
 * pixels. Two ridge regressions (one per screen axis) are fitted on the base
 * features (per-eye iris ratios, head pose + translation, face position/scale,
 * eye-look blendshapes) plus quadratic terms in the four per-eye iris ratios,
 * with an unpenalised intercept. The ridge strength is chosen by
 * leave-one-out cross-validation on the calibration points, and the resulting
 * LOO residual in pixels is reported as calibration quality.
 *
 * Unlike the old exact-fit five-point triangulation the map is smooth
 * everywhere, averages landmark noise, has no single centre node that warps
 * the interior, and is linear in head pose so posture changes no longer move
 * the pointer on their own. Features with no variation across the calibration
 * samples (e.g. head pose when the head was perfectly still) get zero weight.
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
    val lambda: Double = 0.0,
    val activeFeatureCount: Int = 0,
    val diagnostics: String = ""
) {
    fun map(sample: GazeSample): Pair<Float, Float> = mapFeatures(sample.modelFeatures())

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
 * Nine-point ridge calibration.
 *
 * Points are expected in 3x3 grid order (top-left, top-centre, top-right,
 * middle-left, centre, middle-right, bottom-left, bottom-centre, bottom-right).
 * Additional anchor points captured from taps may be appended; the calibration
 * is refitted on the combined set.
 */
object GazeCalibrator {
    const val MIN_POINTS = 9
    const val MIN_FEATURE_RANGE = 0.004
    const val VAR_FLOOR = 1e-6
    const val QUADRATIC_COUNT = 10
    const val FEATURE_COUNT = GazeSample.MODEL_FEATURE_COUNT + QUADRATIC_COUNT

    /** Pose/position terms need enough samples to be estimated without overfitting. */
    const val MIN_POINTS_FOR_POSE = 18

    /** Quadratic iris terms need even more support (base 9 + accepted tap anchors). */
    const val MIN_POINTS_FOR_QUADRATIC = 30

    /** A richer tier must reduce LOO RMS by at least 10% to be selected. */
    const val TIER_IMPROVEMENT = 0.90

    // Core: per-eye iris ratios only. Linear in four features is a stable
    // per-eye affine map for the initial 9-point calibration.
    private val CORE_INDICES = intArrayOf(0, 1, 2, 3)
    // Pose/position correction: yaw, pitch, face centre x/y, face scale.
    private val POSE_INDICES = intArrayOf(4, 5, 10, 11, 12)
    private val QUADRATIC_INDICES = IntArray(QUADRATIC_COUNT) { GazeSample.MODEL_FEATURE_COUNT + it }

    // Ridge strengths relative to the number of samples (so the same list
    // covers 9 calibration points and later refits with tap anchors).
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
        out[base + 4] = tL * tR
        out[base + 5] = vL * vR
        out[base + 6] = tL * vL
        out[base + 7] = tR * vR
        out[base + 8] = tL * vR
        out[base + 9] = tR * vL
        return out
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
        val centreLoo: Double,
        val lambda: Double,
        val candidateCount: Int,
        val tier: String
    )

    internal fun tierIndices(n: Int): List<Pair<String, List<Int>>> {
        val tiers = ArrayList<Pair<String, List<Int>>>(3)
        tiers += "iris4" to CORE_INDICES.toList()
        if (n >= MIN_POINTS_FOR_POSE) {
            tiers += "iris4+pose5" to (CORE_INDICES.toList() + POSE_INDICES.toList())
        }
        if (n >= MIN_POINTS_FOR_QUADRATIC) {
            tiers += "iris4+pose5+quad10" to (
                CORE_INDICES.toList() + POSE_INDICES.toList() + QUADRATIC_INDICES.toList()
                )
        }
        return tiers
    }

    private fun fitTier(
        n: Int,
        design: Array<DoubleArray>,
        targetX: DoubleArray,
        targetY: DoubleArray,
        candidates: List<Int>,
        tier: String
    ): TierFit? {
        val mean = DoubleArray(FEATURE_COUNT)
        val std = DoubleArray(FEATURE_COUNT)
        for (j in candidates) {
            var sum = 0.0
            for (i in 0 until n) sum += design[i][j]
            val m = sum / n
            mean[j] = m
            var ss = 0.0
            for (i in 0 until n) {
                val d = design[i][j] - m
                ss += d * d
            }
            std[j] = sqrt(ss / n)
        }
        val active = candidates.filter { std[it] > VAR_FLOOR }
        if (active.size < 2) return null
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
        val centreIndex = if (n > 4) 4 else -1
        var bestLambda = 0.0
        var bestScore = Double.MAX_VALUE
        var bestWx = DoubleArray(p)
        var bestWy = DoubleArray(p)
        var bestH = DoubleArray(n)
        var bestPredX = DoubleArray(n)
        var bestPredY = DoubleArray(n)
        var bestMeanX = 0.0
        var bestMeanY = 0.0

        for (factor in LAMBDA_FACTORS) {
            val lambda = factor * n
            val a = Array(p) { Array(p) { 0.0 } }
            for (r in 0 until p) {
                for (c in r until p) {
                    var sum = 0.0
                    for (i in 0 until n) sum += zt[r][i] * zt[c][i]
                    if (r == c) sum += lambda
                    a[r][c] = sum
                    a[c][r] = sum
                }
            }
            val chol = cholesky(a) ?: continue
            var meanX = 0.0
            var meanY = 0.0
            for (i in 0 until n) {
                meanX += targetX[i]
                meanY += targetY[i]
            }
            meanX /= n
            meanY /= n
            val bX = DoubleArray(p)
            val bY = DoubleArray(p)
            for (k in 0 until p) {
                var sx = 0.0
                var sy = 0.0
                for (i in 0 until n) {
                    sx += zt[k][i] * (targetX[i] - meanX)
                    sy += zt[k][i] * (targetY[i] - meanY)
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
                // The intercept is unpenalised, so the hat matrix includes the
                // 1/n mean term: h_ii = 1/n + z_i (Z'Z + lambda I)^-1 z_i'.
                h[i] = 1.0 / n + dot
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
                score += lx * lx + ly * ly
            }
            if (!ok) continue
            score /= n
            if (score < bestScore) {
                bestScore = score
                bestLambda = lambda
                bestWx = wx
                bestWy = wy
                bestH = h
                bestPredX = predX
                bestPredY = predY
                bestMeanX = meanX
                bestMeanY = meanY
            }
        }
        if (bestScore == Double.MAX_VALUE) return null

        var looSumSq = 0.0
        var looMax = 0.0
        var centreLoo = 0.0
        var trainSumSq = 0.0
        for (i in 0 until n) {
            val trDx = targetX[i] - bestPredX[i]
            val trDy = targetY[i] - bestPredY[i]
            trainSumSq += trDx * trDx + trDy * trDy
            val denom = (1.0 - bestH[i]).coerceAtLeast(1e-8)
            val lx = (targetX[i] - bestPredX[i]) / denom
            val ly = (targetY[i] - bestPredY[i]) / denom
            val err = hypot(lx, ly)
            looSumSq += err * err
            looMax = maxOf(looMax, err)
            if (i == centreIndex) centreLoo = err
        }
        val trainRms = sqrt(trainSumSq / n)
        val looRms = sqrt(looSumSq / n)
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
            interceptX = bestMeanX,
            interceptY = bestMeanY,
            trainingRms = trainRms,
            looRms = looRms,
            looMax = looMax,
            centreLoo = centreLoo,
            lambda = bestLambda,
            candidateCount = candidates.size,
            tier = tier
        )
    }

    fun solve(
        points: List<CalibrationPoint>,
        screenWidthPx: Float,
        screenHeightPx: Float
    ): CalibrationResult {
        if (points.size < MIN_POINTS) {
            return CalibrationResult.Failure("$MIN_POINTS calibration points are needed")
        }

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

        // Try progressively richer tiers; a richer tier is only used if it
        // genuinely improves leave-one-out error by at least 10%, so noisy
        // pose/quadratic terms fall back to the stable per-eye iris map.
        var best: TierFit? = null
        for ((tier, candidates) in tierIndices(n)) {
            val fit = fitTier(n, design, targetX, targetY, candidates, tier) ?: continue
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
        val diagnostics = String.format(
            Locale.US,
            "ridge %dpt tier=%s lambda=%.3g active=%d/%d LOO rms=%.1fpx max=%.1fpx centre=%.1fpx " +
                "trainRms=%.1fpx rangeGx=%.4f rangeGy=%.4f",
            n, best.tier, best.lambda, best.activeIndices.size, best.candidateCount,
            best.looRms, best.looMax, best.centreLoo,
            best.trainingRms, rangeGx, rangeGy
        )
        // LOO is reported as calibration quality, not a hard failure: real
        // front cameras produce substantial vertical-feature noise, and
        // rejecting calibration on that would leave users in a retry loop.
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
                centreResidualPx = best.centreLoo,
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
