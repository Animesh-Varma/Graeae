package dev.animeshvarma.graeae.model

import dev.animeshvarma.graeae.gaze.CalibrationPreset

enum class TrackingStatus {
    IDLE,
    INITIALIZING,
    CALIBRATING,
    TRACKING,
    FACE_LOST,
    ERROR
}

/**
 * Edge-rich 17-point calibration order (Loupe, 22 Dec): centre first, then a
 * serpentine perimeter (corners, edge midpoints, quarter points on the long
 * edges), then four interior supports. Coordinates live in
 * [dev.animeshvarma.graeae.gaze.CalibrationLayout].
 */
enum class CalibrationStep {
    CENTRE,
    TOP_LEFT, TOP_MID, TOP_RIGHT,
    RIGHT_UPPER, RIGHT_MID, RIGHT_LOWER,
    BOTTOM_RIGHT, BOTTOM_MID, BOTTOM_LEFT,
    LEFT_LOWER, LEFT_MID, LEFT_UPPER,
    INNER_TOP_LEFT, INNER_TOP_RIGHT, INNER_BOTTOM_RIGHT, INNER_BOTTOM_LEFT,
    // Detailed (25-point) extras: quarters on the remaining edges + inner midpoints.
    TOP_Q1, TOP_Q3, BOTTOM_Q1, BOTTOM_Q3,
    INNER_MID_TOP, INNER_MID_BOTTOM, INNER_MID_LEFT, INNER_MID_RIGHT,
    DONE;

    companion object {
        val GRID_STEPS: List<CalibrationStep> = entries.filter { it != DONE }
        val FIRST: CalibrationStep = GRID_STEPS.first()
    }
}

/** Local gaze feature model. Both use the bundled MediaPipe Face Landmarker. */
enum class TrackingModel(val label: String) {
    /** Current default: iris-centre geometry relative to the eye-corner line. */
    IRIS_LANDMARKS("Iris landmarks (default)"),

    /** Alternative MediaPipe eye-look blendshapes, useful for comparison. */
    BLENDSHAPES("Eye blendshapes (experimental)")
}

data class GraeaeUiState(
    val status: TrackingStatus = TrackingStatus.IDLE,
    val calibrationStep: CalibrationStep = CalibrationStep.FIRST,
    val gazeX: Float? = null,
    val gazeY: Float? = null,
    val pointerConfidence: Float = 1f,
    val pointerPredicted: Boolean = false,
    val logMessage: String = "Ready to calibrate.",
    val calibrationError: String? = null,
    val calibrationHint: String? = null,
    val trackingModel: TrackingModel = TrackingModel.IRIS_LANDMARKS,
    val calibrationPreset: CalibrationPreset = CalibrationPreset.DEFAULT,
    val savedProfileReady: Boolean = false
)

/** User-facing copy for the saved-calibration quick start / presets. */
object GraeaeCopy {
    const val SAVED_CALIBRATION_RESTORED = "Saved calibration restored — Start tracking"
    const val SAVED_CALIBRATION_DETAIL =
        "No need to repeat the calibration dots. Start tracking to resume immediately."
    const val CLEAR_SAVED_CALIBRATION = "Clear saved calibration"
    const val START_TRACKING = "Start tracking"
    const val INITIATE_CALIBRATION = "Initiate Neural Calibration"

    fun startLabel(savedProfileReady: Boolean): String =
        if (savedProfileReady) START_TRACKING else INITIATE_CALIBRATION

    fun idleStatusMessage(savedProfileReady: Boolean, presetLabel: String, pointCount: Int): String =
        if (savedProfileReady) {
            "$SAVED_CALIBRATION_RESTORED ($presetLabel, $pointCount points)"
        } else {
            "Ready to calibrate — choose a detail preset, then look at the dots."
        }

    fun presetLabel(preset: CalibrationPreset): String = "${preset.label} (${preset.pointCount} points)"
}
