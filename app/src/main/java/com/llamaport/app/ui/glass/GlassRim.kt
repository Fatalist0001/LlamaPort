package com.llamaport.app.ui.glass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.NinePatch
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.Build
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import com.llamaport.app.ui.theme.ObsidianPalette
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * How the edge of a glass shape catches the light, ported from exteraless
 * (`blur3/drawable/GlassRim*`, GPLv3).
 *
 * Inside the shape: two crescents, each the shape minus its own copy shifted
 * along the light — the top one lit, the bottom one opposite. Outside: a ring
 * whose strength may change around the shape ([RimMode.Outline]) or an even
 * stroke inside the edge ([RimMode.Even]).
 *
 * Every layer is a white mask baked once into a nine-patch and tinted when
 * drawn, so colours, alpha and themes cost nothing; only the geometry is baked.
 */

enum class RimMode { Crescents, Even, Outline, Off }

enum class GlassLightMode { Fixed, Sensor }

/** Degrees, 0 from straight above, positive towards the left: the crescents' shift is (sin, cos). */
internal data class GlassRim(
    val lightAngleDeg: Float,
    val topWidthPx: Float,
    val topColor: Int,
    val bottomWidthPx: Float,
    val bottomColor: Int,
    val ringWidthPx: Float,
    val ringColor: Int,
    val ringTop: Float,
    val ringBottom: Float,
    val ringSides: Float,
    val ringExp: Float,
    val strokeWidthPx: Float,
    val strokeColor: Int,
) {
    internal val hasRing: Boolean
        get() = ringWidthPx > 0.05f && (ringColor ushr 24) != 0 && (ringTop > 0f || ringBottom > 0f || ringSides > 0f)

    internal val hasTop: Boolean
        get() = topWidthPx > 0.05f && (topColor ushr 24) != 0

    internal val hasBottom: Boolean
        get() = bottomWidthPx > 0.05f && (bottomColor ushr 24) != 0

    internal val hasStroke: Boolean
        get() = strokeWidthPx > 0.05f && (strokeColor ushr 24) != 0

    internal val isEvenRing: Boolean
        get() = ringTop == ringSides && ringBottom == ringSides
}

/**
 * Catches the light from straight above; [GlassRim] uses 0 for the top and 45
 * for the top-left, as the reference does for the tab bar and the QR screen.
 */
internal fun buildGlassRim(
    palette: ObsidianPalette,
    mode: RimMode,
    strength: Float,
    lightAngleDeg: Float,
    density: Float,
    borderWidthPx: Float,
): GlassRim? {
    if (mode == RimMode.Off) return null
    val s = strength.coerceIn(0f, 2f)
    if (s <= 0.01f) return null

    val bright = palette.glassBorderBright
    val dim = palette.glassBorderDim
    // The reference strokes are tuned for Telegram's saturated wallpaper; on the
    // flat Obsidian plate they need a little more body to read at 0.4 dp.
    val topAlpha = ((if (palette.isDark) 0.30f else 0.62f) * s).coerceIn(0f, 1f)
    val bottomAlpha = ((if (palette.isDark) 0.16f else 0.26f) * s).coerceIn(0f, 1f)
    val strokeWidth = 0.4f * density

    return when (mode) {
        RimMode.Crescents -> GlassRim(
            lightAngleDeg = lightAngleDeg,
            topWidthPx = strokeWidth,
            topColor = bright.copy(alpha = topAlpha).toArgb(),
            bottomWidthPx = strokeWidth,
            bottomColor = dim.copy(alpha = bottomAlpha).toArgb(),
            ringWidthPx = 0f,
            ringColor = 0,
            ringTop = 0f,
            ringBottom = 0f,
            ringSides = 0f,
            ringExp = 0f,
            strokeWidthPx = 0f,
            strokeColor = 0,
        )

        RimMode.Even -> GlassRim(
            lightAngleDeg = 0f,
            topWidthPx = 0f,
            topColor = 0,
            bottomWidthPx = 0f,
            bottomColor = 0,
            ringWidthPx = 0f,
            ringColor = 0,
            ringTop = 0f,
            ringBottom = 0f,
            ringSides = 0f,
            ringExp = 0f,
            strokeWidthPx = strokeWidth * 1.4f,
            strokeColor = lerp(bright, dim, 0.5f)
                .copy(alpha = (0.22f * s).coerceIn(0f, 1f))
                .toArgb(),
        )

        RimMode.Outline -> GlassRim(
            lightAngleDeg = lightAngleDeg,
            topWidthPx = 0f,
            topColor = 0,
            bottomWidthPx = 0f,
            bottomColor = 0,
            ringWidthPx = borderWidthPx.coerceAtLeast(1f),
            ringColor = palette.hairline.copy(alpha = 0.9f).toArgb(),
            ringTop = 1f,
            ringBottom = 1f,
            ringSides = 1f,
            ringExp = 0f,
            strokeWidthPx = 0f,
            strokeColor = 0,
        )

        RimMode.Off -> null
    }
}

