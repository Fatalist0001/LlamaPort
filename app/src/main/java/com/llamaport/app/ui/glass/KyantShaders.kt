package com.llamaport.app.ui.glass

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * AGSL shaders adapted from Kyant0/AndroidLiquidGlass (`backdrop`, Apache License 2.0)
 * for native Compose RenderEffect integration on Android API 33+.
 */
internal object KyantShaders {
    private const val TAG = "KyantShaders"

    @Volatile
    var shaderBroken: Boolean = false

    private const val ROUNDED_RECT_SDF = """
        float radiusAt(float2 centeredCoord, float4 radii) {
            if (centeredCoord.x >= 0.0) {
                if (centeredCoord.y <= 0.0) return radii.y;
                else return radii.z;
            } else {
                if (centeredCoord.y <= 0.0) return radii.x;
                else return radii.w;
            }
        }

        float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            float outside = length(max(cornerCoord, 0.0)) - radius;
            float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
            return outside + inside;
        }

        float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
                float2 clamped = max(cornerCoord, 0.0);
                float len = length(clamped);
                if (len < 0.0001) return float2(0.0, -1.0);
                return sign(coord) * (clamped / len);
            } else {
                float gradX = step(cornerCoord.y, cornerCoord.x);
                return sign(coord) * float2(gradX, 1.0 - gradX);
            }
        }
    """

    const val REFRACTION_AGSL = """
        uniform shader content;
        uniform float2 size;
        uniform float2 offset;
        uniform float4 cornerRadii;
        uniform float  refractionHeight;
        uniform float  refractionAmount;
        uniform float  depthEffect;
        uniform float2 sampleLo;
        uniform float2 sampleHi;

        $ROUNDED_RECT_SDF

        float circleMap(float x) {
            return 1.0 - sqrt(max(0.0, 1.0 - x * x));
        }

        half4 main(float2 coord) {
            float2 halfSize = size * 0.5;
            float2 centeredCoord = (coord + offset) - halfSize;
            float radius = radiusAt(centeredCoord, cornerRadii);

            float sd = sdRoundedRect(centeredCoord, halfSize, radius);
            if (-sd >= refractionHeight) {
                return content.eval(clamp(coord, sampleLo, sampleHi));
            }
            sd = min(sd, 0.0);

            float d = circleMap(1.0 - (-sd / max(refractionHeight, 1.0))) * refractionAmount;
            float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
            float2 g = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
            float cLen = length(centeredCoord);
            if (depthEffect > 0.001 && cLen > 0.001) {
                g = normalize(g + depthEffect * (centeredCoord / cLen));
            }

            float2 refractedCoord = clamp(coord + d * g, sampleLo, sampleHi);
            return content.eval(refractedCoord);
        }
    """

