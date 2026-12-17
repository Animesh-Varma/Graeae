package dev.animeshvarma.graeae.gaze

/** Pure decoding of L2CS-Net's 90-bin yaw/pitch softmax outputs. */
object L2csDecode {
    /**
     * Expected angle in degrees from a 90-bin softmax over 4-degree bins in
     * [-180, 180]. Safe when probabilities are unnormalised.
     */
    fun decodeAngle(probabilities: FloatArray): Float {
        var weighted = 0.0
        var total = 0.0
        for (i in probabilities.indices) {
            val p = probabilities[i].toDouble().coerceAtLeast(0.0)
            weighted += p * i
            total += p
        }
        if (total <= 0.0) return 0f
        return ((weighted / total) * 4.0 - 180.0).toFloat()
    }
}