/**
 * The sensor reports the direction *towards* the light in screen coordinates
 * (x right, y down); the rim wants the crescents' shift, which is the opposite
 * direction, measured from straight above towards the left.
 */
internal fun rimLightAngleDegFromSensor(angleRad: Float): Float {
    var deg = -(Math.toDegrees(angleRad.toDouble()) + 90.0)
    while (deg > 180.0) deg -= 360.0
    while (deg < -180.0) deg += 360.0
    return deg.toFloat()
}

/* Geometry: what a mask depends on, kept free of Android types so it is testable. */

internal class RimGeometry {
    var layer: Int = 0
    val radiiQ: IntArray = IntArray(8)
    var offsetX: Float = 0f
    var offsetY: Float = 0f
    var cornerL: Int = 0
    var cornerT: Int = 0
    var cornerR: Int = 0
    var cornerB: Int = 0
    var width: Int = 0
    var height: Int = 0
    var sliceX: Boolean = false
    var sliceY: Boolean = false
    var ringWidthQ: Int = 0
    var angleQ: Int = 0
    var ringTopQ: Int = 0
    var ringBottomQ: Int = 0
    var ringSidesQ: Int = 0
    var ringExpQ: Int = 0

    fun key(): Long {
        var k = 0xcbf29ce484222325uL.toLong()
        k = mix(k, layer)
        for (r in radiiQ) k = mix(k, r)
        k = mix(k, offsetX.toRawBits().toInt())
        k = mix(k, offsetY.toRawBits().toInt())
        k = mix(k, if (sliceX) -1 else width)
        k = mix(k, if (sliceY) -1 else height)
        k = mix(k, ringWidthQ)
        k = mix(k, angleQ)
        k = mix(k, ringTopQ)
        k = mix(k, ringBottomQ)
        k = mix(k, ringSidesQ)
        k = mix(k, ringExpQ)
        return k
    }

    private fun mix(k: Long, v: Int): Long {
        var x = k xor (v.toLong() and 0xffffffffL)
        x *= 0x100000001b3L
        return x
    }
}

/** Radii scaled down together where a side is shorter than its two corners, as a path's round rect does. */
internal fun fitRadii(input: FloatArray, widthPx: Int, heightPx: Int): FloatArray {
    var scale = 1f
    fun fit(side: Float, sum: Float) {
        if (sum > side && sum > 0f) scale = min(scale, side / sum)
    }
    fit(widthPx.toFloat(), input[0] + input[2])
    fit(widthPx.toFloat(), input[6] + input[4])
    fit(heightPx.toFloat(), input[1] + input[7])
    fit(heightPx.toFloat(), input[3] + input[5])
    return FloatArray(8) { max(0f, input[it]) * scale }
}

internal fun rimGeometry(layer: Int, rim: GlassRim, radii: FloatArray, w: Int, h: Int): RimGeometry {
    val g = RimGeometry()
    g.layer = layer
    for (i in 0..7) g.radiiQ[i] = Math.round(radii[i] * 4f)

    val a = Math.toRadians(rim.lightAngleDeg.toDouble())
    val sinA = sin(a).toFloat()
    val cosA = cos(a).toFloat()

    when (layer) {
        LAYER_STROKE -> {
            g.ringWidthQ = Math.round(rim.strokeWidthPx * 16f)
        }
        LAYER_RING -> {
            g.ringWidthQ = Math.round(rim.ringWidthPx * 16f)
            g.angleQ = if (rim.isEvenRing) 0 else Math.round(rim.lightAngleDeg * 2f)
            g.ringTopQ = Math.round(rim.ringTop * 1000f)
            g.ringBottomQ = Math.round(rim.ringBottom * 1000f)
            g.ringSidesQ = Math.round(rim.ringSides * 1000f)
            g.ringExpQ = if (rim.isEvenRing) 0 else Math.round(rim.ringExp * 1000f)
        }
        else -> {
            val t = if (layer == LAYER_TOP) rim.topWidthPx else -rim.bottomWidthPx
            // quantized: the same rim at slightly different subpixel widths is one mask
            g.offsetX = round(sinA * t * 8f) / 8f
            g.offsetY = round(cosA * t * 8f) / 8f
        }
    }

    val ox = abs(g.offsetX)
    val oy = abs(g.offsetY)
    g.cornerL = ceil(max(radii[0], radii[6]) + ox).toInt() + 1
    g.cornerR = ceil(max(radii[2], radii[4]) + ox).toInt() + 1
    g.cornerT = ceil(max(radii[1], radii[3]) + oy).toInt() + 1
    g.cornerB = ceil(max(radii[5], radii[7]) + oy).toInt() + 1
    g.sliceX = w >= g.cornerL + g.cornerR + 2
    g.sliceY = h >= g.cornerT + g.cornerB + 2
    g.width = if (g.sliceX) g.cornerL + g.cornerR + 2 else w
    g.height = if (g.sliceY) g.cornerT + g.cornerB + 2 else h
    return g
}

