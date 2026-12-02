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
    /** Grain on the glass surface, 0..1; drawn under the rim and the content. */
    val noiseAmount: Float = clarityToNoise(GlassPreset.Balanced.clarity),
    val noiseScaleDp: Float = 1.0f,
    /** Edge highlight strength; the rim is baked once per geometry and tinted per draw. */
    val rimStrength: Float = 1.0f,
    val rimMode: RimMode = RimMode.Crescents,
    val lightMode: GlassLightMode = GlassLightMode.Fixed,
    /** Degrees, 0 from straight above, positive towards the left. */
    val lightAngleDeg: Float = 0f,
    val interactiveHighlight: Boolean = true,
    /** Lens render scale: 1 = full resolution, 2-3 = cheaper, softer refraction band. */
    val lensDownsample: Int = 2,
    /** Full-screen blur while a dialog is open; off costs less and keeps the dialog local. */
    val fullScreenBlurInDialogs: Boolean = true,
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
                noiseAmount = clarityToNoise(c),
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
                noiseAmount = clarityToNoise(c),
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

        /** Maps clarity [0..1] to grain: a matte surface shows more of it than crystal. */
        fun clarityToNoise(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (0.35f - 0.27f * c).coerceIn(0.02f, 0.4f)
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
            noiseAmount = prefs.getFloat("noise_amount", d.noiseAmount).coerceIn(0f, 1f),
            noiseScaleDp = prefs.getFloat("noise_scale", d.noiseScaleDp).coerceIn(0.5f, 3f),
            // "specular" is the key the Kyant-era build wrote; keep reading it once.
            rimStrength = prefs.getFloat("rim_strength", prefs.getFloat("specular", d.rimStrength)).coerceIn(0f, 2f),
            rimMode = runCatching {
                RimMode.valueOf(prefs.getString("rim_mode", d.rimMode.name) ?: d.rimMode.name)
            }.getOrDefault(d.rimMode),
            lightMode = runCatching {
                GlassLightMode.valueOf(prefs.getString("light_mode", d.lightMode.name) ?: d.lightMode.name)
            }.getOrDefault(d.lightMode),
            lightAngleDeg = prefs.getFloat("light_angle", d.lightAngleDeg).coerceIn(-180f, 180f),
            interactiveHighlight = prefs.getBoolean("interactive_hl", d.interactiveHighlight),
            lensDownsample = prefs.getInt("lens_ds", d.lensDownsample).coerceIn(1, 3),
            fullScreenBlurInDialogs = prefs.getBoolean("dialog_full_blur", d.fullScreenBlurInDialogs),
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
            .putFloat("noise_amount", settings.noiseAmount)
            .putFloat("noise_scale", settings.noiseScaleDp)
            .putFloat("rim_strength", settings.rimStrength)
            .putString("rim_mode", settings.rimMode.name)
            .putString("light_mode", settings.lightMode.name)
            .putFloat("light_angle", settings.lightAngleDeg)
            .putBoolean("interactive_hl", settings.interactiveHighlight)
            .putInt("lens_ds", settings.lensDownsample)
            .putBoolean("dialog_full_blur", settings.fullScreenBlurInDialogs)
            .apply()
    }
}
