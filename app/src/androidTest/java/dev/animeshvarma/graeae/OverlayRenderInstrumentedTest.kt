package dev.animeshvarma.graeae

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.animeshvarma.graeae.overlay.GazeOverlayView
import dev.animeshvarma.graeae.overlay.OverlayGeometry
import dev.animeshvarma.graeae.overlay.OverlayMode
import dev.animeshvarma.graeae.overlay.OverlaySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class OverlayRenderInstrumentedTest {

    private fun render(
        settings: OverlaySettings,
        frame: Bitmap? = null,
        modeOverride: OverlayMode? = null
    ): Bitmap {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val view = GazeOverlayView(context)
        val geometry = OverlayGeometry(
            contentOriginX = 0f, contentOriginY = 0f,
            contentWidthPx = 200f, contentHeightPx = 200f,
            displayWidthPx = 200f, displayHeightPx = 200f, density = 1f
        )
        view.setGeometry(geometry)
        view.setSettings(settings)
        if (modeOverride != null) view.setModeOverride(modeOverride)
        if (frame != null) view.setCaptureFrame(frame)
        view.setGazeScreen(100f, 100f, 0L)
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 200, 200)
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        view.draw(canvas)
        return bitmap
    }

    @Test
    fun showModeDrawsTransparentHoleAndOpaqueBlackOutside() {
        val settings = OverlaySettings(
            mode = OverlayMode.SHOW,
            outsideDim = 1f,
            scrimColor = Color.BLACK,
            showPointer = false,
            showCrosshair = false,
            spotRadiusFraction = 0.20f, // radius 40px
            featherFraction = 0.30f
        )
        val bmp = render(settings)
        val center = bmp.getPixel(100, 100)
        val outside = bmp.getPixel(5, 5)
        val feather = bmp.getPixel(135, 100) // inside feather band (28..40px)
        assertEquals("hole must be transparent", 0, Color.alpha(center))
        assertEquals("outside must be opaque", 255, Color.alpha(outside))
        assertEquals(Color.BLACK, outside)
        assertTrue("feather alpha=${Color.alpha(feather)}", Color.alpha(feather) in 1..254)
    }

    @Test
    fun dimModeDrawsTranslucentScrim() {
        val settings = OverlaySettings(
            mode = OverlayMode.DIM,
            outsideDim = 0.72f,
            scrimColor = Color.BLACK,
            showPointer = false,
            spotRadiusFraction = 0.20f
        )
        val bmp = render(settings)
        val outsideAlpha = Color.alpha(bmp.getPixel(5, 5))
        assertTrue("outside alpha=$outsideAlpha", abs(outsideAlpha - 184) <= 3)
        assertEquals(0, Color.alpha(bmp.getPixel(100, 100)))
    }

    @Test
    fun blurModeDrawsSharpHoleOverBlurredBackdrop() {
        val frame = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until 200) {
            for (x in 0 until 200) {
                frame.setPixel(
                    x, y,
                    if (((x / 4) + (y / 4)) % 2 == 0) Color.RED else Color.BLUE
                )
            }
        }
        val settings = OverlaySettings(
            mode = OverlayMode.BLUR,
            showPointer = false,
            spotRadiusFraction = 0.20f,
            featherFraction = 0.10f,
            blurRadiusDp = 14
        )
        val bmp = render(settings, frame = frame)
        val sharpCenter = bmp.getPixel(100, 100)
        val outside = bmp.getPixel(10, 10)
        // Centre shows the unblurred frame pixel (red or blue, high saturation).
        assertEquals(frame.getPixel(100, 100), sharpCenter)
        // Outside is a blend from the blurred checkerboard, not pure red/blue.
        val r = Color.red(outside)
        val b = Color.blue(outside)
        assertTrue("outside=($r,$b) should be blurred mix", r > 20 && b > 20)
    }

    @Test
    fun blurModeFallsBackToShowWhenCaptureInactive() {
        val settings = OverlaySettings(
            mode = OverlayMode.BLUR,
            blurFallback = dev.animeshvarma.graeae.overlay.BlurFallback.SHOW,
            showPointer = false,
            outsideDim = 1f,
            scrimColor = Color.BLACK,
            spotRadiusFraction = 0.20f
        )
        val bmp = render(settings, modeOverride = OverlayMode.SHOW)
        assertEquals(255, Color.alpha(bmp.getPixel(5, 5)))
        assertEquals(0, Color.alpha(bmp.getPixel(100, 100)))
    }

    @Test
    fun passThroughDarkDrawsFullScrimForWindowAlphaControl() {
        val settings = OverlaySettings(
            mode = OverlayMode.SHOW,
            touchPassThrough = true,
            passThroughDim = 0.5f,
            showPointer = false,
            scrimColor = Color.BLACK,
            spotRadiusFraction = 0.20f,
            featherFraction = 0.10f
        )
        val bmp = render(settings)
        // View draws the scrim opaque; window alpha (0.5, <=0.8) controls transparency.
        assertEquals(255, Color.alpha(bmp.getPixel(5, 5)))
        assertEquals(Color.BLACK, bmp.getPixel(5, 5))
        assertEquals(0, Color.alpha(bmp.getPixel(100, 100)))
    }

    @Test
    fun passThroughBlurKeepsGazeHoleTransparentOverBlurredBackdrop() {
        val frame = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until 200) {
            for (x in 0 until 200) {
                frame.setPixel(
                    x, y,
                    if (((x / 4) + (y / 4)) % 2 == 0) Color.RED else Color.BLUE
                )
            }
        }
        val settings = OverlaySettings(
            mode = OverlayMode.SHOW,
            touchPassThrough = true,
            passThroughBackdrop = dev.animeshvarma.graeae.overlay.PassThroughBackdrop.BLUR,
            passThroughDim = 0.6f,
            showPointer = false,
            spotRadiusFraction = 0.20f,
            featherFraction = 0.10f,
            blurRadiusDp = 14
        )
        val bmp = render(settings, frame = frame)
        // Pass-through blur lets the live app show through the hole.
        assertEquals(0, Color.alpha(bmp.getPixel(100, 100)))
        val outside = bmp.getPixel(10, 10)
        assertEquals(255, Color.alpha(outside))
        val r = Color.red(outside)
        val b = Color.blue(outside)
        assertTrue("outside=($r,$b) should be blurred mix", r > 20 && b > 20)
    }
}