    const val REFRACTION_DISPERSION_AGSL = """
        uniform shader content;
        uniform float2 size;
        uniform float2 offset;
        uniform float4 cornerRadii;
        uniform float  refractionHeight;
        uniform float  refractionAmount;
        uniform float  depthEffect;
        uniform float  chromaticAberration;
        uniform float2 sampleLo;
        uniform float2 sampleHi;

        $ROUNDED_RECT_SDF

        float circleMap(float x) {
            return 1.0 - sqrt(max(0.0, 1.0 - x * x));
        }

        half4 main(float2 coord) {
            float2 halfSize = size * 0.5;
            float2 centeredCoord = (coord + offset) - halfSize;
            float radius = radiusAt(centeredCoord, cornerRadii);

            float sd = sdRoundedRect(centeredCoord, halfSize, radius);
            if (-sd >= refractionHeight) {
                return content.eval(clamp(coord, sampleLo, sampleHi));
            }
            sd = min(sd, 0.0);

            float d = circleMap(1.0 - (-sd / max(refractionHeight, 1.0))) * refractionAmount;
            float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
            float2 g = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
            float cLen = length(centeredCoord);
            if (depthEffect > 0.001 && cLen > 0.001) {
                g = normalize(g + depthEffect * (centeredCoord / cLen));
            }

            float2 refractedCoord = coord + d * g;
            float denom = max(halfSize.x * halfSize.y, 1.0);
            float dispersionIntensity = chromaticAberration * ((centeredCoord.x * centeredCoord.y) / denom);
            float2 dispersedCoord = d * g * dispersionIntensity;

            half4 color = half4(0.0);

            half4 red = content.eval(clamp(refractedCoord + dispersedCoord, sampleLo, sampleHi));
            color.r += red.r / 3.5;
            color.a += red.a / 7.0;

            half4 orange = content.eval(clamp(refractedCoord + dispersedCoord * (2.0 / 3.0), sampleLo, sampleHi));
            color.r += orange.r / 3.5;
            color.g += orange.g / 7.0;
            color.a += orange.a / 7.0;

            half4 yellow = content.eval(clamp(refractedCoord + dispersedCoord * (1.0 / 3.0), sampleLo, sampleHi));
            color.r += yellow.r / 3.5;
            color.g += yellow.g / 3.5;
            color.a += yellow.a / 7.0;

            half4 green = content.eval(clamp(refractedCoord, sampleLo, sampleHi));
            color.g += green.g / 3.5;
            color.a += green.a / 7.0;

            half4 cyan = content.eval(clamp(refractedCoord - dispersedCoord * (1.0 / 3.0), sampleLo, sampleHi));
            color.g += cyan.g / 3.5;
            color.b += cyan.b / 3.0;
            color.a += cyan.a / 7.0;

            half4 blue = content.eval(clamp(refractedCoord - dispersedCoord * (2.0 / 3.0), sampleLo, sampleHi));
            color.b += blue.b / 3.0;
            color.a += blue.a / 7.0;

            half4 purple = content.eval(clamp(refractedCoord - dispersedCoord, sampleLo, sampleHi));
            color.r += purple.r / 7.0;
            color.b += purple.b / 3.0;
            color.a += purple.a / 7.0;

            return color;
        }
    """

    const val DEFAULT_HIGHLIGHT_AGSL = """
        uniform float2 size;
        uniform float4 cornerRadii;
        layout(color) uniform half4 color;
        uniform float  angle;
        uniform float  falloff;

        $ROUNDED_RECT_SDF

        half4 main(float2 coord) {
            float2 halfSize = size * 0.5;
            float2 centeredCoord = coord - halfSize;
            float radius = radiusAt(centeredCoord, cornerRadii);

            float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
            float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius);
            float2 normal = float2(cos(angle), sin(angle));
            float d = dot(grad, normal);
            float intensity = pow(abs(d), max(falloff, 0.05));
            return color * intensity;
        }
    """

    const val INTERACTIVE_GLOW_AGSL = """
        layout(color) uniform half4 color;
        uniform float  radius;
        uniform float2 position;

        half4 main(float2 coord) {
            float dist = distance(coord, position);
            float intensity = smoothstep(radius, radius * 0.35, dist);
            return color * intensity;
        }
    """

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun compileOrNull(source: String): RuntimeShader? {
        if (shaderBroken) return null
        return try {
            RuntimeShader(source)
        } catch (t: Throwable) {
            Log.e(TAG, "AGSL compile failed, falling back permanently", t)
            shaderBroken = true
            null
        }
    }

