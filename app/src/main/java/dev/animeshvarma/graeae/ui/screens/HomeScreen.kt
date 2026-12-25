package dev.animeshvarma.graeae.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.animeshvarma.graeae.GraeaeViewModel
import dev.animeshvarma.graeae.gaze.CalibrationGeometry
import dev.animeshvarma.graeae.gaze.CalibrationLayout
import dev.animeshvarma.graeae.gaze.CalibrationPreset
import dev.animeshvarma.graeae.model.CalibrationStep
import dev.animeshvarma.graeae.model.GraeaeCopy
import dev.animeshvarma.graeae.model.GraeaeUiState
import dev.animeshvarma.graeae.model.TrackingModel
import dev.animeshvarma.graeae.model.TrackingStatus
import dev.animeshvarma.graeae.overlay.OverlayMode
import dev.animeshvarma.graeae.overlay.OverlayRuntimeState
import dev.animeshvarma.graeae.overlay.PassThroughBackdrop
import dev.animeshvarma.graeae.ui.components.GazePointer

private fun hasCameraPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

@Composable
fun HomeScreen(
    viewModel: GraeaeViewModel,
    uiState: GraeaeUiState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val calibrationProgress by viewModel.calibrationProgress.collectAsState()
    val overlaySettings by viewModel.overlaySettings.collectAsState()
    val overlayState by viewModel.overlayState.collectAsState()

    var hasPermission by remember { mutableStateOf(hasCameraPermission(context)) }
    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var canPostNotifications by remember { mutableStateOf(hasNotificationPermission(context)) }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var contentOriginX by remember { mutableStateOf(0f) }
    var contentOriginY by remember { mutableStateOf(0f) }
    var afterNotificationPermission by remember { mutableStateOf<(() -> Unit)?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasPermission = granted
        permissionDenied = !granted
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        canPostNotifications = granted
        val action = afterNotificationPermission
        afterNotificationPermission = null
        action?.invoke()
    }
    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            viewModel.startBlurOverlay(result.resultCode, result.data)
        }
    }
    val beginOverlayStart: () -> Unit = {
        val doStart: () -> Unit = {
            val wantsBlurBackdrop = if (overlaySettings.touchPassThrough) {
                overlaySettings.passThroughBackdrop == PassThroughBackdrop.BLUR
            } else {
                overlaySettings.mode == OverlayMode.BLUR
            }
            if (wantsBlurBackdrop &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            ) {
                val mpm = context.getSystemService(MediaProjectionManager::class.java)
                runCatching { mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent()) }
            } else {
                viewModel.setOverlayEnabled(true)
            }
            Unit
        }
        if (!canPostNotifications) {
            afterNotificationPermission = doStart
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            doStart()
        }
    }

    // Re-check on return from system settings (camera + overlay permission).
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = hasCameraPermission(context)
                hasPermission = granted
                if (granted) permissionDenied = false
                hasOverlayPermission = Settings.canDrawOverlays(context)
                canPostNotifications = hasNotificationPermission(context)
                viewModel.refreshOverlayState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (!hasPermission) {
        PermissionCard(
            denied = permissionDenied,
            onAllow = { permissionLauncher.launch(Manifest.permission.CAMERA) },
            onOpenSettings = { openAppSettings(context) },
            modifier = modifier
        )
        return
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                val pos = coordinates.localToWindow(Offset.Zero)
                if (kotlin.math.abs(pos.x - contentOriginX) > 0.5f ||
                    kotlin.math.abs(pos.y - contentOriginY) > 0.5f
                ) {
                    contentOriginX = pos.x
                    contentOriginY = pos.y
                }
            }
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        // Loupe 22 Dec edge-rich layout inset: max(16dp, 2.5% of side),
        // top/bottom capped at 48dp; corners sit 6dp further in for the bezel.
        // At least 44px keeps the 40px target ring + 3px stroke unclipped.
        val minInsetPx = with(density) { 16.dp.toPx() }.coerceAtLeast(44f)
        val edgeInsetX = maxOf(minInsetPx, 0.025f * widthPx)
        val edgeInsetY = minOf(
            maxOf(minInsetPx, 0.025f * heightPx),
            with(density) { 48.dp.toPx() }
        )
        val cornerOffsetPx = with(density) { 6.dp.toPx() }
        val calibrationGeometry = remember(widthPx, heightPx, edgeInsetX, edgeInsetY, cornerOffsetPx) {
            CalibrationGeometry(widthPx, heightPx, edgeInsetX, edgeInsetY, cornerOffsetPx)
        }

        LaunchedEffect(widthPx, heightPx, edgeInsetX, edgeInsetY, cornerOffsetPx, contentOriginX, contentOriginY) {
            viewModel.setScreenDimensions(
                widthPx, heightPx, edgeInsetX, edgeInsetY, cornerOffsetPx,
                contentOriginX, contentOriginY
            )
        }

        if (showSettings) {
            OverlaySettingsScreen(
                settings = overlaySettings,
                overlayState = overlayState,
                canDrawOverlays = hasOverlayPermission,
                canPostNotifications = canPostNotifications,
                screenMinDp = minOf(maxWidth.value, maxHeight.value),
                onSettingsChange = { viewModel.updateOverlaySettings(it) },
                onRequestOverlayPermission = { openOverlayPermissionSettings(context) },
                onRequestNotificationPermission = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                onBack = { showSettings = false }
            )
        } else {
            when (uiState.status) {
                TrackingStatus.INITIALIZING -> InitializingScreen(
                    message = uiState.logMessage,
                    onCancel = { viewModel.stopTracking() }
                )

                TrackingStatus.CALIBRATING -> CalibrationOverlay(
                    uiState = uiState,
                    geometry = calibrationGeometry,
                    progress = calibrationProgress,
                    onRetry = { viewModel.retryCalibration() },
                    onCancel = { viewModel.stopTracking() }
                )

                TrackingStatus.TRACKING, TrackingStatus.FACE_LOST -> TrackingScreen(
                    uiState = uiState,
                    overlayState = overlayState,
                    overlayModeLabel = overlaySettings.mode.label,
                    calibrationPointCount = uiState.calibrationPreset.pointCount,
                    canDrawOverlays = hasOverlayPermission,
                    onStop = { viewModel.stopTracking() },
                    onRecalibrate = { viewModel.recalibrate() },
                    onAnchorTap = { x, y -> viewModel.onTap(x, y) },
                    onToggleOverlay = { enable ->
                        if (!enable) {
                            viewModel.setOverlayEnabled(false)
                        } else if (!Settings.canDrawOverlays(context)) {
                            openOverlayPermissionSettings(context)
                        } else {
                            beginOverlayStart()
                        }
                    },
                    onOpenOverlaySettings = { showSettings = true }
                )

                else -> IdleScreen(
                    uiState = uiState,
                    onStart = { viewModel.startCalibration() },
                    onStop = { viewModel.stopTracking() },
                    onModelSelected = { viewModel.setTrackingModel(it) },
                    onPresetSelected = { viewModel.setCalibrationPreset(it) },
                    onClearSavedCalibration = { viewModel.clearSavedCalibration() },
                    onOpenOverlaySettings = { showSettings = true }
                )
            }
        }

        val px = uiState.gazeX
        val py = uiState.gazeY
        if (!showSettings && uiState.status == TrackingStatus.TRACKING && px != null && py != null) {
            val pointerAlpha = if (uiState.pointerConfidence < 0.75f) 0.55f else 1f
            GazePointer(x = px, y = py, alpha = pointerAlpha)
        }
    }
}

