package com.llamaport.app.ui.glass

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.RenderEffect as ComposeRenderEffect
import kotlin.math.roundToInt

/** Caches the blur of the shared backdrop layer: one effect per quantized radius. */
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
