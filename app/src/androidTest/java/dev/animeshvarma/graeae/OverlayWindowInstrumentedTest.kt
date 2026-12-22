package dev.animeshvarma.graeae

import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.animeshvarma.graeae.model.TrackingStatus
import dev.animeshvarma.graeae.overlay.OverlayGeometry
import dev.animeshvarma.graeae.overlay.OverlayMode
import dev.animeshvarma.graeae.overlay.OverlaySettings
import dev.animeshvarma.graeae.overlay.OverlayWindowController
import dev.animeshvarma.graeae.overlay.TrackedPointer
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Requires overlay permission granted to the target package (adb appops set
 * dev.animeshvarma.graeae SYSTEM_ALERT_WINDOW allow). Skips when not granted.
 */
@RunWith(AndroidJUnit4::class)
class OverlayWindowInstrumentedTest {

    @Test
    fun showOverlayWindowAppearsWithClearHoleOverApp() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        assumeTrue("overlay permission not granted", Settings.canDrawOverlays(context))
        val km = context.getSystemService(android.app.KeyguardManager::class.java)
        assumeTrue("device is locked, cannot capture underlying app", km == null || !km.isKeyguardLocked)
        val launch = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)
        Thread.sleep(1000)
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        var controller: OverlayWindowController? = null
        var enabled = false
        var error: String? = null
        inst.runOnMainSync {
            val c = OverlayWindowController(context)
            c.setGeometry(
                OverlayGeometry(0f, 0f, w.toFloat(), h.toFloat(), w.toFloat(), h.toFloat(), dm.density)
            )
            c.setSettings(
                OverlaySettings(
                    mode = OverlayMode.SHOW,
                    outsideDim = 1f,
                    scrimColor = Color.BLACK,
                    showPointer = false,
                    showCrosshair = false,
                    spotRadiusFraction = 0.15f,
                    featherFraction = 0.20f
                )
            )
            c.setActivityForeground(false)
            enabled = c.setEnabled(true)
            error = c.lastError
            c.updateGaze(
                TrackedPointer(TrackingStatus.TRACKING, w / 2f, h / 2f, false, SystemClock.uptimeMillis())
            )
            controller = c
        }
        assertTrue("overlay should enable: $error", enabled)
        Thread.sleep(400)
        assertTrue("overlay should be visible", controller!!.isVisible())
        Thread.sleep(350)
        val shot = inst.uiAutomation.takeScreenshot()
        assertNotNull("screenshot", shot)
        val corner = shot!!.getPixel(10, shot.height / 2)
        val center = shot.getPixel(shot.width / 2, shot.height / 2)
        val cornerBright = Color.red(corner) + Color.green(corner) + Color.blue(corner)
        val centerBright = Color.red(center) + Color.green(center) + Color.blue(center)
        println("OVERLAY_SHOT corner=$cornerBright center=$centerBright")
        assertTrue("outside should be darkened, brightness=$cornerBright", cornerBright < 30)
        assertTrue("hole should reveal the app, brightness=$centerBright", centerBright > 25)
        inst.runOnMainSync { controller?.remove() }
    }
}