@Composable
private fun PermissionCard(
    denied: Boolean,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.Visibility, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text("Graeae follows your eyes", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text(
            "Graeae uses the front camera to estimate where you are looking. " +
                "Everything is processed on this device: no frames leave the phone and the app has no internet permission.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
        if (!denied) {
            Button(onClick = onAllow, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("Allow camera")
            }
        } else {
            Text(
                "Camera access is required for gaze tracking. Enable it in system settings, then come back.",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Text("Open settings")
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onAllow) { Text("Try again") }
        }
    }
}

@Composable
private fun StatusCard(message: String, modifier: Modifier = Modifier, isError: Boolean = false) {
    val container = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant
    val content = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
    val borderColor = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        border = BorderStroke(1.dp, borderColor),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth().animateContentSize()
    ) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (isError) {
                Icon(
                    Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Something went wrong",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
            }
            Text(message, style = MaterialTheme.typography.bodyMedium, color = content, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun IdleScreen(
    uiState: GraeaeUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onModelSelected: (TrackingModel) -> Unit,
    onPresetSelected: (CalibrationPreset) -> Unit,
    onClearSavedCalibration: () -> Unit,
    onOpenOverlaySettings: () -> Unit
) {
    val isError = uiState.status == TrackingStatus.ERROR
    val saved = uiState.savedProfileReady && !isError
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Default.Visibility,
            null,
            Modifier.size(72.dp),
            tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(16.dp))
        Text("Graeae Neural Core", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(32.dp))
        StatusCard(
            message = if (saved) {
                GraeaeCopy.idleStatusMessage(
                    true, uiState.calibrationPreset.label, uiState.calibrationPreset.pointCount
                )
            } else uiState.logMessage,
            isError = isError
        )
        if (saved) {
            Spacer(Modifier.height(6.dp))
            Text(
                GraeaeCopy.SAVED_CALIBRATION_DETAIL,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(16.dp))
        TrackingModelSelector(selected = uiState.trackingModel, onSelect = onModelSelected)
        Spacer(Modifier.height(12.dp))
        CalibrationPresetSelector(
            selected = uiState.calibrationPreset,
            onSelect = onPresetSelected
        )
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onOpenOverlaySettings,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            Text("Overlay settings")
        }
        Spacer(Modifier.height(16.dp))
        if (isError) {
            FilledTonalButton(
                onClick = onStart,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ),
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) {
                Icon(Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(8.dp))
                Text("Try again")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onStop,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) {
                Text("Dismiss")
            }
        } else {
            FilledTonalButton(onClick = onStart, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                Icon(Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(8.dp))
                Text(GraeaeCopy.startLabel(saved))
            }
            if (saved) {
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onClearSavedCalibration) {
                    Text(GraeaeCopy.CLEAR_SAVED_CALIBRATION)
                }
            }
        }
    }
}

