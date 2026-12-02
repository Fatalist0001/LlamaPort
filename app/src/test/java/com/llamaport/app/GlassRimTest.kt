package com.llamaport.app

import com.llamaport.app.ui.glass.GlassRim
import com.llamaport.app.ui.glass.LAYER_TOP
import com.llamaport.app.ui.glass.fitRadii
import com.llamaport.app.ui.glass.rimGeometry
import com.llamaport.app.ui.glass.rimLightAngleDegFromSensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2

class GlassRimTest {

    private fun crescentRim(lightAngleDeg: Float, topWidthPx: Float) = GlassRim(
        lightAngleDeg = lightAngleDeg,
        topWidthPx = topWidthPx,
        topColor = 0x40FFFFFF,
        bottomWidthPx = topWidthPx,
        bottomColor = 0x20FFFFFF,
        ringWidthPx = 0f,
        ringColor = 0,
        ringTop = 0f,
        ringBottom = 0f,
        ringSides = 0f,
        ringExp = 0f,
        strokeWidthPx = 0f,
        strokeColor = 0,
    )

    private val radii = floatArrayOf(24f, 24f, 24f, 24f, 24f, 24f, 24f, 24f)

    @Test
    fun subpixelJitterKeepsTheBakedMask() {
        val a = rimGeometry(LAYER_TOP, crescentRim(30f, 1.1f), radii, 300, 120)
        val b = rimGeometry(LAYER_TOP, crescentRim(30.01f, 1.12f), radii, 300, 120)
        assertEquals(a.key(), b.key())
    }

    @Test
    fun realChangeRebakesTheMask() {
        val a = rimGeometry(LAYER_TOP, crescentRim(30f, 1.1f), radii, 300, 120)
        val b = rimGeometry(LAYER_TOP, crescentRim(30f, 3.5f), radii, 300, 120)
        assertNotEquals(a.key(), b.key())

        val c = rimGeometry(LAYER_TOP, crescentRim(60f, 1.1f), radii, 300, 120)
        assertNotEquals(a.key(), c.key())
    }

    @Test
    fun radiiAreScaledDownOnShortSides() {
        val input = floatArrayOf(100f, 100f, 100f, 100f, 100f, 100f, 100f, 100f)
        val fitted = fitRadii(input, widthPx = 60, heightPx = 40)
        // each side fits two corners: min(60/200, 40/200) = 0.2
        assertEquals(20f, fitted[0], 0.001f)
        assertEquals(20f, fitted[7], 0.001f)
    }

    @Test
    fun sensorLightMapsToCrescentAngle() {
        // The default light vector (0.866, 0.5) points right-down: the rim must sit
        // on the opposite, bottom-right edge, i.e. the crescents shift up-left.
        val angle = rimLightAngleDegFromSensor(atan2(0.5f, 0.866f))
        assertEquals(-120f, angle, 0.5f)
        assertTrue(angle in -180f..180f)
    }
}
