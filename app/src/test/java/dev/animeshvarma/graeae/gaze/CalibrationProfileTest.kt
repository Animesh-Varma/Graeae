package dev.animeshvarma.graeae.gaze

import dev.animeshvarma.graeae.model.CalibrationStep
import dev.animeshvarma.graeae.model.TrackingModel
import dev.animeshvarma.graeae.model.TrackingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationProfileTest {

    private val width = 1080f
    private val height = 2400f
    private val geometry = GazeSession.resolveGeometry(width, height, 44f, 60f, 16f)

    private fun newSession(
        preset: CalibrationPreset = CalibrationPreset.STANDARD
    ) = GazeSession(
        screenWidthPx = width,
        screenHeightPx = height,
        edgeInsetX = 44f,
        edgeInsetY = 60f,
        cornerOffsetPx = 16f,
        calibrationPreset = preset
    )

    private fun featureForScreen(x: Float, y: Float): Pair<Float, Float> =
        ((1404f - x) / 1728f) to ((y + 1200f) / 4800f)

    private fun feedPoint(session: GazeSession, screenX: Float, screenY: Float, startMs: Long): Long {
        val (gx, gy) = featureForScreen(screenX, screenY)
        var t = startMs
        repeat(38) {
            session.onSample(GazeSample(gx, gy), t)
            t += 33
        }
        return t
    }

    private fun calibrate(
        session: GazeSession,
        startMs: Long = 0L,
        preset: CalibrationPreset = CalibrationPreset.STANDARD
    ): Long {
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
        assertEquals(preset.pointCount, steps)
        return t
    }

    private fun profileFor(
        session: GazeSession,
        model: TrackingModel = TrackingModel.IRIS_LANDMARKS,
        preset: CalibrationPreset = CalibrationPreset.STANDARD
    ): CalibrationProfile {
        val snapshot = requireNotNull(session.exportSnapshot())
        return CalibrationProfile(
            trackingModel = model,
            calibrationPreset = preset,
            widthPx = session.currentGeometry.widthPx,
            heightPx = session.currentGeometry.heightPx,
            edgeInsetX = session.currentGeometry.insetX,
            edgeInsetY = session.currentGeometry.insetY,
            cornerOffsetPx = session.currentGeometry.cornerOffsetPx,
            snapshot = snapshot
        )
    }

    @Test
    fun `profile json round trip preserves calibration points and anchors`() {
        val session = newSession()
        var t = calibrate(session)
        val (gx, gy) = featureForScreen(810f, 600f)
        repeat(8) {
            session.onSample(GazeSample(gx, gy), t)
            t += 33
        }
        val tapped = session.onTap(810f, 600f, t)
        assertTrue("anchor should save: ${tapped.message}", tapped.message.contains("anchor saved"))
        assertTrue(tapped.profileRevision > 0)

        val profile = profileFor(session)
        assertTrue(profile.isValid())
        assertEquals(CalibrationPreset.STANDARD.pointCount, profile.snapshot.basePoints.size)
        assertEquals(1, profile.snapshot.anchors.size)

        val json = CalibrationProfileJson.encode(profile)
        assertTrue(json.contains("\"version\":1"))
        assertTrue(json.contains("\"trackingModel\":\"IRIS_LANDMARKS\""))
        assertFalse(json.contains("data:image"))
        val decoded = CalibrationProfileJson.decode(json)
        assertNotNull(decoded)
        assertEquals(profile, decoded)
        assertTrue(decoded!!.isValid())
        assertEquals(1, decoded.snapshot.anchors.size)
        assertEquals(810f, decoded.snapshot.anchors.first().screenX, 0.001f)
        assertEquals(CalibrationZone.AUTO, decoded.snapshot.anchors.first().zone)
        assertEquals(profile.snapshot.basePoints, decoded.snapshot.basePoints)
        assertEquals(profile.snapshot.calibration, decoded.snapshot.calibration)
    }

    @Test
    fun `restored profile resumes tracking without repeating dots`() {
        val original = newSession(CalibrationPreset.FAST)
        val t = calibrate(original, preset = CalibrationPreset.FAST)
        val profile = profileFor(original, preset = CalibrationPreset.FAST)
        val decoded = CalibrationProfileJson.decode(CalibrationProfileJson.encode(profile))!!

        val restored = newSession(CalibrationPreset.FAST)
        val starting = restored.start(decoded.snapshot)
        assertEquals(TrackingStatus.INITIALIZING, starting.status)
        assertEquals(CalibrationStep.DONE, starting.calibrationStep)
        assertTrue(starting.message.contains("saved calibration restored"))

        val ready = restored.onCameraReady()
        assertEquals(TrackingStatus.TRACKING, ready.status)
        assertEquals(CalibrationStep.DONE, ready.calibrationStep)
        assertTrue(ready.message.contains("Tracking active"))
        assertNull("pointer waits for the first sample", ready.pointerX)

        // Original and restored maps agree for a probe point.
        val (gx, gy) = featureForScreen(540f, 1200f)
        val before = original.onSample(GazeSample(gx, gy), t + 100)
        val after = restored.onSample(GazeSample(gx, gy), t + 100)
        assertEquals(before.pointerX!!, after.pointerX!!, 0.01f)
        assertEquals(before.pointerY!!, after.pointerY!!, 0.01f)
        assertEquals(540f, after.pointerX!!, 90f)
        assertEquals(1200f, after.pointerY!!, 120f)
        assertTrue(restored.state.profileRevision > 0)
    }

    @Test
    fun `restored anchors are kept for later refits`() {
        val session = newSession()
        var t = calibrate(session)
        val (gx, gy) = featureForScreen(810f, 600f)
        repeat(8) {
            session.onSample(GazeSample(gx, gy), t)
            t += 33
        }
        assertTrue(session.onTap(810f, 600f, t).message.contains("anchor saved"))
        val profile = profileFor(session)
        val snapshot = CalibrationProfileJson.decode(CalibrationProfileJson.encode(profile))!!.snapshot
        assertEquals(1, snapshot.anchors.size)

        val restored = newSession()
        restored.start(snapshot)
        restored.onCameraReady()
        // Feed the same fixation and accept another anchor; stored anchor count grows from 1.
        var ts = t + 100
        repeat(8) {
            restored.onSample(GazeSample(gx, gy), ts)
            ts += 33
        }
        val second = restored.onTap(810f, 600f, ts)
        assertTrue("second anchor: ${second.message}", second.message.contains("anchor saved (2)"))
        assertEquals(2, restored.exportSnapshot()!!.anchors.size)
    }

    @Test
    fun `mismatched geometry orientation model or preset invalidates profile`() {
        val session = newSession()
        calibrate(session)
        val profile = profileFor(session)
        assertTrue(profile.matches(TrackingModel.IRIS_LANDMARKS, CalibrationPreset.STANDARD, geometry))
        assertTrue(profile.matchesGeometry(session.currentGeometry))

        // Orientation change (portrait -> landscape) swaps width/height.
        val rotated = GazeSession.resolveGeometry(height, width, 60f, 44f, 16f)
        assertFalse(profile.matchesGeometry(rotated))
        assertFalse(profile.matches(TrackingModel.IRIS_LANDMARKS, CalibrationPreset.STANDARD, rotated))
        // Same orientation but a different inset/dimension.
        val resized = GazeSession.resolveGeometry(width + 4f, height, 44f, 60f, 16f)
        assertFalse(profile.matchesGeometry(resized))
        val shiftedInset = GazeSession.resolveGeometry(width, height, 50f, 60f, 16f)
        assertFalse(profile.matchesGeometry(shiftedInset))
        // Model or preset change invalidates.
        assertFalse(profile.matches(TrackingModel.BLENDSHAPES, CalibrationPreset.STANDARD, geometry))
        assertFalse(profile.matches(TrackingModel.IRIS_LANDMARKS, CalibrationPreset.QUICK, geometry))
        // Within 1px tolerance still matches (float rounding from layout).
        val nudged = GazeSession.resolveGeometry(width + 0.4f, height - 0.4f, 44.4f, 59.6f, 16.2f)
        assertTrue(profile.matchesGeometry(nudged))
    }

    @Test
    fun `corrupt or malformed json is rejected`() {
        val session = newSession()
        calibrate(session)
        val valid = CalibrationProfileJson.encode(profileFor(session))
        assertNotNull(CalibrationProfileJson.decode(valid))

        val corruptCases = listOf(
            "",
            "{",
            "not json",
            valid.dropLast(1),
            valid + " trailing",
            valid.replace("\"version\":1", "\"version\":999"),
            valid.replace("\"trackingModel\":\"IRIS_LANDMARKS\"", "\"trackingModel\":\"L2CS\""),
            valid.replace("\"calibrationPreset\":\"STANDARD\"", "\"calibrationPreset\":\"NOPE\""),
            valid.replaceFirst("\"activeIndices\":[", "\"activeIndices\":[999,"),
            valid.replaceFirst("\"std\":[", "\"std\":[0,"),
            valid.replace("\"widthPx\":1080.0", "\"widthPx\":-1.0"),
            valid.replaceFirst("\"mean\":[", "\"mean\":[] ,\"ignored\":["),
            "{\"version\":1,\"trackingModel\":\"IRIS_LANDMARKS\"}"
        )
        for (bad in corruptCases) {
            assertNull("should reject: ${bad.take(80)}", CalibrationProfileJson.decode(bad))
        }
    }

    @Test
    fun `invalid snapshot falls back to normal calibration`() {
        val session = newSession()
        calibrate(session)
        val profile = profileFor(session)
        val badCalibration = profile.snapshot.calibration.copy(mean = emptyList())
        val badSnapshot = profile.snapshot.copy(calibration = badCalibration)
        assertFalse(badSnapshot.isValid())

        val fresh = newSession()
        val started = fresh.start(badSnapshot)
        assertEquals(TrackingStatus.INITIALIZING, started.status)
        assertEquals(CalibrationStep.FIRST, started.calibrationStep)
        val ready = fresh.onCameraReady()
        assertEquals(TrackingStatus.CALIBRATING, ready.status)
        assertEquals(CalibrationStep.CENTRE, ready.calibrationStep)
        assertTrue(ready.message.contains("look at each dot"))
    }

    @Test
    fun `invalid fitted data and profiles are rejected by validation`() {
        val session = newSession()
        calibrate(session)
        val profile = profileFor(session)
        assertFalse(profile.copy(widthPx = 0f).isValid())
        assertFalse(profile.copy(version = 99).isValid())
        assertFalse(profile.copy(snapshot = profile.snapshot.copy(basePoints = emptyList())).isValid())
        val cal = profile.snapshot.calibration
        assertFalse(cal.copy(std = cal.std.map { 0.0 }).isValid())
        assertFalse(cal.copy(weightsX = cal.weightsX + 1.0).isValid())
        assertFalse(cal.copy(activeIndices = cal.activeIndices.map { GazeCalibrator.FEATURE_COUNT }).isValid())
        assertFalse(cal.copy(interceptX = Double.NaN).isValid())
        assertNull(cal.copy(interceptY = Double.POSITIVE_INFINITY).toCalibration())
        // Sanity: an untouched profile remains valid.
        assertTrue(profile.isValid())
        assertNotNull(profile.snapshot.calibration.toCalibration())
    }
}
