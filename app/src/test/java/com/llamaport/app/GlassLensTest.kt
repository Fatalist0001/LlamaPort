package com.llamaport.app

import androidx.compose.ui.graphics.Color
import com.llamaport.app.ui.glass.CornerRadiiPx
import com.llamaport.app.ui.glass.lensKey
import com.llamaport.app.ui.glass.lensThicknessPx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class GlassLensTest {

    private val radii = CornerRadiiPx.uniform(24f)

    private fun key(
        width: Float = 300f,
        height: Float = 120f,
        thickness: Float = 30f,
        intensity: Float = 0.75f,
        downsample: Int = 2,
    ) = lensKey(
        widthPx = width,
        heightPx = height,
        padding = 4,
        radii = radii,
        thicknessPx = thickness,
        intensity = intensity,
        ior = 1.5f,
        tint = Color(0x33000000),
        saturation = 1.4f,
        downsample = downsample,
    )

    @Test
    fun thicknessIsCappedOnSmallControls() {
        // 36 dp at 3x density, asking for an 11 dp bevel: the cap is a fifth of the side.
        val small = lensThicknessPx(108f, 108f, 3f, 11f)
        assertEquals(108f / 5f, small, 0.01f)

        // A wide input bar keeps the requested thickness.
        val bar = lensThicknessPx(1000f, 180f, 3f, 11f)
        assertEquals(33f, bar, 0.01f)
    }

    @Test
    fun thicknessNeverDropsBelowOnePixel() {
        assertEquals(1f, lensThicknessPx(4f, 4f, 1f, 0f), 0.001f)
    }

    @Test
    fun downsampleChangesTheEffectKey() {
        assertNotEquals(key(downsample = 1), key(downsample = 2))
        assertNotEquals(key(downsample = 2), key(downsample = 3))
    }

    @Test
    fun subpixelJitterKeepsTheEffectKey() {
        assertEquals(key(width = 300f, height = 120f), key(width = 300.2f, height = 120.1f))
    }
}
