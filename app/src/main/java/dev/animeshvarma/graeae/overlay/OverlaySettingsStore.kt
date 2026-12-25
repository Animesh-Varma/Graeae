package dev.animeshvarma.graeae.overlay

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Single in-process source of truth for [OverlaySettings]. Loads with
 * normalize()/per-field fallbacks, writes SharedPreferences (`graeae_overlay`)
 * and updates a StateFlow that both the Activity and overlay service observe.
 */
object OverlaySettingsStore {
    private const val PREFS = "graeae_overlay"
    private const val KEY_SCHEMA = "schemaVersion"
    private const val SCHEMA = 1

    private var prefs: SharedPreferences? = null
    private val _settings = MutableStateFlow(OverlaySettings.DEFAULTS.normalize())
    val settings: StateFlow<OverlaySettings> = _settings.asStateFlow()

    @Synchronized
    fun ensureInit(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _settings.value = read(p).normalize()
        if (!p.contains(KEY_SCHEMA)) {
            p.edit().putInt(KEY_SCHEMA, SCHEMA).apply()
        }
    }

    fun update(context: Context, transform: (OverlaySettings) -> OverlaySettings) {
        ensureInit(context)
        val next = transform(_settings.value).normalize()
        _settings.value = next
        write(prefs, next)
    }

    fun set(context: Context, settings: OverlaySettings) {
        ensureInit(context)
        val next = settings.normalize()
        _settings.value = next
        write(prefs, next)
    }

    fun current(): OverlaySettings = _settings.value

    private fun read(p: SharedPreferences): OverlaySettings {
        val d = OverlaySettings.DEFAULTS
        val modeName = p.getString("mode", d.mode.name)
        val fallbackName = p.getString("blurFallback", d.blurFallback.name)
        val passThroughBackdropName = p.getString("passThroughBackdrop", d.passThroughBackdrop.name)
        return OverlaySettings(
            mode = OverlayMode.entries.firstOrNull { it.name == modeName } ?: d.mode,
            enabled = p.getBoolean("enabled", d.enabled),
            spotRadiusFraction = p.getFloat("spotRadiusFraction", d.spotRadiusFraction),
            featherFraction = p.getFloat("featherFraction", d.featherFraction),
            outsideDim = p.getFloat("outsideDim", d.outsideDim),
            scrimColor = p.getInt("scrimColor", d.scrimColor),
            blurRadiusDp = p.getInt("blurRadiusDp", d.blurRadiusDp),
            blurFallback = BlurFallback.entries.firstOrNull { it.name == fallbackName } ?: d.blurFallback,
            showPointer = p.getBoolean("showPointer", d.showPointer),
            pointerRadiusDp = p.getInt("pointerRadiusDp", d.pointerRadiusDp),
            pointerColor = p.getInt("pointerColor", d.pointerColor),
            showCrosshair = p.getBoolean("showCrosshair", d.showCrosshair),
            offsetXDp = p.getFloat("offsetX", d.offsetXDp),
            offsetYDp = p.getFloat("offsetY", d.offsetYDp),
            smoothing = p.getFloat("smoothing", d.smoothing),
            predictionEnabled = p.getBoolean("predictionEnabled", d.predictionEnabled),
            touchPassThrough = p.getBoolean("touchPassThrough", d.touchPassThrough),
            passThroughDim = p.getFloat("passThroughDim", d.passThroughDim),
            passThroughBackdrop = PassThroughBackdrop.entries.firstOrNull { it.name == passThroughBackdropName }
                ?: d.passThroughBackdrop,
            keepScreenOn = p.getBoolean("keepScreenOn", d.keepScreenOn),
            showHandle = p.getBoolean("showHandle", d.showHandle)
        ).normalize()
    }

    private fun write(p: SharedPreferences?, s: OverlaySettings) {
        val p = p ?: return
        p.edit()
            .putInt(KEY_SCHEMA, SCHEMA)
            .putString("mode", s.mode.name)
            .putBoolean("enabled", s.enabled)
            .putFloat("spotRadiusFraction", s.spotRadiusFraction)
            .putFloat("featherFraction", s.featherFraction)
            .putFloat("outsideDim", s.outsideDim)
            .putInt("scrimColor", s.scrimColor)
            .putInt("blurRadiusDp", s.blurRadiusDp)
            .putString("blurFallback", s.blurFallback.name)
            .putBoolean("showPointer", s.showPointer)
            .putInt("pointerRadiusDp", s.pointerRadiusDp)
            .putInt("pointerColor", s.pointerColor)
            .putBoolean("showCrosshair", s.showCrosshair)
            .putFloat("offsetX", s.offsetXDp)
            .putFloat("offsetY", s.offsetYDp)
            .putFloat("smoothing", s.smoothing)
            .putBoolean("predictionEnabled", s.predictionEnabled)
            .putBoolean("touchPassThrough", s.touchPassThrough)
            .putFloat("passThroughDim", s.passThroughDim)
            .putString("passThroughBackdrop", s.passThroughBackdrop.name)
            .putBoolean("keepScreenOn", s.keepScreenOn)
            .putBoolean("showHandle", s.showHandle)
            .apply()
    }
}
