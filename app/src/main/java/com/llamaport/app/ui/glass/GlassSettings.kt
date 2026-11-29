package com.llamaport.app.ui.glass

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.math.abs
import kotlin.math.pow

/**
 * Temporary testing presets for Liquid Glass material clarity:
 * - [Frosted] matches Apple's readability-first Regular material.
 * - [Balanced] is the default middle ground.
 * - [Crystal] matches high-transparency Clear material with pronounced refraction.
 * - [Custom] is selected when fine-grained optical sliders are modified manually.
 */
enum class GlassPreset(val label: String, val clarity: Float) {
    Frosted("Матовое", 0.15f),
    Balanced("Баланс", 0.55f),
    Crystal("Хрусталь", 0.95f),
    Custom("Своё", 0.55f),
}

/**
 * Runtime Liquid Glass tuning parameters derived from QWEA0/Liquid-Glass-Android
 * (AGSL lens pipeline: blur, SDF bevel, inverse-power refraction, dispersion,
 * dual-lobe 30°/210° specular highlight and optional gravity-sensor light source).
 *
 * Kept separate from LLM [com.llamaport.app.Settings] and [com.llamaport.app.UiState]
 * so adjusting clarity or highlight never invalidates prompt caches or chat lists.
 */
@Immutable
data class GlassSettings(
    val enabled: Boolean = true,
    val preset: GlassPreset = GlassPreset.Balanced,
    val clarity: Float = GlassPreset.Balanced.clarity,
    val blurRadiusDp: Float = clarityToBlurDp(GlassPreset.Balanced.clarity),
    val refractionPx: Float = clarityToRefractionPx(GlassPreset.Balanced.clarity),
    val bevelDp: Float = 14f,
    val falloff: Float = 2.0f,
    val dispersion: Float = 0.08f,
    val tintAlpha: Float = clarityToTintAlpha(GlassPreset.Balanced.clarity),
    val specularStrength: Float = 1.0f,
    val rimGlowDp: Float = 6f,
    val adaptiveTint: Boolean = true,
    val sensorHighlight: Boolean = false,
) {
    companion object {
        val Default = GlassSettings()

        fun fromPreset(
            preset: GlassPreset,
            current: GlassSettings = Default,
        ): GlassSettings {
            if (preset == GlassPreset.Custom) {
                return current.copy(preset = GlassPreset.Custom)
            }
            val c = preset.clarity.coerceIn(0f, 1f)
            return current.copy(
                preset = preset,
                clarity = c,
                blurRadiusDp = clarityToBlurDp(c),
                refractionPx = clarityToRefractionPx(c),
                tintAlpha = clarityToTintAlpha(c),
                bevelDp = when (preset) {
                    GlassPreset.Frosted -> 12f
                    GlassPreset.Balanced -> 14f
                    GlassPreset.Crystal -> 18f
                    GlassPreset.Custom -> current.bevelDp
                },
                dispersion = when (preset) {
                    GlassPreset.Frosted -> 0.04f
                    GlassPreset.Balanced -> 0.08f
                    GlassPreset.Crystal -> 0.14f
                    GlassPreset.Custom -> current.dispersion
                },
            )
        }

        fun withClarity(
            clarity: Float,
            current: GlassSettings = Default,
        ): GlassSettings {
            val c = clarity.coerceIn(0f, 1f)
            val matchedPreset = listOf(GlassPreset.Frosted, GlassPreset.Balanced, GlassPreset.Crystal)
                .firstOrNull { abs(it.clarity - c) <= 0.025f }
                ?: GlassPreset.Custom
            return current.copy(
                preset = matchedPreset,
                clarity = c,
                blurRadiusDp = clarityToBlurDp(c),
                refractionPx = clarityToRefractionPx(c),
                tintAlpha = clarityToTintAlpha(c),
            )
        }

        /**
         * Maps clarity [0..1] to backdrop blur radius in dp:
         * 0.0 -> 18 dp (frosted), 0.55 -> ~6.1 dp (balanced), >=0.95 -> <=0.5 dp (crystal).
         */
        fun clarityToBlurDp(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (18f * (1f - c).pow(1.35f)).coerceIn(0f, 28f)
        }

        /**
         * Maps clarity [0..1] to glass body tint alpha:
         * 0.0 -> 0.44, 0.55 -> 0.22, 1.0 -> 0.04.
         */
        fun clarityToTintAlpha(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (0.04f + 0.40f * (1f - c)).coerceIn(0.02f, 0.65f)
        }

        /**
         * Maps clarity [0..1] to edge refraction displacement in px:
         * clearer glass lets more edge lens compression show through.
         */
        fun clarityToRefractionPx(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (24f + 64f * c).coerceIn(0f, 140f)
        }

        /**
         * Subtle Clear-mode dimming so light foreground remains legible over bright content
         * when blur is near zero.
         */
        fun clarityToDimAmount(clarity: Float, isDark: Boolean): Float {
            val c = clarity.coerceIn(0f, 1f)
            if (c <= 0.55f) return 0f
            val t = ((c - 0.55f) / 0.45f).coerceIn(0f, 1f)
            return if (isDark) 0.12f * t else 0.03f * t
        }
    }
}

