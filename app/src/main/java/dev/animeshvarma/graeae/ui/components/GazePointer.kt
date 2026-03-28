package dev.animeshvarma.graeae.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke

/**
 * Renders the floating tracking circle.
 * Separated into a component to ensure it recomposes independently from the rest of the UI.
 */
@Composable
fun GazePointer(targetX: Float, targetY: Float, isActive: Boolean) {
    if (!isActive) return

    // Secondary UI smoothing layer using Spring Physics
    val animX by animateFloatAsState(
        targetValue = targetX,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "pointerX"
    )

    val animY by animateFloatAsState(
        targetValue = targetY,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "pointerY"
    )

    val pointerColor = MaterialTheme.colorScheme.primary

    Canvas(modifier = Modifier.fillMaxSize()) {
        // Draw an Apple-style hollow pointer
        drawCircle(
            color = pointerColor,
            radius = 36f,
            center = Offset(animX, animY),
            style = Stroke(width = 8f)
        )
        // Inner dot
        drawCircle(
            color = pointerColor.copy(alpha = 0.5f),
            radius = 12f,
            center = Offset(animX, animY)
        )
    }
}