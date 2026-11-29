package com.llamaport.app.ui.glass

import android.graphics.Color as AndroidColor
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.llamaport.app.ui.motion.LocalReducedMotion
import com.llamaport.app.ui.theme.ObsidianPalette
import com.llamaport.app.ui.theme.ObsidianTheme
import kotlin.math.ceil
import kotlin.math.min

private const val BLUR_DOWNSAMPLE = 0.25f
private const val BLUR_UPSAMPLE = 1f / BLUR_DOWNSAMPLE

internal class LiquidBackdropController(
    val backdropLayer: GraphicsLayer,
    val blurredLayer: GraphicsLayer,
) {
    var rootCoords: LayoutCoordinates? = null
    var active: Boolean = false
    var blurredActive: Boolean = false
    var isRecording: Boolean = false
    var fullScreenOverlayOpen: Boolean = false
}

internal val LocalLiquidBackdrop = staticCompositionLocalOf<LiquidBackdropController?> { null }
internal val LocalGlassLightDirection = staticCompositionLocalOf { LightDirection() }
internal val LocalLiquidDialogHost = staticCompositionLocalOf<LiquidDialogHostState?> { null }

private class BackdropPositionHolder {
    var x: Float = 0f
    var y: Float = 0f
    var valid: Boolean = false
}

/**
 * Provides shared backdrop, light direction and dialog portal state across a root
 * container (including [androidx.compose.material3.ModalNavigationDrawer], sheets
 * and dialogs), while [backdropModifier] marks the exact subtree recorded as
 * the sampled backdrop.
 */
@Composable
fun ProvideLiquidBackdrop(
    content: @Composable (backdropModifier: Modifier, dialogOverlay: @Composable () -> Unit) -> Unit,
) {
    val settings = LocalGlassSettings.current
    val lightDir by rememberGlassLightDirection(settings.enabled && settings.sensorHighlight)
    val backdropLayer = rememberGraphicsLayer().apply { clip = true }
    val blurredLayer = rememberGraphicsLayer().apply {
        clip = true
        compositingStrategy = CompositingStrategy.Offscreen
    }
    val blurCache = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) BlurOnlyEffectCache() else null
    }
    val controller = remember(backdropLayer, blurredLayer) {
        LiquidBackdropController(backdropLayer, blurredLayer)
    }
    val dialogHost = remember { LiquidDialogHostState() }
    val useBackdrop = settings.enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    controller.active = useBackdrop

    val backdropModifier = if (useBackdrop) {
        Modifier
            .onPlaced { controller.rootCoords = it }
            .drawWithContent {
                controller.isRecording = true
                try {
                    backdropLayer.record {
                        this@drawWithContent.drawContent()
                    }
                    val blurPx = (settings.blurRadiusDp * density).coerceIn(0f, 72f)
                    if (blurPx > 0.5f && blurCache != null) {
                        val bw = ceil(size.width * BLUR_DOWNSAMPLE).toInt().coerceAtLeast(1)
                        val bh = ceil(size.height * BLUR_DOWNSAMPLE).toInt().coerceAtLeast(1)
                        val fullBlur = controller.fullScreenOverlayOpen || dialogHost.hasEntries
                        val topBandH = (160.dp.toPx() * BLUR_DOWNSAMPLE).coerceAtMost(bh.toFloat())
                        val botBandStart = (bh - 170.dp.toPx() * BLUR_DOWNSAMPLE).coerceAtLeast(0f)
                        blurredLayer.record(size = IntSize(bw, bh)) {
                            if (fullBlur) {
                                clipRect(0f, 0f, bw.toFloat(), bh.toFloat()) {
                                    scale(
                                        scaleX = BLUR_DOWNSAMPLE,
                                        scaleY = BLUR_DOWNSAMPLE,
                                        pivot = Offset.Zero,
                                    ) {
                                        drawLayer(backdropLayer)
                                    }
                                }
                            } else {
                                clipRect(0f, 0f, bw.toFloat(), topBandH) {
                                    scale(
                                        scaleX = BLUR_DOWNSAMPLE,
                                        scaleY = BLUR_DOWNSAMPLE,
                                        pivot = Offset.Zero,
                                    ) {
                                        drawLayer(backdropLayer)
                                    }
                                }
                                clipRect(0f, botBandStart, bw.toFloat(), bh.toFloat()) {
                                    scale(
                                        scaleX = BLUR_DOWNSAMPLE,
                                        scaleY = BLUR_DOWNSAMPLE,
                                        pivot = Offset.Zero,
                                    ) {
                                        drawLayer(backdropLayer)
                                    }
                                }
                            }
                        }
                        blurredLayer.renderEffect = blurCache.getOrBuild(blurPx * BLUR_DOWNSAMPLE)
                        controller.blurredActive = true
                    } else {
                        controller.blurredActive = false
                    }
                } finally {
                    controller.isRecording = false
                }
                drawLayer(backdropLayer)
            }
    } else {
        Modifier
    }

    CompositionLocalProvider(
        LocalLiquidBackdrop provides controller,
        LocalGlassLightDirection provides lightDir,
        LocalLiquidDialogHost provides dialogHost,
    ) {
        content(backdropModifier) {
            dialogHost.RenderAll()
        }
    }
}

