package com.llamaport.app.ui.glass

import androidx.compose.runtime.Immutable
import kotlin.math.min

/** Per-corner radii in pixels, clamped so no corner eats its side. */
@Immutable
internal data class CornerRadiiPx(
    val tl: Float,
    val tr: Float,
    val br: Float,
    val bl: Float,
) {
    fun clampedTo(width: Float, height: Float): CornerRadiiPx {
        val cap = (min(width, height) * 0.5f).coerceAtLeast(0f)
        return CornerRadiiPx(
            tl = tl.coerceIn(0f, cap),
            tr = tr.coerceIn(0f, cap),
            br = br.coerceIn(0f, cap),
            bl = bl.coerceIn(0f, cap),
        )
    }

    companion object {
        fun uniform(radiusPx: Float) = CornerRadiiPx(radiusPx, radiusPx, radiusPx, radiusPx)
    }
}