internal const val LAYER_TOP = 0
internal const val LAYER_BOTTOM = 1
internal const val LAYER_RING = 2
internal const val LAYER_STROKE = 3
private const val LAYERS = 4

internal class GlassRimRenderer {

    private val entries = arrayOfNulls<RimEntry>(LAYERS)
    private val keys = LongArray(LAYERS) { Long.MIN_VALUE }
    private val paints = Array(LAYERS) { Paint(Paint.FILTER_BITMAP_FLAG) }
    private val filterColors = IntArray(LAYERS) { Int.MIN_VALUE }
    private val filters = arrayOfNulls<PorterDuffColorFilter>(LAYERS)
    private val dst = Rect()

    fun draw(
        scope: DrawScope,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radii: FloatArray,
        rim: GlassRim,
        alpha: Float = 1f,
    ) {
        val w = right - left
        val h = bottom - top
        if (w < 1f || h < 1f || alpha <= 0f) return
        val fitted = fitRadii(radii, w.roundToInt(), h.roundToInt())
        val a = alpha.coerceIn(0f, 1f)
        if (rim.hasRing) drawLayer(scope, LAYER_RING, left, top, right, bottom, fitted, rim, rim.ringColor, a)
        if (rim.hasTop) drawLayer(scope, LAYER_TOP, left, top, right, bottom, fitted, rim, rim.topColor, a)
        if (rim.hasBottom) drawLayer(scope, LAYER_BOTTOM, left, top, right, bottom, fitted, rim, rim.bottomColor, a)
        if (rim.hasStroke) drawLayer(scope, LAYER_STROKE, left, top, right, bottom, fitted, rim, rim.strokeColor, a)
    }

