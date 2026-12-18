package dev.animeshvarma.graeae.ml

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import dev.animeshvarma.graeae.gaze.GazeSample
import dev.animeshvarma.graeae.gaze.L2csDecode

/**
 * Normalized face bounding box from MediaPipe landmarks (0..1 image coords).
 */
data class FaceBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

/**
 * On-device L2CS-Net (ResNet-50, trained on Gaze360) converted to LiteRT fp16.
 *
 * Input: centered face crop resized to 448x448, RGB ImageNet-normalized, NCHW.
 * Outputs: two 90-bin softmax distributions over yaw and pitch in [-180, 180] deg.
 * Inference runs entirely locally and is confined to the single thread that
 * created and closes this object (see GazeTrackerEngine.l2csExecutor).
 */
class L2csGazeEstimator(
    private val context: Context,
    private val debugTag: String = "GraeaeML"
) : AutoCloseable {

    private val model: CompiledModel
    private val inputs = mutableListOf<TensorBuffer>()
    private val outputs = mutableListOf<TensorBuffer>()

    init {
        val environment = Environment.create()
        var loaded: CompiledModel? = null
        try {
            val created = try {
                build(environment, Accelerator.GPU, Accelerator.CPU)
            } catch (e: Exception) {
                Log.w(debugTag, "L2CS GPU initialization failed, retrying on CPU", e)
                build(environment, Accelerator.CPU)
            }
            loaded = created.first
            model = created.first
            inputs += created.second
            outputs += created.third
            Log.i(debugTag, "L2CS model ready (${MODEL_ASSET}, GPU with CPU fallback)")
        } catch (e: Exception) {
            (inputs + outputs).forEach { runCatching { it.close() } }
            inputs.clear()
            outputs.clear()
            runCatching { loaded?.close() }
            throw e
        }
    }

    private fun build(
        environment: Environment,
        vararg accelerators: Accelerator
    ): Triple<CompiledModel, List<TensorBuffer>, List<TensorBuffer>> {
        val created = CompiledModel.create(
            context.assets,
            MODEL_ASSET,
            CompiledModel.Options(*accelerators),
            environment
        )
        val ins = mutableListOf<TensorBuffer>()
        val outs = mutableListOf<TensorBuffer>()
        try {
            ins += created.createInputBuffers()
            outs += created.createOutputBuffers()
            // Warm-up: first GPU run compiles shaders; do it off the UI path.
            ins[0].writeFloat(FloatArray(INPUT_SIZE))
            created.run(ins, outs)
            outs[0].readFloat()
            outs[1].readFloat()
            return Triple(created, ins, outs)
        } catch (e: Exception) {
            (ins + outs).forEach { runCatching { it.close() } }
            runCatching { created.close() }
            throw e
        }
    }

    /**
     * Returns yaw/pitch as 2-D gaze features normalized to roughly [-1, 1]
     * (degrees / 180), so the same calibration capture thresholds apply.
     */
    fun estimate(frame: Bitmap, bounds: FaceBounds, eyesOpen: Boolean): GazeSample? {
        val input = preprocess(frame, bounds)
        inputs[0].writeFloat(input)
        model.run(inputs, outputs)
        val yawBins = outputs[0].readFloat()
        val pitchBins = outputs[1].readFloat()
        if (yawBins.isEmpty() || pitchBins.isEmpty()) return null
        val yaw = L2csDecode.decodeAngle(yawBins)
        val pitch = L2csDecode.decodeAngle(pitchBins)
        if (!yaw.isFinite() || !pitch.isFinite()) return null
        return GazeSample(
            gx = yaw / 180f,
            gy = pitch / 180f,
            eyesOpen = eyesOpen
        )
    }

    override fun close() {
        (inputs + outputs).forEach { runCatching { it.close() } }
        inputs.clear()
        outputs.clear()
        runCatching { model.close() }
    }

    internal companion object {
        const val MODEL_ASSET = "l2cs_gaze_fp16.tflite"
        const val INPUT_SIZE_PX = 448
        const val INPUT_SIZE = 1 * 3 * INPUT_SIZE_PX * INPUT_SIZE_PX
        private const val CROP_MARGIN = 0.10f
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

        private fun preprocess(frame: Bitmap, bounds: FaceBounds): FloatArray {
            val fw = frame.width.toFloat()
            val fh = frame.height.toFloat()
            val rawLeft = bounds.left.coerceIn(0f, 1f) * fw
            val rawRight = bounds.right.coerceIn(0f, 1f) * fw
            val rawTop = bounds.top.coerceIn(0f, 1f) * fh
            val rawBottom = bounds.bottom.coerceIn(0f, 1f) * fh
            val bw = (rawRight - rawLeft).coerceAtLeast(1f)
            val bh = (rawBottom - rawTop).coerceAtLeast(1f)
            val x0 = (rawLeft - bw * CROP_MARGIN).toInt().coerceIn(0, frame.width - 1)
            val y0 = (rawTop - bh * CROP_MARGIN).toInt().coerceIn(0, frame.height - 1)
            val x1 = (rawRight + bw * CROP_MARGIN).toInt().coerceIn(x0 + 1, frame.width)
            val y1 = (rawBottom + bh * CROP_MARGIN).toInt().coerceIn(y0 + 1, frame.height)
            val cw = x1 - x0
            val ch = y1 - y0
            val crop = Bitmap.createBitmap(frame, x0, y0, cw, ch)
            val scaled = if (crop.width == INPUT_SIZE_PX && crop.height == INPUT_SIZE_PX) {
                crop
            } else {
                Bitmap.createScaledBitmap(crop, INPUT_SIZE_PX, INPUT_SIZE_PX, true)
            }
            val pixels = IntArray(INPUT_SIZE_PX * INPUT_SIZE_PX)
            scaled.getPixels(pixels, 0, INPUT_SIZE_PX, 0, 0, INPUT_SIZE_PX, INPUT_SIZE_PX)
            if (scaled !== crop) scaled.recycle()
            if (crop !== frame) crop.recycle()

            val plane = INPUT_SIZE_PX * INPUT_SIZE_PX
            val out = FloatArray(3 * plane)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = ((p shr 16) and 0xFF) / 255f
                val g = ((p shr 8) and 0xFF) / 255f
                val b = (p and 0xFF) / 255f
                out[i] = (r - MEAN[0]) / STD[0]
                out[plane + i] = (g - MEAN[1]) / STD[1]
                out[2 * plane + i] = (b - MEAN[2]) / STD[2]
            }
            return out
        }
    }
}
