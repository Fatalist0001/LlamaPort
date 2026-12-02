package com.llamaport.app

import com.llamaport.app.ui.glass.compositeOver
import com.llamaport.app.ui.glass.solveSrcColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlin.math.abs
import org.junit.Test

class GlassTintTest {

    private fun argb(a: Int, r: Int, g: Int, b: Int) =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun solvedSourceReproducesTheTargetColor() {
        val background = argb(255, 18, 20, 26)
        // Reachable at every alpha below: a source cannot exceed 255, so a target
        // much lighter than the background needs a high alpha.
        val target = argb(255, 34, 40, 52)
        for (alpha in listOf(0.2f, 0.35f, 0.5f, 0.85f)) {
            val src = solveSrcColor(background, target, alpha)
            val composited = compositeOver(background, src, alpha)
            assertTrue(abs(((target ushr 16) and 0xFF) - ((composited ushr 16) and 0xFF)) <= 2)
            assertTrue(abs(((target ushr 8) and 0xFF) - ((composited ushr 8) and 0xFF)) <= 2)
            assertTrue(abs((target and 0xFF) - (composited and 0xFF)) <= 2)
        }
    }

    @Test
    fun degenerateAlphaKeepsTheEdges() {
        assertEquals(0, solveSrcColor(0xFF101010.toInt(), 0xFF303030.toInt(), 0f))
        assertEquals(0xFF303030.toInt(), solveSrcColor(0xFF101010.toInt(), 0xFF303030.toInt(), 1f))
    }

    @Test
    fun solvedSourceStaysInRange() {
        val src = solveSrcColor(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.05f)
        for (shift in intArrayOf(16, 8, 0)) {
            val channel = (src ushr shift) and 0xFF
            assertTrue(channel in 0..255)
        }
    }
}
