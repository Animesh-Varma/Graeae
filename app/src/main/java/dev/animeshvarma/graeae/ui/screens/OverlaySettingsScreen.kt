package dev.animeshvarma.graeae.ui.screens

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.animeshvarma.graeae.overlay.BlurFallback
import dev.animeshvarma.graeae.overlay.OverlayMode
import dev.animeshvarma.graeae.overlay.OverlayRuntimeState
import dev.animeshvarma.graeae.overlay.OverlaySettings
import dev.animeshvarma.graeae.overlay.PassThroughBackdrop
import kotlin.math.roundToInt

@Composable
fun OverlaySettingsScreen(
    settings: OverlaySettings,
    overlayState: OverlayRuntimeState,
    canDrawOverlays: Boolean,
    canPostNotifications: Boolean,
    screenMinDp: Float,
    onSettingsChange: (OverlaySettings) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onBack: () -> Unit
) {
    val blurSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("Back") }
            Spacer(Modifier.width(8.dp))
            Text(
                "Overlay settings",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (canDrawOverlays) "Overlay permission: granted" else "Overlay permission: not granted",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (!canDrawOverlays) {
                    Text(
                        "Grant 'Display over other apps' in system settings. Some OEMs also require an " +
                            "auto-start/background switch.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onRequestOverlayPermission,
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) { Text("Grant overlay permission") }
                } else {
                    val status = when {
                        overlayState.error != null -> "Overlay: ${overlayState.error}"
                        overlayState.enabled && overlayState.visible -> "Overlay visible over other apps"
                        overlayState.enabled -> "Overlay armed — switch to another app to use it"
                        else -> "Overlay off"
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !canPostNotifications) {
                    Text(
                        "Notifications are off (service still runs; notification is hidden).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = onRequestNotificationPermission,
                        modifier = Modifier.fillMaxWidth().height(44.dp)
                    ) { Text("Allow notifications") }
                }
                val requestsBlur = if (settings.touchPassThrough) {
                    settings.passThroughBackdrop == PassThroughBackdrop.BLUR
                } else {
                    settings.mode == OverlayMode.BLUR
                }
                if (requestsBlur && blurSupported) {
                    Text(
                        "Blur asks for screen capture consent each time. Pick a single app (not Entire screen).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Text(
            "Show: exact spotlight (opaque outside, clear feathered hole). Dim: softer translucent " +
                "scrim. Blur (experimental, Android 14+): captures an app and blurs it outside the " +
                "hole — latency, consent, and FLAG_SECURE black-out apply. Touch pass-through lets " +
                "taps reach the app below with adjustable darkness or a Blur backdrop.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        SwitchRow(
            title = "Let touches through (pass-through click)",
            subtitle = "Window alpha is capped at 80% so taps reach the app below; choose dark scrim opacity or a Blur backdrop",
            checked = settings.touchPassThrough,
            onChange = { onSettingsChange(settings.copy(touchPassThrough = it)) }
        )

        if (settings.touchPassThrough) {
            Text("Pass-through backdrop", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PassThroughBackdrop.entries.forEach { backdrop ->
                    val enabled = backdrop != PassThroughBackdrop.BLUR || blurSupported
                    FilterChip(
                        selected = settings.passThroughBackdrop == backdrop,
                        enabled = enabled,
                        onClick = { onSettingsChange(settings.copy(passThroughBackdrop = backdrop)) },
                        label = {
                            Text(
                                if (backdrop == PassThroughBackdrop.BLUR && !blurSupported) {
                                    "Blur (needs Android 14+)"
                                } else {
                                    backdrop.label
                                }
                            )
                        }
                    )
                }
            }
            if (settings.passThroughBackdrop == PassThroughBackdrop.BLUR && !blurSupported) {
                Text(
                    "Blur needs Android 14+; pass-through will use the dark scrim fallback.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ParamSlider(
                label = "Pass-through darkness / opacity",
                value = settings.passThroughDim,
                range = 0f..OverlaySettings.PASS_THROUGH_MAX_ALPHA,
                valueText = "${(settings.passThroughDim * 100).roundToInt()}% dark " +
                    "(${(100 - settings.passThroughDim * 100).roundToInt()}% see-through)",
                onChange = { onSettingsChange(settings.copy(passThroughDim = it)) }
            )
            Text(
                "Android 12+ caps pass-through overlay opacity at 80% so touches pass through. " +
                    "Lower values are more transparent. Dark pass-through is a dim, not a privacy shield.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (settings.passThroughBackdrop == PassThroughBackdrop.BLUR && blurSupported) {
                Text(
                    "Blur backdrop: asks for screen capture consent each start; pick a single app. " +
                        "The gaze hole stays transparent (live app); outside is blurred at the chosen opacity. " +
                        "Falls back to the dark scrim on cancel/stop/protected content.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ParamSlider(
                    label = "Blur strength",
                    value = settings.blurRadiusDp.toFloat(),
                    range = 0f..48f,
                    valueText = "${settings.blurRadiusDp} dp",
                    onChange = { onSettingsChange(settings.copy(blurRadiusDp = it.roundToInt())) }
                )
            }
        } else {
            Text("Mode", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OverlayMode.entries.forEach { mode ->
                    val enabled = mode != OverlayMode.BLUR || blurSupported
                    FilterChip(
                        selected = settings.mode == mode,
                        enabled = enabled,
                        onClick = {
                            val next = when (mode) {
                                OverlayMode.DIM -> settings.copy(
                                    mode = mode,
                                    outsideDim = if (settings.mode == OverlayMode.SHOW) OverlaySettings.DIM_DEFAULT_OUTSIDE else settings.outsideDim
                                )
                                OverlayMode.SHOW -> settings.copy(
                                    mode = mode,
                                    outsideDim = if (settings.mode == OverlayMode.DIM && settings.outsideDim <= 0.73f) 1.0f else settings.outsideDim
                                )
                                OverlayMode.BLUR -> settings.copy(mode = mode)
                            }
                            onSettingsChange(next)
                        },
                        label = { Text(if (mode == OverlayMode.BLUR && !blurSupported) "Blur (needs Android 14+)" else mode.label) }
                    )
                }
            }
        }

        ParamSlider(
            label = "Hole size",
            value = settings.spotRadiusFraction,
            range = 0.06f..0.40f,
            valueText = "${(settings.spotRadiusFraction * screenMinDp).roundToInt()} dp",
            onChange = { onSettingsChange(settings.copy(spotRadiusFraction = it)) }
        )
        ParamSlider(
            label = "Edge softness",
            value = settings.featherFraction,
            range = 0f..0.9f,
            valueText = "${(settings.featherFraction * 100).roundToInt()}%",
            onChange = { onSettingsChange(settings.copy(featherFraction = it)) }
        )
        if (!settings.touchPassThrough) {
            ParamSlider(
                label = "Darkness outside",
                value = settings.outsideDim,
                range = 0.30f..1.0f,
                valueText = "${(settings.outsideDim * 100).roundToInt()}%",
                onChange = { onSettingsChange(settings.copy(outsideDim = it)) }
            )
        }

        Text("Scrim colour", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        ColorSwatches(
            selected = settings.scrimColor,
            colors = listOf(
                "Black" to 0xFF000000.toInt(),
                "Navy" to 0xFF0A1428.toInt(),
                "Grey" to 0xFF303030.toInt()
            ),
            onSelect = { onSettingsChange(settings.copy(scrimColor = it)) }
        )

        SwitchRow(
            title = "Show circle / pointer ring",
            subtitle = "Ring at the gaze point (the show circle toggle)",
            checked = settings.showPointer,
            onChange = { onSettingsChange(settings.copy(showPointer = it)) }
        )
        ParamSlider(
            label = "Pointer radius",
            value = settings.pointerRadiusDp.toFloat(),
            range = 6f..40f,
            valueText = "${settings.pointerRadiusDp} dp",
            onChange = { onSettingsChange(settings.copy(pointerRadiusDp = it.roundToInt())) }
        )
        Text("Pointer colour", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        ColorSwatches(
            selected = settings.pointerColor,
            colors = listOf(
                "Lilac" to 0xFFD0BCFF.toInt(),
                "White" to 0xFFFFFFFF.toInt(),
                "Cyan" to 0xFF80DEEA.toInt()
            ),
            onSelect = { onSettingsChange(settings.copy(pointerColor = it)) }
        )
        SwitchRow(
            title = "Crosshair",
            subtitle = "Draw a crosshair through the hole centre",
            checked = settings.showCrosshair,
            onChange = { onSettingsChange(settings.copy(showCrosshair = it)) }
        )

        if (!settings.touchPassThrough && settings.mode == OverlayMode.BLUR) {
            ParamSlider(
                label = "Blur strength",
                value = settings.blurRadiusDp.toFloat(),
                range = 0f..48f,
                valueText = "${settings.blurRadiusDp} dp",
                onChange = { onSettingsChange(settings.copy(blurRadiusDp = it.roundToInt())) }
            )
            Text("Blur fallback", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BlurFallback.entries.forEach { fb ->
                    FilterChip(
                        selected = settings.blurFallback == fb,
                        onClick = { onSettingsChange(settings.copy(blurFallback = fb)) },
                        label = { Text(fb.label) }
                    )
                }
            }
        }

        ParamSlider(
            label = "Smoothing (${String.format(java.util.Locale.US, "%.2f", settings.overlayCutoffHz())} Hz)",
            value = settings.smoothing,
            range = 0f..1f,
            valueText = "${(settings.smoothing * 100).roundToInt()}%",
            onChange = { onSettingsChange(settings.copy(smoothing = it)) }
        )
        SwitchRow(
            title = "Predict briefly when lost",
            subtitle = "Use short coasting instead of freezing immediately",
            checked = settings.predictionEnabled,
            onChange = { onSettingsChange(settings.copy(predictionEnabled = it)) }
        )
        ParamSlider(
            label = "Nudge centre X",
            value = settings.offsetXDp,
            range = -OverlaySettings.MAX_OFFSET_DP..OverlaySettings.MAX_OFFSET_DP,
            valueText = "${settings.offsetXDp.roundToInt()} dp",
            onChange = { onSettingsChange(settings.copy(offsetXDp = it)) }
        )
        ParamSlider(
            label = "Nudge centre Y",
            value = settings.offsetYDp,
            range = -OverlaySettings.MAX_OFFSET_DP..OverlaySettings.MAX_OFFSET_DP,
            valueText = "${settings.offsetYDp.roundToInt()} dp",
            onChange = { onSettingsChange(settings.copy(offsetYDp = it)) }
        )

        SwitchRow(
            title = "Keep screen on",
            subtitle = "Hold the display awake while the overlay runs",
            checked = settings.keepScreenOn,
            onChange = { onSettingsChange(settings.copy(keepScreenOn = it)) }
        )

        OutlinedButton(
            onClick = { onSettingsChange(OverlaySettings()) },
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("Reset defaults") }
        Text(
            "System UI (status/navigation bars, keyboard, notification shade, lock screen) is drawn " +
                "above the overlay; apps can hide overlays on secure screens. " +
                "The default opaque shield blocks touches to apps underneath; turn the overlay off " +
                "from the notification or this app to interact. Pass-through lets taps through via <=80% window opacity.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ColorSwatches(
    selected: Int,
    colors: List<Pair<String, Int>>,
    onSelect: (Int) -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        colors.forEach { (label, argb) ->
            FilterChip(
                selected = selected == argb,
                onClick = { onSelect(argb) },
                label = { Text(label) }
            )
        }
    }
}

@Composable
private fun ParamSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueText: String,
    onChange: (Float) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range
        )
    }
}