    /** Vibrancy color matrix from Kyant0/AndroidLiquidGlass ColorFilter.kt. */
    fun createVibrancyColorMatrix(saturation: Float = 1.4f): ColorMatrix {
        val invSat = 1f - saturation
        val r = 0.213f * invSat
        val g = 0.715f * invSat
        val b = 0.072f * invSat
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

@Immutable
internal data class KyantLensGeometry(
    val refractionHeightPx: Float,
    val refractionAmountPx: Float,
)

/**
 * Keeps refraction meniscus proportional on small 42–48 dp circular/pill buttons
 * while preserving full meniscus depth on larger cards and containers.
 */
internal fun computeKyantLensGeometry(
    widthPx: Float,
    heightPx: Float,
    density: Float,
    refractionHeightDp: Float,
    refractionAmountDp: Float,
): KyantLensGeometry {
    val shortSide = min(widthPx, heightPx).coerceAtLeast(1f)
    val rawH = (refractionHeightDp * density).coerceAtLeast(2f)
    val rawA = (refractionAmountDp * density).coerceAtLeast(0f)
    val effH = min(rawH, shortSide * 0.45f).coerceAtLeast(2f)
    val effA = min(rawA, shortSide * 0.65f).coerceAtLeast(0f)
    return KyantLensGeometry(
        refractionHeightPx = effH,
        refractionAmountPx = effA,
    )
}

@Immutable
internal data class KyantEffectKey(
    val widthQ: Int,
    val heightQ: Int,
    val padding: Int,
    val blurHalfPx: Int,
    val tlQ: Int,
    val trQ: Int,
    val brQ: Int,
    val blQ: Int,
    val refractHQ: Int,
    val refractAQ: Int,
    val depthQ: Int,
    val dispersionQ: Int,
    val vibrancy: Boolean,
) {
    companion object {
        fun from(
            widthPx: Float,
            heightPx: Float,
            padding: Int,
            blurRadiusPx: Float,
            radii: CornerRadiiPx,
            geometry: KyantLensGeometry,
            depthEffect: Float,
            dispersion: Float,
            vibrancy: Boolean,
        ): KyantEffectKey = KyantEffectKey(
            widthQ = widthPx.roundToInt(),
            heightQ = heightPx.roundToInt(),
            padding = padding,
            blurHalfPx = (blurRadiusPx * 2f).roundToInt(),
            tlQ = radii.tl.roundToInt(),
            trQ = radii.tr.roundToInt(),
            brQ = radii.br.roundToInt(),
            blQ = radii.bl.roundToInt(),
            refractHQ = geometry.refractionHeightPx.roundToInt(),
            refractAQ = geometry.refractionAmountPx.roundToInt(),
            depthQ = (depthEffect * 50f).roundToInt(),
            dispersionQ = (dispersion * 50f).roundToInt(),
            vibrancy = vibrancy,
        )
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class KyantEffectCache {
    private var plainShader: RuntimeShader? = null
    private var dispersionShader: RuntimeShader? = null
    private val vibrancyFilter by lazy {
        ColorMatrixColorFilter(KyantShaders.createVibrancyColorMatrix(1.4f))
    }

    private var lastKey: KyantEffectKey? = null
    private var cachedEffect: ComposeRenderEffect? = null

    fun getOrBuild(
        key: KyantEffectKey,
        widthPx: Float,
        heightPx: Float,
        padding: Int,
        blurRadiusPx: Float,
        radii: CornerRadiiPx,
        geometry: KyantLensGeometry,
        depthEffect: Float,
        dispersion: Float,
        vibrancy: Boolean,
    ): ComposeRenderEffect? {
        if (KyantShaders.shaderBroken) return null
        if (key == lastKey && cachedEffect != null) return cachedEffect

        val useDispersion = dispersion > 0.02f && geometry.refractionAmountPx > 0.5f
        val shader = if (useDispersion) {
            dispersionShader ?: KyantShaders.compileOrNull(KyantShaders.REFRACTION_DISPERSION_AGSL)
                ?.also { dispersionShader = it }
        } else {
            plainShader ?: KyantShaders.compileOrNull(KyantShaders.REFRACTION_AGSL)
                ?.also { plainShader = it }
        } ?: return null

        return try {
            val recW = widthPx + 2f * padding
            val recH = heightPx + 2f * padding
            val loX = 1f
            val loY = 1f
            val hiX = (recW - 1f).coerceAtLeast(loX)
            val hiY = (recH - 1f).coerceAtLeast(loY)

            shader.setFloatUniform("size", widthPx, heightPx)
            shader.setFloatUniform("offset", -padding.toFloat(), -padding.toFloat())
            shader.setFloatUniform("cornerRadii", radii.tl, radii.tr, radii.br, radii.bl)
            shader.setFloatUniform("refractionHeight", geometry.refractionHeightPx)
            shader.setFloatUniform("refractionAmount", -geometry.refractionAmountPx)
            shader.setFloatUniform("depthEffect", depthEffect)
            shader.setFloatUniform("sampleLo", loX, loY)
            shader.setFloatUniform("sampleHi", hiX, hiY)
            if (useDispersion) {
                shader.setFloatUniform("chromaticAberration", dispersion)
            }

            var inner: RenderEffect? = if (vibrancy) {
                RenderEffect.createColorFilterEffect(vibrancyFilter)
            } else {
                null
            }

            if (blurRadiusPx > 0.5f) {
                val blur = RenderEffect.createBlurEffect(
                    blurRadiusPx,
                    blurRadiusPx,
                    Shader.TileMode.CLAMP,
                )
                inner = if (inner != null) {
                    RenderEffect.createChainEffect(blur, inner)
                } else {
                    blur
                }
            }

            val lens = if (geometry.refractionAmountPx > 0.5f) {
                if (inner != null) {
                    RenderEffect.createChainEffect(
                        RenderEffect.createRuntimeShaderEffect(shader, "content"),
                        inner,
                    )
                } else {
                    RenderEffect.createRuntimeShaderEffect(shader, "content")
                }
            } else {
                inner
            }

            lens?.asComposeRenderEffect()?.also {
                lastKey = key
                cachedEffect = it
            }
        } catch (t: Throwable) {
            Log.e("KyantEffectCache", "RenderEffect build failed, falling back", t)
            KyantShaders.shaderBroken = true
            cachedEffect = null
            lastKey = null
            null
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class KyantHighlightCache {
    private var shader: RuntimeShader? = null
    private var lastW = -1
    private var lastH = -1
    private var lastAngleQ = Int.MIN_VALUE
    private var lastColorArgb = 0
    private var lastFalloffQ = -1
    private var lastTl = -1
    private var lastTr = -1
    private var lastBr = -1
    private var lastBl = -1

    fun shaderOrNull(
        widthPx: Float,
        heightPx: Float,
        radii: CornerRadiiPx,
        color: Color,
        angleRad: Float,
        falloff: Float,
    ): RuntimeShader? {
        if (KyantShaders.shaderBroken) return null
        val sh = shader ?: KyantShaders.compileOrNull(KyantShaders.DEFAULT_HIGHLIGHT_AGSL)
            ?.also { shader = it } ?: return null

        val wQ = widthPx.roundToInt()
        val hQ = heightPx.roundToInt()
        val aQ = (angleRad * 100f).roundToInt()
        val cArgb = color.toArgb()
        val fQ = (falloff * 20f).roundToInt()
        val tl = radii.tl.roundToInt()
        val tr = radii.tr.roundToInt()
        val br = radii.br.roundToInt()
        val bl = radii.bl.roundToInt()

        if (wQ != lastW || hQ != lastH || aQ != lastAngleQ || cArgb != lastColorArgb ||
            fQ != lastFalloffQ || tl != lastTl || tr != lastTr || br != lastBr || bl != lastBl
        ) {
            sh.setFloatUniform("size", widthPx, heightPx)
            sh.setFloatUniform("cornerRadii", radii.tl, radii.tr, radii.br, radii.bl)
            sh.setColorUniform(
                "color",
                android.graphics.Color.valueOf(
                    color.red,
                    color.green,
                    color.blue,
                    color.alpha,
                ),
            )
            sh.setFloatUniform("angle", angleRad)
            sh.setFloatUniform("falloff", falloff)
            lastW = wQ
            lastH = hQ
            lastAngleQ = aQ
            lastColorArgb = cArgb
            lastFalloffQ = fQ
            lastTl = tl
            lastTr = tr
            lastBr = br
            lastBl = bl
        }
        return sh
    }
}

@RequiresApi(Build.VERSION_CODES.S)
internal class BlurOnlyEffectCache {
    private var lastBlurHalfPx = -1
    private var cachedEffect: ComposeRenderEffect? = null

    fun getOrBuild(blurRadiusPx: Float): ComposeRenderEffect? {
        if (blurRadiusPx <= 0.5f) return null
        val q = (blurRadiusPx * 2f).roundToInt()
        if (q == lastBlurHalfPx && cachedEffect != null) return cachedEffect
        return RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP)
            .asComposeRenderEffect()
            .also {
                lastBlurHalfPx = q
                cachedEffect = it
            }
    }
}
