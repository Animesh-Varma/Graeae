package dev.animeshvarma.graeae.util

/**
 * Exponential Moving Average (EMA) filter.
 * This is the secret to "Absolute Smoothness". It takes raw, jittery ML coordinates
 * and blends them with the previous frame's history to create a liquid-smooth glide.
 */
class SmoothingFilter(private val alpha: Float = 0.15f) {
    private var currentX = -1f
    private var currentY = -1f

    fun filter(newX: Float, newY: Float): Pair<Float, Float> {
        if (currentX == -1f) {
            currentX = newX
            currentY = newY
            return Pair(currentX, currentY)
        }

        currentX = alpha * newX + (1 - alpha) * currentX
        currentY = alpha * newY + (1 - alpha) * currentY
        return Pair(currentX, currentY)
    }

    fun reset() {
        currentX = -1f
        currentY = -1f
    }
}