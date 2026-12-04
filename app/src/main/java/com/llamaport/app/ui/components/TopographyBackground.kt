package com.llamaport.app.ui.components

import android.graphics.BitmapShader
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.imageResource
import com.llamaport.app.R
import com.llamaport.app.ui.motion.LocalReducedMotion
import com.llamaport.app.ui.theme.ObsidianTheme
import kotlin.math.floor
import kotlin.math.max

/** A full, seamless deformation cycle takes this much actual message scrolling. */
private const val SCROLL_CYCLE_DP = 12_000.0

/** Scroll distance, never a clock: an opposite delta restores the same picture. */
@Stable
internal class TopographyMotionState {
    private var travel = 0.0
    var phase by mutableFloatStateOf(0f)
        private set

    fun scrollBy(deltaDp: Float) {
        if (!deltaDp.isFinite() || deltaDp == 0f) return
        val next = travel + deltaDp / SCROLL_CYCLE_DP
        travel = next - floor(next)
        phase = travel.toFloat()
    }
}

/** Scroll-driven procedural contours, with a static texture on older renderers. */
@Composable
internal fun TopographyCanvas(
    motion: TopographyMotionState?,
    modifier: Modifier = Modifier,
) {
    val palette = ObsidianTheme.palette
    val reduced = LocalReducedMotion.current
    val procedural = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) TopographyShader.createOrNull() else null
    }
    val background = (if (palette.isDark) Color.Black else palette.background).toArgb()
    val contour = (if (palette.isDark) Color.White else palette.textSecondary).toArgb()
    val bitmap = ImageBitmap.imageResource(R.drawable.obsidian_topography).asAndroidBitmap()
    val shader = remember(bitmap) { BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
    val matrix = remember { Matrix() }
    val paint = remember(shader, palette) {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            this.shader = shader
            if (!palette.isDark) {
                val background = palette.background
                val line = palette.textSecondary
                colorFilter = ColorMatrixColorFilter(floatArrayOf(
                    line.red - background.red, 0f, 0f, 0f, background.red * 255f,
                    0f, line.green - background.green, 0f, 0f, background.green * 255f,
                    0f, 0f, line.blue - background.blue, 0f, background.blue * 255f,
                    0f, 0f, 0f, 1f, 0f,
                ))
            }
        }
    }
    Canvas(modifier.graphicsLayer()) {
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && procedural != null && native.isHardwareAccelerated) {
                // This is the only observation of scroll phase: no list recomposition.
                val phase = if (reduced) 0f else motion?.phase ?: 0f
                procedural.draw(native, size.width, size.height, density, phase, background, contour)
            } else {
                // AGSL needs API 33 and a hardware Canvas. Keep the fallback anchored.
                val scale = max(size.width / bitmap.width, size.height / bitmap.height)
                matrix.setScale(scale, scale)
                shader.setLocalMatrix(matrix)
                native.drawRect(0f, 0f, size.width, size.height, paint)
            }
        }
    }
}
