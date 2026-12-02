package com.llamaport.app.ui.glass

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The liquid-glass lens of exteraless (`blur3/LiquidGlassEffect` + `liquid_glass_shader.agsl`,
 * GPLv3), ported to a Compose `RenderEffect`.
 *
 * The edge is a quarter-round bevel of radius [thickness]: its surface normal goes
 * from parallel to the screen at the border to straight up one thickness inside.
 * The shader bends the backdrop along that normal with Snell's law (index of
 * refraction [ior]) and composites the tint over the result in the same pass.
 *
 * The shader works in the pixels of the recorded layer, so the sizes of the shape
 * are passed in those pixels; the layer is exactly the element plus [LENS_PADDING]
 * on each side, which also gives the edge room for its anti-aliasing.
 */
internal object ExteraLens {

    /** Layers are recorded this much larger than the element on every side. */
    const val LENS_PADDING: Int = 4

    internal const val TAG = "ExteraLens"

    @Volatile
    var broken: Boolean = false
        private set

    fun markBroken() {
        broken = true
    }

    fun createShaderOrNull(): RuntimeShader? {
        if (broken) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return try {
            RuntimeShader(AGSL)
        } catch (t: Throwable) {
            Log.e(TAG, "AGSL compile failed, the lens falls back to the blur", t)
            broken = true
            null
        }
    }

    private const val AGSL = """
uniform shader img;

uniform float2 center;
uniform float2 size;
uniform float4 radius;
uniform float thickness;
uniform float refract_index;
uniform float refract_intensity;
uniform float4 foreground_color_premultiplied;

half sdfRect(half2 p, half4 r) {
  r.xy = (p.x > 0.0) ? r.xy : r.zw;
  r.x  = (p.y > 0.0) ? r.x  : r.y;
  half2 q = abs(p) - size + r.x;
  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r.x;
}

half4 srcOver(half4 src, half4 dst) {
    half3 outRGB = (src.rgb + dst.rgb * (1.0 - src.a));
    float outA = src.a + (1.0 - src.a) * dst.a;
    return half4(outRGB, outA);
}

half4 main(in float2 fragCoord) {
  half2 p = fragCoord - center;
  half sdRaw = sdfRect(p, radius);
  half2 uv = fragCoord;
  // past the edge the lens goes on as at the edge: the outline clips it, but a
  // downsampled glass is upscaled over it
  half sd = min(sdRaw, 0.0);
  half sdX = sdfRect(p + half2(1.0, 0.0), radius);
  half sdY = sdfRect(p + half2(0.0, 1.0), radius);

  half n_cos = max(thickness + sd, 0.0) / thickness;
  half n_cos2 = n_cos * n_cos;
  half n_sin = sqrt(1.0 - n_cos2);
  half3 normal = normalize(half3((sdX - sdRaw) * n_cos, (sdY - sdRaw) * n_cos, n_sin));

  half3 refract_vec = refract(half3(0.0, 0.0, -1.0), normal, 1.0 / refract_index);
  half h = sd < -thickness ? thickness : sqrt(sd * (-2.0 * thickness - sd));
  half refract_length = (h + 8.0 * thickness) / -refract_vec.z;

  uv += refract_vec.xy * refract_length * refract_intensity;
  // on a small shape the edge samples past the far side: stay within the shape,
  // whatever the grid of a downsampled node
  uv = clamp(uv, center - size + 0.5, center + size - 0.5);

  return srcOver(half4(foreground_color_premultiplied), img.eval(uv));
}
"""
}

/** What the cached [ComposeRenderEffect] depends on; everything is quantized so jitter does not rebuild it. */
internal data class LensKey(
    val widthQ: Int,
    val heightQ: Int,
    val padding: Int,
    val downsample: Int,
    val radiiQ: IntArray,
    val thicknessQ: Int,
    val intensityQ: Int,
    val iorQ: Int,
    val tintArgb: Int,
    val saturationQ: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LensKey) return false
        return widthQ == other.widthQ &&
            heightQ == other.heightQ &&
            padding == other.padding &&
            downsample == other.downsample &&
            thicknessQ == other.thicknessQ &&
            intensityQ == other.intensityQ &&
            iorQ == other.iorQ &&
            tintArgb == other.tintArgb &&
            saturationQ == other.saturationQ &&
            radiiQ.contentEquals(other.radiiQ)
    }

    override fun hashCode(): Int {
        var result = widthQ
        result = 31 * result + heightQ
        result = 31 * result + padding
        result = 31 * result + downsample
        result = 31 * result + radiiQ.contentHashCode()
        result = 31 * result + thicknessQ
        result = 31 * result + intensityQ
        result = 31 * result + iorQ
        result = 31 * result + tintArgb
        result = 31 * result + saturationQ
        return result
    }
}

