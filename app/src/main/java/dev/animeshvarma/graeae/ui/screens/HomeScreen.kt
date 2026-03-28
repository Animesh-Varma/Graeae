package dev.animeshvarma.graeae.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.animeshvarma.graeae.GraeaeViewModel
import dev.animeshvarma.graeae.ml.GazeTrackerEngine
import dev.animeshvarma.graeae.model.CalibrationStep
import dev.animeshvarma.graeae.model.TrackingStatus
import dev.animeshvarma.graeae.model.GraeaeUiState
import dev.animeshvarma.graeae.ui.components.GazePointer

@Composable
fun HomeScreen(
    viewModel: GraeaeViewModel,
    uiState: GraeaeUiState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val calibrationProgress by viewModel.calibrationProgress.collectAsState()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted -> viewModel.onPermissionResult(isGranted) }

    val engine = remember { GazeTrackerEngine(context) }

    LaunchedEffect(Unit) {
        if (!uiState.isCameraPermissionGranted) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(uiState.isCameraPermissionGranted) {
        if (uiState.isCameraPermissionGranted) {
            engine.start(
                lifecycleOwner = lifecycleOwner,
                onGazeDetected = { irisX, irisY ->
                    viewModel.processMLCoordinates(irisX, irisY)
                },
                onError = {}
            )
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }

        LaunchedEffect(widthPx, heightPx) {
            viewModel.setScreenDimensions(widthPx, heightPx)
        }

        // --- CALIBRATION OVERLAY ---
        if (uiState.status == TrackingStatus.CALIBRATING) {
            Box(modifier = Modifier.fillMaxSize()) {
                val padX = widthPx * 0.1f
                val padY = heightPx * 0.1f

                val (targetX, targetY) = when (uiState.calibrationStep) {
                    CalibrationStep.TOP_LEFT -> Pair(padX, padY)
                    CalibrationStep.TOP_RIGHT -> Pair(widthPx - padX, padY)
                    CalibrationStep.BOTTOM_RIGHT -> Pair(widthPx - padX, heightPx - padY)
                    CalibrationStep.BOTTOM_LEFT -> Pair(padX, heightPx - padY)
                    CalibrationStep.CENTER -> Pair(widthPx / 2f, heightPx / 2f)
                    CalibrationStep.DONE -> Pair(-100f, -100f)
                }

                // Draw the auto-filling target
                AutoCalibrationTarget(x = targetX, y = targetY, progress = calibrationProgress)

                Text(
                    text = "Stare directly at the red dot...",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.Center).padding(top = 100.dp)
                )
            }
        } else {
            // --- MAIN UI CONTENT ---
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Default.Visibility, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.height(16.dp))
                Text("Graeae Neural Core", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(32.dp))

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().animateContentSize()
                ) {
                    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Status: ${uiState.status.name}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(4.dp))
                        Text(uiState.logMessage, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                Spacer(modifier = Modifier.height(32.dp))

                if (uiState.status == TrackingStatus.IDLE) {
                    FilledTonalButton(onClick = { viewModel.initializeModel() }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                        Icon(Icons.Default.PlayArrow, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Initiate Neural Calibration")
                    }
                } else if (uiState.status == TrackingStatus.TRACKING) {
                    OutlinedButton(onClick = { viewModel.stopTracking() }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error), modifier = Modifier.fillMaxWidth().height(56.dp)) {
                        Icon(Icons.Default.Stop, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Terminate Tracking")
                    }
                }
            }
        }

        // --- THE IN-APP POINTER OVERLAY ---
        GazePointer(
            targetX = uiState.gazeX,
            targetY = uiState.gazeY,
            isActive = uiState.status == TrackingStatus.TRACKING
        )
    }
}

/**
 * Visual target that automatically fills a circular progress ring based on frame capture.
 */
@Composable
fun AutoCalibrationTarget(x: Float, y: Float, progress: Float) {
    val color = MaterialTheme.colorScheme.error
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(100, easing = LinearEasing),
        label = "progress"
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
        // Inner dot
        drawCircle(color = color, radius = 12f, center = Offset(x, y))

        // Progress ring background
        drawCircle(color = color.copy(alpha = 0.2f), radius = 40f, center = Offset(x, y), style = Stroke(width = 6f))

        // Auto-filling progress arc
        drawArc(
            color = color,
            startAngle = -90f,
            sweepAngle = 360f * animatedProgress,
            useCenter = false,
            topLeft = Offset(x - 40f, y - 40f),
            size = Size(80f, 80f),
            style = Stroke(width = 6f, cap = StrokeCap.Round)
        )
    }
}