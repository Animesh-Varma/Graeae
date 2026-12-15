package dev.animeshvarma.graeae.gaze

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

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

internal data class FPoint(val x: Double, val y: Double)
internal data class SPoint(val x: Double, val y: Double)

/**
 * Piecewise-affine map from iris features to screen pixels: four barycentric
 * triangles around the centre sample — [TL,TR,C], [TR,BR,C], [BR,BL,C],
 * [BL,TL,C] — mapping feature space to screen space. The map passes exactly
 * through all five calibration points, so a nonlinear/non-parallelogram warp
 * (different row spans, an off-centre middle sample) is preserved instead of
 * averaged away by a global fit.
 *
 * Feature points outside the calibrated quadrilateral are extrapolated from the
 * nearest triangle with the same barycentric formula (continuous piecewise
 * extension); callers clamp the resulting screen coordinates.
 */
class GazeCalibration internal constructor(
    private val tl: FPoint,
    private val tr: FPoint,
    private val br: FPoint,
    private val bl: FPoint,
    private val c: FPoint,
    private val tlS: SPoint,
    private val trS: SPoint,
    private val brS: SPoint,
    private val blS: SPoint,
    private val cS: SPoint,
    val centreResidualPx: Double = 0.0,
    val maxResidualPx: Double = 0.0,
    val diagnostics: String = ""
) {
    fun map(gx: Float, gy: Float): Pair<Float, Float> {
        val p = FPoint(gx.toDouble(), gy.toDouble())
        val triangles = arrayOf(
            Triple(tl, tr, c) to Triple(tlS, trS, cS),
            Triple(tr, br, c) to Triple(trS, brS, cS),
            Triple(br, bl, c) to Triple(brS, blS, cS),
            Triple(bl, tl, c) to Triple(blS, tlS, cS)
        )
        var nearest: Pair<Triple<SPoint, SPoint, SPoint>, Triple<Double, Double, Double>>? = null
        var nearestDist = Double.MAX_VALUE
        for ((f, s) in triangles) {
            val w = barycentric(p, f.first, f.second, f.third) ?: continue
            if (w.first >= -INSIDE_EPS && w.second >= -INSIDE_EPS && w.third >= -INSIDE_EPS) {
                return interpolate(w, s).toFloatPair()
            }
            val d = centroidDistance2(p, f.first, f.second, f.third)
            if (d < nearestDist) {
                nearestDist = d
                nearest = s to w
            }
        }
        val (s, w) = nearest ?: return cS.x.toFloat() to cS.y.toFloat()
        return interpolate(w, s).toFloatPair()
    }

    private fun interpolate(
        w: Triple<Double, Double, Double>,
        s: Triple<SPoint, SPoint, SPoint>
    ): Pair<Double, Double> =
        (w.first * s.first.x + w.second * s.second.x + w.third * s.third.x) to
            (w.first * s.first.y + w.second * s.second.y + w.third * s.third.y)

    private fun Pair<Double, Double>.toFloatPair(): Pair<Float, Float> =
        first.toFloat() to second.toFloat()

    private companion object {
        const val INSIDE_EPS = 1e-9
    }
}

/** Barycentric weights of p in triangle (a,b,c), or null when degenerate. */
private fun barycentric(p: FPoint, a: FPoint, b: FPoint, c: FPoint): Triple<Double, Double, Double>? {
    val denom = (b.y - c.y) * (a.x - c.x) + (c.x - b.x) * (a.y - c.y)
    if (abs(denom) < 1e-12) return null
    val wa = ((b.y - c.y) * (p.x - c.x) + (c.x - b.x) * (p.y - c.y)) / denom
    val wb = ((c.y - a.y) * (p.x - c.x) + (a.x - c.x) * (p.y - c.y)) / denom
    return Triple(wa, wb, 1.0 - wa - wb)
}

private fun centroidDistance2(p: FPoint, a: FPoint, b: FPoint, c: FPoint): Double {
    val cx = (a.x + b.x + c.x) / 3.0
    val cy = (a.y + b.y + c.y) / 3.0
    val dx = p.x - cx
    val dy = p.y - cy
    return dx * dx + dy * dy
}

/**
 * Five-point piecewise-affine calibration.
 *
 * Points are expected in calibration order (top-left, top-right, bottom-right,
 * bottom-left, centre). The fit is exact through all five points; validation
 * only rejects degenerate geometry (the centre outside the corner
 * quadrilateral, collapsed triangles, or too little eye movement overall).
 */
object GazeCalibrator {
    const val CENTRE_RESIDUAL_FRACTION = 0.05
    const val MAX_RESIDUAL_FRACTION = 0.15
    const val MIN_FEATURE_RANGE = 0.004
    const val MIN_TRIANGLE_AREA = 1e-9
    const val CENTRE_INSIDE_FRACTION = 0.01

