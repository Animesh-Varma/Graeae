package dev.animeshvarma.graeae.model

import dev.animeshvarma.graeae.gaze.CalibrationPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GraeaeCopyTest {

    @Test
    fun `idle start copy distinguishes restored calibration from first calibration`() {
        assertEquals(GraeaeCopy.INITIATE_CALIBRATION, GraeaeCopy.startLabel(savedProfileReady = false))
        assertEquals(GraeaeCopy.START_TRACKING, GraeaeCopy.startLabel(savedProfileReady = true))

        val fresh = GraeaeCopy.idleStatusMessage(false, "Standard", 17)
        assertTrue(fresh.contains("Ready to calibrate"))
        assertTrue(fresh.contains("preset"))

        val restored = GraeaeCopy.idleStatusMessage(true, "Standard", 17)
        assertTrue(restored.contains("Saved calibration restored — Start tracking"))
        assertTrue(restored.contains("Standard"))
        assertTrue(restored.contains("17 points"))
        assertTrue(GraeaeCopy.SAVED_CALIBRATION_DETAIL.contains("No need to repeat the calibration dots"))
    }

    @Test
    fun `preset labels include point counts and fast is marked experimental`() {
        assertEquals("Fast (5 points)", GraeaeCopy.presetLabel(CalibrationPreset.FAST))
        assertEquals("Quick (9 points)", GraeaeCopy.presetLabel(CalibrationPreset.QUICK))
        assertEquals("Standard (17 points)", GraeaeCopy.presetLabel(CalibrationPreset.STANDARD))
        assertEquals("Detailed (25 points)", GraeaeCopy.presetLabel(CalibrationPreset.DETAILED))
        assertTrue(CalibrationPreset.FAST.summary.contains("experimental"))
        assertEquals(CalibrationPreset.STANDARD, CalibrationPreset.DEFAULT)
    }
}
