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
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Shape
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
import com.llamaport.app.ui.glass.liquidSpecularCard
import com.llamaport.app.ui.motion.LocalReducedMotion
import com.llamaport.app.ui.motion.MotionTokens
import com.llamaport.app.ui.motion.pressable
import com.llamaport.app.ui.theme.EyebrowStyle
import com.llamaport.app.ui.theme.ObsidianTheme
import com.llamaport.app.ui.theme.PillShape

/**
 * App-wide canvas: deep obsidian (or daylight pearl) with soft dual-pole ambient
 * light and a whisper-quiet technical dot matrix so Liquid Glass rims always have
 * subtle depth and micro-detail to refract.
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
            val topGlow = Brush.radialGradient(
                colors = listOf(
                    palette.ambientGlowA.copy(
                        alpha = when {
                            !glassEnabled -> if (palette.isDark) 0.035f else 0.05f
                            palette.isDark -> 0.11f
                            else -> 0.14f
                        },
                    ),
                    Color.Transparent,
                ),
                center = Offset(size.width * 0.82f, size.height * 0.06f),
                radius = size.width * 0.92f,
            )
            val bottomGlow = if (glassEnabled) {
                Brush.radialGradient(
                    colors = listOf(
                        palette.ambientGlowB.copy(alpha = if (palette.isDark) 0.06f else 0.12f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * 0.15f, size.height * 0.86f),
                    radius = size.width * 0.85f,
                )
            } else {
                null
            }
            val dotPoints = if (glassEnabled) {
                val stepPx = 28.dp.toPx()
                val cols = (size.width / stepPx).toInt().coerceAtMost(24)
                val rows = (size.height / stepPx).toInt().coerceAtMost(44)
                if (cols > 0 && rows > 0) {
                    val list = ArrayList<Offset>(cols * rows)
                    val offsetX = (size.width - (cols - 1) * stepPx) * 0.5f
                    val offsetY = (size.height - (rows - 1) * stepPx) * 0.5f
                    for (r in 0 until rows) {
                        val y = offsetY + r * stepPx
                        for (c in 0 until cols) {
                            list.add(Offset(offsetX + c * stepPx, y))
                        }
                    }
                    list
                } else {
                    emptyList()
                }
            } else {
                emptyList()
            }
            val dotColor = palette.silver.copy(alpha = if (palette.isDark) 0.055f else 0.08f)
            val dotStroke = 1.2.dp.toPx()
            onDrawBehind {
                drawRect(brush = topGlow)
                if (bottomGlow != null) {
                    drawRect(brush = bottomGlow)
                }
                if (dotPoints.isNotEmpty()) {
                    drawPoints(
                        points = dotPoints,
                        pointMode = PointMode.Points,
                        color = dotColor,
                        strokeWidth = dotStroke,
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
        val surfaceModifier = if (liquidGlass) {
            Modifier.liquidGlass(
                shape = shape,
                fallbackColor = if (container != Color.Transparent) container else ObsidianTheme.palette.card,
            )
        } else if (container != Color.Transparent || borderColor != null) {
            Modifier.liquidSpecularCard(
                shape = shape,
                containerColor = if (container != Color.Transparent) container else ObsidianTheme.palette.card.copy(alpha = 0.4f),
                borderAccent = borderColor,
            )
        } else {
            Modifier
        }
        Box(
            modifier = modifier
                .size(size)
                .graphicsLayer { alpha = if (enabled) 1f else 0.38f }
                .then(surfaceModifier)
                .clip(shape)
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
    } else {
        // No press Animatable and no graphics layer. The regular clickable
        // overload creates interaction machinery lazily, and haptics run only
        // after a successful click so a vertical scroll never buzzes.
        val haptics = LocalHapticFeedback.current
        Box(
            modifier = modifier
                .size(size)
                .then(
                    if (container != Color.Transparent || borderColor != null) {
                        Modifier.liquidSpecularCard(
                            shape = shape,
                            containerColor = if (container != Color.Transparent) container else ObsidianTheme.palette.card.copy(alpha = 0.4f),
                            borderAccent = borderColor,
                        )
                    } else {
                        Modifier
                    },
                )
                .clip(shape)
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

/** Brand button: silver glass for primary action, specular glass for the rest. */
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
        ObsidianButtonStyle.Primary -> if (glassEnabled) palette.silver.copy(alpha = 0.90f) else palette.silver
        ObsidianButtonStyle.Secondary -> palette.nested
        ObsidianButtonStyle.Ghost -> palette.card.copy(alpha = 0.55f)
    }
    val contentColor = when (style) {
        ObsidianButtonStyle.Primary -> palette.onSilver
        ObsidianButtonStyle.Secondary -> palette.textPrimary
        ObsidianButtonStyle.Ghost -> palette.textSecondary
    }
    val shape = PillShape
    val surfaceModifier = when {
        liquidGlass && style != ObsidianButtonStyle.Primary -> Modifier.liquidGlass(
            shape = shape,
            fallbackColor = background,
        )
        liquidGlass && style == ObsidianButtonStyle.Primary -> Modifier.liquidGlass(
            shape = shape,
            tintColor = palette.silver.copy(alpha = if (palette.isDark) 0.78f else 0.86f),
            fallbackColor = palette.silver,
        )
        style == ObsidianButtonStyle.Primary -> Modifier
            .background(background, shape)
            .border(1.dp, palette.glassBorderBright.copy(alpha = if (glassEnabled) 0.55f else 0f), shape)
        else -> Modifier.liquidSpecularCard(
            shape = shape,
            containerColor = background,
            borderAccent = if (!glassEnabled && style == ObsidianButtonStyle.Secondary) palette.hairlineStrong else null,
        )
    }
    Box(
        modifier = modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .heightIn(min = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .then(surfaceModifier)
            .clip(shape)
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

/** Compact technical pill; [selected] gives it a silver specular rim. */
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
    val border = if (selected) palette.silver.copy(alpha = 0.50f) else null
    val base = modifier
        .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
        .liquidSpecularCard(
            shape = PillShape,
            containerColor = bg,
            borderAccent = border,
        )
        .clip(PillShape)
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
        destructive -> palette.error.copy(alpha = 0.16f)
        accent -> palette.nested
        else -> palette.card.copy(alpha = 0.45f)
    }
    val border = when {
        destructive -> palette.error.copy(alpha = 0.48f)
        accent -> null
        else -> null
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
            .liquidSpecularCard(
                shape = PillShape,
                containerColor = bg,
                borderAccent = border,
            )
            .clip(PillShape)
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
