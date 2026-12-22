package dev.animeshvarma.graeae.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke

/**
 * Renders the floating tracking circle at the already-filtered screen point.
 * Smoothing happens once, in the One Euro filter, so there is no spring here.
 */
@Composable
fun GazePointer(x: Float, y: Float, alpha: Float = 1f) {
    val pointerColor = MaterialTheme.colorScheme.primary
    Canvas(modifier = Modifier.fillMaxSize()) {
        drawCircle(
            color = pointerColor.copy(alpha = alpha),
            radius = 36f,
            center = Offset(x, y),
            style = Stroke(width = 8f)
        )
        drawCircle(
            color = pointerColor.copy(alpha = 0.5f * alpha),
            radius = 12f,
            center = Offset(x, y)
        )
    }
}