    fun solve(
        points: List<CalibrationPoint>,
        screenWidthPx: Float,
        screenHeightPx: Float
    ): CalibrationResult {
        if (points.size < 5) return CalibrationResult.Failure("five calibration points are needed")
        val tl = points[0]
        val tr = points[1]
        val br = points[2]
        val bl = points[3]
        val c = points[4]

        val rangeGx = points.maxOf { it.gx.toDouble() } - points.minOf { it.gx.toDouble() }
        val rangeGy = points.maxOf { it.gy.toDouble() } - points.minOf { it.gy.toDouble() }
        if (rangeGx < MIN_FEATURE_RANGE || rangeGy < MIN_FEATURE_RANGE) {
            return CalibrationResult.Failure(
                "not enough eye movement — look at each dot and hold it",
                diagnostics = String.format(
                    Locale.US,
                    "rangeGx=%.4f rangeGy=%.4f",
                    rangeGx, rangeGy
                )
            )
        }

        val f = { p: CalibrationPoint -> FPoint(p.gx.toDouble(), p.gy.toDouble()) }
        val corners = listOf(f(tl), f(tr), f(br), f(bl))
        val centre = f(c)
        val quadDiag = hypot(
            corners.maxOf { it.x } - corners.minOf { it.x },
            corners.maxOf { it.y } - corners.minOf { it.y }
        )
        val margin = CENTRE_INSIDE_FRACTION * quadDiag
        if (!insideQuadWithMargin(centre, corners, margin)) {
            return CalibrationResult.Failure(
                "the centre point is outside the corner points — retry calibration",
                diagnostics = String.format(
                    Locale.US,
                    "centre=(%.4f,%.4f) quadDiag=%.4f margin=%.4f",
                    centre.x, centre.y, quadDiag, margin
                )
            )
        }

        val triangles = listOf(
            Triple(corners[0], corners[1], centre),
            Triple(corners[1], corners[2], centre),
            Triple(corners[2], corners[3], centre),
            Triple(corners[3], corners[0], centre)
        )
        val minArea = triangles.minOf { triArea(it.first, it.second, it.third) }
        if (minArea < MIN_TRIANGLE_AREA) {
            return CalibrationResult.Failure(
                "degenerate calibration geometry — retry calibration",
                diagnostics = String.format(Locale.US, "minTriArea=%.3e", minArea)
            )
        }

        val s = { p: CalibrationPoint -> SPoint(p.screenX.toDouble(), p.screenY.toDouble()) }
        val minDim = minOf(screenWidthPx, screenHeightPx).toDouble()
        val diagnostics = String.format(
            Locale.US,
            "piecewise-affine 5pt exact fit; centreInsideQuad=true minTriArea=%.3e " +
                "rangeGx=%.4f rangeGy=%.4f fitResidual=0.0px (limits centre<=%.1f max<=%.1f)",
            minArea, rangeGx, rangeGy,
            CENTRE_RESIDUAL_FRACTION * minDim, MAX_RESIDUAL_FRACTION * minDim
        )
        return CalibrationResult.Success(
            GazeCalibration(
                tl = corners[0], tr = corners[1], br = corners[2], bl = corners[3], c = centre,
                tlS = s(tl), trS = s(tr), brS = s(br), blS = s(bl), cS = s(c),
                centreResidualPx = 0.0,
                maxResidualPx = 0.0,
                diagnostics = diagnostics
            )
        )
    }

    private fun triArea(a: FPoint, b: FPoint, c: FPoint): Double =
        abs((b.x - a.x) * (c.y - a.y) - (c.x - a.x) * (b.y - a.y)) / 2.0

    /** Point strictly inside a (possibly concave) quadrilateral, with an edge margin. */
    private fun insideQuadWithMargin(p: FPoint, corners: List<FPoint>, margin: Double): Boolean {
        if (!pointInPolygon(p, corners)) return false
        for (i in corners.indices) {
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            if (distToSegment(p, a, b) < margin) return false
        }
        return true
    }

    private fun pointInPolygon(p: FPoint, corners: List<FPoint>): Boolean {
        var inside = false
        for (i in corners.indices) {
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            if ((a.y > p.y) != (b.y > p.y)) {
                val x = a.x + (p.y - a.y) * (b.x - a.x) / (b.y - a.y)
                if (p.x < x) inside = !inside
            }
        }
        return inside
    }

    private fun distToSegment(p: FPoint, a: FPoint, b: FPoint): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        if (len2 < 1e-18) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0.0, 1.0)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }
}