@Composable
private fun TrackingModelSelector(
    selected: TrackingModel,
    onSelect: (TrackingModel) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Tracking model",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Text(selected.label)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                TrackingModel.entries.forEach { model ->
                    DropdownMenuItem(
                        text = { Text(model.label) },
                        onClick = {
                            expanded = false
                            onSelect(model)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun CalibrationPresetSelector(
    selected: CalibrationPreset,
    onSelect: (CalibrationPreset) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Calibration detail",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Text(GraeaeCopy.presetLabel(selected))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                CalibrationPreset.entries.forEach { preset ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(GraeaeCopy.presetLabel(preset))
                                Text(
                                    preset.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        onClick = {
                            expanded = false
                            onSelect(preset)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun TrackingScreen(
    uiState: GraeaeUiState,
    overlayState: OverlayRuntimeState,
    overlayModeLabel: String,
    calibrationPointCount: Int,
    canDrawOverlays: Boolean,
    onStop: () -> Unit,
    onRecalibrate: () -> Unit,
    onAnchorTap: (Float, Float) -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onOpenOverlaySettings: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize()) {
        // Background tap layer: tapping where you are looking adds a drift
        // anchor. Buttons above consume their own taps.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(uiState.status) {
                    if (uiState.status == TrackingStatus.TRACKING) {
                        detectTapGestures { offset -> onAnchorTap(offset.x, offset.y) }
                    }
                }
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(Icons.Default.Visibility, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text("Graeae Neural Core", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(20.dp))
            StatusCard(message = uiState.logMessage)
            Spacer(Modifier.height(10.dp))
            Text(
                "Tap anywhere you are looking to correct drift — no full recalibration needed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(14.dp))
            val overlayText = when {
                overlayState.error != null -> "Overlay: ${overlayState.error}"
                overlayState.enabled && overlayState.visible -> "Overlay ($overlayModeLabel) visible over other apps."
                overlayState.enabled -> "Overlay ($overlayModeLabel) armed — switch to another app to use it."
                else -> "Overlay off — mode: $overlayModeLabel."
            }
            Text(
                overlayText,
                style = MaterialTheme.typography.bodySmall,
                color = if (overlayState.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onToggleOverlay(!overlayState.enabled) },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Text(
                    when {
                        overlayState.enabled -> "Stop overlay"
                        !canDrawOverlays -> "Grant overlay permission"
                        else -> "Start overlay over other apps"
                    }
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenOverlaySettings,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text("Overlay settings")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onRecalibrate,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Text("Recalibrate ($calibrationPointCount points)")
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onStop,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Icon(Icons.Default.Stop, null)
                Spacer(Modifier.width(8.dp))
                Text("Terminate Tracking")
            }
        }
    }
}

@Composable
private fun InitializingScreen(
    message: String,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Default.Visibility, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text("Graeae Neural Core", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(32.dp))
        StatusCard(message = message)
        Spacer(Modifier.height(32.dp))
        OutlinedButton(
            onClick = onCancel,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth().height(56.dp)
        ) {
            Text("Cancel")
        }
    }
}

@Composable
private fun CalibrationOverlay(
    uiState: GraeaeUiState,
    geometry: CalibrationGeometry,
    progress: Float,
    onRetry: () -> Unit,
    onCancel: () -> Unit
) {
    val step = uiState.calibrationStep
    val (targetX, targetY) = CalibrationLayout.target(step, geometry)
        ?: Pair(-100f, -100f)

    Box(modifier = Modifier.fillMaxSize()) {
        AutoCalibrationTarget(x = targetX, y = targetY, progress = progress)

        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(48.dp))
            Text(
                text = "Hold the phone comfortably and steady — look at each dot until the ring fills.",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            val hint = uiState.calibrationHint
            val preset = uiState.calibrationPreset
            val pointNumber = (preset.steps.indexOf(step) + 1).coerceAtLeast(1)
            Text(
                text = when {
                    hint != null -> hint
                    uiState.calibrationError != null -> "Calibration looks off: ${uiState.calibrationError}"
                    else -> "Point $pointNumber of ${preset.pointCount} — look at the dot and hold your gaze."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (uiState.calibrationError != null || hint != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.weight(1f))
            if (uiState.calibrationError != null) {
                Button(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) {
                    Text("Retry calibration", fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(8.dp))
            }
            OutlinedButton(
                onClick = onCancel,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) {
                Text("Cancel", fontWeight = FontWeight.SemiBold)
            }
            // Keep the bottom edge calibration dot clear of Cancel.
            Spacer(Modifier.height(48.dp))
        }
    }
}

/** Visual target that fills a circular progress ring as the point is captured. */
@Composable
fun AutoCalibrationTarget(x: Float, y: Float, progress: Float) {
    val color = MaterialTheme.colorScheme.error
    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(100, easing = LinearEasing),
        label = "progress"
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
        drawCircle(color = color, radius = 12f, center = Offset(x, y))
        drawCircle(color = color.copy(alpha = 0.2f), radius = 40f, center = Offset(x, y), style = Stroke(width = 6f))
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

private fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun openOverlayPermissionSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
