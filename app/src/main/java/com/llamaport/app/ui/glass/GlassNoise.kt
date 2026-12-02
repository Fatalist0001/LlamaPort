package com.llamaport.app.ui.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import kotlin.math.roundToInt

/**
 * Grain on the glass surface. The reference has none — a bare blur reads as
 * perfectly smooth plastic, and on the flat Obsidian plate that looks synthetic —
 * so this is a LlamaPort extra: a small tiling alpha texture, fixed in the
 * element's coordinates (it must not swim while the content behind scrolls),
 * drawn under the rim and the content.
 *
 * The bitmap is generated once from a deterministic hash, so the grain is the
 * same across launches and the generator is testable without Android.
 */
internal object GlassNoise {

    private const val SIZE = 128
    private const val SEED = 0x9E3779B9.toInt()

    /** 0..255 alpha for the grain pixel; stable for the same coordinates. */
    internal fun alphaAt(x: Int, y: Int): Int {
        var h = x * 0x27d4eb2d + y * 0x165667b1 + SEED
        h = h xor (h ushr 15)
        h *= 0x85ebca6b.toInt()
        h = h xor (h ushr 13)
        h *= 0xc2b2ae35.toInt()
        h = h xor (h ushr 16)
        // Keep the grain in the lower half of the range: the slider scales it further.
        return h and 0x7F
    }

    private val bitmap: Bitmap by lazy { buildBitmap() }

    private val brushes = object : LinkedHashMap<Int, ShaderBrush>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ShaderBrush>?): Boolean =
            size > 8
    }

    /** The grain at [scale] pixels per texel, tiled over the element. */
    fun brush(scale: Float): ShaderBrush {
        val quantized = ((scale.coerceAtLeast(0.5f)) * 4f).roundToInt()
        return brushes.getOrPut(quantized) {
            val s = quantized / 4f
            val matrix = Matrix().apply { setScale(s, s) }
            val shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            shader.setLocalMatrix(matrix)
            ShaderBrush(shader)
        }
    }

    private fun buildBitmap(): Bitmap {
        val pixels = IntArray(SIZE * SIZE)
        for (y in 0 until SIZE) {
            for (x in 0 until SIZE) {
                val a = alphaAt(x, y)
                pixels[y * SIZE + x] = (a shl 24) or 0xFFFFFF
            }
        }
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        bitmap.prepareToDraw()
        return bitmap
    }
}
