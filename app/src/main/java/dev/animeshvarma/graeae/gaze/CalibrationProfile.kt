package dev.animeshvarma.graeae.gaze

import android.content.Context
import dev.animeshvarma.graeae.model.TrackingModel
import java.util.Locale
import kotlin.math.abs

/** Serializable fitted ridge map (no images, identifiers or biometric data). */
data class FittedCalibrationData(
    val activeIndices: List<Int>,
    val mean: List<Double>,
    val std: List<Double>,
    val weightsX: List<Double>,
    val weightsY: List<Double>,
    val interceptX: Double,
    val interceptY: Double,
    val trainingResidualPx: Double,
    val looResidualPx: Double,
    val maxResidualPx: Double,
    val centreResidualPx: Double,
    val innerResidualPx: Double,
    val edgeResidualPx: Double,
    val lambda: Double,
    val activeFeatureCount: Int,
    val diagnostics: String
) {
    fun isValid(): Boolean {
        val p = activeIndices.size
        if (p < 2 || mean.size != p || std.size != p || weightsX.size != p || weightsY.size != p) {
            return false
        }
        if (activeFeatureCount != p) return false
        if (activeIndices.any { it < 0 || it >= GazeCalibrator.FEATURE_COUNT }) return false
        if (activeIndices.distinct().size != p) return false
        if (mean.any { !it.isFinite() } || std.any { !it.isFinite() || it <= 0.0 }) return false
        if (weightsX.any { !it.isFinite() } || weightsY.any { !it.isFinite() }) return false
        val scalars = listOf(
            interceptX, interceptY, trainingResidualPx, looResidualPx, maxResidualPx,
            centreResidualPx, innerResidualPx, edgeResidualPx, lambda
        )
        if (scalars.any { !it.isFinite() }) return false
        if (trainingResidualPx < 0.0 || looResidualPx < 0.0 || maxResidualPx < 0.0 ||
            centreResidualPx < 0.0 || innerResidualPx < 0.0 || edgeResidualPx < 0.0 || lambda < 0.0
        ) {
            return false
        }
        return diagnostics.length <= MAX_DIAGNOSTICS
    }

    fun toCalibration(): GazeCalibration? {
        if (!isValid()) return null
        return GazeCalibration(
            activeIndices = activeIndices.toIntArray(),
            mean = mean.toDoubleArray(),
            std = std.toDoubleArray(),
            weightsX = weightsX.toDoubleArray(),
            weightsY = weightsY.toDoubleArray(),
            interceptX = interceptX,
            interceptY = interceptY,
            trainingResidualPx = trainingResidualPx,
            looResidualPx = looResidualPx,
            maxResidualPx = maxResidualPx,
            centreResidualPx = centreResidualPx,
            innerResidualPx = innerResidualPx,
            edgeResidualPx = edgeResidualPx,
            lambda = lambda,
            activeFeatureCount = activeFeatureCount,
            diagnostics = diagnostics
        )
    }

    companion object {
        const val MAX_DIAGNOSTICS = 1024
    }
}

/** One stored calibration/tap-anchor sample (eye features only; no image). */
data class StoredCalibrationPoint(
    val sample: GazeSample,
    val screenX: Float,
    val screenY: Float,
    val weight: Float,
    val zone: CalibrationZone
) {
    fun isValid(): Boolean {
        if (!sample.isFinite()) return false
        if (sample.eyeLook.size > GazeSample.LOOK_COUNT) return false
        if (!screenX.isFinite() || !screenY.isFinite()) return false
        if (!weight.isFinite() || weight <= 0f) return false
        return true
    }

    fun toCalibrationPoint(): CalibrationPoint =
        CalibrationPoint(sample, screenX, screenY, weight, zone)

    companion object {
        fun from(point: CalibrationPoint) = StoredCalibrationPoint(
            sample = point.sample,
            screenX = point.screenX,
            screenY = point.screenY,
            weight = point.weight,
            zone = point.zone
        )
    }
}

