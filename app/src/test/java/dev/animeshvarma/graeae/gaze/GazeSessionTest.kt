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

    private fun newSession(preset: CalibrationPreset = CalibrationPreset.STANDARD) =
        GazeSession(screenWidthPx = width, screenHeightPx = height, calibrationPreset = preset)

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
        var steps = 0
        while (session.state.calibrationStep != CalibrationStep.DONE) {
            val step = session.state.calibrationStep
            val (tx, ty) = session.targetFor(step)!!
            t = feedPoint(session, tx, ty, t)
            steps++
            check(steps <= 40) { "calibration did not finish" }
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
        assertEquals(CalibrationStep.FIRST, ready.calibrationStep)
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
        repeat(CalibrationPreset.STANDARD.pointCount) {
            repeat(38) {
                session.onSample(GazeSample(0.5f, 0.5f), t)
                t += 33
            }
        }
        assertEquals(TrackingStatus.CALIBRATING, session.state.status)
        assertEquals(CalibrationStep.FIRST, session.state.calibrationStep)
        val error = session.state.calibrationError
        assertNotNull(error)
        assertTrue("error=$error", error!!.contains("eye movement"))
        assertTrue(session.state.message.contains("Retry calibration"))

        // More samples do not silently restart or clear the failure.
        repeat(80) {
            session.onSample(GazeSample(0.7f, 0.3f), t)
            t += 33
        }
        assertEquals(CalibrationStep.FIRST, session.state.calibrationStep)
        assertEquals(error, session.state.calibrationError)
        assertNull(session.state.pointerX)

        val retried = session.retryCalibration()
        assertEquals(TrackingStatus.CALIBRATING, retried.status)
        assertEquals(CalibrationStep.FIRST, retried.calibrationStep)
        assertNull(retried.calibrationError)
        assertTrue(retried.message.contains("look at each dot"))

        val (tx, ty) = session.targetFor(CalibrationStep.FIRST)!!
        t = feedPoint(session, tx, ty, t)
        assertEquals(CalibrationStep.TOP_LEFT, session.state.calibrationStep)
        assertNull(session.state.calibrationError)
    }

    @Test
    fun `mirrored live features calibrate and track the same screen points`() {
        val session = newSession()
        session.start()
        session.onCameraReady()
        var t = 0L
        for (step in CalibrationPreset.STANDARD.steps) {
            val (tx, ty) = session.targetFor(step)!!
            val (baseGx, gy) = featureForScreen(tx, ty)
            val gx = 1f - baseGx
            repeat(38) {
                session.onSample(GazeSample(gx, gy), t)
                t += 33
            }
        }
        assertEquals(TrackingStatus.TRACKING, session.state.status)
        assertNull(session.state.calibrationError)

        val (tx, ty) = session.targetFor(CalibrationStep.FIRST)!!
        val (baseGx, gy) = featureForScreen(tx, ty)
        val state = session.onSample(GazeSample(1f - baseGx, gy), t)
        assertEquals(TrackingStatus.TRACKING, state.status)
        assertEquals(tx, state.pointerX!!, 40f)
        assertEquals(ty, state.pointerY!!, 40f)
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
        assertEquals(CalibrationStep.FIRST, recal.calibrationStep)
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
        // regularised refit absorb the posture bias (17 base points mean each
        // anchor is one equal-weight sample).
        for (i in 0 until 6) {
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
        assertEquals(CalibrationStep.FIRST, session.state.calibrationStep)
        assertEquals(0f, session.state.progress, 0.001f)
        assertEquals("Hold still — keep looking at the dot.", session.state.calibrationHint)
        assertNull(session.state.calibrationError)

        val (tx, ty) = session.targetFor(CalibrationStep.FIRST)!!
        t = feedPoint(session, tx, ty, t)
        assertEquals(CalibrationStep.TOP_LEFT, session.state.calibrationStep)
        assertNull(session.state.calibrationHint)
    }

    @Test
    fun `calibration presets expose 5 9 17 and 25 point layouts and start at centre`() {
        assertEquals(5, CalibrationPreset.FAST.pointCount)
        assertEquals(9, CalibrationPreset.QUICK.pointCount)
        assertEquals(17, CalibrationPreset.STANDARD.pointCount)
        assertEquals(25, CalibrationPreset.DETAILED.pointCount)
        assertEquals(CalibrationPreset.STANDARD, CalibrationPreset.DEFAULT)
        assertEquals(CalibrationStep.CENTRE, CalibrationPreset.FAST.steps.first())
        assertEquals(CalibrationStep.CENTRE, CalibrationPreset.QUICK.steps.first())
        assertEquals(CalibrationStep.CENTRE, CalibrationPreset.STANDARD.steps.first())
        assertEquals(CalibrationStep.CENTRE, CalibrationPreset.DETAILED.steps.first())
        assertEquals(
            listOf(
                CalibrationStep.CENTRE,
                CalibrationStep.TOP_LEFT, CalibrationStep.TOP_RIGHT,
                CalibrationStep.BOTTOM_RIGHT, CalibrationStep.BOTTOM_LEFT
            ),
            CalibrationPreset.FAST.steps
        )
        assertEquals(CalibrationPreset.FAST.pointCount, CalibrationPreset.FAST.steps.distinct().size)
        assertEquals(CalibrationPreset.QUICK.pointCount, CalibrationPreset.QUICK.steps.distinct().size)
        assertEquals(CalibrationPreset.STANDARD.pointCount, CalibrationPreset.STANDARD.steps.distinct().size)
        assertEquals(CalibrationPreset.DETAILED.pointCount, CalibrationPreset.DETAILED.steps.distinct().size)
        assertEquals(CalibrationTier.IRIS4, CalibrationPreset.FAST.tier)
        assertEquals(CalibrationTier.IRIS4, CalibrationPreset.QUICK.tier)
        assertEquals(CalibrationTier.IRIS4_POSE, CalibrationPreset.STANDARD.tier)
        assertEquals(CalibrationTier.IRIS4_POSE_SQUARES, CalibrationPreset.DETAILED.tier)

        val session = GazeSession(
            screenWidthPx = width, screenHeightPx = height,
            edgeInsetX = 44f, edgeInsetY = 60f, cornerOffsetPx = 16f
        )
        // Standard layout coordinates.
        val centre = session.targetFor(CalibrationStep.CENTRE)!!
        assertEquals(540f, centre.first, 0.01f)
        assertEquals(1200f, centre.second, 0.01f)
        val tl = session.targetFor(CalibrationStep.TOP_LEFT)!!
        assertEquals(60f, tl.first, 0.01f)
        assertEquals(76f, tl.second, 0.01f)
        val rm = session.targetFor(CalibrationStep.RIGHT_MID)!!
        assertEquals(width - 44f, rm.first, 0.01f)
        assertEquals(1200f, rm.second, 0.01f)
        val inner = session.targetFor(CalibrationStep.INNER_TOP_LEFT)!!
        assertEquals(0.30f * width, inner.first, 0.01f)
        assertEquals(0.30f * height, inner.second, 0.01f)
        // Detailed extra points.
        val topQ1 = session.targetFor(CalibrationStep.TOP_Q1)!!
        assertEquals(0.25f * width, topQ1.first, 0.01f)
        assertEquals(60f, topQ1.second, 0.01f)
        val midTop = session.targetFor(CalibrationStep.INNER_MID_TOP)!!
        assertEquals(0.50f * width, midTop.first, 0.01f)
        assertEquals(0.30f * height, midTop.second, 0.01f)
        assertNull(session.targetFor(CalibrationStep.DONE))
        for (step in CalibrationStep.GRID_STEPS) {
            val (x, y) = session.targetFor(step)!!
            assertTrue("$step x=$x out of bounds", x >= 44f - 0.01f && x <= width - 44f + 0.01f)
            assertTrue("$step y=$y out of bounds", y >= 60f - 0.01f && y <= height - 60f + 0.01f)
        }
        // Zones and weights.
        assertEquals(CalibrationZone.CENTRE, CalibrationLayout.zone(CalibrationStep.CENTRE))
        assertEquals(CalibrationZone.INNER, CalibrationLayout.zone(CalibrationStep.INNER_TOP_LEFT))
        assertEquals(CalibrationZone.INNER, CalibrationLayout.zone(CalibrationStep.INNER_MID_TOP))
        assertEquals(CalibrationZone.EDGE, CalibrationLayout.zone(CalibrationStep.TOP_Q1))
        assertEquals(1.5f, CalibrationLayout.weight(CalibrationStep.CENTRE), 0.001f)
        assertEquals(1.25f, CalibrationLayout.weight(CalibrationStep.INNER_TOP_RIGHT), 0.001f)
        assertEquals(1.0f, CalibrationLayout.weight(CalibrationStep.BOTTOM_MID), 0.001f)
        // Fast (5): centre + four corners, centre weighted like Quick.
        val fastZones = CalibrationPreset.FAST.steps.map { CalibrationLayout.zone(it) }
        assertEquals(
            listOf(
                CalibrationZone.CENTRE,
                CalibrationZone.EDGE, CalibrationZone.EDGE,
                CalibrationZone.EDGE, CalibrationZone.EDGE
            ),
            fastZones
        )
        assertEquals(1.5f, CalibrationLayout.weight(CalibrationPreset.FAST.steps.first()), 0.001f)
        for (step in CalibrationPreset.FAST.steps) {
            val (x, y) = session.targetFor(step)!!
            assertTrue("$step x=$x out of bounds", x >= 44f - 0.01f && x <= width - 44f + 0.01f)
            assertTrue("$step y=$y out of bounds", y >= 60f - 0.01f && y <= height - 60f + 0.01f)
        }
        assertTrue(CalibrationPreset.FAST.summary.contains("5 points"))
        assertTrue(CalibrationPreset.FAST.summary.contains("experimental"))
    }

    @Test
    fun `fast five-point calibration steps through progress and reaches tracking`() {
        val session = newSession(CalibrationPreset.FAST)
        session.start()
        session.onCameraReady()
        assertEquals(CalibrationPreset.FAST.steps.first(), session.state.calibrationStep)
        assertEquals(0f, session.state.progress, 0.001f)
        var t = 0L
        // First target: 8 discard frames, then 15 captured frames => about half progress.
        val (firstX, firstY) = session.targetFor(session.state.calibrationStep)!!
        val (fgx, fgy) = featureForScreen(firstX, firstY)
        repeat(8 + 15) {
            session.onSample(GazeSample(fgx, fgy), t)
            t += 33
        }
        assertEquals(0.5f, session.state.progress, 0.02f)
        assertEquals(CalibrationStep.CENTRE, session.state.calibrationStep)
        // Finish the centre point (15 more captured frames), then the 4 corners.
        repeat(15) {
            session.onSample(GazeSample(fgx, fgy), t)
            t += 33
        }
        assertEquals(CalibrationStep.TOP_LEFT, session.state.calibrationStep)
        var completed = 0
        while (session.state.calibrationStep != CalibrationStep.DONE) {
            val step = session.state.calibrationStep
            val (tx, ty) = session.targetFor(step)!!
            t = feedPoint(session, tx, ty, t)
            completed++
            check(completed <= 6) {
                "fast calibration did not finish: step=${session.state.calibrationStep} " +
                    "msg=${session.state.message} err=${session.state.calibrationError}"
            }
        }
        assertEquals(4, completed)
        assertEquals(TrackingStatus.TRACKING, session.state.status)
        assertEquals(TrackingStatus.TRACKING, session.state.status)
        assertTrue(session.state.profileRevision > 0)
        val (mx, my) = session.onSample(GazeSample(fgx, fgy), t).let {
            it.pointerX!! to it.pointerY!!
        }
        assertEquals(540f, mx, 90f)
        assertEquals(1200f, my, 120f)
    }

    @Test
    fun `each calibration preset completes and reaches tracking`() {
        for (preset in CalibrationPreset.entries) {
            val session = newSession(preset)
            session.start()
            session.onCameraReady()
            assertEquals(preset.steps.first(), session.state.calibrationStep)
            var t = calibrate(session)
            assertEquals(TrackingStatus.TRACKING, session.state.status)
            val (gx, gy) = featureForScreen(540f, 1200f)
            val state = session.onSample(GazeSample(gx, gy), t)
            assertEquals(TrackingStatus.TRACKING, state.status)
            assertTrue("$preset pointer=${state.pointerX},${state.pointerY}",
                hypot(state.pointerX!! - 540f, state.pointerY!! - 1200f) < 90f)
        }
    }

    @Test
    fun `changing calibration preset resets session and updates copy`() {
        val session = newSession(CalibrationPreset.STANDARD)
        calibrate(session)
        assertEquals(TrackingStatus.TRACKING, session.state.status)
        val changed = session.setCalibrationPreset(CalibrationPreset.QUICK)
        assertEquals(TrackingStatus.IDLE, changed.status)
        assertEquals(CalibrationStep.CENTRE, changed.calibrationStep)
        assertTrue(changed.message.contains("Quick calibration (9 points)"))
        // Selecting the same preset is a no-op.
        val same = session.setCalibrationPreset(CalibrationPreset.QUICK)
        assertEquals(changed, same)
    }

    @Test
    fun `landscape layout puts quarter points on the long top and bottom edges`() {
        val g = CalibrationGeometry(2400f, 1080f, insetX = 60f, insetY = 44f, cornerOffsetPx = 16f)
        val ru = CalibrationLayout.target(CalibrationStep.RIGHT_UPPER, g)!!
        assertEquals(0.75f * 2400f, ru.first, 0.01f)
        assertEquals(44f, ru.second, 0.01f)
        val lm = CalibrationLayout.target(CalibrationStep.LEFT_MID, g)!!
        assertEquals(60f, lm.first, 0.01f)
        assertEquals(0.5f * 1080f, lm.second, 0.01f)
    }

    @Test
    fun `lost face coasts briefly along recent motion then hides`() {
        val session = newSession()
        var t = calibrate(session)
        val y = 1200f
        var x = 300f
        repeat(16) {
            val (gx, gy) = featureForScreen(x, y)
            session.onSample(GazeSample(gx, gy), t)
            t += 33
            x += 18f
        }
        val beforeX = session.state.pointerX!!
        val lastSampleMs = t - 33
        val coast1 = session.onSample(null, lastSampleMs + 100)
        assertEquals(TrackingStatus.TRACKING, coast1.status)
        assertTrue("expected rightward coast: before=$beforeX coast=${coast1.pointerX}", coast1.pointerX!! > beforeX)
        val coast2 = session.onSample(null, lastSampleMs + 200)
        assertEquals(TrackingStatus.TRACKING, coast2.status)
        assertTrue("coast should keep moving or settle: ${coast1.pointerX} -> ${coast2.pointerX}", coast2.pointerX!! >= coast1.pointerX!! - 0.01f)
        // Bounded short coast: never a huge jump.
        assertTrue("coast jump too large", coast2.pointerX!! - beforeX < width * 0.12f)
        // Past the hold window the pointer still hides.
        val lost = session.onSample(null, lastSampleMs + 350)
        assertEquals(TrackingStatus.FACE_LOST, lost.status)
        assertNull(lost.pointerX)
        assertNull(lost.pointerY)
    }

    @Test
    fun `tick after calibration but before the first sample never invents a pointer`() {
        val session = newSession()
        val t = calibrate(session)
        val ticked = session.onTick(t + 50)
        assertEquals(TrackingStatus.TRACKING, ticked.status)
        assertNull(ticked.pointerX)
        assertNull(ticked.pointerY)
        val nullSample = session.onSample(null, t + 60)
        assertEquals(TrackingStatus.TRACKING, nullSample.status)
        assertNull(nullSample.pointerX)
        assertNull(nullSample.pointerY)
    }

    @Test
    fun `tick also advances the short coast while frames are missing`() {
        val session = newSession()
        var t = calibrate(session)
        val y = 1200f
        var x = 800f
        repeat(16) {
            val (gx, gy) = featureForScreen(x, y)
            session.onSample(GazeSample(gx, gy), t)
            t += 33
            x -= 18f // moving left
        }
        val beforeX = session.state.pointerX!!
        val lastSampleMs = t - 33
        val coasted = session.onTick(lastSampleMs + 120)
        assertEquals(TrackingStatus.TRACKING, coasted.status)
        assertTrue("expected leftward tick coast: before=$beforeX coast=${coasted.pointerX}", coasted.pointerX!! < beforeX)
        val lost = session.onTick(lastSampleMs + 350)
        assertEquals(TrackingStatus.FACE_LOST, lost.status)
        assertNull(lost.pointerX)
    }

    @Test
    fun `blink holds the pointer and reopening at the same fixation does not jump`() {
        val session = newSession()
        var t = calibrate(session)
        val (gx, gy) = featureForScreen(540f, 1200f)
        repeat(6) {
            session.onSample(GazeSample(gx, gy), t)
            t += 33
        }
        val heldX = session.state.pointerX!!
        val heldY = session.state.pointerY!!
        // 180 ms blink at rest: pointer must not coast away or move.
        repeat(6) { i ->
            val st = session.onSample(GazeSample(gx + 0.05f, gy, eyesOpen = false), t + i * 30L)
            assertEquals(TrackingStatus.TRACKING, st.status)
            assertEquals(heldX, st.pointerX!!, 0.01f)
            assertEquals(heldY, st.pointerY!!, 0.01f)
        }
        val reopenAt = t + 210L
        val reopened = session.onSample(GazeSample(gx + 0.001f, gy), reopenAt)
        assertEquals(TrackingStatus.TRACKING, reopened.status)
        // Small fixation-consistent reopen: no jump beyond a few pixels/frame.
        assertTrue(
            "reopen jumped ${hypot(reopened.pointerX!! - heldX, reopened.pointerY!! - heldY)}px",
            hypot(reopened.pointerX!! - heldX, reopened.pointerY!! - heldY) < 20f
        )
    }

    @Test
    fun `blink-saccade snaps to the new fixation without animating across`() {
        val session = newSession()
        var t = calibrate(session)
        val (gx, gy) = featureForScreen(200f, 400f)
        repeat(6) {
            session.onSample(GazeSample(gx, gy), t)
            t += 33
        }
        val heldX = session.state.pointerX!!
        // Close eyes, then reopen looking far away (different corner).
        repeat(4) { i ->
            session.onSample(GazeSample(gx, gy, eyesOpen = false), t + i * 30L)
        }
        val (newGx, newGy) = featureForScreen(850f, 1800f)
        val reopenAt = t + 150L
        val reopened = session.onSample(GazeSample(newGx, newGy), reopenAt)
        assertEquals(TrackingStatus.TRACKING, reopened.status)
        assertTrue("expected snap away from held $heldX, got ${reopened.pointerX}", reopened.pointerX!! > 700f)
        assertEquals(850f, reopened.pointerX!!, 80f)
        assertEquals(1800f, reopened.pointerY!!, 100f)
    }

    @Test
    fun `tick glides between samples when moving and stays still at rest`() {
        val session = newSession()
        var t = calibrate(session)
        // Moving gaze: 20px/frame ~ 600 px/s.
        var x = 300f
        val y = 1200f
        repeat(14) {
            val (gx, gy) = featureForScreen(x, y)
            session.onSample(GazeSample(gx, gy), t)
            t += 33
            x += 20f
        }
        val afterSample = session.state.pointerX!!
        val glided = session.onTick(t + 16)
        assertEquals(TrackingStatus.TRACKING, glided.status)
        assertTrue("expected glide rightward: $afterSample -> ${glided.pointerX}", glided.pointerX!! > afterSample)
        // Stationary gaze after settling: tick must not invent motion.
        var ts = t + 33
        val (sx, sy) = featureForScreen(540f, 1200f)
        repeat(40) {
            session.onSample(GazeSample(sx, sy), ts)
            ts += 33
        }
        val still = session.state.pointerX!!
        val tickedStill = session.onTick(ts + 16L)
        assertEquals(still, tickedStill.pointerX!!, 0.5f)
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
