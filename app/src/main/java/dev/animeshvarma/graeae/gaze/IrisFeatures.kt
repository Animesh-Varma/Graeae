package dev.animeshvarma.graeae.gaze

/** A MediaPipe face landmark in normalised image coordinates (0..1). */
data class NormalizedPoint(val x: Float, val y: Float)

/**
 * Gaze features in image space. [gx] increases toward image-right (the subject's
 * left on an unmirrored front-camera frame); [gy] increases toward image-bottom.
 */
data class GazeSample(
    val gx: Float,
    val gy: Float,
    val eyesOpen: Boolean = true
)

/**
 * Turns the 478 MediaPipe face landmarks into a 2-D iris-ratio vector.
 *
 * Uses the iris centre of each eye relative to that eye's corners and lids:
 * the iris is projected onto the corner-to-corner axis for the horizontal
 * ratio, and placed between the upper/lower lid for the vertical ratio. Both
 * eyes are averaged. Returns null when the face landmarks are missing or the
 * eye geometry is degenerate.
 */
object IrisFeatures {
    private const val RIGHT_IRIS = 468
    private const val LEFT_IRIS = 473

    private data class Eye(
        val iris: Int,
        val cornerA: Int,
        val cornerB: Int,
        val upperLid: Int,
        val lowerLid: Int
    )

    private val EYES = listOf(
        Eye(iris = RIGHT_IRIS, cornerA = 33, cornerB = 133, upperLid = 159, lowerLid = 145),
        Eye(iris = LEFT_IRIS, cornerA = 362, cornerB = 263, upperLid = 386, lowerLid = 374)
    )

    private const val MIN_EYE_EXTENT = 1e-4f
    const val DEFAULT_BLINK_THRESHOLD = 0.55f

    fun extract(
        landmarks: List<NormalizedPoint>,
        blendshapes: Map<String, Float>? = null,
        blinkThreshold: Float = DEFAULT_BLINK_THRESHOLD
    ): GazeSample? {
        if (landmarks.size <= LEFT_IRIS) return null

        var sumX = 0f
        var sumY = 0f
        var counted = 0
        for (eye in EYES) {
            val a = landmarks[eye.cornerA]
            val b = landmarks[eye.cornerB]
            val iris = landmarks[eye.iris]
            val upper = landmarks[eye.upperLid]
            val lower = landmarks[eye.lowerLid]

            // Order the corners left-to-right in image space so the ratio grows with image-x.
            val left = if (a.x <= b.x) a else b
            val right = if (a.x <= b.x) b else a
            val axisX = right.x - left.x
            val axisY = right.y - left.y
            val axisLen2 = axisX * axisX + axisY * axisY
            if (axisLen2 < MIN_EYE_EXTENT * MIN_EYE_EXTENT) continue

            val t = ((iris.x - left.x) * axisX + (iris.y - left.y) * axisY) / axisLen2
            val eyeHeight = lower.y - upper.y
            if (eyeHeight < MIN_EYE_EXTENT) continue
            val v = (iris.y - upper.y) / eyeHeight
            if (t < -0.25f || t > 1.25f || v < -0.25f || v > 1.25f) continue

            sumX += t
            sumY += v
            counted++
        }
        if (counted == 0) return null

        val eyesOpen = if (blendshapes == null) {
            true
        } else {
            val blinkL = blendshapes["eyeBlinkLeft"] ?: 0f
            val blinkR = blendshapes["eyeBlinkRight"] ?: 0f
            (blinkL + blinkR) / 2f < blinkThreshold
        }
        return GazeSample(gx = sumX / counted, gy = sumY / counted, eyesOpen = eyesOpen)
    }
}
