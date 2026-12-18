package dev.animeshvarma.graeae.gaze

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.hypot

/** A MediaPipe face landmark in normalised image coordinates (0..1). */
data class NormalizedPoint(val x: Float, val y: Float)

/** Head pose and position decoded from MediaPipe's facial transformation matrix. */
data class HeadPose(
    val yawDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val tx: Float = 0f,
    val ty: Float = 0f,
    val tz: Float = 0f
) {
    companion object {
        val NONE = HeadPose()
    }
}

/** Face-in-frame position and size from the landmark bounding box (normalised coords). */
data class FaceMetrics(
    val centreX: Float = 0f,
    val centreY: Float = 0f,
    val scale: Float = 0f
) {
    companion object {
        val NONE = FaceMetrics()
    }
}

/**
 * Gaze features for one frame.
 *
 * [gx]/[gy] remain the 2-D summary used for logging, capture spread checks and
 * the appearance/blendshape model paths. The iris path also fills per-eye
 * features ([tLeft]/[vLeft] for landmark 473, [tRight]/[vRight] for 468),
 * head pose/translation, face-in-frame geometry and the eight `eyeLook*`
 * blendshape scores so the ridge calibration can condition screen position on
 * posture instead of mapping eye-in-head alone.
 */
data class GazeSample(
    val gx: Float,
    val gy: Float,
    val eyesOpen: Boolean = true,
    val tLeft: Float = gx,
    val vLeft: Float = gy,
    val tRight: Float = gx,
    val vRight: Float = gy,
    val pose: HeadPose = HeadPose.NONE,
    val face: FaceMetrics = FaceMetrics.NONE,
    val eyeLook: List<Float> = emptyList()
) {
    /** Flat vector for capture averaging: [gx, gy, 21 model features]. */
    fun captureVector(): FloatArray {
        val out = FloatArray(CAPTURE_VECTOR_SIZE)
        out[0] = gx
        out[1] = gy
        val model = modelFeatures()
        System.arraycopy(model, 0, out, 2, MODEL_FEATURE_COUNT)
        return out
    }

    /** 21 base model features (before quadratic expansion in the calibrator). */
    fun modelFeatures(): FloatArray {
        val out = FloatArray(MODEL_FEATURE_COUNT)
        out[0] = tLeft
        out[1] = vLeft
        out[2] = tRight
        out[3] = vRight
        out[4] = pose.yawDeg
        out[5] = pose.pitchDeg
        out[6] = pose.rollDeg
        out[7] = pose.tx
        out[8] = pose.ty
        out[9] = pose.tz
        out[10] = face.centreX
        out[11] = face.centreY
        out[12] = face.scale
        for (i in 0 until LOOK_COUNT) {
            out[13 + i] = eyeLook.getOrElse(i) { 0f }
        }
        return out
    }

    companion object {
        const val LOOK_COUNT = 8
        const val MODEL_FEATURE_COUNT = 21
        const val CAPTURE_VECTOR_SIZE = 2 + MODEL_FEATURE_COUNT

        fun fromCaptureVector(vector: FloatArray, eyesOpen: Boolean): GazeSample {
            require(vector.size == CAPTURE_VECTOR_SIZE) {
                "capture vector must be $CAPTURE_VECTOR_SIZE, was ${vector.size}"
            }
            val model = vector.copyOfRange(2, CAPTURE_VECTOR_SIZE)
            return GazeSample(
                gx = vector[0],
                gy = vector[1],
                eyesOpen = eyesOpen,
                tLeft = model[0],
                vLeft = model[1],
                tRight = model[2],
                vRight = model[3],
                pose = HeadPose(
                    yawDeg = model[4],
                    pitchDeg = model[5],
                    rollDeg = model[6],
                    tx = model[7],
                    ty = model[8],
                    tz = model[9]
                ),
                face = FaceMetrics(
                    centreX = model[10],
                    centreY = model[11],
                    scale = model[12]
                ),
                eyeLook = model.copyOfRange(13, 13 + LOOK_COUNT).toList()
            )
        }
    }
}

/**
 * Decodes MediaPipe's 4x4 facial transformation matrix into yaw/pitch/roll
 * degrees and translation. Handles both row-major and column-major packing
 * (the homogeneous row tells them apart); exact axis signs do not matter
 * because the ridge calibration learns each feature's weight and sign.
 */
object FacePose {
    private const val RAD_TO_DEG = (180.0 / Math.PI).toFloat()

    fun fromMatrix(matrix: FloatArray?): HeadPose {
        if (matrix == null || matrix.size != 16) return HeadPose.NONE
        if (matrix.any { !it.isFinite() }) return HeadPose.NONE
        // Column-major storage puts the homogeneous row in the last column.
        val columnMajor = abs(matrix[3]) < 1e-3f &&
            abs(matrix[7]) < 1e-3f &&
            abs(matrix[11]) < 1e-3f &&
            abs(matrix[15] - 1f) < 1e-2f
        fun r(row: Int, col: Int): Float =
            if (columnMajor) matrix[col * 4 + row] else matrix[row * 4 + col]

        val yaw = atan2(r(0, 2).toDouble(), r(2, 2).toDouble()).toFloat() * RAD_TO_DEG
        val pitch = asin((-r(1, 2)).toDouble().coerceIn(-1.0, 1.0)).toFloat() * RAD_TO_DEG
        val roll = atan2(r(1, 0).toDouble(), r(1, 1).toDouble()).toFloat() * RAD_TO_DEG
        val tx: Float
        val ty: Float
        val tz: Float
        if (columnMajor) {
            tx = matrix[12]
            ty = matrix[13]
            tz = matrix[14]
        } else {
            tx = matrix[3]
            ty = matrix[7]
            tz = matrix[11]
        }
        return HeadPose(
            yawDeg = yaw,
            pitchDeg = pitch,
            rollDeg = roll,
            tx = tx,
            ty = ty,
            tz = tz
        )
    }
}