/**
 * Thickness of the lens: the requested dp, capped so a 36 dp button does not turn
 * into a ball and a 72 dp bar still reads as glass. 1/5 is the reference's cap.
 */
internal fun lensThicknessPx(widthPx: Float, heightPx: Float, density: Float, thicknessDp: Float): Float {
    val requested = (thicknessDp * density).coerceAtLeast(1f)
    val cap = min(widthPx, heightPx) / 5f
    return max(min(requested, cap), 1f)
}

/** Snell's law with the tint composited in the same pass; one texture fetch per pixel. */
internal class LensEffectCache {

    private var key: LensKey? = null
    private var effect: ComposeRenderEffect? = null

    fun getOrBuild(
        key: LensKey,
        shader: RuntimeShader,
        widthPx: Float,
        heightPx: Float,
        radii: CornerRadiiPx,
        thicknessPx: Float,
        intensity: Float,
        ior: Float,
        tint: Color,
        saturation: Float,
        downsample: Int,
    ): ComposeRenderEffect? {
        if (key == this.key && effect != null) return effect
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null

        return try {
            val padding = key.padding.toFloat()
            val scale = 1f / downsample.coerceAtLeast(1)
            val tintArgb = tint.toArgb()
            val alpha = android.graphics.Color.alpha(tintArgb) / 255f
            val red = android.graphics.Color.red(tintArgb) / 255f * alpha
            val green = android.graphics.Color.green(tintArgb) / 255f * alpha
            val blue = android.graphics.Color.blue(tintArgb) / 255f * alpha

            // The shader works in the pixels of the recorded layer, which may be
            // downsampled: every size is scaled together with it.
            shader.setFloatUniform("center", (padding + widthPx / 2f) * scale, (padding + heightPx / 2f) * scale)
            shader.setFloatUniform("size", widthPx / 2f * scale, heightPx / 2f * scale)
            // (bottom-right, top-right, bottom-left, top-left) as the shader reads them
            shader.setFloatUniform("radius", radii.br * scale, radii.tr * scale, radii.bl * scale, radii.tl * scale)
            shader.setFloatUniform("thickness", thicknessPx * scale)
            shader.setFloatUniform("refract_index", ior)
            shader.setFloatUniform("refract_intensity", intensity)
            shader.setFloatUniform("foreground_color_premultiplied", red, green, blue, alpha)

            val lens = RenderEffect.createRuntimeShaderEffect(shader, "img")
            val inner = if (saturation > 1.01f || saturation < 0.99f) {
                RenderEffect.createColorFilterEffect(
                    ColorMatrixColorFilter(saturationMatrix(saturation)),
                )
            } else {
                null
            }
            val chained = if (inner != null) RenderEffect.createChainEffect(lens, inner) else lens

            chained.asComposeRenderEffect().also {
                this.key = key
                effect = it
            }
        } catch (t: Throwable) {
            Log.e(ExteraLens.TAG, "RenderEffect build failed, falling back", t)
            ExteraLens.markBroken()
            effect = null
            this.key = null
            null
        }
    }

    private fun saturationMatrix(saturation: Float): ColorMatrix {
        val inv = 1f - saturation
        val r = 0.213f * inv
        val g = 0.715f * inv
        val b = 0.072f * inv
        return ColorMatrix(
            floatArrayOf(
                r + saturation, g, b, 0f, 0f,
                r, g + saturation, b, 0f, 0f,
                r, g, b + saturation, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }
}

internal fun lensKey(
    widthPx: Float,
    heightPx: Float,
    padding: Int,
    radii: CornerRadiiPx,
    thicknessPx: Float,
    intensity: Float,
    ior: Float,
    tint: Color,
    saturation: Float,
    downsample: Int,
): LensKey = LensKey(
    widthQ = widthPx.roundToInt(),
    heightQ = heightPx.roundToInt(),
    padding = padding,
    downsample = downsample,
    radiiQ = intArrayOf(
        (radii.tl * 4f).roundToInt(),
        (radii.tr * 4f).roundToInt(),
        (radii.br * 4f).roundToInt(),
        (radii.bl * 4f).roundToInt(),
    ),
    thicknessQ = (thicknessPx * 4f).roundToInt(),
    intensityQ = (intensity * 100f).roundToInt(),
    iorQ = (ior * 100f).roundToInt(),
    tintArgb = tint.toArgb(),
    saturationQ = (saturation * 100f).roundToInt(),
)