    private fun drawLayer(
        scope: DrawScope,
        layer: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radii: FloatArray,
        rim: GlassRim,
        color: Int,
        alpha: Float,
    ) {
        val w = (right - left).roundToInt()
        val h = (bottom - top).roundToInt()
        if (w < 1 || h < 1) return

        val geometry = rimGeometry(layer, rim, radii, w, h)
        val key = geometry.key()
        val cached = entries[layer]
        val entry = if (cached != null && keys[layer] == key) {
            cached
        } else {
            val fresh = RimMaskCache.get(key)
                ?: bake(layer, rim, geometry)?.also { RimMaskCache.put(key, it) }
                ?: return
            keys[layer] = key
            entries[layer] = fresh
            fresh
        }

        val paint = paints[layer]
        val opaque = color or 0xFF000000.toInt()
        if (filters[layer] == null || filterColors[layer] != opaque) {
            filterColors[layer] = opaque
            filters[layer] = PorterDuffColorFilter(opaque, PorterDuff.Mode.SRC_IN)
        }
        paint.colorFilter = filters[layer]
        val maskAlpha = (android.graphics.Color.alpha(color) * min(1f, alpha)).roundToInt()
        if (maskAlpha <= 0) return
        paint.alpha = maskAlpha

        dst.set(
            (left - entry.pad).roundToInt(),
            (top - entry.pad).roundToInt(),
            (right + entry.pad).roundToInt(),
            (bottom + entry.pad).roundToInt(),
        )
        entry.patch?.let { patch ->
            scope.drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    native.drawPatch(patch, dst, paint)
                } else {
                    @Suppress("DEPRECATION")
                    patch.draw(native, dst, paint)
                }
            }
        } ?: scope.drawIntoCanvas { canvas ->
            entry.bitmap?.let { bitmap ->
                canvas.nativeCanvas.drawBitmap(bitmap, null, dst, paint)
            }
        }
    }

    private fun bake(layer: Int, rim: GlassRim, g: RimGeometry): RimEntry? = try {
        val pad = if (layer == LAYER_RING) ceil(rim.ringWidthPx).toInt() + 2 else 1
        val bw = g.width + 2 * pad
        val bh = g.height + 2 * pad
        if (bw <= 0 || bh <= 0) {
            null
        } else {
            val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val e = RectF(pad.toFloat(), pad.toFloat(), (pad + g.width).toFloat(), (pad + g.height).toFloat())
            val radii = FloatArray(8) { g.radiiQ[it] / 4f }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = android.graphics.Color.WHITE

            when (layer) {
                LAYER_RING -> {
                    val rw = rim.ringWidthPx
                    val ring = RectF(e)
                    ring.inset(-rw / 2f, -rw / 2f)
                    val ringRadii = FloatArray(8) { if (radii[it] > 0f) radii[it] + rw / 2f else 0f }
                    val path = Path()
                    path.addRoundRect(ring, ringRadii, Path.Direction.CW)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = rw
                    if (!rim.isEvenRing) {
                        paint.shader = ringSweep(rim, e)
                    } else {
                        paint.alpha = (255f * min(1f, rim.ringSides)).roundToInt()
                    }
                    canvas.drawPath(path, paint)
                }

                LAYER_STROKE -> {
                    val shape = Path()
                    shape.addRoundRect(e, radii, Path.Direction.CW)
                    drawInnerStroke(canvas, shape, rim.strokeWidthPx, paint)
                }

                else -> {
                    // the crescent: the shape with its copy shifted along the light clipped out
                    val shape = Path()
                    shape.addRoundRect(e, radii, Path.Direction.CW)
                    val shifted = Path()
                    shifted.addRoundRect(
                        e.left + g.offsetX,
                        e.top + g.offsetY,
                        e.right + g.offsetX,
                        e.bottom + g.offsetY,
                        radii,
                        Path.Direction.CW,
                    )
                    canvas.save()
                    canvas.clipOutPath(shifted)
                    canvas.drawPath(shape, paint)
                    canvas.restore()
                }
            }
            bitmap.prepareToDraw()

            val x1 = if (g.sliceX) pad + g.cornerL else pad + g.width / 2
            val x2 = x1 + if (g.sliceX) 2 else 1
            val y1 = if (g.sliceY) pad + g.cornerT else pad + g.height / 2
            val y2 = y1 + if (g.sliceY) 2 else 1
            val chunk = NinePatchBuilder.createChunk(x1, x2, y1, y2, 0, 0, 0, 0)
            val patch = try {
                NinePatch(bitmap, chunk, null)
            } catch (t: Throwable) {
                Log.e(TAG, "nine-patch mask failed, falling back to a bitmap", t)
                null
            }
            RimEntry(patch, bitmap, pad, bitmap.byteCount)
        }
    } catch (t: Throwable) {
        Log.e(TAG, "rim mask bake failed", t)
        null
    }

    /** The ring's strength around the shape, a(θ) = edge + (sides − edge)·|cos θ|^exp, the light's edge up. */
    private fun ringSweep(rim: GlassRim, e: RectF): SweepGradient {
        val n = 73
        val colors = IntArray(n)
        val positions = FloatArray(n)
        for (i in 0 until n) {
            val th = Math.toRadians(i * 5.0)
            val side = abs(cos(th)).pow(rim.ringExp.toDouble()).toFloat()
            val edge = if (sin(th) < 0) rim.ringTop else rim.ringBottom
            val a = (edge + (rim.ringSides - edge) * side).coerceIn(0f, 1f)
            colors[i] = (round(255f * a).toInt() shl 24) or 0xFFFFFF
            positions[i] = i / (n - 1f)
        }
        val sweep = SweepGradient(0f, 0f, colors, positions)
        val matrix = Matrix()
        // up to the light: the light from the top-left turns the axis to the left
        matrix.setRotate(-rim.lightAngleDeg)
        matrix.postScale(e.width() / max(1f, e.height()), 1f)
        matrix.postTranslate(e.centerX(), e.centerY())
        sweep.setLocalMatrix(matrix)
        return sweep
    }

    private fun drawInnerStroke(canvas: Canvas, shape: Path, width: Float, paint: Paint) {
        canvas.save()
        canvas.clipPath(shape)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width * 2f
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(shape, paint)
        canvas.restore()
    }

    private class RimEntry(
        val patch: NinePatch?,
        val bitmap: Bitmap?,
        val pad: Int,
        val bytes: Int,
    )

    private companion object {
        const val TAG = "GlassRimRenderer"
        const val CACHE_BYTES = 4 * 1024 * 1024
    }

    /** Masks are shared by every glass surface: a frame with the same geometry looks nothing up. */
    private object RimMaskCache {
        private val map = object : LinkedHashMap<Long, RimEntry>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, RimEntry>?): Boolean = false
        }
        private var bytes = 0

        fun get(key: Long): RimEntry? = synchronized(this) { map[key] }

        fun put(key: Long, entry: RimEntry) {
            synchronized(this) {
                map.put(key, entry)?.let { bytes -= it.bytes }
                bytes += entry.bytes
                val iterator = map.entries.iterator()
                while (bytes > CACHE_BYTES && iterator.hasNext()) {
                    val eldest = iterator.next()
                    bytes -= eldest.value.bytes
                    iterator.remove()
                }
            }
        }
    }
}