val LocalGlassSettings = staticCompositionLocalOf { GlassSettings.Default }

internal object GlassSettingsCodec {
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PRESET = "preset"
    private const val KEY_CLARITY = "clarity"
    private const val KEY_BLUR_DP = "blur_dp"
    private const val KEY_REFRACT_PX = "refract_px"
    private const val KEY_BEVEL_DP = "bevel_dp"
    private const val KEY_FALLOFF = "falloff"
    private const val KEY_DISPERSION = "dispersion"
    private const val KEY_TINT_ALPHA = "tint_alpha"
    private const val KEY_SPECULAR = "specular"
    private const val KEY_RIM_GLOW_DP = "rim_glow_dp"
    private const val KEY_ADAPTIVE_TINT = "adaptive_tint"
    private const val KEY_SENSOR_HIGHLIGHT = "sensor_highlight"

    fun read(prefs: SharedPreferences): GlassSettings {
        val d = GlassSettings.Default
        val presetName = prefs.getString(KEY_PRESET, d.preset.name) ?: d.preset.name
        val preset = GlassPreset.entries.firstOrNull { it.name == presetName } ?: d.preset
        val clarity = prefs.getFloat(KEY_CLARITY, d.clarity).coerceIn(0f, 1f)
        return GlassSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, d.enabled),
            preset = preset,
            clarity = clarity,
            blurRadiusDp = prefs.getFloat(KEY_BLUR_DP, d.blurRadiusDp).coerceIn(0f, 28f),
            refractionPx = prefs.getFloat(KEY_REFRACT_PX, d.refractionPx).coerceIn(0f, 140f),
            bevelDp = prefs.getFloat(KEY_BEVEL_DP, d.bevelDp).coerceIn(4f, 48f),
            falloff = prefs.getFloat(KEY_FALLOFF, d.falloff).coerceIn(0f, 4f),
            dispersion = prefs.getFloat(KEY_DISPERSION, d.dispersion).coerceIn(0f, 0.35f),
            tintAlpha = prefs.getFloat(KEY_TINT_ALPHA, d.tintAlpha).coerceIn(0.02f, 0.65f),
            specularStrength = prefs.getFloat(KEY_SPECULAR, d.specularStrength).coerceIn(0f, 2f),
            rimGlowDp = prefs.getFloat(KEY_RIM_GLOW_DP, d.rimGlowDp).coerceIn(0f, 14f),
            adaptiveTint = prefs.getBoolean(KEY_ADAPTIVE_TINT, d.adaptiveTint),
            sensorHighlight = prefs.getBoolean(KEY_SENSOR_HIGHLIGHT, d.sensorHighlight),
        )
    }

    fun write(prefs: SharedPreferences, settings: GlassSettings) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putString(KEY_PRESET, settings.preset.name)
            .putFloat(KEY_CLARITY, settings.clarity)
            .putFloat(KEY_BLUR_DP, settings.blurRadiusDp)
            .putFloat(KEY_REFRACT_PX, settings.refractionPx)
            .putFloat(KEY_BEVEL_DP, settings.bevelDp)
            .putFloat(KEY_FALLOFF, settings.falloff)
            .putFloat(KEY_DISPERSION, settings.dispersion)
            .putFloat(KEY_TINT_ALPHA, settings.tintAlpha)
            .putFloat(KEY_SPECULAR, settings.specularStrength)
            .putFloat(KEY_RIM_GLOW_DP, settings.rimGlowDp)
            .putBoolean(KEY_ADAPTIVE_TINT, settings.adaptiveTint)
            .putBoolean(KEY_SENSOR_HIGHLIGHT, settings.sensorHighlight)
            .apply()
    }
}

class GlassSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "llamaport_glass_prefs",
        Context.MODE_PRIVATE,
    )

    fun load(): GlassSettings = GlassSettingsCodec.read(prefs)

    fun save(settings: GlassSettings) {
        GlassSettingsCodec.write(prefs, settings)
    }
}
