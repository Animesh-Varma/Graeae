package dev.animeshvarma.graeae.gaze

/**
 * Alternative gaze features from MediaPipe Face Landmarker eye-look blendshapes.
 *
 * The scores already encode left/right/up/down eye-look state; we combine both
 * eyes into a 2-D vector in the same shape as [IrisFeatures], so the five-point
 * piecewise-affine calibration and tracking pipeline are unchanged. This is an
 * experimental comparison mode; iris landmarks remain the default because they
 * give a stronger, more local eye-position signal on live faces.
 */
object BlendshapeFeatures {
    private val LOOK_KEYS = listOf(
        "eyeLookInLeft", "eyeLookOutLeft", "eyeLookUpLeft", "eyeLookDownLeft",
        "eyeLookInRight", "eyeLookOutRight", "eyeLookUpRight", "eyeLookDownRight"
    )
    const val DEFAULT_BLINK_THRESHOLD = 0.55f

    fun extract(
        scores: Map<String, Float>?,
        blinkThreshold: Float = DEFAULT_BLINK_THRESHOLD
    ): GazeSample? {
        if (scores == null) return null
        if (LOOK_KEYS.none { scores.containsKey(it) }) return null

        fun score(name: String): Float = scores[name] ?: 0f
        // Eye look-in is toward the nose, look-out away. Combining the two eyes
        // keeps the same sign convention; calibration learns the screen axes.
        val gx = (
            (score("eyeLookInLeft") - score("eyeLookOutLeft")) +
                (score("eyeLookOutRight") - score("eyeLookInRight"))
            ) / 2f
        val gy = (
            (score("eyeLookUpLeft") - score("eyeLookDownLeft")) +
                (score("eyeLookUpRight") - score("eyeLookDownRight"))
            ) / 2f
        val eyesOpen = (score("eyeBlinkLeft") + score("eyeBlinkRight")) / 2f < blinkThreshold
        return GazeSample(gx = gx, gy = gy, eyesOpen = eyesOpen)
    }
}
