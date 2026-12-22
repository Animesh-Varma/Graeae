package dev.animeshvarma.graeae.gaze

import dev.animeshvarma.graeae.model.CalibrationStep
import kotlin.math.max
import kotlin.math.min

enum class CalibrationZone { AUTO, CENTRE, INNER, EDGE }

/** Screen geometry for the edge-rich 17-point calibration layout. */
data class CalibrationGeometry(
    val widthPx: Float,
    val heightPx: Float,
    val insetX: Float,
    val insetY: Float,
    val cornerOffsetPx: Float
)

/**
 * Loupe's 22 Dec edge-rich 17-point layout: centre first, then a serpentine
 * perimeter (4 corners, 4 edge midpoints, 4 quarter points on the two long
 * edges), then 4 interior supports. Corners are offset slightly further in to
 * clear rounded bezels. Targets are inside the content area minus the safe
 * inset, so the outer extrapolation band is ~2.5-4% instead of 10%.
 */
object CalibrationLayout {
    const val POINT_COUNT = 17

    fun defaultGeometry(widthPx: Float, heightPx: Float): CalibrationGeometry {
        val minDim = min(widthPx, heightPx)
        // Density-free fallback: ~16dp inset at a typical 2.6x phone density,
        // capped like Loupe's formula; UI passes exact dp-derived values.
        val insetX = max(0.025f * widthPx, 44f)
        val insetY = min(max(0.025f * heightPx, 44f), 0.12f * minDim)
        return CalibrationGeometry(
            widthPx = widthPx,
            heightPx = heightPx,
            insetX = insetX,
            insetY = insetY,
            cornerOffsetPx = 0.015f * minDim
        )
    }

    fun target(step: CalibrationStep, g: CalibrationGeometry): Pair<Float, Float>? {
        if (step == CalibrationStep.DONE) return null
        val w = g.widthPx
        val h = g.heightPx
        val ix = g.insetX
        val iy = g.insetY
        val c = g.cornerOffsetPx
        val portrait = h >= w
        val left = ix + c
        val right = w - ix - c
        val top = iy + c
        val bottom = h - iy - c
        return when (step) {
            CalibrationStep.CENTRE -> 0.5f * w to 0.5f * h
            CalibrationStep.TOP_LEFT -> left to top
            CalibrationStep.TOP_MID -> 0.5f * w to iy
            CalibrationStep.TOP_RIGHT -> right to top
            CalibrationStep.RIGHT_UPPER -> if (portrait) (w - ix) to (0.25f * h) else (0.75f * w) to iy
            CalibrationStep.RIGHT_MID -> (w - ix) to (0.5f * h)
            CalibrationStep.RIGHT_LOWER -> if (portrait) (w - ix) to (0.75f * h) else (0.75f * w) to (h - iy)
            CalibrationStep.BOTTOM_RIGHT -> right to bottom
            CalibrationStep.BOTTOM_MID -> 0.5f * w to (h - iy)
            CalibrationStep.BOTTOM_LEFT -> left to bottom
            CalibrationStep.LEFT_LOWER -> if (portrait) ix to (0.75f * h) else (0.25f * w) to (h - iy)
            CalibrationStep.LEFT_MID -> ix to (0.5f * h)
            CalibrationStep.LEFT_UPPER -> if (portrait) ix to (0.25f * h) else (0.25f * w) to iy
            CalibrationStep.INNER_TOP_LEFT -> 0.30f * w to 0.30f * h
            CalibrationStep.INNER_TOP_RIGHT -> 0.70f * w to 0.30f * h
            CalibrationStep.INNER_BOTTOM_RIGHT -> 0.70f * w to 0.70f * h
            CalibrationStep.INNER_BOTTOM_LEFT -> 0.30f * w to 0.70f * h
            CalibrationStep.DONE -> null
        }
    }

    fun zone(step: CalibrationStep): CalibrationZone = when (step) {
        CalibrationStep.CENTRE -> CalibrationZone.CENTRE
        CalibrationStep.INNER_TOP_LEFT,
        CalibrationStep.INNER_TOP_RIGHT,
        CalibrationStep.INNER_BOTTOM_RIGHT,
        CalibrationStep.INNER_BOTTOM_LEFT -> CalibrationZone.INNER
        CalibrationStep.DONE -> CalibrationZone.AUTO
        else -> CalibrationZone.EDGE
    }

    fun weight(step: CalibrationStep): Float = when (zone(step)) {
        CalibrationZone.CENTRE -> 1.5f
        CalibrationZone.INNER -> 1.25f
        CalibrationZone.EDGE -> 1.0f
        CalibrationZone.AUTO -> 1.0f
    }
}
