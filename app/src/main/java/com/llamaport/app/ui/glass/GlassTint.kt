package com.llamaport.app.ui.glass

import kotlin.math.roundToInt

/**
 * Colour of the glass surface, ported from exteraless
 * (`BlurredBackgroundProviderImpl.solveSrcColor`, GPLv3).
 *
 * The reference describes the surface by an opaque target colour and a
 * translucency: the source colour is solved so that compositing it at [alpha]
 * over [background] reproduces the target. It keeps the glass reading as the
 * theme's surface instead of as "whatever 20% of the background is".
 */
internal fun solveSrcColor(background: Int, target: Int, alpha: Float): Int {
    val a = alpha.coerceIn(0f, 1f)
    if (a <= 0f) return 0
    if (a >= 1f) return target

    val inv = 1f - a
    fun channel(bg: Int, out: Int): Int =
        ((out - bg * inv) / a).roundToInt().coerceIn(0, 255)

    val r = channel((background ushr 16) and 0xFF, (target ushr 16) and 0xFF)
    val g = channel((background ushr 8) and 0xFF, (target ushr 8) and 0xFF)
    val b = channel(background and 0xFF, target and 0xFF)
    return ((a * 255f).roundToInt().coerceIn(0, 255) shl 24) or (r shl 16) or (g shl 8) or b
}

/** Composite `src` at [alpha] over an opaque background, the forward of [solveSrcColor]. */
internal fun compositeOver(background: Int, src: Int, alpha: Float): Int {
    val a = alpha.coerceIn(0f, 1f)
    val inv = 1f - a
    fun channel(bg: Int, s: Int): Int =
        (s * a + bg * inv).roundToInt().coerceIn(0, 255)

    val r = channel((background ushr 16) and 0xFF, (src ushr 16) and 0xFF)
    val g = channel((background ushr 8) and 0xFF, (src ushr 8) and 0xFF)
    val b = channel(background and 0xFF, src and 0xFF)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}
