package dev.animeshvarma.graeae.gaze

import dev.animeshvarma.graeae.model.CalibrationStep
import dev.animeshvarma.graeae.model.TrackingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GazeSessionTest {

    private val width = 1080f
    private val height = 2400f

    private fun newSession() = GazeSession(screenWidthPx = width, screenHeightPx = height)

    private fun featureForScreen(x: Float, y: Float): Pair<Float, Float> =
        ((1404f - x) / 1728f) to ((y + 1200f) / 4800f)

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
        t = feedPoint(session, 0.1f * width, 0.1f * height, t)
        assertEquals(CalibrationStep.TOP_RIGHT, session.state.calibrationStep)
        t = feedPoint(session, 0.9f * width, 0.1f * height, t)
        assertEquals(CalibrationStep.BOTTOM_RIGHT, session.state.calibrationStep)
        t = feedPoint(session, 0.9f * width, 0.9f * height, t)
        assertEquals(CalibrationStep.BOTTOM_LEFT, session.state.calibrationStep)
        t = feedPoint(session, 0.1f * width, 0.9f * height, t)
        assertEquals(CalibrationStep.CENTER, session.state.calibrationStep)
        t = feedPoint(session, 0.5f * width, 0.5f * height, t)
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
        // A late ready signal must not move an errored session into calibration.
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
        // No face or closed eyes do not count.
        repeat(20) { session.onSample(null, it * 33L) }
        repeat(20) { session.onSample(GazeSample(0.5f, 0.5f, eyesOpen = false), it * 33L) }
        assertEquals(0f, session.state.progress, 0.001f)

        repeat(8) { session.onSample(GazeSample(0.5f, 0.5f), it * 33L) } // discarded
        assertEquals(0f, session.state.progress, 0.001f)
        repeat(15) { session.onSample(GazeSample(0.5f, 0.5f), it * 33L) }
        assertEquals(15f / 30f, session.state.progress, 0.02f)
    }

    @Test
    fun `five-point calibration reaches tracking and maps to screen`() {
        val session = newSession()
        var t = calibrate(session)
        assertEquals(TrackingStatus.TRACKING, session.state.status)
        assertEquals(CalibrationStep.DONE, session.state.calibrationStep)
        assertNull("pointer waits for the first tracking sample", session.state.pointerX)

        val (gx, gy) = featureForScreen(540f, 1200f)
        val state = session.onSample(GazeSample(gx, gy), t)
        assertEquals(TrackingStatus.TRACKING, state.status)
        assertNotNull(state.pointerX)
        assertEquals(540f, state.pointerX!!, 8f)
        assertEquals(1200f, state.pointerY!!, 8f)
    }

    @Test
    fun `pointer follows the user's direction after calibration`() {
        val session = newSession()
        var t = calibrate(session)
        // Looking at the screen's right side: image-left, smaller gx.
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
        repeat(5) {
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

        // Explicit retry clears the reason and starts point 1 again.
        val retried = session.retryCalibration()
        assertEquals(TrackingStatus.CALIBRATING, retried.status)
        assertEquals(CalibrationStep.TOP_LEFT, retried.calibrationStep)
        assertNull(retried.calibrationError)
        assertTrue(retried.message.contains("move only your eyes"))

        t = feedPoint(session, 0.1f * width, 0.1f * height, t)
        assertEquals(CalibrationStep.TOP_RIGHT, session.state.calibrationStep)
        assertNull(session.state.calibrationError)
    }

    @Test
    fun `mirrored live features calibrate and track the same screen points`() {
        val session = newSession()
        session.start()
        session.onCameraReady()
        var t = 0L
        // Mirrored horizontal features: looking at the left target reports the right-eye side.
        val targets = listOf(
            0.1f * width to 0.1f * height,
            0.9f * width to 0.1f * height,
            0.9f * width to 0.9f * height,
            0.1f * width to 0.9f * height,
            0.5f * width to 0.5f * height
        )
        val features = listOf(
            0.25f to 0.30f,
            0.75f to 0.30f,
            0.75f to 0.70f,
            0.25f to 0.70f,
            0.50f to 0.50f
        )
        for (i in targets.indices) {
            repeat(38) {
                session.onSample(GazeSample(features[i].first, features[i].second), t)
                t += 33
            }
        }
        assertEquals(TrackingStatus.TRACKING, session.state.status)
        assertNull(session.state.calibrationError)

        val state = session.onSample(GazeSample(0.25f, 0.30f), t)
        assertEquals(TrackingStatus.TRACKING, state.status)
        assertEquals(108f, state.pointerX!!, 6f)
        assertEquals(240f, state.pointerY!!, 6f)
    }

    @Test
    fun `no face holds the pointer for 300ms then hides it`() {
        val session = newSession()
        var t = calibrate(session)
        val (gx, gy) = featureForScreen(540f, 1200f)
        val tracking = session.onSample(GazeSample(gx, gy), t)
        val heldX = tracking.pointerX!!
        assertEquals(TrackingStatus.TRACKING, tracking.status)

        // Within the hold window the last point stays.
        val holding = session.onSample(null, t + 200)
        assertEquals(TrackingStatus.TRACKING, holding.status)
        assertEquals(heldX, holding.pointerX!!, 0.001f)

        // Past 300ms it pauses and hides the pointer; never (0,0).
        val lost = session.onSample(null, t + 301)
        assertEquals(TrackingStatus.FACE_LOST, lost.status)
        assertNull(lost.pointerX)
        assertNull(lost.pointerY)
        assertTrue(lost.message.contains("Face not found"))

        // A face again is held hidden until reacquisition stabilises.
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
        assertEquals(540f, back.pointerX!!, 8f)
    }

    @Test
    fun `wild landmarks after face loss are filtered before the pointer returns`() {
        val session = newSession()
        var t = calibrate(session)
        val (centerGx, centerGy) = featureForScreen(540f, 1200f)
        session.onSample(GazeSample(centerGx, centerGy), t)
        t += 33
        // Lose the face and wait past the hold window.
        session.onSample(null, t + 400)
        val lost = session.state
        assertEquals(TrackingStatus.FACE_LOST, lost.status)
        assertNull(lost.pointerX)
        var ts = t + 450

        // Four wild corner frames followed by a stable centre frame still leave
        // the pointer hidden because the reacquisition window spread is unstable.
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

        // Five fresh stable centre samples finally resume at the centre.
        repeat(4) {
            val s = session.onSample(GazeSample(centerGx, centerGy), ts)
            assertEquals(TrackingStatus.FACE_LOST, s.status)
            assertNull(s.pointerX)
            ts += 33
        }
        val stable = session.onSample(GazeSample(centerGx, centerGy), ts)
        assertEquals(TrackingStatus.TRACKING, stable.status)
        assertEquals(540f, stable.pointerX!!, 8f)
        assertEquals(1200f, stable.pointerY!!, 8f)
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

        // Lose the face, then reacquire looking near the centre.
        session.onSample(null, t + 400)
        assertEquals(TrackingStatus.FACE_LOST, session.state.status)
        var ts = t + 450
        repeat(5) {
            session.onSample(GazeSample(centerGx, centerGy), ts)
            ts += 33
        }
        val back = session.state
        assertEquals(TrackingStatus.TRACKING, back.status)
        assertEquals(540f, back.pointerX!!, 8f)
        assertEquals(1200f, back.pointerY!!, 8f)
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

        // Samples during the fresh calibration are collected, not mapped.
        t += 33
        val samples = session.onSample(GazeSample(gx, gy), t)
        assertEquals(TrackingStatus.CALIBRATING, samples.status)
        assertNull(samples.pointerX)
    }

    @Test
    fun `tick hides the pointer when frames stop and later reports no camera frames`() {
        val session = newSession()
        val t = calibrate(session)
        val (gx, gy) = featureForScreen(540f, 1200f)
        session.onSample(GazeSample(gx, gy), t)
        assertEquals(TrackingStatus.TRACKING, session.onTick(t + 200).status)

        // 100 ms ticker: first the face is declared lost, then the source is declared stale.
        val lost = session.onTick(t + 400)
        assertEquals(TrackingStatus.FACE_LOST, lost.status)
        assertNull(lost.pointerX)
        assertTrue(lost.message.contains("Face not found"))

        val stale = session.onTick(t + 700)
        assertEquals(TrackingStatus.FACE_LOST, stale.status)
        assertNull(stale.pointerX)
        assertTrue("message=${stale.message}", stale.message.contains("no camera frames"))

        // A late null sample must not rewrite the stale message.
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

        // Samples after the reset are ignored until a new calibration starts.
        val (gx, gy) = featureForScreen(540f, 1200f)
        session.onSample(GazeSample(gx, gy), 10_000L)
        assertEquals(TrackingStatus.IDLE, session.state.status)
        assertNull(session.state.pointerX)

        // Setting the same size again is a no-op.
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
        // 20% of 45 is trimmed from each tail; the eight 0.9 outliers are dropped.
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
            session.onSample(GazeSample(0.5f, 0.5f), t) // settle
            t += 33
        }
        // 30 captured samples that swing far more than the 0.03 spread limit.
        for (i in 0 until 30) {
            val gx = if (i % 2 == 0) 0.35f else 0.80f
            session.onSample(GazeSample(gx, 0.5f), t)
            t += 33
        }
        assertEquals(CalibrationStep.TOP_LEFT, session.state.calibrationStep)
        assertEquals(0f, session.state.progress, 0.001f)
        assertEquals("Hold still — keep looking at the dot.", session.state.calibrationHint)
        assertNull(session.state.calibrationError)

        // A stable capture of the same point then advances normally.
        t = feedPoint(session, 0.1f * width, 0.1f * height, t)
        assertEquals(CalibrationStep.TOP_RIGHT, session.state.calibrationStep)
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
