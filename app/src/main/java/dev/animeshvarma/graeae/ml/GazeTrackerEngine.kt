package dev.animeshvarma.graeae.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import java.util.concurrent.Executors

class GazeTrackerEngine(private val context: Context) {

    private var faceLandmarker: FaceLandmarker? = null
    // Pixel 9 can handle heavy synchronous processing easily
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null

    fun start(
        lifecycleOwner: LifecycleOwner,
        onGazeDetected: (gazeX: Float, gazeY: Float) -> Unit,
        onError: (String) -> Unit
    ) {
        try {
            val baseOptions = BaseOptions.builder().setModelAssetPath("face_landmarker.task").build()

            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                // IMAGE mode (Synchronous) completely fixes the CameraX Buffer Warning
                .setRunningMode(RunningMode.IMAGE)
                // ACTIVATING THE DEEP LEARNING BLENDSHAPES
                .setOutputFaceBlendshapes(true)
                .build()

            faceLandmarker = FaceLandmarker.createFromOptions(context, options)
        } catch (e: Exception) {
            onError("Ensure face_landmarker.task is in src/main/assets/. Error: ${e.message}")
            return
        }

        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { imageProxy ->
                        processFrameSync(imageProxy, onGazeDetected)
                    }
                }

            val cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
            cameraProvider?.unbindAll()
            cameraProvider?.bindToLifecycle(lifecycleOwner, cameraSelector, imageAnalyzer)

        }, ContextCompat.getMainExecutor(context))
    }

    private fun processFrameSync(imageProxy: ImageProxy, onGazeDetected: (Float, Float) -> Unit) {
        try {
            val bitmap = imageProxy.toBitmap()
            val matrix = Matrix().apply {
                postRotate(imageProxy.imageInfo.rotationDegrees.toFloat())
                postScale(-1f, 1f) // Mirror the front camera
            }
            val rotatedBitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
            val mpImage = BitmapImageBuilder(rotatedBitmap).build()

            // Synchronous block prevents buffer overflow
            val result = faceLandmarker?.detect(mpImage)

            if (result != null && result.faceBlendshapes().isPresent) {
                val blendshapes = result.faceBlendshapes().get().firstOrNull()

                if (blendshapes != null) {
                    // Helper to extract AI scores (0.0 to 1.0)
                    fun getScore(name: String): Float {
                        return blendshapes.find { it.categoryName() == name }?.score() ?: 0f
                    }

                    // Extract pure neural eye vectors
                    val lookInL = getScore("eyeLookInLeft")
                    val lookOutL = getScore("eyeLookOutLeft")
                    val lookUpL = getScore("eyeLookUpLeft")
                    val lookDownL = getScore("eyeLookDownLeft")

                    val lookInR = getScore("eyeLookInRight")
                    val lookOutR = getScore("eyeLookOutRight")
                    val lookUpR = getScore("eyeLookUpRight")
                    val lookDownR = getScore("eyeLookDownRight")

                    // X Axis: Positive = Looking Right, Negative = Looking Left
                    val eyeXL = lookInL - lookOutL
                    val eyeXR = lookOutR - lookInR
                    val gazeX = (eyeXL + eyeXR) / 2f

                    // Y Axis: Positive = Looking Down, Negative = Looking Up
                    val eyeYL = lookDownL - lookUpL
                    val eyeYR = lookDownR - lookUpR
                    val gazeY = (eyeYL + eyeYR) / 2f

                    onGazeDetected(gazeX, gazeY)
                }
            }
        } catch (e: Exception) {
            Log.e("GraeaeML", "Frame dropped: ${e.message}")
        } finally {
            // Guarantee closure to keep CameraX happy
            imageProxy.close()
        }
    }

    fun stop() {
        cameraProvider?.unbindAll()
        faceLandmarker?.close()
        cameraExecutor.shutdown()
    }
}