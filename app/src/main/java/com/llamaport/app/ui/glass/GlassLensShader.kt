package com.llamaport.app.ui.glass

import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import kotlin.math.min
import kotlin.math.roundToInt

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
internal data class AdaptiveLensGeometry(
    val bevelPx: Float,
    val refractPx: Float,
    val rimBandMaxPx: Float,
)

/**
 * Scales bevel, refraction and rim glow down on small controls (< 110 dp) so a 42 dp
 * circular icon button keeps a crisp rim instead of turning entirely into bevel,
 * matching QWEA0/Liquid-Glass-Android's `adaptiveLensScale`.
 */
internal fun computeAdaptiveLensGeometry(
    widthPx: Float,
    heightPx: Float,
    density: Float,
    bevelDp: Float,
    refractPx: Float,
    rimGlowDp: Float,
): AdaptiveLensGeometry {
    val shortSide = min(widthPx, heightPx).coerceAtLeast(1f)
    val refPx = (110f * density).coerceAtLeast(1f)
    val rawBevel = bevelDp * density
    val rawRim = rimGlowDp * density

    val effBevel = min(rawBevel, shortSide * 0.30f).coerceAtLeast(2f)
    val smallScale = if (shortSide < refPx) (shortSide / refPx) else 1f
    val effRefract = min(refractPx, shortSide * 0.70f * smallScale).coerceAtLeast(0f)
    val effRim = min(rawRim, shortSide * 0.12f).coerceAtLeast(0f)
    return AdaptiveLensGeometry(
        bevelPx = effBevel,
        refractPx = effRefract,
        rimBandMaxPx = effRim,
    )
}

/**
 * Quantized key guarding `RenderEffect` / `RuntimeShader` rebuilds so static or slowly
 * changing frames reuse the exact same native `ComposeRenderEffect` at 120 Hz.
 */
@Immutable
internal data class LensUniformKey(
    val widthQ: Int,
    val heightQ: Int,
    val margin: Int,
    val blurHalfPx: Int,
    val tlQ: Int,
    val trQ: Int,
    val brQ: Int,
    val blQ: Int,
    val bevelQ: Int,
    val refractQ: Int,
    val falloffQ: Int,
    val dispersionQ: Int,
    val lightXQ: Int,
    val lightYQ: Int,
    val specQ: Int,
    val rimBandQ: Int,
    val tintArgb: Int,
    val adaptiveTint: Boolean,
    val isDark: Boolean,
    val dimQ: Int,
    val satQ: Int,
    val pressQ: Int,
) {
    companion object {
        fun from(
            widthPx: Float,
            heightPx: Float,
            margin: Int,
            blurRadiusPx: Float,
            radii: CornerRadiiPx,
            geometry: AdaptiveLensGeometry,
            falloff: Float,
            dispersion: Float,
            lightX: Float,
            lightY: Float,
            specularStrength: Float,
            tintArgb: Int,
            adaptiveTint: Boolean,
            isDark: Boolean,
            dimAmount: Float,
            saturationFactor: Float,
            press: Float,
        ): LensUniformKey = LensUniformKey(
            widthQ = widthPx.roundToInt(),
            heightQ = heightPx.roundToInt(),
            margin = margin,
            blurHalfPx = (blurRadiusPx * 2f).roundToInt(),
            tlQ = radii.tl.roundToInt(),
            trQ = radii.tr.roundToInt(),
            brQ = radii.br.roundToInt(),
            blQ = radii.bl.roundToInt(),
            bevelQ = geometry.bevelPx.roundToInt(),
            refractQ = geometry.refractPx.roundToInt(),
            falloffQ = (falloff * 20f).roundToInt(),
            dispersionQ = (dispersion * 100f).roundToInt(),
            lightXQ = (lightX * 125f).roundToInt(),
            lightYQ = (lightY * 125f).roundToInt(),
            specQ = (specularStrength * 50f).roundToInt(),
            rimBandQ = geometry.rimBandMaxPx.roundToInt(),
            tintArgb = tintArgb,
            adaptiveTint = adaptiveTint,
            isDark = isDark,
            dimQ = (dimAmount * 100f).roundToInt(),
            satQ = (saturationFactor * 50f).roundToInt(),
            pressQ = (press * 50f).roundToInt(),
        )
    }
}

