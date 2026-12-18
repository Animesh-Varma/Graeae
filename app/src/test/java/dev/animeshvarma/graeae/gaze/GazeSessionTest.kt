package dev.animeshvarma.graeae.gaze

import dev.animeshvarma.graeae.model.CalibrationStep
import dev.animeshvarma.graeae.model.TrackingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class GazeSessionTest {

    private val width = 1080f
    private val height = 2400f

    private fun newSession() = GazeSession(screenWidthPx = width, screenHeightPx = height)

    private fun featureForScreen(x: Float, y: Float): Pair<Float, Float> =
        ((1404f - x) / 1728f) to ((y + 1200f) / 4800f)

    private val gridTargets: List<Pair<Float, Float>> = buildList {
        val xs = listOf(0.1f, 0.5f, 0.9f).map { it * width }
        val ys = listOf(0.1f, 0.5f, 0.9f).map { it * height }
        for (y in ys) for (x in xs) add(x to y)
    }

    private val expectedNext = listOf(
        CalibrationStep.TOP_CENTRE,
        CalibrationStep.TOP_RIGHT,
        CalibrationStep.MIDDLE_LEFT,
        CalibrationStep.CENTRE,
        CalibrationStep.MIDDLE_RIGHT,
        CalibrationStep.BOTTOM_LEFT,
        CalibrationStep.BOTTOM_CENTRE,
        CalibrationStep.BOTTOM_RIGHT,
        CalibrationStep.DONE
    )

    /** Feeds 38 frames (8 discarded, 30 captured) at one calibration target. */
    private fun feedPoint(session: GazeSession, screenX: Float, screenY: Float, startMs: Long): Long {
        val (gx, gy) = featureForScreen(screenX, screenY)
        var t = startMs
        repeat(38) {
            session.onSample(GazeSample(gx, gy), t)
            t += 33
        }
        return t
    }

    private fun calibrate(session: GazeSession, startMs: Long = 0L): Long {
        session.start()
        session.onCameraReady()
        var t = startMs
        for (i in gridTargets.indices) {
            t = feedPoint(session, gridTargets[i].first, gridTargets[i].second, t)
            if (i < expectedNext.size - 1) {
                assertEquals(expectedNext[i], session.state.calibrationStep)
            }
        }
        assertEquals(CalibrationStep.DONE, session.state.calibrationStep)
        return t
    }

    @Test
    fun `start waits for the camera before entering calibration`() {
        val session = newSession()
        val started = session.start()
        assertEquals(TrackingStatus.INITIALIZING, started.status)
        assertTrue(started.message.contains("Starting camera"))
        assertEquals(0f, started.progress, 0.001f)
        assertNull(started.pointerX)

        val ready = session.onCameraReady()
        assertEquals(TrackingStatus.CALIBRATING, ready.status)
        assertEquals(CalibrationStep.TOP_LEFT, ready.calibrationStep)
        assertEquals(0f, ready.progress, 0.001f)
        assertTrue(ready.message.contains("look at each dot"))
    }

    @Test
    fun `samples before the camera is ready are ignored`() {
        val session = newSession()
        session.start()
        repeat(60) { session.onSample(GazeSample(0.6f, 0.4f), it * 33L) }
        assertEquals(TrackingStatus.INITIALIZING, session.state.status)
        assertEquals(0f, session.state.progress, 0.001f)
        assertNull(session.state.pointerX)
    }

    @Test
    fun `a bind failure during initializing goes straight to error`() {
        val session = newSession()
        session.start()
        val failed = session.fail("Front camera is not available")
        assertEquals(TrackingStatus.ERROR, failed.status)
        assertEquals("Front camera is not available", failed.message)
        assertEquals(TrackingStatus.ERROR, session.onCameraReady().status)
    }

    @Test
    fun `stop during initializing returns to idle`() {
        val session = newSession()
        session.start()
        val stopped = session.stop()
        assertEquals(TrackingStatus.IDLE, stopped.status)
        assertNull(stopped.pointerX)
    }

    @Test
    fun `progress advances only on valid samples after the discard window`() {
        val session = newSession()
        session.start()
        session.onCameraReady()
        repeat(20) { session.onSample(null, it * 33L) }
        repeat(20) { session.onSample(GazeSample(0.5f, 0.5f, eyesOpen = false), it * 33L) }
        assertEquals(0f, session.state.progress, 0.001f)

        repeat(8) { session.onSample(GazeSample(0.5f, 0.5f), it * 33L) }
        assertEquals(0f, session.state.progress, 0.001f)
        repeat(15) { session.onSample(GazeSample(0.5f, 0.5f), it * 33L) }
        assertEquals(15f / 30f, session.state.progress, 0.02f)
    }

    @Test
    fun `nine-point calibration reaches tracking and maps to screen`() {
        val session = newSession()
        var t = calibrate(session)
        assertEquals(TrackingStatus.TRACKING, session.state.status)
        assertEquals(CalibrationStep.DONE, session.state.calibrationStep)
        assertNull("pointer waits for the first tracking sample", session.state.pointerX)

        val (gx, gy) = featureForScreen(540f, 1200f)
        val state = session.onSample(GazeSample(gx, gy), t)
        assertEquals(TrackingStatus.TRACKING, state.status)
        assertNotNull(state.pointerX)
        assertEquals(540f, state.pointerX!!, 35f)
        assertEquals(1200f, state.pointerY!!, 35f)
    }

    @Test
    fun `pointer follows the user's direction after calibration`() {
        val session = newSession()
        var t = calibrate(session)
        val (rightGx, _) = featureForScreen(972f, 1200f)
        val (leftGx, _) = featureForScreen(108f, 1200f)
        repeat(10) {
            session.onSample(GazeSample(rightGx, 0.5f), t)
            t += 33
        }
        val right = session.state.pointerX!!
        repeat(30) {
            session.onSample(GazeSample(leftGx, 0.5f), t)
            t += 33
        }
        val left = session.state.pointerX!!
        assertTrue("right=$right left=$left", right > 600f && left < 480f)
    }

    @Test
    fun `a failed calibration holds its reason until retry`() {
        val session = newSession()
        session.start()
        session.onCameraReady()
        var t = 0L
        // Identical features at every target: no eye movement.
        repeat(9) {
            repeat(38) {
                session.onSample(GazeSample(0.5f, 0.5f), t)
                t += 33
            }
        }
        assertEquals(TrackingStatus.CALIBRATING, session.state.status)
        assertEquals(CalibrationStep.TOP_LEFT, session.state.calibrationStep)
        val error = session.state.calibrationError
        assertNotNull(error)
        assertTrue("error=$error", error!!.contains("eye movement"))
        assertTrue(session.state.message.contains("Retry calibration"))

        // More samples do not silently restart or clear the failure.
        repeat(80) {
            session.onSample(GazeSample(0.7f, 0.3f), t)
            t += 33
        }
        assertEquals(CalibrationStep.TOP_LEFT, session.state.calibrationStep)
        assertEquals(error, session.state.calibrationError)
        assertNull(session.state.pointerX)

        val retried = session.retryCalibration()
        assertEquals(TrackingStatus.CALIBRATING, retried.status)
        assertEquals(CalibrationStep.TOP_LEFT, retried.calibrationStep)
        assertNull(retried.calibrationError)
        assertTrue(retried.message.contains("look at each dot"))

        t = feedPoint(session, 0.1f * width, 0.1f * height, t)
        assertEquals(CalibrationStep.TOP_CENTRE, session.state.calibrationStep)
        assertNull(session.state.calibrationError)
    }

    @Test
    fun `mirrored live features calibrate and track the same screen points`() {
        val session = newSession()
        session.start()
        session.onCameraReady()
        var t = 0L
        val features = listOf(
            0.25f to 0.30f, 0.50f to 0.30f, 0.75f to 0.30f,
            0.25f to 0.50f, 0.50f to 0.50f, 0.75f to 0.50f,
            0.25f to 0.70f, 0.50f to 0.70f, 0.75f to 0.70f
        )
        for (i in gridTargets.indices) {
            repeat(38) {
                session.onSample(GazeSample(features[i].first, features[i].second), t)
                t += 33
            }
        }
        assertEquals(TrackingStatus.TRACKING, session.state.status)
        assertNull(session.state.calibrationError)

        val state = session.onSample(GazeSample(0.25f, 0.30f), t)
        assertEquals(TrackingStatus.TRACKING, state.status)
        assertEquals(108f, state.pointerX!!, 40f)
        assertEquals(240f, state.pointerY!!, 40f)
    }

    @Test
    fun `no face holds the pointer for 300ms then hides it`() {
        val session = newSession()
        var t = calibrate(session)
        val (gx, gy) = featureForScreen(540f, 1200f)
        val tracking = session.onSample(GazeSample(gx, gy), t)
        val heldX = tracking.pointerX!!
        assertEquals(TrackingStatus.TRACKING, tracking.status)

        val holding = session.onSample(null, t + 200)
        assertEquals(TrackingStatus.TRACKING, holding.status)
        assertEquals(heldX, holding.pointerX!!, 0.001f)

        val lost = session.onSample(null, t + 301)
        assertEquals(TrackingStatus.FACE_LOST, lost.status)
        assertNull(lost.pointerX)
        assertNull(lost.pointerY)
        assertTrue(lost.message.contains("Face not found"))

        val first = session.onSample(GazeSample(gx, gy), t + 400)
        assertEquals(TrackingStatus.FACE_LOST, first.status)
        assertNull(first.pointerX)
        assertTrue(first.message.contains("hold still", ignoreCase = true))
        var ti = t + 433
        repeat(4) {
            session.onSample(GazeSample(gx, gy), ti)
            ti += 33
        }
        val back = session.state
        assertEquals(TrackingStatus.TRACKING, back.status)
        assertNotNull(back.pointerX)
        assertEquals(540f, back.pointerX!!, 35f)
    }

    @Test
    fun `wild landmarks after face loss are filtered before the pointer returns`() {
        val session = newSession()
        var t = calibrate(session)
        val (centerGx, centerGy) = featureForScreen(540f, 1200f)
        session.onSample(GazeSample(centerGx, centerGy), t)
        t += 33
        session.onSample(null, t + 400)
        val lost = session.state
        assertEquals(TrackingStatus.FACE_LOST, lost.status)
        assertNull(lost.pointerX)
        var ts = t + 450

        val (wildGx, wildGy) = featureForScreen(972f, 219f)
        repeat(4) {
            val s = session.onSample(GazeSample(wildGx, wildGy), ts)
            assertEquals(TrackingStatus.FACE_LOST, s.status)
            assertNull(s.pointerX)
            ts += 33
        }
        val unstable = session.onSample(GazeSample(centerGx, centerGy), ts)
        assertEquals(TrackingStatus.FACE_LOST, unstable.status)
        assertNull(unstable.pointerX)
        ts += 33

        repeat(4) {
            val s = session.onSample(GazeSample(centerGx, centerGy), ts)
            assertEquals(TrackingStatus.FACE_LOST, s.status)
            assertNull(s.pointerX)
            ts += 33
        }
        val stable = session.onSample(GazeSample(centerGx, centerGy), ts)
        assertEquals(TrackingStatus.TRACKING, stable.status)
        assertEquals(540f, stable.pointerX!!, 35f)
        assertEquals(1200f, stable.pointerY!!, 35f)
    }

    @Test
    fun `reacquisition restarts the filter at the new gaze point`() {
        val session = newSession()
        var t = calibrate(session)
        val (leftGx, leftGy) = featureForScreen(108f, 219f)
        val (centerGx, centerGy) = featureForScreen(540f, 1200f)
        repeat(10) {
            session.onSample(GazeSample(leftGx, leftGy), t)
            t += 33
        }
        assertEquals(TrackingStatus.TRACKING, session.state.status)
        assertTrue(session.state.pointerX!! < 250f)

        session.onSample(null, t + 400)
        assertEquals(TrackingStatus.FACE_LOST, session.state.status)
        var ts = t + 450
        repeat(5) {
            session.onSample(GazeSample(centerGx, centerGy), ts)
            ts += 33
        }
        val back = session.state
        assertEquals(TrackingStatus.TRACKING, back.status)
        assertEquals(540f, back.pointerX!!, 35f)
        assertEquals(1200f, back.pointerY!!, 35f)
    }

    @Test
    fun `recalibrate returns to the first dot and drops the old map`() {
        val session = newSession()
        var t = calibrate(session)
        val (gx, gy) = featureForScreen(540f, 1200f)
        session.onSample(GazeSample(gx, gy), t)
        assertEquals(TrackingStatus.TRACKING, session.state.status)

        val recal = session.recalibrate()
        assertEquals(TrackingStatus.CALIBRATING, recal.status)
        assertEquals(CalibrationStep.TOP_LEFT, recal.calibrationStep)
        assertNull(recal.pointerX)
        assertNull(recal.pointerY)
        assertTrue(recal.message.contains("Recalibrating"))

        t += 33
        val samples = session.onSample(GazeSample(gx, gy), t)
        assertEquals(TrackingStatus.CALIBRATING, samples.status)
        assertNull(samples.pointerX)
    }

    @Test
    fun `tap anchor refits the map without full recalibration`() {
        val session = newSession()
        var t = calibrate(session)
        val targetX = 540f
        val targetY = 1200f
        val (trueGx, trueGy) = featureForScreen(targetX, targetY)
        // Drift: posture change moves features by (dgx, dgy) while the user
        // still looks at screen centre.
        val driftGx = 0.025f
        val driftGy = 0.020f
        val drifted = GazeSample(trueGx + driftGx, trueGy + driftGy)
        repeat(30) {
            session.onSample(drifted, t)
            t += 33
        }
        val beforeX = session.state.pointerX!!
        val beforeY = session.state.pointerY!!
        val beforeError = hypot(beforeX - targetX, beforeY - targetY)
        assertTrue("expected drift before anchor, error=$beforeError", beforeError > 70f)

        // Tap where the user is actually looking, a few times to let the
        // regularised refit absorb the posture bias.
        for (i in 0 until 3) {
            repeat(8) {
                session.onSample(drifted, t)
                t += 33
            }
            val tapped = session.onTap(targetX, targetY, t)
            assertTrue(
                "tap should be accepted: message=${tapped.message}",
                tapped.message.contains("anchor saved")
            )
            t += 33
        }
        repeat(10) {
            session.onSample(drifted, t)
            t += 33
        }
        val afterX = session.state.pointerX!!
        val afterY = session.state.pointerY!!
        val afterError = hypot(afterX - targetX, afterY - targetY)
        assertTrue(
            "before=($beforeX,$beforeY) err=$beforeError after=($afterX,$afterY) err=$afterError",
            afterError < beforeError - 20f
        )
    }

    @Test
    fun `tap anchor uses only the stable suffix after a saccade`() {
        val session = newSession()
        var t = calibrate(session)
        val (oldGx, oldGy) = featureForScreen(540f, 1200f)
        val targetX = 810f
        val targetY = 600f
        val (newGx, newGy) = featureForScreen(targetX, targetY)
        // Old fixation for ~330ms, then new fixation for ~150ms before tap.
        repeat(10) {
            session.onSample(GazeSample(oldGx, oldGy), t)
            t += 33
        }
        repeat(5) {
            session.onSample(GazeSample(newGx, newGy), t)
            t += 33
        }
        // The whole 0.5 s window spans the saccade, but the stable suffix is
        // the new fixation and must still be accepted.
        val tapped = session.onTap(targetX, targetY, t)
        assertTrue("expected stable suffix anchor: ${tapped.message}", tapped.message.contains("anchor saved"))
        // Feedback persists briefly instead of being overwritten by the next sample.
        val next = session.onSample(GazeSample(newGx, newGy), t + 33)
        assertTrue("feedback should persist: ${next.message}", next.message.contains("anchor saved"))
        // After the feedback window the normal tracking message returns.
        val later = session.onSample(GazeSample(newGx, newGy), t + 1_700)
        assertEquals("Tracking active.", later.message)
    }

    @Test
    fun `implausible or unstable taps are ignored with visible feedback`() {
        val session = newSession()
        var t = calibrate(session)
        val (gx, gy) = featureForScreen(540f, 1200f)
        repeat(10) {
            session.onSample(GazeSample(gx, gy), t)
            t += 33
        }
        // Tap far from the current estimate (> 15% of screen diagonal).
        val far = session.onTap(108f, 2160f, t)
        assertTrue(!far.message.contains("anchor saved"))
        assertTrue("expected rejection feedback: ${far.message}", far.message.startsWith("Tap ignored"))
        // Tap with too little recent history.
        val old = session.onTap(540f, 1200f, t + 5_000)
        assertTrue(!old.message.contains("anchor saved"))
        assertTrue(old.message.startsWith("Tap ignored"))
        // Unstable features before the tap.
        var ts = t + 5_033
        for (i in 0 until 10) {
            val jitter = if (i % 2 == 0) 0.05f else -0.05f
            session.onSample(GazeSample(gx + jitter, gy), ts)
            ts += 33
        }
        val unstable = session.onTap(540f, 1200f, ts)
        assertTrue("unstable tap should be ignored: ${unstable.message}", !unstable.message.contains("anchor saved"))
        assertTrue(unstable.message.startsWith("Tap ignored"))
    }

    @Test
    fun `tick hides the pointer when frames stop and later reports no camera frames`() {
        val session = newSession()
        val t = calibrate(session)
        val (gx, gy) = featureForScreen(540f, 1200f)
        session.onSample(GazeSample(gx, gy), t)
        assertEquals(TrackingStatus.TRACKING, session.onTick(t + 200).status)

        val lost = session.onTick(t + 400)
        assertEquals(TrackingStatus.FACE_LOST, lost.status)
        assertNull(lost.pointerX)
        assertTrue(lost.message.contains("Face not found"))

        val stale = session.onTick(t + 700)
        assertEquals(TrackingStatus.FACE_LOST, stale.status)
        assertNull(stale.pointerX)
        assertTrue("message=${stale.message}", stale.message.contains("no camera frames"))

        val lateSample = session.onSample(null, t + 800)
        assertTrue(lateSample.message.contains("no camera frames"))
    }

    @Test
    fun `closed eyes hold the pointer then pause`() {
        val session = newSession()
        var t = calibrate(session)
        val (gx, gy) = featureForScreen(540f, 1200f)
        val tracking = session.onSample(GazeSample(gx, gy, eyesOpen = true), t)
        val heldX = tracking.pointerX!!

        val closed = session.onSample(GazeSample(gx + 0.05f, gy, eyesOpen = false), t + 100)
        assertEquals(TrackingStatus.TRACKING, closed.status)
        assertEquals(heldX, closed.pointerX!!, 0.001f)

        val stillClosed = session.onSample(GazeSample(gx, gy, eyesOpen = false), t + 601)
        assertEquals(TrackingStatus.FACE_LOST, stillClosed.status)
        assertNull(stillClosed.pointerX)
        assertTrue(stillClosed.message.contains("Eyes not visible"))
    }

    @Test
    fun `a screen size change mid-session invalidates calibration`() {
        val session = newSession()
        calibrate(session)
        assertEquals(TrackingStatus.TRACKING, session.state.status)

        val changed = session.setScreenSize(720f, 1280f)
        assertTrue(changed)
        assertEquals(TrackingStatus.IDLE, session.state.status)
        assertNull(session.state.pointerX)
        assertTrue(session.state.message.contains("calibrate again"))

        val (gx, gy) = featureForScreen(540f, 1200f)
        session.onSample(GazeSample(gx, gy), 10_000L)
        assertEquals(TrackingStatus.IDLE, session.state.status)
        assertNull(session.state.pointerX)

        assertTrue(!session.setScreenSize(720f, 1280f))
    }

    @Test
    fun `no face during calibration shows a hint after the grace period and clears on a valid sample`() {
        val session = newSession()
        session.start()
        session.onCameraReady()
        session.onSample(null, 1_000)
        assertNull(session.state.calibrationHint)
        session.onSample(null, 2_000)
        assertNull("1s is still inside the grace period", session.state.calibrationHint)

        val hinted = session.onSample(null, 2_600)
        assertNotNull(hinted.calibrationHint)
        assertTrue(hinted.calibrationHint!!.contains("No face detected"))

        val valid = session.onSample(GazeSample(0.6f, 0.4f), 2_700)
        assertNull(valid.calibrationHint)
    }

    @Test
    fun `closed eyes during calibration show the eyes hint`() {
        val session = newSession()
        session.start()
        session.onCameraReady()
        session.onSample(GazeSample(0.5f, 0.5f, eyesOpen = false), 1_000)
        val hinted = session.onSample(GazeSample(0.5f, 0.5f, eyesOpen = false), 2_600)
        assertNotNull(hinted.calibrationHint)
        assertTrue(hinted.calibrationHint!!.contains("Eyes closed"))
    }

    @Test
    fun `no frames at all during calibration also produce the no-face hint`() {
        val session = newSession()
        session.start()
        session.onCameraReady()
        session.onTick(1_000)
        assertNull(session.state.calibrationHint)
        val hinted = session.onTick(2_600)
        assertTrue(hinted.calibrationHint!!.contains("No face detected"))
    }

    @Test
    fun `trimmed mean ignores outlier frames and reports the kept spread`() {
        val normal = List(37) { 0.60f }
        val outliers = List(8) { 0.90f }
        val (mean, spread) = GazeSession.trimmedMean(normal + outliers)
        assertEquals(0.60f, mean, 0.001f)
        assertEquals(0f, spread, 0.0001f)
    }

    @Test
    fun `an unstable capture restarts the same point with a hold-still hint`() {
        val session = newSession()
        session.start()
        session.onCameraReady()
        var t = 0L
        repeat(8) {
            session.onSample(GazeSample(0.5f, 0.5f), t)
            t += 33
        }
        for (i in 0 until 30) {
            val gx = if (i % 2 == 0) 0.35f else 0.80f
            session.onSample(GazeSample(gx, 0.5f), t)
            t += 33
        }
        assertEquals(CalibrationStep.TOP_LEFT, session.state.calibrationStep)
        assertEquals(0f, session.state.progress, 0.001f)
        assertEquals("Hold still — keep looking at the dot.", session.state.calibrationHint)
        assertNull(session.state.calibrationError)

        t = feedPoint(session, 0.1f * width, 0.1f * height, t)
        assertEquals(CalibrationStep.TOP_CENTRE, session.state.calibrationStep)
        assertNull(session.state.calibrationHint)
    }

    @Test
    fun `stop and fail leave tracking cleanly`() {
        val session = newSession()
        session.start()
        val stopped = session.stop()
        assertEquals(TrackingStatus.IDLE, stopped.status)
        assertNull(stopped.pointerX)

        val failed = session.fail("No front camera available")
        assertEquals(TrackingStatus.ERROR, failed.status)
        assertEquals("No front camera available", failed.message)
        assertNull(failed.pointerX)
    }
}