/**
 * Turns the 478 MediaPipe face landmarks into gaze features.
 *
 * Both iris ratios are measured relative to the eye-corner line (corners
 * 33/133 and 362/263), not the eyelids, so blinking or squinting does not move
 * them:
 *  - [tLeft]/[tRight]: horizontal projection of each iris centre onto its
 *    corner-to-corner axis, as a fraction of that axis;
 *  - [vLeft]/[vRight]: signed perpendicular offset of the iris centre from the
 *    corner line, in units of inter-corner distance; positive is image-down.
 *
 * Both eyes are kept separately (convergence is signal, especially at screen
 * centre) and averaged into [GazeSample.gx]/[GazeSample.gy]. Face-in-frame
 * position/size is computed from the landmark bounding box; head pose comes
 * from MediaPipe's facial transformation matrix; `eyeLook*` blendshape scores
 * are carried as optional extra features.
 *
 * Returns null when the face landmarks are missing or eye geometry is
 * degenerate.
 */
object IrisFeatures {
    private const val RIGHT_IRIS = 468
    private const val LEFT_IRIS = 473

    private val EYE_LOOK_KEYS = listOf(
        "eyeLookInLeft", "eyeLookOutLeft", "eyeLookUpLeft", "eyeLookDownLeft",
        "eyeLookInRight", "eyeLookOutRight", "eyeLookUpRight", "eyeLookDownRight"
    )

    private data class Eye(
        val iris: Int,
        val cornerA: Int,
        val cornerB: Int
    )

    // Order: subject's left eye (landmarks 473/362/263, image-right),
    // subject's right eye (468/33/133, image-left).
    private val LEFT_EYE = Eye(iris = LEFT_IRIS, cornerA = 362, cornerB = 263)
    private val RIGHT_EYE = Eye(iris = RIGHT_IRIS, cornerA = 33, cornerB = 133)
    private val EYES = listOf(LEFT_EYE, RIGHT_EYE)

    private const val MIN_EYE_EXTENT = 1e-4f
    private const val MIN_AXIS_LEN2 = MIN_EYE_EXTENT * MIN_EYE_EXTENT
    const val DEFAULT_BLINK_THRESHOLD = 0.55f

    private data class EyeRatio(val t: Float, val v: Float)

    fun extract(
        landmarks: List<NormalizedPoint>,
        blendshapes: Map<String, Float>? = null,
        pose: HeadPose = HeadPose.NONE,
        face: FaceMetrics? = null,
        blinkThreshold: Float = DEFAULT_BLINK_THRESHOLD
    ): GazeSample? {
        if (landmarks.size <= LEFT_IRIS) return null

        val ratios = arrayOfNulls<EyeRatio>(2)
        for ((index, eye) in EYES.withIndex()) {
            val a = landmarks[eye.cornerA]
            val b = landmarks[eye.cornerB]
            val iris = landmarks[eye.iris]

            // Order the corners left-to-right in image space so the horizontal
            // ratio grows with image-x and the normal points image-down.
            val left = if (a.x <= b.x) a else b
            val right = if (a.x <= b.x) b else a
            val axisX = right.x - left.x
            val axisY = right.y - left.y
            val axisLen2 = axisX * axisX + axisY * axisY
            if (axisLen2 < MIN_AXIS_LEN2) continue

            val dx = iris.x - left.x
            val dy = iris.y - left.y
            val t = (dx * axisX + dy * axisY) / axisLen2
            // Prepared cross product: positive when the iris is below the corner
            // line (image y grows downward); normalised by |axis|^2 gives units
            // of eye width.
            val v = (axisX * dy - axisY * dx) / axisLen2
            if (t < -0.25f || t > 1.25f || v < -0.75f || v > 0.75f) continue
            ratios[index] = EyeRatio(t, v)
        }
        val valid = ratios.filterNotNull()
        if (valid.isEmpty()) return null
        // If one eye is degenerate, use the other eye's ratio for both slots.
        val leftRatio = ratios[0] ?: valid[0]
        val rightRatio = ratios[1] ?: valid[0]

        val eyesOpen = if (blendshapes == null) {
            true
        } else {
            val blinkL = blendshapes["eyeBlinkLeft"] ?: 0f
            val blinkR = blendshapes["eyeBlinkRight"] ?: 0f
            (blinkL + blinkR) / 2f < blinkThreshold
        }
        val eyeLook = if (blendshapes == null) {
            emptyList()
        } else {
            EYE_LOOK_KEYS.map { blendshapes[it] ?: 0f }
        }
        val metrics = face ?: faceMetrics(landmarks)
        return GazeSample(
            gx = (leftRatio.t + rightRatio.t) / 2f,
            gy = (leftRatio.v + rightRatio.v) / 2f,
            eyesOpen = eyesOpen,
            tLeft = leftRatio.t,
            vLeft = leftRatio.v,
            tRight = rightRatio.t,
            vRight = rightRatio.v,
            pose = pose,
            face = metrics,
            eyeLook = eyeLook
        )
    }

    /** Face bounding box centre and size in normalised image coordinates. */
    fun faceMetrics(landmarks: List<NormalizedPoint>): FaceMetrics {
        if (landmarks.isEmpty()) return FaceMetrics.NONE
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in landmarks) {
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        if (minX > maxX || minY > maxY) return FaceMetrics.NONE
        val w = maxX - minX
        val h = maxY - minY
        return FaceMetrics(
            centreX = (minX + maxX) / 2f,
            centreY = (minY + maxY) / 2f,
            scale = hypot(w, h)
        )
    }
}
