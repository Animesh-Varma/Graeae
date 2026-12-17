package dev.animeshvarma.graeae.model

enum class TrackingStatus {
    IDLE,
    INITIALIZING,
    CALIBRATING,
    TRACKING,
    FACE_LOST,
    ERROR
}

enum class CalibrationStep {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_RIGHT,
    BOTTOM_LEFT,
    CENTER,
    DONE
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
    val calibrationStep: CalibrationStep = CalibrationStep.TOP_LEFT,
    val gazeX: Float? = null,
    val gazeY: Float? = null,
    val logMessage: String = "Ready to calibrate.",
    val calibrationError: String? = null,
    val calibrationHint: String? = null,
    val trackingModel: TrackingModel = TrackingModel.IRIS_LANDMARKS
)
