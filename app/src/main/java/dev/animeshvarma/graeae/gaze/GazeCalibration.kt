package dev.animeshvarma.graeae.gaze

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/** One calibration target: the gaze features seen while the user looks at a screen point. */
data class CalibrationPoint(
    val gx: Float,
    val gy: Float,
    val screenX: Float,
    val screenY: Float
)

sealed interface CalibrationResult {
    data class Success(val calibration: GazeCalibration) : CalibrationResult
    data class Failure(val reason: String, val diagnostics: String = "") : CalibrationResult
}

/**
 * Affine map from normalised iris features to screen pixels.
 *
 * The map is fitted directly from captured features to the known screen targets,
 * so its slopes carry whatever mirroring/orientation the live camera actually
 * has (a mirrored front buffer simply yields a positive x slope). No sign
 * convention is assumed; residual size is the quality gate.
 */
class GazeCalibration internal constructor(
    private val ax: Double,
    private val bx: Double,
    private val cx: Double,
    private val ay: Double,
    private val by: Double,
    private val cy: Double,
    private val meanGx: Double,
    private val meanGy: Double,
    private val rangeGx: Double,
    private val rangeGy: Double,
    val centreResidualPx: Double,
    val maxResidualPx: Double,
    val diagnostics: String = ""
) {
    fun map(gx: Float, gy: Float): Pair<Float, Float> {
        val u = (gx - meanGx) / rangeGx
        val v = (gy - meanGy) / rangeGy
        return (ax * u + bx * v + cx).toFloat() to (ay * u + by * v + cy).toFloat()
    }
}

/**
 * Five-point ridge least-squares affine calibration.
 *
 * The last point is the centre sample; points are expected in calibration order
 * (top-left, top-right, bottom-right, bottom-left, centre). Features are
 * normalised by their own range before solving so the ridge term is scale-fair.
 */
object GazeCalibrator {
    const val DEFAULT_RIDGE = 1e-3
    const val CENTRE_RESIDUAL_FRACTION = 0.05
    const val MAX_RESIDUAL_FRACTION = 0.15
    const val MIN_FEATURE_RANGE = 0.004

    fun solve(
        points: List<CalibrationPoint>,
        screenWidthPx: Float,
        screenHeightPx: Float,
        ridge: Double = DEFAULT_RIDGE
    ): CalibrationResult {
        if (points.size < 5) return CalibrationResult.Failure("five calibration points are needed")
        val n = points.size.toDouble()
        val meanGx = points.sumOf { it.gx.toDouble() } / n
        val meanGy = points.sumOf { it.gy.toDouble() } / n
        val rangeGx = points.maxOf { it.gx.toDouble() } - points.minOf { it.gx.toDouble() }
        val rangeGy = points.maxOf { it.gy.toDouble() } - points.minOf { it.gy.toDouble() }
        if (rangeGx < MIN_FEATURE_RANGE || rangeGy < MIN_FEATURE_RANGE) {
            return CalibrationResult.Failure(
                "not enough eye movement — look at each dot and hold it",
                diagnostics = String.format(
                    Locale.US,
                    "rangeGx=%.4f rangeGy=%.4f meanGx=%.4f meanGy=%.4f",
                    rangeGx, rangeGy, meanGx, meanGy
                )
            )
        }

        val ata = Array(3) { DoubleArray(3) }
        val atx = DoubleArray(3)
        val aty = DoubleArray(3)
        for (p in points) {
            val u = (p.gx - meanGx) / rangeGx
            val v = (p.gy - meanGy) / rangeGy
            val row = doubleArrayOf(u, v, 1.0)
            for (i in 0..2) {
                for (j in 0..2) ata[i][j] += row[i] * row[j]
                atx[i] += row[i] * p.screenX
                aty[i] += row[i] * p.screenY
            }
        }
        ata[0][0] += ridge
        ata[1][1] += ridge

        val coefX = solve3(ata, atx) ?: return CalibrationResult.Failure("calibration solve failed")
        val coefY = solve3(ata, aty) ?: return CalibrationResult.Failure("calibration solve failed")

        var maxResidual = 0.0
        var centreResidual = 0.0
        points.forEachIndexed { index, p ->
            val u = (p.gx - meanGx) / rangeGx
            val v = (p.gy - meanGy) / rangeGy
            val rx = coefX[0] * u + coefX[1] * v + coefX[2] - p.screenX
            val ry = coefY[0] * u + coefY[1] * v + coefY[2] - p.screenY
            val r = hypot(rx, ry)
            if (r > maxResidual) maxResidual = r
            if (index == points.lastIndex) centreResidual = r
        }

        val minDim = minOf(screenWidthPx, screenHeightPx).toDouble()
        // The mapping is fitted from captured features to the actual screen targets,
        // so its slopes already reflect the live camera's mirroring/orientation.
        // Only fit quality matters; no slope-sign assumption is enforced.
        val diagnostics = String.format(
            Locale.US,
            "coeffX=[%.6f, %.6f, %.2f] coeffY=[%.6f, %.6f, %.2f] " +
                "centreResidual=%.1fpx maxResidual=%.1fpx (limits %.1f/%.1f)",
            coefX[0], coefX[1], coefX[2], coefY[0], coefY[1], coefY[2],
            centreResidual, maxResidual,
            CENTRE_RESIDUAL_FRACTION * minDim, MAX_RESIDUAL_FRACTION * minDim
        )
        if (centreResidual > CENTRE_RESIDUAL_FRACTION * minDim) {
            return CalibrationResult.Failure("the centre point does not fit — retry calibration", diagnostics)
        }
        if (maxResidual > MAX_RESIDUAL_FRACTION * minDim) {
            return CalibrationResult.Failure("the corner points disagree — retry calibration", diagnostics)
        }
        return CalibrationResult.Success(
            GazeCalibration(
                ax = coefX[0], bx = coefX[1], cx = coefX[2],
                ay = coefY[0], by = coefY[1], cy = coefY[2],
                meanGx = meanGx, meanGy = meanGy,
                rangeGx = rangeGx, rangeGy = rangeGy,
                centreResidualPx = centreResidual,
                maxResidualPx = maxResidual,
                diagnostics = diagnostics
            )
        )
    }

    /** Gaussian elimination with partial pivoting for a 3x3 system. */
    private fun solve3(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val m = Array(3) { i -> doubleArrayOf(a[i][0], a[i][1], a[i][2], b[i]) }
        for (col in 0..2) {
            var pivot = col
            for (r in col + 1..2) {
                if (abs(m[r][col]) > abs(m[pivot][col])) pivot = r
            }
            if (abs(m[pivot][col]) < 1e-12) return null
            val tmp = m[col]
            m[col] = m[pivot]
            m[pivot] = tmp
            val div = m[col][col]
            for (j in col..3) m[col][j] /= div
            for (r in 0..2) {
                if (r == col) continue
                val factor = m[r][col]
                if (factor != 0.0) {
                    for (j in col..3) m[r][j] -= factor * m[col][j]
                }
            }
        }
        return doubleArrayOf(m[0][3], m[1][3], m[2][3])
    }
}
