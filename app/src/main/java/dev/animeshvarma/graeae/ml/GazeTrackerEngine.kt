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
import dev.animeshvarma.graeae.gaze.BlendshapeFeatures
import dev.animeshvarma.graeae.gaze.FacePose
import dev.animeshvarma.graeae.gaze.GazeSample
import dev.animeshvarma.graeae.gaze.IrisFeatures
import dev.animeshvarma.graeae.gaze.NormalizedPoint
import dev.animeshvarma.graeae.model.TrackingModel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Guards error delivery: only while a session is running, at most once per
 * session, and never after [close] even if the dispatched callback runs late.
 */
internal class ErrorReporter(private val dispatch: (() -> Unit) -> Unit) {

    @Volatile
    var active: Boolean = false
        private set

    private val reported = AtomicBoolean(false)

    fun open() {
        active = true
        reported.set(false)
    }

    fun close() {
        active = false
    }

    fun report(message: String, deliver: (String) -> Unit) {
        if (!active) return
        if (!reported.compareAndSet(false, true)) return
        dispatch { if (active) deliver(message) }
    }
}

/**
 * Front-camera capture + MediaPipe FaceLandmarker (LIVE_STREAM) + iris features.
 *
 * The analysis frame is rotated upright and NOT mirrored; mirroring belongs to
 * the screen mapping (the calibration targets are real screen positions). The
 * model is loaded off the main thread. Callbacks are always posted to the main
 * thread. Failures are reported via [onError] instead of crashing or being
 * swallowed, and a failure that arrives after [stop] is ignored.
 */
class GazeTrackerEngine(private val context: Context) {

    private var faceLandmarker: FaceLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraExecutor: ExecutorService? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val errors = ErrorReporter { block -> mainHandler.post(block) }

    fun start(
        lifecycleOwner: LifecycleOwner,
        trackingModel: TrackingModel = TrackingModel.IRIS_LANDMARKS,
        onSample: (GazeSample?) -> Unit,
        onReady: () -> Unit,
        onError: (String) -> Unit
    ) {
        stop()
        running.set(true)
        errors.open()

        val executor = Executors.newSingleThreadExecutor()
        cameraExecutor = executor

        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL_ASSET).build())
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumFaces(1)
            .setOutputFaceBlendshapes(true)
            .setOutputFacialTransformationMatrixes(true)
            .setResultListener { result, _ ->
                if (!running.get()) return@setResultListener
                val face = result.faceLandmarks().firstOrNull()
                val scores = result.faceBlendshapes().orElse(null)
                    ?.firstOrNull()
                    ?.associate { it.categoryName() to it.score() }

                val sample = try {
                    if (face.isNullOrEmpty()) {
                        null
                    } else {
                        val points = face.map { NormalizedPoint(it.x(), it.y()) }
                        val pose = FacePose.fromMatrix(
                            result.facialTransformationMatrixes().orElse(null)?.firstOrNull()
                        )
                        when (trackingModel) {
                            TrackingModel.IRIS_LANDMARKS -> IrisFeatures.extract(points, scores, pose)
                            TrackingModel.BLENDSHAPES -> BlendshapeFeatures.extract(scores)
                        }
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

        executor.execute {
            val landmarker: FaceLandmarker? = try {
                FaceLandmarker.createFromOptions(context, options)
            } catch (e: Exception) {
                Log.e(TAG, "FaceLandmarker init failed", e)
                val message = "Face model could not be loaded: ${e.message ?: e.javaClass.simpleName}"
                mainHandler.post { if (running.get()) deliverError(message, onError) }
                null
            }
            if (landmarker == null) return@execute
            if (!running.get()) {
                runCatching { landmarker.close() }
                return@execute
            }
            faceLandmarker = landmarker
            mainHandler.post {
                if (running.get()) bindCamera(lifecycleOwner, executor, onSample, onReady, onError)
            }
        }
    }

    private fun bindCamera(
        lifecycleOwner: LifecycleOwner,
        executor: ExecutorService,
        onSample: (GazeSample?) -> Unit,
        onReady: () -> Unit,
        onError: (String) -> Unit
    ) {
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
                // Only now may the UI ask the user to calibrate.
                mainHandler.post { if (running.get()) onReady() }
            } catch (e: Exception) {
                Log.e(TAG, "Front camera bind failed", e)
                val message = "Front camera is not available: ${e.message ?: e.javaClass.simpleName}"
                mainHandler.post { if (running.get()) deliverError(message, onError) }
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
        errors.report(message, onError)
    }

    /** An error that ends an active start attempt: deliver once, then stop. */
    private fun deliverError(message: String, onError: (String) -> Unit) {
        if (!running.get()) return
        onError(message)
        stop()
    }

    fun stop() {
        running.set(false)
        errors.close()
        runCatching { cameraProvider?.unbindAll() }
        cameraProvider = null
        val landmarker = faceLandmarker
        faceLandmarker = null
        val executor = cameraExecutor
        cameraExecutor = null
        if (landmarker != null) {
            if (executor != null) {
                runCatching { executor.execute { runCatching { landmarker.close() } } }
            } else {
                runCatching { landmarker.close() }
            }
        }
        executor?.shutdown()
        mainHandler.removeCallbacksAndMessages(null)
    }

    private companion object {
        const val TAG = "GraeaeML"
        const val MODEL_ASSET = "face_landmarker.task"
    }
}
