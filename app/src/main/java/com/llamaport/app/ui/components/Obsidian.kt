package com.llamaport.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.llamaport.app.ui.AppIcons
import com.llamaport.app.ui.glass.LocalGlassSettings
import com.llamaport.app.ui.glass.liquidGlass
import com.llamaport.app.ui.glass.rememberLiquidPressState
import com.llamaport.app.ui.motion.LocalReducedMotion
import com.llamaport.app.ui.motion.MotionTokens
import com.llamaport.app.ui.motion.pressable
import com.llamaport.app.ui.theme.EyebrowStyle
import com.llamaport.app.ui.theme.ObsidianTheme
import com.llamaport.app.ui.theme.PillShape

/**
 * Dimensional Obsidian (or Daylight pearl) canvas with soft ambient colour waves
 * and crisp architectural contour arcs cached via `drawWithCache`. Having real
 * tonal variation and fine curves behind floating Liquid Glass elements makes
 * edge refraction and dispersion clearly legible even on empty screens.
 */
@Composable
fun ObsidianBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = ObsidianTheme.palette
    val glassEnabled = LocalGlassSettings.current.enabled
    Box(
        modifier = modifier.background(
            Brush.verticalGradient(
                0f to palette.surface,
                0.45f to palette.background,
                1f to palette.background,
            ),
        ),
    ) {
        Spacer(Modifier.fillMaxSize().drawWithCache {
            val w = size.width
            val h = size.height
            val sapphire = if (palette.isDark) Color(0xFF3E68B2) else Color(0xFF6B94DB)
            val indigo = if (palette.isDark) Color(0xFF5D4C96) else Color(0xFF9C8CE0)
            val cyanSlate = if (palette.isDark) Color(0xFF3A7B96) else Color(0xFF6BB5CC)

            val topGlow = Brush.radialGradient(
                colors = listOf(
                    sapphire.copy(alpha = if (glassEnabled) (if (palette.isDark) 0.24f else 0.26f) else 0.04f),
                    Color.Transparent,
                ),
                center = Offset(w * 0.80f, h * 0.08f),
                radius = w * 0.95f,
            )
            val midGlow = if (glassEnabled) {
                Brush.radialGradient(
                    colors = listOf(
                        indigo.copy(alpha = if (palette.isDark) 0.16f else 0.18f),
                        Color.Transparent,
                    ),
                    center = Offset(w * 0.16f, h * 0.46f),
                    radius = w * 0.88f,
                )
            } else {
                null
            }
            val bottomGlow = if (glassEnabled) {
                Brush.radialGradient(
                    colors = listOf(
                        cyanSlate.copy(alpha = if (palette.isDark) 0.20f else 0.22f),
                        Color.Transparent,
                    ),
                    center = Offset(w * 0.78f, h * 0.88f),
                    radius = w * 0.90f,
                )
            } else {
                null
            }

            // Sweeping geometric ribbons + crisp contour arcs positioned behind the
            // top bar, center hero/cards and bottom dock so edge refraction is vivid.
            val topRibbon = if (glassEnabled) {
                Path().apply {
                    moveTo(-w * 0.1f, h * 0.14f)
                    cubicTo(w * 0.28f, h * 0.02f, w * 0.65f, h * 0.18f, w * 1.1f, h * 0.06f)
                }
            } else {
                null
            }
            val midRibbon = if (glassEnabled) {
                Path().apply {
                    moveTo(-w * 0.1f, h * 0.62f)
                    cubicTo(w * 0.30f, h * 0.50f, w * 0.70f, h * 0.74f, w * 1.1f, h * 0.54f)
                }
            } else {
                null
            }
            val bottomRibbon = if (glassEnabled) {
                Path().apply {
                    moveTo(-w * 0.1f, h * 0.93f)
                    cubicTo(w * 0.32f, h * 0.84f, w * 0.68f, h * 0.98f, w * 1.1f, h * 0.88f)
                }
            } else {
                null
            }

            val ribbonBrush = Brush.horizontalGradient(
                listOf(
                    sapphire.copy(alpha = if (palette.isDark) 0.22f else 0.26f),
                    palette.silver.copy(alpha = if (palette.isDark) 0.18f else 0.22f),
                    cyanSlate.copy(alpha = if (palette.isDark) 0.22f else 0.26f),
                ),
            )
            val arcColor = palette.silver.copy(alpha = if (palette.isDark) 0.09f else 0.12f)
            val softStroke = Stroke(width = 28.dp.toPx())
            val crispStroke = Stroke(width = 1.1.dp.toPx())

            onDrawBehind {
                drawRect(brush = topGlow)
                if (midGlow != null) drawRect(brush = midGlow)
                if (bottomGlow != null) drawRect(brush = bottomGlow)

                if (topRibbon != null && midRibbon != null && bottomRibbon != null) {
                    drawPath(topRibbon, brush = ribbonBrush, style = softStroke)
                    drawPath(midRibbon, brush = ribbonBrush, style = softStroke)
                    drawPath(bottomRibbon, brush = ribbonBrush, style = softStroke)

                    drawPath(topRibbon, color = arcColor, style = crispStroke)
                    drawPath(midRibbon, color = arcColor, style = crispStroke)
                    drawPath(bottomRibbon, color = arcColor, style = crispStroke)

                    // Subtle large precision rings crossing the top and bottom glass bands
                    drawCircle(
                        color = arcColor,
                        radius = w * 0.42f,
                        center = Offset(w * 0.76f, h * 0.10f),
                        style = crispStroke,
                    )
                    drawCircle(
                        color = arcColor.copy(alpha = arcColor.alpha * 0.75f),
                        radius = w * 0.56f,
                        center = Offset(w * 0.24f, h * 0.88f),
                        style = crispStroke,
                    )
                }
            }
        })
        content()
    }
}

