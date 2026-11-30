package com.llamaport.app.ui.glass

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.math.abs
import kotlin.math.pow

/**
 * Testing presets for Kyant0-style Liquid Glass clarity:
 * - [Frosted] gives stronger blur and body tint for maximum legibility.
 * - [Balanced] gives the signature iOS 26 / Kyant0 liquid meniscus with light diffusion.
 * - [Crystal] is water-clear (`blur = 0 dp`) with pronounced convex lens refraction & dispersion.
 * - [Custom] is selected when fine optical sliders are adjusted manually.
 */
enum class GlassPreset(val label: String, val clarity: Float) {
    Frosted("Матовое", 0.20f),
    Balanced("Баланс", 0.65f),
    Crystal("Хрусталь", 0.95f),
    Custom("Своё", 0.65f),
}

/**
 * Liquid Glass optical parameters based on Kyant0/AndroidLiquidGlass (`backdrop`)
 * and tuned via the in-app testing panel.
 */
@Immutable
data class GlassSettings(
    val enabled: Boolean = true,
    val preset: GlassPreset = GlassPreset.Balanced,
    val clarity: Float = GlassPreset.Balanced.clarity,
    val blurRadiusDp: Float = clarityToBlurDp(GlassPreset.Balanced.clarity),
    val refractionHeightDp: Float = clarityToRefractionHeightDp(GlassPreset.Balanced.clarity),
    val refractionAmountDp: Float = clarityToRefractionAmountDp(GlassPreset.Balanced.clarity),
    val depthEffect: Float = clarityToDepthEffect(GlassPreset.Balanced.clarity),
    val dispersion: Float = clarityToDispersion(GlassPreset.Balanced.clarity),
    val tintAlpha: Float = clarityToTintAlpha(GlassPreset.Balanced.clarity),
    val specularStrength: Float = 1.0f,
    val highlightFalloff: Float = 1.0f,
    val interactiveHighlight: Boolean = true,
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
                refractionHeightDp = clarityToRefractionHeightDp(c),
                refractionAmountDp = clarityToRefractionAmountDp(c),
                depthEffect = clarityToDepthEffect(c),
                dispersion = clarityToDispersion(c),
                tintAlpha = clarityToTintAlpha(c),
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
                refractionHeightDp = clarityToRefractionHeightDp(c),
                refractionAmountDp = clarityToRefractionAmountDp(c),
                depthEffect = clarityToDepthEffect(c),
                dispersion = clarityToDispersion(c),
                tintAlpha = clarityToTintAlpha(c),
            )
        }

        /** Maps clarity [0..1] to subtle blur: 0 -> 14dp, 0.20 -> 9.8dp, 0.65 -> 2.6dp, >=0.92 -> 0dp. */
        fun clarityToBlurDp(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            if (c >= 0.92f) return 0f
            return (14f * (1f - c).pow(1.6f)).coerceIn(0f, 18f)
        }

        /** Maps clarity [0..1] to meniscus bevel width in dp. */
        fun clarityToRefractionHeightDp(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (8f + 7f * c).coerceIn(4f, 28f)
        }

        /** Maps clarity [0..1] to inward refraction displacement in dp. */
        fun clarityToRefractionAmountDp(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (14f + 16f * c).coerceIn(0f, 40f)
        }

        /** Maps clarity [0..1] to radial 3D lens curvature. */
        fun clarityToDepthEffect(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (0.15f + 0.25f * c).coerceIn(0f, 1f)
        }

        /** Maps clarity [0..1] to chromatic dispersion strength. */
        fun clarityToDispersion(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return if (c <= 0.40f) 0f else ((c - 0.40f) / 0.60f * 0.85f).coerceIn(0f, 1f)
        }

        /** Maps clarity [0..1] to glass surface tint alpha. */
        fun clarityToTintAlpha(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (0.03f + 0.36f * (1f - c).pow(1.2f)).coerceIn(0.02f, 0.55f)
        }
    }
}

val LocalGlassSettings = staticCompositionLocalOf { GlassSettings.Default }

class GlassSettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "llamaport_glass_prefs_v2",
        Context.MODE_PRIVATE,
    )

    fun load(): GlassSettings {
        val d = GlassSettings.Default
        val presetName = prefs.getString("preset", d.preset.name) ?: d.preset.name
        val preset = GlassPreset.entries.firstOrNull { it.name == presetName } ?: d.preset
        val clarity = prefs.getFloat("clarity", d.clarity).coerceIn(0f, 1f)
        return GlassSettings(
            enabled = prefs.getBoolean("enabled", d.enabled),
            preset = preset,
            clarity = clarity,
            blurRadiusDp = prefs.getFloat("blur_dp", d.blurRadiusDp).coerceIn(0f, 18f),
            refractionHeightDp = prefs.getFloat("refract_h_dp", d.refractionHeightDp).coerceIn(2f, 28f),
            refractionAmountDp = prefs.getFloat("refract_a_dp", d.refractionAmountDp).coerceIn(0f, 40f),
            depthEffect = prefs.getFloat("depth_effect", d.depthEffect).coerceIn(0f, 1f),
            dispersion = prefs.getFloat("dispersion", d.dispersion).coerceIn(0f, 1f),
            tintAlpha = prefs.getFloat("tint_alpha", d.tintAlpha).coerceIn(0.02f, 0.55f),
            specularStrength = prefs.getFloat("specular", d.specularStrength).coerceIn(0f, 2f),
            highlightFalloff = prefs.getFloat("highlight_falloff", d.highlightFalloff).coerceIn(0.3f, 3f),
            interactiveHighlight = prefs.getBoolean("interactive_hl", d.interactiveHighlight),
            sensorHighlight = prefs.getBoolean("sensor_hl", d.sensorHighlight),
        )
    }

    fun save(settings: GlassSettings) {
        prefs.edit()
            .putBoolean("enabled", settings.enabled)
            .putString("preset", settings.preset.name)
            .putFloat("clarity", settings.clarity)
            .putFloat("blur_dp", settings.blurRadiusDp)
            .putFloat("refract_h_dp", settings.refractionHeightDp)
            .putFloat("refract_a_dp", settings.refractionAmountDp)
            .putFloat("depth_effect", settings.depthEffect)
            .putFloat("dispersion", settings.dispersion)
            .putFloat("tint_alpha", settings.tintAlpha)
            .putFloat("specular", settings.specularStrength)
            .putFloat("highlight_falloff", settings.highlightFalloff)
            .putBoolean("interactive_hl", settings.interactiveHighlight)
            .putBoolean("sensor_hl", settings.sensorHighlight)
            .apply()
    }
}
