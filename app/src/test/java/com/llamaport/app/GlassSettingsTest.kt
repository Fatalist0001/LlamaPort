package com.llamaport.app

import com.llamaport.app.ui.glass.CornerRadiiPx
import com.llamaport.app.ui.glass.GlassLightMode
import com.llamaport.app.ui.glass.GlassPreset
import com.llamaport.app.ui.glass.GlassSettings
import com.llamaport.app.ui.glass.RimMode
import com.llamaport.app.ui.glass.KyantEffectKey
import com.llamaport.app.ui.glass.computeKyantLensGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassSettingsTest {

    @Test
    fun clarityCurvesAreMonotonicAndBounded() {
        val frostedBlur = GlassSettings.clarityToBlurDp(0f)
        val midBlur = GlassSettings.clarityToBlurDp(0.65f)
        val crystalBlur = GlassSettings.clarityToBlurDp(0.95f)
        assertTrue(frostedBlur > midBlur)
        assertTrue(midBlur > crystalBlur)
        assertEquals(14f, frostedBlur, 0.01f)
        assertEquals(0f, crystalBlur, 0.01f)

        val frostedTint = GlassSettings.clarityToTintAlpha(0f)
        val midTint = GlassSettings.clarityToTintAlpha(0.65f)
        val crystalTint = GlassSettings.clarityToTintAlpha(1f)
        assertTrue(frostedTint > midTint)
        assertTrue(midTint > crystalTint)

        val frostedAmount = GlassSettings.clarityToIntensity(0f)
        val midAmount = GlassSettings.clarityToIntensity(0.65f)
        val crystalAmount = GlassSettings.clarityToIntensity(1f)
        assertTrue(crystalAmount > midAmount)
        assertTrue(midAmount > frostedAmount)

        val frostedThickness = GlassSettings.clarityToThicknessDp(0f)
        val crystalThickness = GlassSettings.clarityToThicknessDp(1f)
        assertTrue(crystalThickness > frostedThickness)

        val frostedNoise = GlassSettings.clarityToNoise(0f)
        val crystalNoise = GlassSettings.clarityToNoise(1f)
        assertTrue(frostedNoise > crystalNoise)
    }

    @Test
    fun presetsPreserveRimAndLightSettings() {
        val base = GlassSettings.Default.copy(
            rimStrength = 1.6f,
            rimMode = RimMode.Outline,
            lightMode = GlassLightMode.Sensor,
            lightAngleDeg = 45f,
            interactiveHighlight = false,
        )
        val crystal = GlassSettings.fromPreset(GlassPreset.Crystal, base)
        assertEquals(GlassPreset.Crystal, crystal.preset)
        assertEquals(1.6f, crystal.rimStrength, 0.001f)
        assertEquals(RimMode.Outline, crystal.rimMode)
        assertEquals(GlassLightMode.Sensor, crystal.lightMode)
        assertEquals(45f, crystal.lightAngleDeg, 0.001f)
        assertEquals(false, crystal.interactiveHighlight)
        assertEquals(0f, crystal.blurRadiusDp, 0.001f)
    }

    @Test
    fun withClarityDetectsPresetsAndClampsOutOfRange() {
        val clampedHigh = GlassSettings.withClarity(1.8f)
        assertEquals(1f, clampedHigh.clarity, 0.001f)
        assertEquals(GlassPreset.Custom, clampedHigh.preset)

        val matchedFrosted = GlassSettings.withClarity(0.21f)
        assertEquals(GlassPreset.Frosted, matchedFrosted.preset)

        val matchedBalanced = GlassSettings.withClarity(0.65f)
        assertEquals(GlassPreset.Balanced, matchedBalanced.preset)

        val custom = GlassSettings.withClarity(0.45f)
        assertEquals(GlassPreset.Custom, custom.preset)
    }

    @Test
    fun kyantLensGeometryScalesDownSmallControls() {
        val density = 3f
        val smallBtn = computeKyantLensGeometry(
            widthPx = 42f * density,
            heightPx = 42f * density,
            density = density,
            refractionHeightDp = 24f,
            refractionAmountDp = 36f,
        )
        val largePill = computeKyantLensGeometry(
            widthPx = 300f * density,
            heightPx = 120f * density,
            density = density,
            refractionHeightDp = 12f,
            refractionAmountDp = 24f,
        )
        assertTrue(smallBtn.refractionHeightPx <= 42f * density * 0.45f + 0.01f)
        assertTrue(smallBtn.refractionAmountPx <= 42f * density * 0.65f + 0.01f)
        assertEquals(12f * density, largePill.refractionHeightPx, 0.01f)
        assertEquals(24f * density, largePill.refractionAmountPx, 0.01f)
    }

    @Test
    fun kyantEffectKeyQuantizesJitterAndDetectsChanges() {
        val radii = CornerRadiiPx.uniform(48f)
        val geom = computeKyantLensGeometry(300f, 120f, 3f, 12f, 24f)
        val k1 = KyantEffectKey.from(
            widthPx = 300f,
            heightPx = 120f,
            padding = 4,
            blurRadiusPx = 0f,
            radii = radii,
            geometry = geom,
            depthEffect = 0.3f,
            dispersion = 0.25f,
            vibrancy = true,
        )
        val kJitter = KyantEffectKey.from(
            widthPx = 300.1f,
            heightPx = 120.1f,
            padding = 4,
            blurRadiusPx = 0f,
            radii = radii,
            geometry = geom,
            depthEffect = 0.305f,
            dispersion = 0.254f,
            vibrancy = true,
        )
        val kChanged = KyantEffectKey.from(
            widthPx = 300f,
            heightPx = 120f,
            padding = 4,
            blurRadiusPx = 0f,
            radii = radii,
            geometry = geom,
            depthEffect = 0.3f,
            dispersion = 0.80f,
            vibrancy = true,
        )
        assertEquals(k1, kJitter)
        assertNotEquals(k1, kChanged)
    }
}
