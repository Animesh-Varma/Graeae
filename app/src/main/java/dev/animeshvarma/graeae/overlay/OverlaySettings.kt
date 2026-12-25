package dev.animeshvarma.graeae.overlay

import kotlin.math.hypot

/**
 * Overlay modes:
 * - [SHOW]: opaque scrim with a feathered transparent hole (exact lighten/show).
 * - [DIM]: softer translucent scrim fallback, option to let touches through.
 * - [BLUR]: experimental MediaProjection capture + app-side blur (Android 14+).
 */
enum class OverlayMode(val label: String) {
    SHOW("Show"),
    DIM("Dim"),
    BLUR("Blur (experimental)")
}

enum class BlurFallback(val label: String) {
    SHOW("Show"),
    DIM("Dim")
}

/** Backdrop used while touch pass-through is enabled. */
enum class PassThroughBackdrop(val label: String) {
    DARK("Dark scrim"),
    BLUR("Blur (experimental)")
}

/**
 * Persisted overlay parameters (Loupe 22 Dec schema).
 *
 * `smoothing` maps inversely to the overlay pointer filter cutoff:
 * 0.0 -> 1.20 Hz (responsive), 1.0 -> 0.20 Hz (heavy), default 0.85 -> 0.35 Hz
 * (the gaze engine default).
 */
data class OverlaySettings(
    val mode: OverlayMode = OverlayMode.SHOW,
    val enabled: Boolean = false,
    /** Hole radius as a fraction of min(screen width, height). */
    val spotRadiusFraction: Float = 0.16f,
    /** Feather width as a fraction of the hole radius. */
    val featherFraction: Float = 0.30f,
    /** Opacity of the outside scrim, 0.30..1.0. */
    val outsideDim: Float = 1.0f,
    /** ARGB scrim colour; default opaque black. */
    val scrimColor: Int = 0xFF000000.toInt(),
    /** Blur radius in dp, 0..48 (BLUR capture mode). */
    val blurRadiusDp: Int = 20,
    /** Mode used when BLUR capture is unavailable/declined/stops. */
    val blurFallback: BlurFallback = BlurFallback.SHOW,
    /** Show a ring at the gaze point (the "show circle" toggle). */
    val showPointer: Boolean = true,
    val pointerRadiusDp: Int = 18,
    val pointerColor: Int = 0xFFD0BCFF.toInt(),
    val showCrosshair: Boolean = false,
    val offsetXDp: Float = 0f,
    val offsetYDp: Float = 0f,
    val smoothing: Float = 0.85f,
    val predictionEnabled: Boolean = true,
    /** Let touches through at the cost of opacity (window alpha <= 0.8). */
    val touchPassThrough: Boolean = false,
    /** Darkness/opacity of the pass-through backdrop, 0..0.8 (capped by Android 12+). */
    val passThroughDim: Float = 0.60f,
    /** Backdrop while touch pass-through is enabled: dark scrim or capture blur. */
    val passThroughBackdrop: PassThroughBackdrop = PassThroughBackdrop.DARK,
    val keepScreenOn: Boolean = false,
    val showHandle: Boolean = false
) {
    fun normalize(): OverlaySettings = copy(
        spotRadiusFraction = spotRadiusFraction.coerceIn(0.06f, 0.40f),
        featherFraction = featherFraction.coerceIn(0f, 0.9f),
        outsideDim = outsideDim.coerceIn(0.30f, 1.0f),
        blurRadiusDp = blurRadiusDp.coerceIn(0, 48),
        pointerRadiusDp = pointerRadiusDp.coerceIn(6, 40),
        offsetXDp = offsetXDp.coerceIn(-MAX_OFFSET_DP, MAX_OFFSET_DP),
        offsetYDp = offsetYDp.coerceIn(-MAX_OFFSET_DP, MAX_OFFSET_DP),
        smoothing = smoothing.coerceIn(0f, 1f),
        passThroughDim = passThroughDim.coerceIn(0f, PASS_THROUGH_MAX_ALPHA)
    )

    /** True when the user selected a blur backdrop (normal Blur mode or pass-through Blur). */
    fun requestsBlur(): Boolean =
        if (touchPassThrough) {
            passThroughBackdrop == PassThroughBackdrop.BLUR
        } else {
            mode == OverlayMode.BLUR
        }

    /** True when the active overlay needs capture blur and the platform supports it (API 34+). */
    fun wantsBlurBackdrop(blurSupported: Boolean): Boolean = requestsBlur() && blurSupported

    /** Map smoothing slider to a One-Euro-like cutoff in Hz (0.20..1.20). */
    fun overlayCutoffHz(): Double = (1.20 - smoothing * 1.00).coerceIn(0.20, 1.20)

    /** Effective drawing mode when capture is not active (BLUR falls back). */
    fun effectiveMode(captureActive: Boolean, blurSupported: Boolean = true): OverlayMode {
        if (touchPassThrough) {
            // Pass-through dark scrim is drawn opaque and window alpha controls
            // transparency; pass-through Blur uses capture when active/supported,
            // otherwise falls back to the dark scrim.
            return if (wantsBlurBackdrop(blurSupported) && captureActive) {
                OverlayMode.BLUR
            } else {
                OverlayMode.SHOW
            }
        }
        if (mode != OverlayMode.BLUR || !blurSupported) {
            return if (mode == OverlayMode.BLUR) blurFallbackMode() else mode
        }
        if (captureActive) return OverlayMode.BLUR
        return blurFallbackMode()
    }

    fun blurFallbackMode(): OverlayMode = when (blurFallback) {
        BlurFallback.SHOW -> OverlayMode.SHOW
        BlurFallback.DIM -> OverlayMode.DIM
    }

    companion object {
        const val MAX_OFFSET_DP = 24f
        /** Default outsideDim when switching to DIM. */
        const val DIM_DEFAULT_OUTSIDE = 0.72f
        /** Android 12+ untrusted-touch clamp for TYPE_APPLICATION_OVERLAY + NOT_TOUCHABLE. */
        const val PASS_THROUGH_MAX_ALPHA = 0.8f
        /** Minimum supported Android 14 for capture blur. */
        const val BLUR_MIN_API = 34
        val DEFAULTS = OverlaySettings()
    }
}

