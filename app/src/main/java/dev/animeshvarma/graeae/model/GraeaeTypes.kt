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
    TOP_CENTRE,
    TOP_RIGHT,
    MIDDLE_LEFT,
    CENTRE,
    MIDDLE_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_CENTRE,
    BOTTOM_RIGHT,
    DONE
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
    val calibrationStep: CalibrationStep = CalibrationStep.TOP_LEFT,
    val gazeX: Float? = null,
    val gazeY: Float? = null,
    val logMessage: String = "Ready to calibrate.",
    val calibrationError: String? = null,
    val calibrationHint: String? = null,
    val trackingModel: TrackingModel = TrackingModel.IRIS_LANDMARKS
)
