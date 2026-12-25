package dev.animeshvarma.graeae.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlaySettingsTest {

    @Test
    fun `defaults match Loupe schema`() {
        val s = OverlaySettings()
        assertEquals(OverlayMode.SHOW, s.mode)
        assertEquals(0.16f, s.spotRadiusFraction, 0.001f)
        assertEquals(0.30f, s.featherFraction, 0.001f)
        assertEquals(1.0f, s.outsideDim, 0.001f)
        assertEquals(0xFF000000.toInt(), s.scrimColor)
        assertEquals(20, s.blurRadiusDp)
        assertEquals(BlurFallback.SHOW, s.blurFallback)
        assertTrue(s.showPointer)
        assertEquals(18, s.pointerRadiusDp)
        assertFalse(s.showCrosshair)
        assertEquals(0.35, s.overlayCutoffHz(), 0.01)
        assertTrue(s.predictionEnabled)
        assertFalse(s.touchPassThrough)
        assertEquals(0.60f, s.passThroughDim, 0.001f)
        assertEquals(PassThroughBackdrop.DARK, s.passThroughBackdrop)
        assertFalse(s.keepScreenOn)
    }

    @Test
    fun `normalize clamps out of range values`() {
        val raw = OverlaySettings(
            spotRadiusFraction = 99f,
            featherFraction = -2f,
            outsideDim = 0.1f,
            blurRadiusDp = 100,
            pointerRadiusDp = 1,
            offsetXDp = 500f,
            offsetYDp = -500f,
            smoothing = 5f,
            passThroughDim = 2f
        ).normalize()
        assertEquals(0.40f, raw.spotRadiusFraction, 0.001f)
        assertEquals(0f, raw.featherFraction, 0.001f)
        assertEquals(0.30f, raw.outsideDim, 0.001f)
        assertEquals(48, raw.blurRadiusDp)
        assertEquals(6, raw.pointerRadiusDp)
        assertEquals(24f, raw.offsetXDp, 0.001f)
        assertEquals(-24f, raw.offsetYDp, 0.001f)
        assertEquals(1f, raw.smoothing, 0.001f)
        assertEquals(0.8f, raw.passThroughDim, 0.001f)

        val low = OverlaySettings(
            spotRadiusFraction = 0f,
            featherFraction = 5f,
            outsideDim = 5f,
            blurRadiusDp = -4,
            pointerRadiusDp = 99,
            smoothing = -3f,
            passThroughDim = -1f
        ).normalize()
        assertEquals(0.06f, low.spotRadiusFraction, 0.001f)
        assertEquals(0.9f, low.featherFraction, 0.001f)
        assertEquals(1.0f, low.outsideDim, 0.001f)
        assertEquals(0, low.blurRadiusDp)
        assertEquals(40, low.pointerRadiusDp)
        assertEquals(0f, low.smoothing, 0.001f)
        assertEquals(0f, low.passThroughDim, 0.001f)
    }

    @Test
    fun `smoothing maps inversely to cutoff 0_20 to 1_20 Hz`() {
        assertEquals(1.20, OverlaySettings(smoothing = 0f).overlayCutoffHz(), 0.001)
        assertEquals(0.35, OverlaySettings(smoothing = 0.85f).overlayCutoffHz(), 0.005)
        assertEquals(0.20, OverlaySettings(smoothing = 1f).overlayCutoffHz(), 0.001)
    }

    @Test
    fun `blur mode falls back to show or dim when capture inactive`() {
        val blurShow = OverlaySettings(mode = OverlayMode.BLUR, blurFallback = BlurFallback.SHOW)
        assertEquals(OverlayMode.SHOW, blurShow.effectiveMode(captureActive = false))
        assertEquals(OverlayMode.BLUR, blurShow.effectiveMode(captureActive = true))
        val blurDim = OverlaySettings(mode = OverlayMode.BLUR, blurFallback = BlurFallback.DIM)
        assertEquals(OverlayMode.DIM, blurDim.effectiveMode(captureActive = false))
        assertEquals(OverlayMode.SHOW, OverlaySettings(mode = OverlayMode.SHOW).effectiveMode(false))
        assertEquals(OverlayMode.DIM, OverlaySettings(mode = OverlayMode.DIM).effectiveMode(false))
        // Blur is disabled below API 34: falls back even if captureActive was requested.
        assertEquals(
            OverlayMode.SHOW,
            blurShow.effectiveMode(captureActive = true, blurSupported = false)
        )
        assertEquals(
            OverlayMode.DIM,
            blurDim.effectiveMode(captureActive = true, blurSupported = false)
        )
    }

    @Test
    fun `pass-through backdrop supports dark scrim opacity and API34 blur fallback`() {
        val dark = OverlaySettings(
            touchPassThrough = true,
            passThroughBackdrop = PassThroughBackdrop.DARK,
            mode = OverlayMode.DIM
        )
        assertFalse(dark.requestsBlur())
        assertFalse(dark.wantsBlurBackdrop(blurSupported = true))
        // Dark pass-through always renders the opaque scrim (window alpha controls transparency).
        assertEquals(OverlayMode.SHOW, dark.effectiveMode(captureActive = true, blurSupported = true))

        val blur = OverlaySettings(
            touchPassThrough = true,
            passThroughBackdrop = PassThroughBackdrop.BLUR,
            mode = OverlayMode.SHOW
        )
        assertTrue(blur.requestsBlur())
        assertTrue(blur.wantsBlurBackdrop(blurSupported = true))
        assertFalse(blur.wantsBlurBackdrop(blurSupported = false))
        assertEquals(OverlayMode.BLUR, blur.effectiveMode(captureActive = true, blurSupported = true))
        assertEquals(OverlayMode.SHOW, blur.effectiveMode(captureActive = false, blurSupported = true))
        assertEquals(OverlayMode.SHOW, blur.effectiveMode(captureActive = true, blurSupported = false))
    }

    @Test
    fun `geometry maps offsets and clamps hole to screen`() {
        val g = OverlayGeometry(
            contentOriginX = 10f, contentOriginY = 20f,
            contentWidthPx = 1080f, contentHeightPx = 2000f,
            displayWidthPx = 1080f, displayHeightPx = 2400f, density = 2f
        )
        val s = OverlaySettings(offsetXDp = 5f, offsetYDp = -4f)
        val (x, y) = g.toScreen(100f, 200f, s)
        assertEquals(120f, x, 0.001f)
        assertEquals(212f, y, 0.001f)
        val (clampedX, clampedY) = g.toScreen(5000f, -5000f, OverlaySettings())
        assertEquals(1080f, clampedX, 0.001f)
        assertEquals(0f, clampedY, 0.001f)
    }

    @Test
    fun `hole radius and feather stops follow fraction formula`() {
        val g = OverlayGeometry(density = 3f)
        val s = OverlaySettings(spotRadiusFraction = 0.16f, featherFraction = 0.30f)
        assertEquals(0.16f * 1080f, g.holeRadiusPx(1080f, 2400f, s), 0.01f)
        val stops = g.featherStops(s)
        assertEquals(0f, stops[0], 0.0001f)
        assertEquals(0.7f, stops[1], 0.001f)
        assertEquals(1f, stops[2], 0.0001f)
        // feather 0 still yields strictly increasing valid stops for RadialGradient.
        val hard = g.featherStops(s.copy(featherFraction = 0f))
        assertTrue(hard[1] > 0.9f && hard[1] < 1f)
        val soft = g.featherStops(s.copy(featherFraction = 0.9f))
        assertEquals(0.1f, soft[1], 0.001f)
    }

    @Test
    fun `pass-through window alpha uses passThroughDim and never exceeds obscuring cap`() {
        assertEquals(1f, effectiveWindowAlpha(OverlaySettings(touchPassThrough = false), 0.8f), 0.0001f)
        assertEquals(
            0f,
            effectiveWindowAlpha(OverlaySettings(touchPassThrough = true, passThroughDim = 0f), 0.8f),
            0.0001f
        )
        assertEquals(
            0.45f,
            effectiveWindowAlpha(OverlaySettings(touchPassThrough = true, passThroughDim = 0.45f), 0.8f),
            0.0001f
        )
        // Android 12+ clamp: values above 0.8 are capped at maxObscuringOpacity.
        assertEquals(
            0.8f,
            effectiveWindowAlpha(OverlaySettings(touchPassThrough = true, passThroughDim = 1f), 0.8f),
            0.0001f
        )
        // Lower device maximum caps further.
        assertEquals(
            0.6f,
            effectiveWindowAlpha(OverlaySettings(touchPassThrough = true, passThroughDim = 0.75f), 0.6f),
            0.0001f
        )
        // Pre-Android 12 pass-through is not opacity-capped by the platform.
        assertEquals(
            0.75f,
            effectiveWindowAlpha(OverlaySettings(touchPassThrough = true, passThroughDim = 0.75f), 1f),
            0.0001f
        )
        // Non-passThrough ignores passThroughDim.
        assertEquals(
            1f,
            effectiveWindowAlpha(OverlaySettings(touchPassThrough = false, passThroughDim = 0.2f), 0.8f),
            0.0001f
        )
    }

    @Test
    fun `overlay smoothing is one-pole and passes first sample through`() {
        val g = OverlayGeometry(density = 1f)
        val s = OverlaySettings(smoothing = 0.85f)
        val first = g.smooth(null, null, 100f, 50f, s, 16)
        assertEquals(100f, first.first, 0.001f)
        assertEquals(50f, first.second, 0.001f)
        val next = g.smooth(100f, 50f, 200f, 50f, s, 16)
        assertTrue("expected partial move, got ${next.first}", next.first > 100f && next.first < 120f)
        // Higher smoothing (lower cutoff) moves less per frame.
        val smoother = g.smooth(100f, 50f, 200f, 50f, s.copy(smoothing = 1f), 16)
        assertTrue(smoother.first < next.first)
    }
}