/** Pure, engine-free snapshot restored into a [GazeSession]. */
data class CalibrationSnapshot(
    val calibration: FittedCalibrationData,
    val basePoints: List<StoredCalibrationPoint>,
    val anchors: List<StoredCalibrationPoint>
) {
    fun isValid(): Boolean {
        if (!calibration.isValid()) return false
        if (basePoints.size < GazeCalibrator.MIN_POINTS_FAST) return false
        if (basePoints.size > MAX_BASE_POINTS) return false
        if (anchors.size > GazeSession.MAX_ANCHORS) return false
        if (basePoints.any { !it.isValid() } || anchors.any { !it.isValid() }) return false
        if (basePoints.any { !it.screenX.isFinite() || !it.screenY.isFinite() }) return false
        return true
    }

    companion object {
        const val MAX_BASE_POINTS = 64
    }
}

/**
 * Local per-device calibration profile. It stores only compact eye/pose
 * features, the fitted ridge parameters, screen geometry and the selected
 * model/preset; no images, contacts, accounts or device identifiers.
 */
data class CalibrationProfile(
    val trackingModel: TrackingModel,
    val calibrationPreset: CalibrationPreset,
    val widthPx: Float,
    val heightPx: Float,
    val edgeInsetX: Float,
    val edgeInsetY: Float,
    val cornerOffsetPx: Float,
    val snapshot: CalibrationSnapshot,
    val version: Int = VERSION
) {
    fun geometry(): CalibrationGeometry =
        CalibrationGeometry(widthPx, heightPx, edgeInsetX, edgeInsetY, cornerOffsetPx)

    fun isValid(): Boolean {
        if (version != VERSION) return false
        val scalars = listOf(widthPx, heightPx, edgeInsetX, edgeInsetY, cornerOffsetPx)
        if (scalars.any { !it.isFinite() }) return false
        if (widthPx <= 0f || heightPx <= 0f) return false
        if (edgeInsetX < 0f || edgeInsetY < 0f || cornerOffsetPx < 0f) return false
        return snapshot.isValid()
    }

    fun matchesGeometry(geometry: CalibrationGeometry, tolerancePx: Float = GEOMETRY_TOLERANCE_PX): Boolean =
        abs(widthPx - geometry.widthPx) <= tolerancePx &&
            abs(heightPx - geometry.heightPx) <= tolerancePx &&
            abs(edgeInsetX - geometry.insetX) <= tolerancePx &&
            abs(edgeInsetY - geometry.insetY) <= tolerancePx &&
            abs(cornerOffsetPx - geometry.cornerOffsetPx) <= tolerancePx

    fun matches(
        trackingModel: TrackingModel,
        calibrationPreset: CalibrationPreset,
        geometry: CalibrationGeometry
    ): Boolean = this.trackingModel == trackingModel &&
        this.calibrationPreset == calibrationPreset &&
        matchesGeometry(geometry)

    companion object {
        const val VERSION = 1
        const val GEOMETRY_TOLERANCE_PX = 1.0f
        const val PREFS_NAME = "graeae_prefs"
        const val KEY = "calibration_profile_v1"
    }
}