/**
 * Single shared backdrop host for all floating Liquid Glass overlays.
 *
 * The [backdrop] subtree (background + main scrolling content) is recorded once
 * into a single [GraphicsLayer]; floating bars, drawers, sheets and dialogs live
 * in [overlays] as later siblings so there is zero re-entry or nested capture.
 */
@Composable
fun LiquidBackdropHost(
    modifier: Modifier = Modifier,
    backdrop: @Composable BoxScope.() -> Unit,
    overlays: @Composable BoxScope.() -> Unit,
) {
    ProvideLiquidBackdrop { backdropModifier, dialogOverlay ->
        Box(modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().then(backdropModifier), content = backdrop)
            Box(Modifier.fillMaxSize()) {
                overlays()
                dialogOverlay()
            }
        }
    }
}

/**
 * Tier-1 Liquid Glass surface with live backdrop sampling:
 * - API 33+: single-pass AGSL SDF lens refraction, dispersion, adaptive tint and
 *   dual-lobe 30°/210° specular rim highlight (with optional RenderEffect Gaussian blur).
 * - API 31–32: hardware RenderEffect blur + translucent tint + specular gradient rim.
 * - API 26–30 or disabled: lightweight translucent/opaque fallback without RenderEffect.
 */
fun Modifier.liquidGlass(
    shape: Shape,
    tintColor: Color? = null,
    blurScale: Float = 1f,
    refractionScale: Float = 1f,
    borderWidth: Dp = 1.dp,
    pressed: Boolean = false,
    fallbackColor: Color? = null,
    skipLensShader: Boolean = false,
    enabled: Boolean = true,
): Modifier = composed {
    val settings = LocalGlassSettings.current
    val palette = ObsidianTheme.palette
    val controller = LocalLiquidBackdrop.current
    val lightDir = LocalGlassLightDirection.current
    val reducedMotion = LocalReducedMotion.current

    if (!enabled || !settings.enabled) {
        val bg = fallbackColor ?: palette.card
        return@composed this
            .background(bg, shape)
            .border(borderWidth, palette.hairline, shape)
    }

    val canUseBackdrop = controller != null && controller.active && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    if (!canUseBackdrop) {
        val tint = tintColor ?: palette.glassFallback.copy(alpha = if (palette.isDark) 0.84f else 0.88f)
        return@composed this.drawBehind {
            drawFallbackGlass(
                shape = shape,
                fill = tint,
                palette = palette,
                specularStrength = settings.specularStrength,
                borderWidthPx = borderWidth.toPx(),
            )
        }
    }

    val posHolder = remember { BackdropPositionHolder() }
    val glassLayer = rememberGraphicsLayer().apply { clip = true }
    val lensCache = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) GlassLensEffectCache() else null
    }
    val blurOnlyCache = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) BlurOnlyEffectCache() else null
    }
    val clipPath = remember { Path() }

    this
        .onPlaced { coords ->
            val root = controller!!.rootCoords
            if (root != null && root.isAttached && coords.isAttached) {
                val pos = root.localPositionOf(coords, Offset.Zero)
                posHolder.x = pos.x
                posHolder.y = pos.y
                posHolder.valid = true
            } else {
                posHolder.valid = false
            }
        }
        .drawBehind {
            val w = size.width
            val h = size.height
            if (w <= 1f || h <= 1f || !posHolder.valid || controller!!.isRecording) {
                val tint = tintColor ?: palette.glassFallback.copy(alpha = 0.82f)
                drawFallbackGlass(shape, tint, palette, settings.specularStrength, borderWidth.toPx())
                return@drawBehind
            }

            val outline = shape.createOutline(size, layoutDirection, this)
            val radii = outlineToCornerRadii(outline, w, h)
            val effectiveTint = tintColor ?: palette.glassSurface.copy(alpha = settings.tintAlpha)
            val useSharedBlur = controller.blurredActive
            val margin = 4
            val recW = (ceil(w).toInt() + 2 * margin).coerceAtLeast(1)
            val recH = (ceil(h).toInt() + 2 * margin).coerceAtLeast(1)

            if (!skipLensShader &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                lensCache != null &&
                GlassLensEffectCache.isSupported
            ) {
                val geometry = computeAdaptiveLensGeometry(
                    widthPx = w,
                    heightPx = h,
                    density = density,
                    bevelDp = settings.bevelDp,
                    refractPx = settings.refractionPx * refractionScale,
                    rimGlowDp = settings.rimGlowDp,
                )
                val dimAmount = GlassSettings.clarityToDimAmount(settings.clarity, palette.isDark)
                val pressAmt = if (pressed && !reducedMotion) 1f else 0f
                val satFactor = if (palette.isDark) 1.16f else 1.10f
                val tintArgb = effectiveTint.toArgb()

                val key = LensUniformKey.from(
                    widthPx = w,
                    heightPx = h,
                    margin = margin,
                    blurRadiusPx = 0f,
                    radii = radii,
                    geometry = geometry,
                    falloff = settings.falloff,
                    dispersion = settings.dispersion,
                    lightX = lightDir.x,
                    lightY = lightDir.y,
                    specularStrength = settings.specularStrength,
                    tintArgb = tintArgb,
                    adaptiveTint = settings.adaptiveTint,
                    isDark = palette.isDark,
                    dimAmount = dimAmount,
                    saturationFactor = satFactor,
                    press = pressAmt,
                )
                val effect = lensCache.getOrBuild(
                    key = key,
                    widthPx = w,
                    heightPx = h,
                    margin = margin,
                    blurRadiusPx = 0f,
                    radii = radii,
                    geometry = geometry,
                    falloff = settings.falloff,
                    dispersion = settings.dispersion,
                    lightX = lightDir.x,
                    lightY = lightDir.y,
                    specularStrength = settings.specularStrength,
                    tintArgb = tintArgb,
                    adaptiveTint = settings.adaptiveTint,
                    isDark = palette.isDark,
                    dimAmount = dimAmount,
                    saturationFactor = satFactor,
                    press = pressAmt,
                    includeBlur = false,
                )
                if (effect != null) {
                    glassLayer.record(size = IntSize(recW, recH)) {
                        clipRect(0f, 0f, recW.toFloat(), recH.toFloat()) {
                            translate(left = margin - posHolder.x, top = margin - posHolder.y) {
                                if (useSharedBlur) {
                                    scale(
                                        scaleX = BLUR_UPSAMPLE,
                                        scaleY = BLUR_UPSAMPLE,
                                        pivot = Offset.Zero,
                                    ) {
                                        drawLayer(controller.blurredLayer)
                                    }
                                } else {
                                    drawLayer(controller.backdropLayer)
                                }
                            }
                        }
                    }
                    glassLayer.renderEffect = effect
                    translate(left = -margin.toFloat(), top = -margin.toFloat()) {
                        drawLayer(glassLayer)
                    }
                    return@drawBehind
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurOnlyCache != null) {
                glassLayer.record(size = IntSize(recW, recH)) {
                    clipRect(0f, 0f, recW.toFloat(), recH.toFloat()) {
                        translate(left = margin - posHolder.x, top = margin - posHolder.y) {
                            if (useSharedBlur) {
                                scale(
                                    scaleX = BLUR_UPSAMPLE,
                                    scaleY = BLUR_UPSAMPLE,
                                    pivot = Offset.Zero,
                                ) {
                                    drawLayer(controller.blurredLayer)
                                }
                            } else {
                                drawLayer(controller.backdropLayer)
                            }
                        }
                    }
                }
                glassLayer.renderEffect = null
                clipPath.reset()
                clipPath.addOutline(outline)
                clipPath(clipPath) {
                    translate(left = -margin.toFloat(), top = -margin.toFloat()) {
                        drawLayer(glassLayer)
                    }
                }
                drawOutline(outline = outline, color = effectiveTint)
                drawDualLobeBorder(outline, palette, settings.specularStrength, borderWidth.toPx())
                return@drawBehind
            }

            drawFallbackGlass(
                shape = shape,
                fill = tintColor ?: palette.glassFallback.copy(alpha = 0.85f),
                palette = palette,
                specularStrength = settings.specularStrength,
                borderWidthPx = borderWidth.toPx(),
            )
        }
}