/**
 * Per-component API 33+ AGSL Liquid Glass 2.0 effect cache ported from
 * QWEA0/Liquid-Glass-Android's `GlassLensRenderer.kt`.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class GlassLensEffectCache {

    companion object {
        private const val TAG = "GlassLensEffect"

        @Volatile
        private var shaderBroken = false

        val isSupported: Boolean
            get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !shaderBroken

        private const val LENS_AGSL = """
            uniform shader content;
            uniform float  margin;
            uniform float2 viewSize;
            uniform float4 radii;
            uniform float  bevel;
            uniform float  refractPx;
            uniform float  falloff;
            uniform float2 sampleLo;
            uniform float2 sampleHi;
            uniform float  dispersion;
            uniform float2 lightDir;
            uniform float  specStrength;
            uniform float  rimBandMax;
            uniform float4 tintColor;
            uniform float  adaptiveTint;
            uniform float  isDarkTheme;
            uniform float  dimAmount;
            uniform float  satFactor;
            uniform float  press;

            half4 main(float2 coord) {
                float2 p = coord - float2(margin, margin);
                if (p.x < 0.0 || p.y < 0.0 || p.x > viewSize.x || p.y > viewSize.y) {
                    return half4(0.0);
                }

                float2 halfSize = viewSize * 0.5;
                float2 localP = p - halfSize;
                float rx = (localP.x > 0.0) ? ((localP.y > 0.0) ? radii.z : radii.y) : ((localP.y > 0.0) ? radii.w : radii.x);
                float2 q = abs(localP) - halfSize + rx;
                float d = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - rx;

                float cov = clamp(0.5 - d / 1.5, 0.0, 1.0);
                if (cov <= 0.004) {
                    return half4(0.0);
                }

                float2 s = float2(localP.x >= 0.0 ? 1.0 : -1.0, localP.y >= 0.0 ? 1.0 : -1.0);
                float2 n;
                if (q.x > 0.0 && q.y > 0.0) {
                    n = s * normalize(q);
                } else if (q.x > q.y) {
                    n = float2(s.x, 0.0);
                } else {
                    n = float2(0.0, s.y);
                }

                float t = clamp(-d / max(bevel, 1.0), 0.0, 1.0);
                float edge = 1.0 - t;
                float slope;
                if (abs(falloff - 2.0) < 0.05) {
                    float inv = 1.0 / (1.0 + 4.0 * t);
                    slope = (inv * inv - 0.04) * 1.0416667;
                } else if (falloff > 0.001) {
                    float gB = pow(5.0, -falloff);
                    slope = (pow(1.0 + 4.0 * t, -falloff) - gB) / (1.0 - gB);
                } else {
                    slope = edge * edge;
                }

                float refr = refractPx * (1.0 + 0.55 * press);
                float2 offset = n * (-slope * refr);

                float2 cG = clamp(coord + offset, sampleLo, sampleHi);
                float3 col;
                if (dispersion > 0.005 && slope > 0.002) {
                    float2 cR = clamp(coord + offset * (1.0 - dispersion * slope), sampleLo, sampleHi);
                    float2 cB = clamp(coord + offset * (1.0 + dispersion * slope), sampleLo, sampleHi);
                    col = float3(
                        content.eval(cR).r,
                        content.eval(cG).g,
                        content.eval(cB).b
                    );
                } else {
                    col = content.eval(cG).rgb;
                }

                // Vibrancy saturation curve
                float lum = dot(col, float3(0.2126, 0.7152, 0.0722));
                if (satFactor <= 1.0) {
                    col = mix(float3(lum), col, satFactor);
                } else {
                    float satNow = max(col.r, max(col.g, col.b)) - min(col.r, min(col.g, col.b));
                    float room = 1.0 - smoothstep(0.2, 0.85, satNow);
                    float hl = 1.0 - smoothstep(0.75, 0.98, lum);
                    float amount = 1.0 + (satFactor - 1.0) * mix(0.3, 1.0, room * hl);
                    col = clamp(mix(float3(lum), col, amount), float3(0.0), float3(1.0));
                }

                // Adaptive luminance tint + surface body tint
                if (adaptiveTint > 0.5) {
                    float lumT = dot(col, float3(0.2126, 0.7152, 0.0722));
                    if (isDarkTheme > 0.5) {
                        float lift = mix(0.14, 0.04, smoothstep(0.15, 0.75, lumT));
                        col = mix(col, tintColor.rgb, max(tintColor.a * 0.75, lift * tintColor.a * 2.2));
                    } else {
                        float frost = mix(0.08, 0.24, smoothstep(0.25, 0.85, lumT));
                        col = mix(col, tintColor.rgb, max(tintColor.a * 0.85, frost * tintColor.a * 1.8));
                    }
                } else {
                    col = mix(col, tintColor.rgb, tintColor.a);
                }
                col = col * (1.0 - dimAmount);

                // Dual-lobe 30°/210° specular rim highlight + inward glow
                float facing = dot(n, -lightDir);
                float fPos = max(facing, 0.0);
                float fNeg = max(-facing, 0.0);
                float fPos2 = fPos * fPos;
                float fNeg2 = fNeg * fNeg;
                float lobeF = fPos2 * fPos2;
                float lobeB = fNeg2 * fNeg2;

                float hair = clamp(1.0 - abs(d + 1.0) / 2.0, 0.0, 1.0) * cov;
                float glow = 0.0;
                if (rimBandMax > 1.5) {
                    float bandW = clamp(bevel * 0.3, 2.0, rimBandMax);
                    float glowIn = clamp((-d - 1.0) / 2.0, 0.0, 1.0);
                    float gLin = clamp(1.0 - (-d - 3.0) / bandW, 0.0, 1.0);
                    glow = glowIn * (gLin * sqrt(gLin)) * cov;
                }
                float specAmt = (hair * 0.55 * (lobeF + lobeB) + glow * 0.12 * lobeF)
                                * specStrength * (1.0 - 0.30 * press);

                if (isDarkTheme > 0.5) {
                    col += float3(specAmt);
                } else {
                    float brightBg = smoothstep(0.76, 0.96, lum);
                    col += float3(specAmt * (1.0 - 0.55 * brightBg));
                    col -= float3(hair * 0.10 * (lobeF + lobeB) * specStrength * brightBg);
                }

                col = clamp(col, float3(0.0), float3(1.0));
                return half4(half3(col * cov), half(cov));
            }
        """
    }

    private var shader: RuntimeShader? = null
    private var lastKey: LensUniformKey? = null
    private var cachedEffect: ComposeRenderEffect? = null

    fun getOrBuild(
        key: LensUniformKey,
        widthPx: Float,
        heightPx: Float,
        margin: Int,
        blurRadiusPx: Float,
        radii: CornerRadiiPx,
        geometry: AdaptiveLensGeometry,
        falloff: Float,
        dispersion: Float,
        lightX: Float,
        lightY: Float,
        specularStrength: Float,
        tintArgb: Int,
        adaptiveTint: Boolean,
        isDark: Boolean,
        dimAmount: Float,
        saturationFactor: Float,
        press: Float,
        includeBlur: Boolean = true,
    ): ComposeRenderEffect? {
        if (shaderBroken) return null
        if (key == lastKey && cachedEffect != null) return cachedEffect

        val sh = shader ?: try {
            RuntimeShader(LENS_AGSL).also { shader = it }
        } catch (t: Throwable) {
            Log.e(TAG, "Lens AGSL compile failed, falling back permanently", t)
            shaderBroken = true
            return null
        }

        return try {
            val loX = margin + 1f
            val loY = margin + 1f
            val hiX = (margin + widthPx - 1f).coerceAtLeast(loX)
            val hiY = (margin + heightPx - 1f).coerceAtLeast(loY)

            sh.setFloatUniform("margin", margin.toFloat())
            sh.setFloatUniform("viewSize", widthPx, heightPx)
            sh.setFloatUniform("radii", radii.tl, radii.tr, radii.br, radii.bl)
            sh.setFloatUniform("bevel", geometry.bevelPx)
            sh.setFloatUniform("refractPx", geometry.refractPx)
            sh.setFloatUniform("falloff", falloff)
            sh.setFloatUniform("sampleLo", loX, loY)
            sh.setFloatUniform("sampleHi", hiX, hiY)
            sh.setFloatUniform("dispersion", dispersion)
            sh.setFloatUniform("lightDir", lightX, lightY)
            sh.setFloatUniform("specStrength", specularStrength)
            sh.setFloatUniform("rimBandMax", geometry.rimBandMaxPx)
            sh.setFloatUniform(
                "tintColor",
                Color.red(tintArgb) / 255f,
                Color.green(tintArgb) / 255f,
                Color.blue(tintArgb) / 255f,
                Color.alpha(tintArgb) / 255f,
            )
            sh.setFloatUniform("adaptiveTint", if (adaptiveTint) 1f else 0f)
            sh.setFloatUniform("isDarkTheme", if (isDark) 1f else 0f)
            sh.setFloatUniform("dimAmount", dimAmount)
            sh.setFloatUniform("satFactor", saturationFactor)
            sh.setFloatUniform("press", press)

            val lens = RenderEffect.createRuntimeShaderEffect(sh, "content")
            val nativeEffect = if (includeBlur && blurRadiusPx > 0.5f) {
                RenderEffect.createChainEffect(
                    lens,
                    RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP),
                )
            } else {
                lens
            }
            nativeEffect.asComposeRenderEffect().also {
                lastKey = key
                cachedEffect = it
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Lens RenderEffect build failed, falling back permanently", t)
            shaderBroken = true
            cachedEffect = null
            lastKey = null
            null
        }
    }
}

/**
 * Simple API 31–32 hardware blur cache (fallback when `RuntimeShader` is unavailable).
 */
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