/** SharedPreferences-backed store in `graeae_prefs` with corruption self-healing. */
object CalibrationProfileStore {
    fun load(context: Context): CalibrationProfile? {
        val prefs = context.getSharedPreferences(CalibrationProfile.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(CalibrationProfile.KEY, null) ?: return null
        val decoded = CalibrationProfileJson.decode(raw)
        if (decoded == null || !decoded.isValid()) {
            prefs.edit().remove(CalibrationProfile.KEY).apply()
            return null
        }
        return decoded
    }

    fun listStatus(context: Context): Boolean = load(context) != null

    fun save(context: Context, profile: CalibrationProfile): Boolean {
        if (!profile.isValid()) {
            clear(context)
            return false
        }
        val json = runCatching { CalibrationProfileJson.encode(profile) }.getOrNull() ?: return false
        context.getSharedPreferences(CalibrationProfile.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(CalibrationProfile.KEY, json)
            .apply()
        return true
    }

    fun clear(context: Context) {
        context.getSharedPreferences(CalibrationProfile.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(CalibrationProfile.KEY)
            .apply()
    }
}

/** Tiny hand-rolled JSON codec (no extra dependency; deterministic and offline). */
object CalibrationProfileJson {
    fun encode(profile: CalibrationProfile): String {
        require(profile.isValid()) { "invalid profile" }
        val sb = StringBuilder(2048)
        sb.append('{')
        sb.append("\"version\":").append(profile.version).append(',')
        sb.append("\"trackingModel\":").append(quote(profile.trackingModel.name)).append(',')
        sb.append("\"calibrationPreset\":").append(quote(profile.calibrationPreset.name)).append(',')
        sb.append("\"geometry\":{")
        sb.append("\"widthPx\":").append(num(profile.widthPx.toDouble())).append(',')
        sb.append("\"heightPx\":").append(num(profile.heightPx.toDouble())).append(',')
        sb.append("\"edgeInsetX\":").append(num(profile.edgeInsetX.toDouble())).append(',')
        sb.append("\"edgeInsetY\":").append(num(profile.edgeInsetY.toDouble())).append(',')
        sb.append("\"cornerOffsetPx\":").append(num(profile.cornerOffsetPx.toDouble()))
        sb.append("},")
        val c = profile.snapshot.calibration
        sb.append("\"calibration\":{")
        sb.append("\"activeIndices\":")
        appendIntList(sb, c.activeIndices)
        sb.append(",\"mean\":")
        appendDoubleList(sb, c.mean)
        sb.append(",\"std\":")
        appendDoubleList(sb, c.std)
        sb.append(",\"weightsX\":")
        appendDoubleList(sb, c.weightsX)
        sb.append(",\"weightsY\":")
        appendDoubleList(sb, c.weightsY)
        sb.append(",\"interceptX\":").append(num(c.interceptX))
        sb.append(",\"interceptY\":").append(num(c.interceptY))
        sb.append(",\"trainingResidualPx\":").append(num(c.trainingResidualPx))
        sb.append(",\"looResidualPx\":").append(num(c.looResidualPx))
        sb.append(",\"maxResidualPx\":").append(num(c.maxResidualPx))
        sb.append(",\"centreResidualPx\":").append(num(c.centreResidualPx))
        sb.append(",\"innerResidualPx\":").append(num(c.innerResidualPx))
        sb.append(",\"edgeResidualPx\":").append(num(c.edgeResidualPx))
        sb.append(",\"lambda\":").append(num(c.lambda))
        sb.append(",\"activeFeatureCount\":").append(c.activeFeatureCount)
        sb.append(",\"diagnostics\":").append(quote(c.diagnostics))
        sb.append("},")
        sb.append("\"basePoints\":")
        appendPoints(sb, profile.snapshot.basePoints)
        sb.append(",\"anchors\":")
        appendPoints(sb, profile.snapshot.anchors)
        sb.append('}')
        return sb.toString()
    }

    fun decode(raw: String): CalibrationProfile? = runCatching {
        val root = JsonParser(raw).parseObject()
        val version = root.int("version")
        if (version != CalibrationProfile.VERSION) return null
        val modelName = root.string("trackingModel")
        val presetName = root.string("calibrationPreset")
        val model = TrackingModel.entries.firstOrNull { it.name == modelName } ?: return null
        val preset = CalibrationPreset.entries.firstOrNull { it.name == presetName } ?: return null
        val geo = root.obj("geometry")
        val cal = root.obj("calibration")
        val activeIndices = cal.intList("activeIndices")
        val fitted = FittedCalibrationData(
            activeIndices = activeIndices,
            mean = cal.doubleList("mean"),
            std = cal.doubleList("std"),
            weightsX = cal.doubleList("weightsX"),
            weightsY = cal.doubleList("weightsY"),
            interceptX = cal.double("interceptX"),
            interceptY = cal.double("interceptY"),
            trainingResidualPx = cal.double("trainingResidualPx"),
            looResidualPx = cal.double("looResidualPx"),
            maxResidualPx = cal.double("maxResidualPx"),
            centreResidualPx = cal.double("centreResidualPx"),
            innerResidualPx = cal.double("innerResidualPx"),
            edgeResidualPx = cal.double("edgeResidualPx"),
            lambda = cal.double("lambda"),
            activeFeatureCount = cal.int("activeFeatureCount"),
            diagnostics = cal.string("diagnostics")
        )
        val profile = CalibrationProfile(
            trackingModel = model,
            calibrationPreset = preset,
            widthPx = geo.double("widthPx").toFloat(),
            heightPx = geo.double("heightPx").toFloat(),
            edgeInsetX = geo.double("edgeInsetX").toFloat(),
            edgeInsetY = geo.double("edgeInsetY").toFloat(),
            cornerOffsetPx = geo.double("cornerOffsetPx").toFloat(),
            snapshot = CalibrationSnapshot(
                calibration = fitted,
                basePoints = parsePoints(root.array("basePoints")),
                anchors = parsePoints(root.array("anchors"))
            ),
            version = version
        )
        if (!profile.isValid()) null else profile
    }.getOrNull()

    private fun appendPoints(sb: StringBuilder, points: List<StoredCalibrationPoint>) {
        sb.append('[')
        points.forEachIndexed { index, p ->
            if (index > 0) sb.append(',')
            val s = p.sample
            sb.append("{\"screenX\":").append(num(p.screenX.toDouble()))
            sb.append(",\"screenY\":").append(num(p.screenY.toDouble()))
            sb.append(",\"weight\":").append(num(p.weight.toDouble()))
            sb.append(",\"zone\":").append(quote(p.zone.name))
            sb.append(",\"sample\":{")
            sb.append("\"gx\":").append(num(s.gx.toDouble()))
            sb.append(",\"gy\":").append(num(s.gy.toDouble()))
            sb.append(",\"eyesOpen\":").append(s.eyesOpen)
            sb.append(",\"tLeft\":").append(num(s.tLeft.toDouble()))
            sb.append(",\"vLeft\":").append(num(s.vLeft.toDouble()))
            sb.append(",\"tRight\":").append(num(s.tRight.toDouble()))
            sb.append(",\"vRight\":").append(num(s.vRight.toDouble()))
            sb.append(",\"yaw\":").append(num(s.pose.yawDeg.toDouble()))
            sb.append(",\"pitch\":").append(num(s.pose.pitchDeg.toDouble()))
            sb.append(",\"roll\":").append(num(s.pose.rollDeg.toDouble()))
            sb.append(",\"tx\":").append(num(s.pose.tx.toDouble()))
            sb.append(",\"ty\":").append(num(s.pose.ty.toDouble()))
            sb.append(",\"tz\":").append(num(s.pose.tz.toDouble()))
            sb.append(",\"faceX\":").append(num(s.face.centreX.toDouble()))
            sb.append(",\"faceY\":").append(num(s.face.centreY.toDouble()))
            sb.append(",\"faceScale\":").append(num(s.face.scale.toDouble()))
            sb.append(",\"eyeLook\":")
            appendDoubleList(sb, s.eyeLook.map { it.toDouble() })
            sb.append("}}")
        }
        sb.append(']')
    }

    private fun parsePoints(array: List<Any?>): List<StoredCalibrationPoint> {
        if (array.size > CalibrationSnapshot.MAX_BASE_POINTS + GazeSession.MAX_ANCHORS) {
            throw IllegalArgumentException("too many points")
        }
        return array.map { item ->
            val o = asObject(item)
            val s = o.obj("sample")
            val look = s.doubleList("eyeLook")
            if (look.size > GazeSample.LOOK_COUNT) throw IllegalArgumentException("eyeLook")
            StoredCalibrationPoint(
                sample = GazeSample(
                    gx = s.double("gx").toFloat(),
                    gy = s.double("gy").toFloat(),
                    eyesOpen = s.bool("eyesOpen"),
                    tLeft = s.double("tLeft").toFloat(),
                    vLeft = s.double("vLeft").toFloat(),
                    tRight = s.double("tRight").toFloat(),
                    vRight = s.double("vRight").toFloat(),
                    pose = HeadPose(
                        yawDeg = s.double("yaw").toFloat(),
                        pitchDeg = s.double("pitch").toFloat(),
                        rollDeg = s.double("roll").toFloat(),
                        tx = s.double("tx").toFloat(),
                        ty = s.double("ty").toFloat(),
                        tz = s.double("tz").toFloat()
                    ),
                    face = FaceMetrics(
                        centreX = s.double("faceX").toFloat(),
                        centreY = s.double("faceY").toFloat(),
                        scale = s.double("faceScale").toFloat()
                    ),
                    eyeLook = look.map { it.toFloat() }
                ),
                screenX = o.double("screenX").toFloat(),
                screenY = o.double("screenY").toFloat(),
                weight = o.double("weight").toFloat(),
                zone = CalibrationZone.entries.firstOrNull { it.name == o.string("zone") }
                    ?: throw IllegalArgumentException("zone")
            )
        }
    }

    private fun appendIntList(sb: StringBuilder, values: List<Int>) {
        sb.append('[')
        values.forEachIndexed { i, v -> if (i > 0) sb.append(','); sb.append(v) }
        sb.append(']')
    }

    private fun appendDoubleList(sb: StringBuilder, values: List<Double>) {
        sb.append('[')
        values.forEachIndexed { i, v -> if (i > 0) sb.append(','); sb.append(num(v)) }
        sb.append(']')
    }

    private fun num(v: Double): String {
        require(v.isFinite()) { "non-finite number" }
        return v.toString()
    }

    private fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch < ' ') sb.append(String.format(Locale.US, "\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun asObject(v: Any?): Map<String, Any?> =
        v as? Map<String, Any?> ?: throw IllegalArgumentException("expected object")

    private fun Map<String, Any?>.require(key: String): Any? =
        if (containsKey(key)) this[key] else throw IllegalArgumentException("missing $key")

    private fun Map<String, Any?>.obj(key: String): Map<String, Any?> = asObject(require(key))

    private fun Map<String, Any?>.array(key: String): List<Any?> =
        require(key) as? List<Any?> ?: throw IllegalArgumentException("expected array $key")

    private fun Map<String, Any?>.string(key: String): String =
        require(key) as? String ?: throw IllegalArgumentException("expected string $key")

    private fun Map<String, Any?>.bool(key: String): Boolean =
        require(key) as? Boolean ?: throw IllegalArgumentException("expected boolean $key")

    private fun Map<String, Any?>.double(key: String): Double {
        val n = require(key) as? Double ?: throw IllegalArgumentException("expected number $key")
        if (!n.isFinite()) throw IllegalArgumentException("non-finite $key")
        return n
    }

    private fun Map<String, Any?>.int(key: String): Int {
        val n = double(key)
        if (n != Math.floor(n) || n < Int.MIN_VALUE || n > Int.MAX_VALUE) {
            throw IllegalArgumentException("expected int $key")
        }
        return n.toInt()
    }

    private fun Map<String, Any?>.doubleList(key: String): List<Double> =
        array(key).map {
            val n = it as? Double ?: throw IllegalArgumentException("expected number")
            if (!n.isFinite()) throw IllegalArgumentException("non-finite")
            n
        }

    private fun Map<String, Any?>.intList(key: String): List<Int> =
        array(key).map {
            val n = it as? Double ?: throw IllegalArgumentException("expected int")
            if (!n.isFinite() || n != Math.floor(n) ||
                n < Int.MIN_VALUE || n > Int.MAX_VALUE
            ) {
                throw IllegalArgumentException("expected int")
            }
            n.toInt()
        }

    private class JsonParser(private val text: String) {
        private var i = 0

        fun parseObject(): Map<String, Any?> {
            skipWs()
            val v = parseValue()
            skipWs()
            if (i != text.length) throw IllegalArgumentException("trailing data")
            return asObject(v)
        }

        private fun parseValue(): Any? {
            skipWs()
            if (i >= text.length) throw IllegalArgumentException("unexpected end")
            return when (val ch = text[i]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("bad char $ch at $i")
            }
        }

        private fun parseObj(): Map<String, Any?> {
            i++ // {
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (peek('}')) { i++; return map }
            while (true) {
                skipWs()
                if (!peek('"')) throw IllegalArgumentException("expected key")
                val key = parseString()
                skipWs()
                expect(':')
                val value = parseValue()
                if (map.containsKey(key)) throw IllegalArgumentException("duplicate key $key")
                map[key] = value
                skipWs()
                if (peek(',')) { i++; continue }
                expect('}')
                return map
            }
        }

        private fun parseArr(): List<Any?> {
            i++ // [
            val list = ArrayList<Any?>()
            skipWs()
            if (peek(']')) { i++; return list }
            while (true) {
                list += parseValue()
                skipWs()
                if (peek(',')) { i++; continue }
                expect(']')
                return list
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                if (i >= text.length) throw IllegalArgumentException("unterminated string")
                val ch = text[i++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= text.length) throw IllegalArgumentException("bad escape")
                        when (val esc = text[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > text.length) throw IllegalArgumentException("bad unicode")
                                val hex = text.substring(i, i + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException("bad unicode")
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("bad escape $esc")
                        }
                    }
                    else -> {
                        if (ch < ' ') throw IllegalArgumentException("control char")
                        sb.append(ch)
                    }
                }
            }
        }

        private fun parseNumber(): Double {
            val start = i
            if (peek('-')) i++
            var digits = 0
            while (i < text.length && text[i].isDigit()) { i++; digits++ }
            if (digits == 0) throw IllegalArgumentException("bad number")
            if (peek('.')) {
                i++
                var frac = 0
                while (i < text.length && text[i].isDigit()) { i++; frac++ }
                if (frac == 0) throw IllegalArgumentException("bad fraction")
            }
            if (i < text.length && (text[i] == 'e' || text[i] == 'E')) {
                i++
                if (i < text.length && (text[i] == '+' || text[i] == '-')) i++
                var exp = 0
                while (i < text.length && text[i].isDigit()) { i++; exp++ }
                if (exp == 0) throw IllegalArgumentException("bad exponent")
            }
            val n = text.substring(start, i).toDoubleOrNull()
                ?: throw IllegalArgumentException("bad number")
            if (!n.isFinite()) throw IllegalArgumentException("non-finite")
            return n
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (!text.startsWith(literal, i)) throw IllegalArgumentException("bad literal")
            i += literal.length
            return value
        }

        private fun skipWs() {
            while (i < text.length && text[i].isWhitespace()) i++
        }

        private fun peek(ch: Char): Boolean = i < text.length && text[i] == ch

        private fun expect(ch: Char) {
            if (!peek(ch)) throw IllegalArgumentException("expected $ch at $i")
            i++
        }
    }
}

private fun GazeSample.isFinite(): Boolean {
    val values = listOf(
        gx, gy, tLeft, vLeft, tRight, vRight,
        pose.yawDeg, pose.pitchDeg, pose.rollDeg, pose.tx, pose.ty, pose.tz,
        face.centreX, face.centreY, face.scale
    )
    if (values.any { !it.isFinite() }) return false
    return eyeLook.all { it.isFinite() }
}
