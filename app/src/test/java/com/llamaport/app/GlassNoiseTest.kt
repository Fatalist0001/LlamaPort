package com.llamaport.app

import com.llamaport.app.ui.glass.GlassNoise
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassNoiseTest {

    @Test
    fun grainIsDeterministic() {
        for (x in 0 until 32) {
            for (y in 0 until 32) {
                assertEquals(GlassNoise.alphaAt(x, y), GlassNoise.alphaAt(x, y))
            }
        }
        assertEquals(GlassNoise.alphaAt(3, 7), GlassNoise.alphaAt(3, 7))
    }

    @Test
    fun grainStaysInTheLowHalfOfAlpha() {
        for (x in 0 until 64) {
            for (y in 0 until 64) {
                val a = GlassNoise.alphaAt(x, y)
                assertTrue("alpha $a", a in 0..0x7F)
            }
        }
    }

    @Test
    fun aBlockOfGrainIsNotConstant() {
        // A constant field would read as a flat tint, not as grain.
        val values = buildSet {
            for (x in 0 until 8) {
                for (y in 0 until 8) {
                    add(GlassNoise.alphaAt(x, y))
                }
            }
        }
        assertTrue("distinct values: ${values.size}", values.size > 8)
    }
}
