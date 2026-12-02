package com.llamaport.app.ui.glass

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import kotlin.math.abs
import kotlin.math.pow

/**
 * Testing presets for the liquid glass optics:
 * - [Frosted] is a matte sheet: more blur, more tint, more grain.
 * - [Balanced] is the everyday glass: a light diffuse body with a visible meniscus.
 * - [Crystal] is water-clear (`blur = 0 dp`) with a pronounced lens and a faint tint.
 * - [Custom] is selected as soon as one of the optical sliders is moved.
 */
enum class GlassPreset(val label: String, val clarity: Float) {
    Frosted("Матовое", 0.20f),
    Balanced("Баланс", 0.65f),
    Crystal("Хрусталь", 0.95f),
    Custom("Своё", 0.65f),
}

/**
 * Every optical knob of the glass. The set follows the reference (tint, blur,
 * lens thickness / intensity / index of refraction, rim, light) plus the
 * LlamaPort additions (grain, lens downsample, dialog blur scope).
 *
 * The [clarity] macro moves the optical core together; individual sliders set
 * [GlassPreset.Custom].
 */
@Immutable
data class GlassSettings(
    val enabled: Boolean = true,
    val preset: GlassPreset = GlassPreset.Balanced,
    val clarity: Float = GlassPreset.Balanced.clarity,
    /** Density of the surface tint, 0..0.85; 0 is fully clear, 1 is an opaque plate. */
    val tintAlpha: Float = clarityToTintAlpha(GlassPreset.Balanced.clarity),
    val blurRadiusDp: Float = clarityToBlurDp(GlassPreset.Balanced.clarity),
    /** Bevel width of the lens; the effective value is capped at a fifth of the short side. */
    val thicknessDp: Float = clarityToThicknessDp(GlassPreset.Balanced.clarity),
    /** How far the refracted ray bends the backdrop, 0..1.5. */
    val intensity: Float = clarityToIntensity(GlassPreset.Balanced.clarity),
    /** Index of refraction; 1.5 is glass, 1.0 disables the bend. */
    val ior: Float = 1.5f,
    /** Saturation boost of the backdrop under the glass, 0.5..3. */
    val saturation: Float = 1.4f,
    /** Grain on the glass surface, 0..1. */
    val noiseAmount: Float = clarityToNoise(GlassPreset.Balanced.clarity),
    val noiseScaleDp: Float = 1.0f,
    /** Edge highlight strength; the rim is baked once per geometry and tinted per draw. */
    val rimStrength: Float = 1.0f,
    val rimMode: RimMode = RimMode.Crescents,
    val lightMode: GlassLightMode = GlassLightMode.Fixed,
    /** Degrees, 0 from straight above, positive towards the left. */
    val lightAngleDeg: Float = 0f,
    /** Drop shadow under the glass, 0..1. */
    val shadowStrength: Float = 0.7f,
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
                tintAlpha = clarityToTintAlpha(c),
                thicknessDp = clarityToThicknessDp(c),
                intensity = clarityToIntensity(c),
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
                tintAlpha = clarityToTintAlpha(c),
                thicknessDp = clarityToThicknessDp(c),
                intensity = clarityToIntensity(c),
                noiseAmount = clarityToNoise(c),
            )
        }

        /** Maps clarity [0..1] to subtle blur: 0 -> 14dp, 0.65 -> 2.6dp, >=0.92 -> 0dp. */
        fun clarityToBlurDp(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            if (c >= 0.92f) return 0f
            return (14f * (1f - c).pow(1.6f)).coerceIn(0f, 24f)
        }

        /** Maps clarity [0..1] to the meniscus bevel width in dp. */
        fun clarityToThicknessDp(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (8f + 7f * c).coerceIn(2f, 24f)
        }

        /** Maps clarity [0..1] to the refraction strength. */
        fun clarityToIntensity(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (0.45f + 0.55f * c).coerceIn(0f, 1.5f)
        }

        /** Maps clarity [0..1] to grain: a matte surface shows more of it than crystal. */
        fun clarityToNoise(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (0.35f - 0.27f * c).coerceIn(0.02f, 0.4f)
        }

        /** Maps clarity [0..1] to glass surface tint alpha. */
        fun clarityToTintAlpha(clarity: Float): Float {
            val c = clarity.coerceIn(0f, 1f)
            return (0.05f + 0.30f * (1f - c).pow(1.2f)).coerceIn(0.02f, 0.85f)
        }
    }
}

// Dynamic on purpose: the glass reads it in the draw phase, and a read of a
// static local is not observed, so a slider or the on/off switch would not
// redraw the surfaces that are already on screen.
val LocalGlassSettings = compositionLocalOf { GlassSettings.Default }

/**
 * Preferences of the glass. The schema moved to v3 when the optics became the
 * exteraless set; a v2 file (the Kyant-era one) is migrated once and left in
 * place, so downgrading the app still finds its settings.
 */
class GlassSettingsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        "llamaport_glass_prefs_v3",
        Context.MODE_PRIVATE,
    )
    private val legacy = context.applicationContext.getSharedPreferences(
        "llamaport_glass_prefs_v2",
        Context.MODE_PRIVATE,
    )

    fun load(): GlassSettings {
        val d = GlassSettings.Default
        if (!prefs.contains(KEY_SCHEMA)) {
            return migrate(d)
        }
        return GlassSettings(
            enabled = prefs.getBoolean("enabled", d.enabled),
            preset = runCatching { GlassPreset.valueOf(prefs.getString("preset", d.preset.name)!!) }
                .getOrDefault(d.preset),
            clarity = prefs.getFloat("clarity", d.clarity).coerceIn(0f, 1f),
            tintAlpha = prefs.getFloat("tint_alpha", d.tintAlpha).coerceIn(0f, 0.85f),
            blurRadiusDp = prefs.getFloat("blur_dp", d.blurRadiusDp).coerceIn(0f, 24f),
            thicknessDp = prefs.getFloat("thickness_dp", d.thicknessDp).coerceIn(2f, 24f),
            intensity = prefs.getFloat("intensity", d.intensity).coerceIn(0f, 1.5f),
            ior = prefs.getFloat("ior", d.ior).coerceIn(1f, 2f),
            saturation = prefs.getFloat("saturation", d.saturation).coerceIn(0.5f, 3f),
            noiseAmount = prefs.getFloat("noise_amount", d.noiseAmount).coerceIn(0f, 1f),
            noiseScaleDp = prefs.getFloat("noise_scale", d.noiseScaleDp).coerceIn(0.5f, 3f),
            rimStrength = prefs.getFloat("rim_strength", d.rimStrength).coerceIn(0f, 2f),
            rimMode = runCatching { RimMode.valueOf(prefs.getString("rim_mode", d.rimMode.name)!!) }
                .getOrDefault(d.rimMode),
            lightMode = runCatching { GlassLightMode.valueOf(prefs.getString("light_mode", d.lightMode.name)!!) }
                .getOrDefault(d.lightMode),
            lightAngleDeg = prefs.getFloat("light_angle", d.lightAngleDeg).coerceIn(-180f, 180f),
            shadowStrength = prefs.getFloat("shadow", d.shadowStrength).coerceIn(0f, 1f),
            interactiveHighlight = prefs.getBoolean("interactive_hl", d.interactiveHighlight),
            lensDownsample = prefs.getInt("lens_ds", d.lensDownsample).coerceIn(1, 3),
            fullScreenBlurInDialogs = prefs.getBoolean("dialog_full_blur", d.fullScreenBlurInDialogs),
        )
    }

    fun save(settings: GlassSettings) {
        prefs.edit()
            .putInt(KEY_SCHEMA, SCHEMA)
            .putBoolean("enabled", settings.enabled)
            .putString("preset", settings.preset.name)
            .putFloat("clarity", settings.clarity)
            .putFloat("tint_alpha", settings.tintAlpha)
            .putFloat("blur_dp", settings.blurRadiusDp)
            .putFloat("thickness_dp", settings.thicknessDp)
            .putFloat("intensity", settings.intensity)
            .putFloat("ior", settings.ior)
            .putFloat("saturation", settings.saturation)
            .putFloat("noise_amount", settings.noiseAmount)
            .putFloat("noise_scale", settings.noiseScaleDp)
            .putFloat("rim_strength", settings.rimStrength)
            .putString("rim_mode", settings.rimMode.name)
            .putString("light_mode", settings.lightMode.name)
            .putFloat("light_angle", settings.lightAngleDeg)
            .putFloat("shadow", settings.shadowStrength)
            .putBoolean("interactive_hl", settings.interactiveHighlight)
            .putInt("lens_ds", settings.lensDownsample)
            .putBoolean("dialog_full_blur", settings.fullScreenBlurInDialogs)
            .apply()
    }

    /** Reads the Kyant-era file once and writes the v3 one; a fresh install gets the defaults. */
    private fun migrate(d: GlassSettings): GlassSettings {
        if (legacy.all.isEmpty()) {
            save(d)
            return d
        }

        val oldThickness = legacy.getFloat("refract_h_dp", d.thicknessDp)
        val oldAmount = legacy.getFloat("refract_a_dp", 24f)
        val presetName = legacy.getString("preset", d.preset.name) ?: d.preset.name

        val migrated = d.copy(
            enabled = legacy.getBoolean("enabled", d.enabled),
            preset = runCatching { GlassPreset.valueOf(presetName) }.getOrDefault(d.preset),
            clarity = legacy.getFloat("clarity", d.clarity).coerceIn(0f, 1f),
            tintAlpha = legacy.getFloat("tint_alpha", d.tintAlpha).coerceIn(0f, 0.85f),
            blurRadiusDp = legacy.getFloat("blur_dp", d.blurRadiusDp).coerceIn(0f, 24f),
            thicknessDp = oldThickness.coerceIn(2f, 24f),
            intensity = (oldAmount / 32f).coerceIn(0f, 1.5f),
            rimStrength = legacy.getFloat(
                "rim_strength",
                legacy.getFloat("specular", d.rimStrength),
            ).coerceIn(0f, 2f),
            rimMode = runCatching { RimMode.valueOf(legacy.getString("rim_mode", d.rimMode.name)!!) }
                .getOrDefault(d.rimMode),
            lightMode = runCatching { GlassLightMode.valueOf(legacy.getString("light_mode", d.lightMode.name)!!) }
                .getOrDefault(d.lightMode),
            lightAngleDeg = legacy.getFloat("light_angle", d.lightAngleDeg).coerceIn(-180f, 180f),
            noiseAmount = legacy.getFloat("noise_amount", d.noiseAmount).coerceIn(0f, 1f),
            noiseScaleDp = legacy.getFloat("noise_scale", d.noiseScaleDp).coerceIn(0.5f, 3f),
            interactiveHighlight = legacy.getBoolean("interactive_hl", d.interactiveHighlight),
            lensDownsample = legacy.getInt("lens_ds", d.lensDownsample).coerceIn(1, 3),
            fullScreenBlurInDialogs = legacy.getBoolean("dialog_full_blur", d.fullScreenBlurInDialogs),
        )
        save(migrated)
        return migrated
    }

    private companion object {
        const val SCHEMA = 3
        const val KEY_SCHEMA = "schema"
    }
}