/**
 * Tier-2 specular glass modifier for scrolling lists (messages, model cards,
 * drawer rows, sandbox entries). Uses zero offscreen backdrop layers or RenderEffects
 * so 120 Hz scrolling stays unaffected while keeping the exact 30°/210° dual-lobe
 * rim language and clarity-responsive translucency.
 */
fun Modifier.liquidSpecularCard(
    shape: Shape,
    containerColor: Color? = null,
    borderAccent: Color? = null,
    borderWidth: Dp = 1.dp,
): Modifier = composed {
    val settings = LocalGlassSettings.current
    val palette = ObsidianTheme.palette

    if (!settings.enabled) {
        return@composed this
            .background(containerColor ?: palette.card, shape)
            .border(borderWidth, borderAccent ?: palette.hairline, shape)
    }

    val clarityFillAlpha = (if (palette.isDark) 0.84f else 0.90f) - settings.clarity * 0.22f
    val baseFill = (containerColor ?: palette.card).let { color ->
        color.copy(alpha = (color.alpha * clarityFillAlpha).coerceIn(0.32f, 0.96f))
    }

    this.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val sheenAlpha = (0.045f * settings.specularStrength).coerceIn(0f, 0.14f)
        val sheenBrush = if (sheenAlpha > 0.002f) {
            Brush.linearGradient(
                colors = listOf(
                    palette.glassBorderBright.copy(alpha = sheenAlpha),
                    Color.Transparent,
                    palette.glassBorderBright.copy(alpha = sheenAlpha * 0.45f),
                ),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            )
        } else {
            null
        }
        val strokeWidth = borderWidth.toPx()
        val borderStroke = Stroke(strokeWidth)
        val borderBrush = if (borderAccent == null) {
            val brightAlpha = (if (palette.isDark) 0.34f else 0.72f) * settings.specularStrength.coerceIn(0f, 2f)
            val dimAlpha = if (palette.isDark) 0.45f else 0.65f
            val bright = palette.glassBorderBright.copy(alpha = brightAlpha.coerceIn(0f, 0.92f))
            val dim = palette.glassBorderDim.copy(alpha = dimAlpha)
            Brush.linearGradient(
                colorStops = arrayOf(
                    0.0f to bright,
                    0.35f to dim,
                    0.68f to dim,
                    1.0f to bright.copy(alpha = (bright.alpha * 0.85f).coerceIn(0f, 0.92f)),
                ),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            )
        } else {
            null
        }
        onDrawBehind {
            drawOutline(outline = outline, color = baseFill)
            if (sheenBrush != null) {
                drawOutline(outline = outline, brush = sheenBrush)
            }
            if (borderAccent != null) {
                drawOutline(outline = outline, color = borderAccent, style = borderStroke)
            } else if (borderBrush != null) {
                drawOutline(outline = outline, brush = borderBrush, style = borderStroke)
            }
        }
    }
}