/** 1 dp border line that separates surfaces without a visible box. */
@Composable
fun Hairline(
    modifier: Modifier = Modifier,
    color: Color = ObsidianTheme.palette.hairline,
) {
    Box(modifier.fillMaxWidth().height(1.dp).background(color))
}

/** Tiny uppercase technical label with a leading silver tick. */
@Composable
fun Eyebrow(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = ObsidianTheme.palette.textMuted,
    tick: Boolean = true,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (tick) {
            Box(
                Modifier
                    .size(width = 10.dp, height = 1.dp)
                    .background(color.copy(alpha = 0.7f)),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text.uppercase(),
            style = EyebrowStyle,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Round state indicator; optionally breathing (loading / generation). */
@Composable
fun StateDot(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 7.dp,
    pulse: Boolean = false,
) {
    val reduced = LocalReducedMotion.current
    val alpha = if (pulse && !reduced) {
        val infinite = androidx.compose.animation.core.rememberInfiniteTransition(label = "stateDot")
        val value by infinite.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                animation = tween(720, easing = androidx.compose.animation.core.LinearEasing),
                repeatMode = androidx.compose.animation.core.RepeatMode.Reverse,
            ),
            label = "stateDotAlpha",
        )
        value
    } else {
        1f
    }
    Box(modifier.size(size)) {
        Canvas(Modifier.matchParentSize()) {
            drawCircle(
                color = color.copy(alpha = 0.16f * alpha),
                radius = this.size.minDimension * 1.5f,
            )
            drawCircle(color = color.copy(alpha = alpha), radius = this.size.minDimension * 0.5f)
        }
    }
}

/**
 * Circular / squircle icon button used in bars and card corners.
 *
 * [pressEffect] adds the press scale and its animation layer. Inside a long
 * scrolling list each instance costs an animation state, a coroutine and a
 * graphics layer, so list rows pass `false` and keep a ripple plus click
 * haptics without paying that per-row animation cost.
 */
@Composable
fun ObsidianIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = ObsidianTheme.palette.textSecondary,
    container: Color = Color.Transparent,
    borderColor: Color? = null,
    size: Dp = 44.dp,
    iconSize: Dp = 20.dp,
    shape: Shape = CircleShape,
    pressEffect: Boolean = true,
    liquidGlass: Boolean = false,
) {
    if (pressEffect) {
        if (liquidGlass) {
            val pressState = rememberLiquidPressState()
            Box(
                modifier = modifier
                    .size(size)
                    .graphicsLayer { alpha = if (enabled) 1f else 0.38f }
                    .liquidGlass(
                        shape = shape,
                        pressState = pressState,
                        fallbackColor = if (container != Color.Transparent) container else ObsidianTheme.palette.card,
                    )
                    .clip(shape)
                    .clickable(enabled = enabled, onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = tint,
                    modifier = Modifier.size(iconSize),
                )
            }
        } else {
            Box(
                modifier = modifier
                    .size(size)
                    .graphicsLayer { alpha = if (enabled) 1f else 0.38f }
                    .clip(shape)
                    .background(container)
                    .then(
                        if (borderColor != null) {
                            Modifier.border(1.dp, borderColor, shape)
                        } else {
                            Modifier
                        },
                    )
                    .pressable(enabled = enabled, onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = tint,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    } else {
        // No press Animatable and no graphics layer. The regular clickable
        // overload creates interaction machinery lazily, and haptics run only
        // after a successful click so a vertical scroll never buzzes.
        val haptics = LocalHapticFeedback.current
        Box(
            modifier = modifier
                .size(size)
                .clip(shape)
                .background(container)
                .then(
                    if (borderColor != null) {
                        Modifier.border(1.dp, borderColor, shape)
                    } else {
                        Modifier
                    },
                )
                .clickable(
                    enabled = enabled,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) tint else tint.copy(alpha = tint.alpha * 0.38f),
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

enum class ObsidianButtonStyle { Primary, Secondary, Ghost }

/** Brand button: optional Liquid Glass button over rich backdrop, or crisp Obsidian pill. */
@Composable
fun ObsidianButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: ObsidianButtonStyle = ObsidianButtonStyle.Primary,
    leadingIcon: ImageVector? = null,
    fillWidth: Boolean = true,
    liquidGlass: Boolean = false,
) {
    val palette = ObsidianTheme.palette
    val glassEnabled = LocalGlassSettings.current.enabled
    val background = when (style) {
        ObsidianButtonStyle.Primary -> palette.silver
        ObsidianButtonStyle.Secondary -> palette.nested
        ObsidianButtonStyle.Ghost -> palette.card.copy(alpha = 0.55f)
    }
    val contentColor = when {
        liquidGlass && glassEnabled && style == ObsidianButtonStyle.Primary -> palette.textPrimary
        style == ObsidianButtonStyle.Primary -> palette.onSilver
        style == ObsidianButtonStyle.Secondary -> palette.textPrimary
        else -> palette.textSecondary
    }
    val shape = PillShape
    if (liquidGlass) {
        val pressState = rememberLiquidPressState()
        val glassTint = when (style) {
            ObsidianButtonStyle.Primary -> palette.silver.copy(alpha = if (palette.isDark) 0.20f else 0.32f)
            ObsidianButtonStyle.Secondary -> null
            ObsidianButtonStyle.Ghost -> palette.glassSurface.copy(alpha = 0.08f)
        }
        Box(
            modifier = modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .heightIn(min = 48.dp)
                .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
                .liquidGlass(
                    shape = shape,
                    tintColor = glassTint,
                    pressState = pressState,
                    fallbackColor = background,
                )
                .clip(shape)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leadingIcon != null) {
                    Icon(
                        leadingIcon,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        return
    }
    Box(
        modifier = modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .heightIn(min = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .clip(shape)
            .background(background)
            .then(
                when (style) {
                    ObsidianButtonStyle.Secondary -> Modifier.border(1.dp, palette.hairlineStrong, shape)
                    ObsidianButtonStyle.Ghost -> Modifier.border(1.dp, palette.hairline, shape)
                    ObsidianButtonStyle.Primary -> Modifier
                },
            )
            .pressable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                Icon(
                    leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(17.dp),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Compact technical pill; [selected] gives it a silver rim. */
@Composable
fun ObsidianChip(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    leading: (@Composable RowScope.() -> Unit)? = null,
) {
    val palette = ObsidianTheme.palette
    val bg = if (selected) palette.elevated else palette.nested
    val border = if (selected) palette.silver.copy(alpha = 0.45f) else palette.hairline
    val base = modifier
        .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
        .clip(PillShape)
        .background(bg)
        .border(1.dp, border, PillShape)
    val clickable = if (onClick != null) {
        base.pressable(enabled = enabled, onClick = onClick)
    } else {
        base
    }
    Row(
        clickable
            .heightIn(min = 40.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke(this)
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) palette.textPrimary else palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Compact pill button for dialog confirm / dismiss actions. */
@Composable
fun ObsidianDialogButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Boolean = false,
    destructive: Boolean = false,
) {
    val palette = ObsidianTheme.palette
    val bg = when {
        destructive -> palette.error.copy(alpha = 0.14f)
        accent -> palette.nested
        else -> Color.Transparent
    }
    val border = when {
        destructive -> palette.error.copy(alpha = 0.42f)
        accent -> palette.hairlineStrong
        else -> palette.hairline
    }
    val textColor = when {
        destructive -> palette.error
        accent -> palette.silver
        else -> palette.textSecondary
    }
    Box(
        modifier = modifier
            .heightIn(min = 42.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .clip(PillShape)
            .background(bg)
            .border(1.dp, border, PillShape)
            .pressable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = textColor,
            fontWeight = if (accent || destructive) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

/** Compact switch with an animated silver thumb and a soft active halo. */
@Composable
fun ObsidianSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = ObsidianTheme.palette
    val reduced = LocalReducedMotion.current
    val haptics = LocalHapticFeedback.current
    val spec = if (reduced) snap<Color>() else tween<Color>(MotionTokens.Durations.SHORT)
    val track by animateColorAsState(
        targetValue = if (checked) palette.silver else palette.nested,
        animationSpec = spec,
        label = "switchTrack",
    )
    val thumb by animateColorAsState(
        targetValue = if (checked) {
            palette.onSilver
        } else {
            palette.textMuted
        },
        animationSpec = spec,
        label = "switchThumb",
    )
    val offset by animateDpAsState(
        targetValue = if (checked) 20.dp else 2.dp,
        animationSpec = if (reduced) snap() else tween(MotionTokens.Durations.SHORT),
        label = "switchOffset",
    )
    val border = if (checked) Color.Transparent else palette.hairlineStrong
    Box(
        modifier = modifier
            .size(width = 44.dp, height = 26.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .clip(PillShape)
            .background(track)
            .border(1.dp, border, PillShape)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(it)
                },
            )
            .padding(2.dp),
    ) {
        Box(
            Modifier
                .offset(x = offset)
                .size(22.dp)
                .background(thumb, CircleShape),
        )
    }
}

/**
 * Premium slider: 3 dp track, silver active segment, optional step ticks and a
 * jewelled thumb. Values are read in the draw phase so dragging does not
 * recompose the surrounding settings panel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObsidianSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val palette = ObsidianTheme.palette
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth().height(40.dp),
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        thumb = { SliderThumb(palette.silver, palette.card) },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(40.dp)) {
                val inset = 10.dp.toPx()
                val width = size.width - inset * 2f
                if (width <= 0f) return@Canvas
                val h = 3.dp.toPx()
                val y = (size.height - h) / 2f
                val range = state.valueRange
                val span = (range.endInclusive - range.start).takeIf { it > 0f } ?: 1f
                val fraction = ((state.value - range.start) / span).coerceIn(0f, 1f)
                val radius = CornerRadius(h / 2f, h / 2f)
                drawRoundRect(
                    color = palette.elevated,
                    topLeft = Offset(inset, y),
                    size = Size(width, h),
                    cornerRadius = radius,
                )
                if (fraction > 0f) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                palette.silverDim,
                                palette.silver,
                            ),
                            startX = inset,
                            endX = inset + width,
                        ),
                        topLeft = Offset(inset, y),
                        size = Size(width * fraction, h),
                        cornerRadius = radius,
                    )
                }
                if (state.steps > 0) {
                    val count = state.steps + 2
                    for (i in 0 until count) {
                        val x = inset + width * (i / (count - 1).toFloat())
                        drawCircle(
                            color = if (x <= inset + width * fraction) {
                                palette.silver.copy(alpha = 0.75f)
                            } else {
                                palette.textMuted.copy(alpha = 0.55f)
                            },
                            radius = 1.1.dp.toPx(),
                            center = Offset(x, size.height / 2f),
                        )
                    }
                }
                // Bright leading point on the track.
                drawCircle(
                    color = palette.silver,
                    radius = 2.4.dp.toPx(),
                    center = Offset(inset + width * fraction, size.height / 2f),
                )
            }
        },
    )
}

@Composable
private fun SliderThumb(accent: Color, core: Color) {
    Box(
        Modifier
            .size(20.dp)
            .background(core, CircleShape)
            .border(1.5.dp, accent, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(6.dp).background(accent, CircleShape))
    }
}

/** Faux outline chip used to label a single fact on a card. */
@Composable
fun ObsidianTag(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = ObsidianTheme.palette.textSecondary,
) {
    val palette = ObsidianTheme.palette
    Box(
        modifier
            .clip(RoundedCornerShape(7.dp))
            .background(palette.elevated.copy(alpha = 0.7f))
            .border(1.dp, palette.hairline, RoundedCornerShape(7.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(text = text, style = EyebrowStyle, color = color, maxLines = 1)
    }
}

/**
 * Chevron for collapsible section headers: points down while collapsed and
 * rotates 180° on expand, with reduced motion switching instantly.
 */
@Composable
fun DisclosureChevron(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = ObsidianTheme.palette.textSecondary,
) {
    val reduced = LocalReducedMotion.current
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduced) {
            snap()
        } else {
            tween(MotionTokens.Durations.SHORT, easing = MotionTokens.Easing.Standard)
        },
        label = "disclosureChevron",
    )
    Icon(
        imageVector = AppIcons.Chevron,
        contentDescription = if (expanded) "Свернуть" else "Открыть",
        tint = tint,
        modifier = modifier
            .size(18.dp)
            .graphicsLayer { rotationZ = rotation },
    )
}
