package dev.animeshvarma.graeae.model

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
    BLENDSHAPES("Eye blendshapes (experimental)"),

    /** ResNet-50 L2CS-Net trained on Gaze360, run locally through LiteRT GPU/CPU. */
    L2CS_HEAVY("L2CS ResNet-50 (heavy, experimental)")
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
    val trackingModel: TrackingModel = TrackingModel.IRIS_LANDMARKS
)
