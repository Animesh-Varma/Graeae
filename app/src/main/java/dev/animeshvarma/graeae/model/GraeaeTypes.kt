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

data class GraeaeUiState(
    val status: TrackingStatus = TrackingStatus.IDLE,
    val calibrationStep: CalibrationStep = CalibrationStep.TOP_LEFT,
    val gazeX: Float? = null,
    val gazeY: Float? = null,
    val isCameraPermissionGranted: Boolean = false,
    val logMessage: String = "Ready to calibrate.",
    val calibrationError: String? = null
)