private fun outlineToCornerRadii(outline: Outline, width: Float, height: Float): CornerRadiiPx =
    when (outline) {
        is Outline.Rounded -> CornerRadiiPx(
            tl = outline.roundRect.topLeftCornerRadius.x,
            tr = outline.roundRect.topRightCornerRadius.x,
            br = outline.roundRect.bottomRightCornerRadius.x,
            bl = outline.roundRect.bottomLeftCornerRadius.x,
        ).clampedTo(width, height)
        is Outline.Rectangle -> CornerRadiiPx(0f, 0f, 0f, 0f)
        is Outline.Generic -> CornerRadiiPx.uniform(min(width, height) * 0.5f)
    }

private fun DrawScope.drawFallbackGlass(
    shape: Shape,
    fill: Color,
    palette: ObsidianPalette,
    specularStrength: Float,
    borderWidthPx: Float,
) {
    val outline = shape.createOutline(size, layoutDirection, this)
    drawOutline(outline = outline, color = fill)
    drawDualLobeBorder(outline, palette, specularStrength, borderWidthPx)
}

private fun DrawScope.drawDualLobeBorder(
    outline: Outline,
    palette: ObsidianPalette,
    specularStrength: Float,
    borderWidthPx: Float,
) {
    val brightAlpha = (if (palette.isDark) 0.34f else 0.72f) * specularStrength.coerceIn(0f, 2f)
    val dimAlpha = if (palette.isDark) 0.45f else 0.65f
    val bright = palette.glassBorderBright.copy(alpha = brightAlpha.coerceIn(0f, 0.92f))
    val dim = palette.glassBorderDim.copy(alpha = dimAlpha)
    val brush = Brush.linearGradient(
        colorStops = arrayOf(
            0.0f to bright,
            0.35f to dim,
            0.68f to dim,
            1.0f to bright.copy(alpha = (bright.alpha * 0.85f).coerceIn(0f, 0.92f)),
        ),
        start = Offset.Zero,
        end = Offset(size.width, size.height),
    )
    drawOutline(
        outline = outline,
        brush = brush,
        style = Stroke(width = borderWidthPx),
    )
}
