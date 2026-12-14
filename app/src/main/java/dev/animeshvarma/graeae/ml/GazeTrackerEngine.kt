package dev.animeshvarma.graeae.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import dev.animeshvarma.graeae.gaze.GazeSample
import dev.animeshvarma.graeae.gaze.IrisFeatures
import dev.animeshvarma.graeae.gaze.NormalizedPoint
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Front-camera capture + MediaPipe FaceLandmarker (LIVE_STREAM) + iris features.
 *
 * The analysis frame is rotated upright and NOT mirrored; mirroring belongs to
 * the screen mapping (the calibration targets are real screen positions). The
 * callback is always posted to the main thread. All failures are reported via
 * [onError] instead of crashing or being swallowed.
 */
class GazeTrackerEngine(private val context: Context) {

    private var faceLandmarker: FaceLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val errorReported = AtomicBoolean(false)

    fun start(
        lifecycleOwner: LifecycleOwner,
        onSample: (GazeSample?) -> Unit,
        onError: (String) -> Unit
    ) {
        stop()
        running.set(true)
        errorReported.set(false)

        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET)
            .build()
        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumFaces(1)
            .setOutputFaceBlendshapes(true)
            .setOutputFacialTransformationMatrixes(false)
            .setResultListener { result, _ ->
                if (!running.get()) return@setResultListener
                val sample = try {
                    val face = result.faceLandmarks().firstOrNull()
                    if (face.isNullOrEmpty()) {
                        null
                    } else {
                        val points = face.map { NormalizedPoint(it.x(), it.y()) }
                        val scores = result.faceBlendshapes().orElse(null)
                            ?.firstOrNull()
                            ?.associate { it.categoryName() to it.score() }
                        IrisFeatures.extract(points, scores)
                    }
                } catch (e: Exception) {
                    reportError("Tracking failed: ${e.message ?: e.javaClass.simpleName}", onError)
                    null
                }
                if (running.get()) {
                    mainHandler.post { if (running.get()) onSample(sample) }
                }
            }
            .setErrorListener { error ->
                reportError("Face model error: ${error.message ?: "unknown"}", onError)
            }
            .build()

        try {
            faceLandmarker = FaceLandmarker.createFromOptions(context, options)
        } catch (e: Exception) {
            running.set(false)
            Log.e(TAG, "FaceLandmarker init failed", e)
            onError("Face model could not be loaded: ${e.message ?: e.javaClass.simpleName}")
            return
        }

        val executor = Executors.newSingleThreadExecutor()
        cameraExecutor = executor
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            if (!running.get()) return@addListener
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                val analyzer = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(
                                    Size(640, 480),
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                )
                            )
                            .build()
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                    .also {
                        it.setAnalyzer(executor) { imageProxy ->
                            analyzeFrame(imageProxy, onSample, onError)
                        }
                    }
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, analyzer)
            } catch (e: Exception) {
                Log.e(TAG, "Front camera bind failed", e)
                running.set(false)
                mainHandler.post {
                    onError("Front camera is not available: ${e.message ?: e.javaClass.simpleName}")
                    stop()
                }
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun analyzeFrame(
        imageProxy: ImageProxy,
        onSample: (GazeSample?) -> Unit,
        onError: (String) -> Unit
    ) {
        try {
            val landmarker = faceLandmarker
            if (landmarker == null || !running.get()) return
            val bitmap = imageProxy.toBitmap()
            val upright = rotateUpright(bitmap, imageProxy.imageInfo.rotationDegrees)
            val mpImage = BitmapImageBuilder(upright).build()
            landmarker.detectAsync(mpImage, SystemClock.uptimeMillis())
        } catch (e: Exception) {
            Log.e(TAG, "Frame analysis failed", e)
            reportError("Tracking failed: ${e.message ?: e.javaClass.simpleName}", onError)
        } finally {
            imageProxy.close()
        }
    }

    /** Rotates the sensor buffer upright; no mirroring here (mirror is a screen-mapping choice). */
    private fun rotateUpright(bitmap: Bitmap, rotationDegrees: Int): Bitmap {
        if (rotationDegrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
    }

    private fun reportError(message: String, onError: (String) -> Unit) {
        if (!errorReported.compareAndSet(false, true)) return
        mainHandler.post { onError(message) }
    }

    fun stop() {
        running.set(false)
        errorReported.set(false)
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        runCatching { faceLandmarker?.close() }
        faceLandmarker = null
        cameraExecutor?.shutdown()
        cameraExecutor = null
        mainHandler.removeCallbacksAndMessages(null)
    }

    private companion object {
        const val TAG = "GraeaeML"
        const val MODEL_ASSET = "face_landmarker.task"
    }
}
