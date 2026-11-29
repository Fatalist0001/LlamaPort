package com.llamaport.app

import com.llamaport.app.ui.glass.CornerRadiiPx
import com.llamaport.app.ui.glass.GlassPreset
import com.llamaport.app.ui.glass.GlassSettings
import com.llamaport.app.ui.glass.LensUniformKey
import com.llamaport.app.ui.glass.computeAdaptiveLensGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassSettingsTest {

    @Test
    fun clarityCurvesAreMonotonicAndBounded() {
        val frostedBlur = GlassSettings.clarityToBlurDp(0f)
        val midBlur = GlassSettings.clarityToBlurDp(0.55f)
        val crystalBlur = GlassSettings.clarityToBlurDp(1f)
        assertTrue(frostedBlur > midBlur)
        assertTrue(midBlur > crystalBlur)
        assertEquals(18f, frostedBlur, 0.01f)
        assertEquals(0f, crystalBlur, 0.01f)

        val frostedTint = GlassSettings.clarityToTintAlpha(0f)
        val midTint = GlassSettings.clarityToTintAlpha(0.55f)
        val crystalTint = GlassSettings.clarityToTintAlpha(1f)
        assertTrue(frostedTint > midTint)
        assertTrue(midTint > crystalTint)

        val frostedRefr = GlassSettings.clarityToRefractionPx(0f)
        val midRefr = GlassSettings.clarityToRefractionPx(0.55f)
        val crystalRefr = GlassSettings.clarityToRefractionPx(1f)
        assertTrue(crystalRefr > midRefr)
        assertTrue(midRefr > frostedRefr)
    }

    @Test
    fun presetsPreserveSpecularAndSensorToggles() {
        val base = GlassSettings.Default.copy(
            specularStrength = 1.6f,
            rimGlowDp = 9f,
            sensorHighlight = true,
            adaptiveTint = false,
        )
        val crystal = GlassSettings.fromPreset(GlassPreset.Crystal, base)
        assertEquals(GlassPreset.Crystal, crystal.preset)
        assertEquals(1.6f, crystal.specularStrength, 0.001f)
        assertEquals(9f, crystal.rimGlowDp, 0.001f)
        assertEquals(true, crystal.sensorHighlight)
        assertEquals(false, crystal.adaptiveTint)
        assertTrue(crystal.blurRadiusDp < 1f)
    }

    @Test
    fun withClarityDetectsPresetsAndClampsOutOfRange() {
        val clampedHigh = GlassSettings.withClarity(1.8f)
        assertEquals(1f, clampedHigh.clarity, 0.001f)
        assertEquals(GlassPreset.Custom, clampedHigh.preset)

        val matchedFrosted = GlassSettings.withClarity(0.16f)
        assertEquals(GlassPreset.Frosted, matchedFrosted.preset)

        val custom = GlassSettings.withClarity(0.35f)
        assertEquals(GlassPreset.Custom, custom.preset)
    }

    @Test
    fun adaptiveLensGeometryScalesDownSmallControls() {
        val density = 3f
        val smallBtn = computeAdaptiveLensGeometry(
            widthPx = 42f * density,
            heightPx = 42f * density,
            density = density,
            bevelDp = 14f,
            refractPx = 70f,
            rimGlowDp = 6f,
        )
        val largeSheet = computeAdaptiveLensGeometry(
            widthPx = 360f * density,
            heightPx = 220f * density,
            density = density,
            bevelDp = 14f,
            refractPx = 70f,
            rimGlowDp = 6f,
        )
        assertTrue(smallBtn.refractPx < largeSheet.refractPx)
        assertTrue(smallBtn.bevelPx <= 42f * density * 0.30f + 0.01f)
        assertEquals(70f, largeSheet.refractPx, 0.01f)
    }

    @Test
    fun lensUniformKeyQuantizesJitterAndDetectsMeaningfulChange() {
        val radii = CornerRadiiPx.uniform(48f)
        val geom = computeAdaptiveLensGeometry(300f, 120f, 3f, 14f, 56f, 6f)
        val k1 = LensUniformKey.from(
            widthPx = 300f,
            heightPx = 120f,
            margin = 24,
            blurRadiusPx = 18.0f,
            radii = radii,
            geometry = geom,
            falloff = 2f,
            dispersion = 0.08f,
            lightX = 0.866f,
            lightY = 0.500f,
            specularStrength = 1.0f,
            tintArgb = 0x381C2028,
            adaptiveTint = true,
            isDark = true,
            dimAmount = 0f,
            saturationFactor = 1.16f,
            press = 0f,
        )
        val kTinyJitter = LensUniformKey.from(
            widthPx = 300f,
            heightPx = 120f,
            margin = 24,
            blurRadiusPx = 18.1f,
            radii = radii,
            geometry = geom,
            falloff = 2f,
            dispersion = 0.08f,
            lightX = 0.867f,
            lightY = 0.501f,
            specularStrength = 1.0f,
            tintArgb = 0x381C2028,
            adaptiveTint = true,
            isDark = true,
            dimAmount = 0f,
            saturationFactor = 1.16f,
            press = 0f,
        )
        val kSpecChanged = LensUniformKey.from(
            widthPx = 300f,
            heightPx = 120f,
            margin = 24,
            blurRadiusPx = 18.0f,
            radii = radii,
            geometry = geom,
            falloff = 2f,
            dispersion = 0.08f,
            lightX = 0.866f,
            lightY = 0.500f,
            specularStrength = 1.5f,
            tintArgb = 0x381C2028,
            adaptiveTint = true,
            isDark = true,
            dimAmount = 0f,
            saturationFactor = 1.16f,
            press = 0f,
        )
        assertEquals(k1, kTinyJitter)
        assertNotEquals(k1, kSpecChanged)
    }
}
