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

    /** Feeds 40 frames (10 discarded, 30 captured) at one calibration target. */
    private fun feedPoint(session: GazeSession, screenX: Float, screenY: Float, startMs: Long): Long {
        val (gx, gy) = featureForScreen(screenX, screenY)
        var t = startMs
        repeat(40) {
            session.onSample(GazeSample(gx, gy), t)
            t += 33
        }
        return t
    }

    private fun calibrate(session: GazeSession, startMs: Long = 0L): Long {
        session.start()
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
    fun `start enters calibration at the first point`() {
        val session = newSession()
        val state = session.start()
        assertEquals(TrackingStatus.CALIBRATING, state.status)
        assertEquals(CalibrationStep.TOP_LEFT, state.calibrationStep)
        assertEquals(0f, state.progress, 0.001f)
        assertNull(state.pointerX)
    }

    @Test
    fun `progress advances only on valid samples after the discard window`() {
        val session = newSession()
        session.start()
        // No face or closed eyes do not count.
        repeat(20) { session.onSample(null, it * 33L) }
        repeat(20) { session.onSample(GazeSample(0.5f, 0.5f, eyesOpen = false), it * 33L) }
        assertEquals(0f, session.state.progress, 0.001f)

        repeat(10) { session.onSample(GazeSample(0.5f, 0.5f), it * 33L) } // discarded
        assertEquals(0f, session.state.progress, 0.001f)
        repeat(15) { session.onSample(GazeSample(0.5f, 0.5f), it * 33L) }
        assertEquals(0.5f, session.state.progress, 0.02f)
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
    fun `bad calibration restarts with a visible reason`() {
        val session = newSession()
        session.start()
        var t = 0L
        // Identical features at every target: no eye movement.
        repeat(5) {
            repeat(40) {
                session.onSample(GazeSample(0.5f, 0.5f), t)
                t += 33
            }
            if (session.state.status == TrackingStatus.CALIBRATING && session.state.calibrationStep != CalibrationStep.TOP_LEFT) {
                // keep going through the points
            }
        }
        assertEquals(TrackingStatus.CALIBRATING, session.state.status)
        assertEquals(CalibrationStep.TOP_LEFT, session.state.calibrationStep)
        val error = session.state.calibrationError
        assertNotNull(error)
        assertTrue("error=$error", error!!.contains("eye movement"))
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

        // A face again resumes tracking.
        val back = session.onSample(GazeSample(gx, gy), t + 400)
        assertEquals(TrackingStatus.TRACKING, back.status)
        assertNotNull(back.pointerX)
    }

    @Test
    fun `tick hides the pointer when frames stop arriving`() {
        val session = newSession()
        val t = calibrate(session)
        val (gx, gy) = featureForScreen(540f, 1200f)
        session.onSample(GazeSample(gx, gy), t)
        assertEquals(TrackingStatus.TRACKING, session.onTick(t + 200).status)
        val stale = session.onTick(t + 700)
        assertEquals(TrackingStatus.FACE_LOST, stale.status)
        assertNull(stale.pointerX)
        assertTrue(stale.message.contains("no camera frames"))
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