/** Pure mapping from calibrated content-area gaze coordinates to overlay screen px. */
data class OverlayGeometry(
    val contentOriginX: Float = 0f,
    val contentOriginY: Float = 0f,
    val contentWidthPx: Float = 1080f,
    val contentHeightPx: Float = 2400f,
    val displayWidthPx: Float = 1080f,
    val displayHeightPx: Float = 2400f,
    val density: Float = 1f
) {
    /** Gaze pointer in content-area px -> screen px for the full-screen overlay. */
    fun toScreen(gazeX: Float, gazeY: Float, settings: OverlaySettings): Pair<Float, Float> {
        val x = contentOriginX + gazeX + settings.offsetXDp * density
        val y = contentOriginY + gazeY + settings.offsetYDp * density
        return x.coerceIn(0f, displayWidthPx) to y.coerceIn(0f, displayHeightPx)
    }

    /** Hole radius in screen px: fraction of min(view width, height). */
    fun holeRadiusPx(widthPx: Float, heightPx: Float, settings: OverlaySettings): Float =
        settings.spotRadiusFraction.coerceIn(0.06f, 0.40f) * minOf(widthPx, heightPx)

    /** Feathered mask stops: clear until (1 - feather) * radius, fade to edge. */
    fun featherStops(settings: OverlaySettings): FloatArray {
        val f = settings.featherFraction.coerceIn(0f, 0.9f)
        return floatArrayOf(0f, (1f - f).coerceIn(0f, 0.999f), 1f)
    }

    /**
     * One-pole smoothing in screen px using the settings' cutoff (0.20..1.20 Hz).
     * `smoothing == 0` still uses a light 1.2 Hz pole; callers wanting raw
     * pass-through can use `snap`/smoothing value 0 and small dt.
     */
    fun smooth(
        previousX: Float?,
        previousY: Float?,
        targetX: Float,
        targetY: Float,
        settings: OverlaySettings,
        dtMs: Long
    ): Pair<Float, Float> {
        if (previousX == null || previousY == null) return targetX to targetY
        val dt = dtMs.coerceIn(1L, 200L) / 1000.0
        val cutoff = settings.overlayCutoffHz()
        val tau = 1.0 / (2.0 * Math.PI * cutoff)
        val alpha = (dt / (tau + dt)).coerceIn(0.01, 1.0)
        return (previousX + alpha * (targetX - previousX)).toFloat() to
            (previousY + alpha * (targetY - previousY)).toFloat()
    }
}

/** Window alpha cap that lets touches pass through on Android 12+. */
internal fun effectiveWindowAlpha(settings: OverlaySettings, maxObscuringOpacity: Float): Float {
    if (!settings.touchPassThrough) return 1f
    return settings.passThroughDim
        .coerceIn(0f, OverlaySettings.PASS_THROUGH_MAX_ALPHA)
        .coerceAtMost(maxObscuringOpacity.coerceIn(0f, 1f))
}

internal fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float =
    hypot((x1 - x2).toDouble(), (y1 - y2).toDouble()).toFloat()
