package com.llamaport.app.ui.glass

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.llamaport.app.ui.motion.LocalReducedMotion
import com.llamaport.app.ui.motion.MotionTokens
import com.llamaport.app.ui.theme.ObsidianTheme
import com.llamaport.app.ui.theme.PillShape
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

private val SheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
private val DialogShape = RoundedCornerShape(28.dp)

internal class LiquidDialogEntry(
    val id: Any,
    content: @Composable () -> Unit,
) {
    var content by mutableStateOf(content)
}

internal class LiquidDialogHostState {
    private val entries = mutableStateListOf<LiquidDialogEntry>()

    val hasEntries: Boolean
        get() = entries.isNotEmpty()

    fun register(entry: LiquidDialogEntry) {
        if (entries.none { it.id === entry.id }) {
            entries.add(entry)
        }
    }

    fun unregister(id: Any) {
        entries.removeAll { it.id === id }
    }

    @Composable
    fun RenderAll() {
        for (entry in entries) {
            key(entry.id) {
                entry.content()
            }
        }
    }
}

/**
 * In-window Liquid Glass modal bottom sheet.
 *
 * Unlike Material's [androidx.compose.material3.ModalBottomSheet], this lives inside
 * the main Activity window so it samples the shared [LiquidBackdropHost] directly,
 * letting the sheet itself refract and blur the chat behind it.
 */
@Composable
fun LiquidBottomSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    maxHeightFraction: Float = 0.92f,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = ObsidianTheme.palette
    val settings = LocalGlassSettings.current
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val dragOffset = remember { Animatable(0f) }
    val backdropController = LocalLiquidBackdrop.current

    DisposableEffect(visible, backdropController) {
        if (visible && backdropController != null) {
            backdropController.fullScreenOverlayOpen = true
        }
        onDispose {
            if (backdropController != null) {
                backdropController.fullScreenOverlayOpen = false
            }
        }
    }

    LaunchedEffect(visible) {
        if (visible) {
            dragOffset.snapTo(0f)
        }
    }

    if (visible) {
        BackHandler(onBack = onDismissRequest)
    }

    val scrimColor = if (palette.isDark) {
        palette.scrim.copy(alpha = 0.56f)
    } else {
        palette.scrim.copy(alpha = 0.28f)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(if (reduced) MotionTokens.Durations.FADE_REDUCED else MotionTokens.Durations.SHORT)),
        exit = fadeOut(tween(if (reduced) MotionTokens.Durations.FADE_REDUCED else MotionTokens.Durations.SHORT)),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(scrimColor)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest,
                ),
        )
    }

    AnimatedVisibility(
        visible = visible,
        enter = if (reduced) {
            fadeIn(tween(MotionTokens.Durations.FADE_REDUCED))
        } else {
            slideInVertically(
                animationSpec = tween(
                    MotionTokens.Durations.PANEL,
                    easing = MotionTokens.Easing.EmphasizedDecelerate,
                ),
                initialOffsetY = { it },
            ) + fadeIn(tween(MotionTokens.Durations.SHORT))
        },
        exit = if (reduced) {
            fadeOut(tween(MotionTokens.Durations.FADE_REDUCED))
        } else {
            slideOutVertically(
                animationSpec = tween(
                    MotionTokens.Durations.SHORT,
                    easing = MotionTokens.Easing.EmphasizedAccelerate,
                ),
                targetOffsetY = { it },
            ) + fadeOut(tween(MotionTokens.Durations.SHORT))
        },
        modifier = modifier.fillMaxSize(),
    ) {
        val screenHeightDp = LocalConfiguration.current.screenHeightDp.dp
        val maxSheetHeight = screenHeightDp * maxHeightFraction
        val dismissThresholdPx = with(density) { 110.dp.toPx() }
        val sheetTintAlpha = max(
            settings.tintAlpha + (if (palette.isDark) 0.42f else 0.56f),
            if (palette.isDark) 0.56f else 0.68f,
        ).coerceAtMost(0.92f)
        val sheetTint = (if (palette.isDark) palette.surface else palette.card)
            .copy(alpha = sheetTintAlpha)

        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .offset { IntOffset(0, dragOffset.value.roundToInt().coerceAtLeast(0)) }
                    .liquidGlass(
                        shape = SheetShape,
                        tintColor = sheetTint,
                        blurScale = 0.72f,
                        refractionScale = 0.75f,
                        fallbackColor = palette.surface,
                        skipLensShader = true,
                    )
                    .clip(SheetShape)
                    .pointerInput(Unit) {}
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { delta ->
                                val next = (dragOffset.value + delta).coerceAtLeast(0f)
                                scope.launch { dragOffset.snapTo(next) }
                            },
                            onDragStopped = { velocity ->
                                if (dragOffset.value > dismissThresholdPx || velocity > 1100f) {
                                    onDismissRequest()
                                } else {
                                    scope.launch {
                                        dragOffset.animateTo(0f, MotionTokens.Springs.Panel)
                                    }
                                }
                            },
                        )
                        .padding(top = 12.dp, bottom = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .width(36.dp)
                            .height(4.dp)
                            .clip(PillShape)
                            .background(palette.silverDim.copy(alpha = 0.45f)),
                    )
                }
                CompositionLocalProvider(LocalContentColor provides palette.textPrimary) {
                    content()
                }
            }
        }
    }
}

/**
 * In-window Liquid Glass modal dialog replacing Material [AlertDialog].
 *
 * Uses [LocalLiquidDialogHost] so dialogs invoked deep inside scrollable sheets or
 * lazy lists still render centered at the root overlay layer over the live backdrop.
 */
@Composable
fun LiquidDialog(
    onDismissRequest: () -> Unit,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
) {
    val host = LocalLiquidDialogHost.current
    if (host == null) {
        val palette = ObsidianTheme.palette
        AlertDialog(
            onDismissRequest = onDismissRequest,
            shape = DialogShape,
            containerColor = palette.card,
            title = title,
            text = text,
            confirmButton = confirmButton,
            dismissButton = dismissButton,
        )
        return
    }

    val onDismissState by rememberUpdatedState(onDismissRequest)
    val titleState by rememberUpdatedState(title)
    val textState by rememberUpdatedState(text)
    val confirmState by rememberUpdatedState(confirmButton)
    val dismissState by rememberUpdatedState(dismissButton)

    val entry = remember {
        LiquidDialogEntry(Any()) {
            LiquidDialogCard(
                onDismissRequest = onDismissState,
                content = {
                    if (titleState != null) {
                        CompositionLocalProvider(LocalContentColor provides ObsidianTheme.palette.textPrimary) {
                            titleState?.invoke()
                        }
                        if (textState != null) Spacer(Modifier.height(14.dp))
                    }
                    if (textState != null) {
                        CompositionLocalProvider(LocalContentColor provides ObsidianTheme.palette.textSecondary) {
                            textState?.invoke()
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        dismissState?.invoke()
                        confirmState()
                    }
                },
            )
        }
    }

    SideEffect {
        entry.content = {
            LiquidDialogCard(
                onDismissRequest = onDismissState,
                content = {
                    if (titleState != null) {
                        CompositionLocalProvider(LocalContentColor provides ObsidianTheme.palette.textPrimary) {
                            titleState?.invoke()
                        }
                        if (textState != null) Spacer(Modifier.height(14.dp))
                    }
                    if (textState != null) {
                        CompositionLocalProvider(LocalContentColor provides ObsidianTheme.palette.textSecondary) {
                            textState?.invoke()
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        dismissState?.invoke()
                        confirmState()
                    }
                },
            )
        }
    }

    DisposableEffect(host, entry) {
        host.register(entry)
        onDispose { host.unregister(entry.id) }
    }
}

/**
 * Portal-hosted custom dialog container for [com.llamaport.app.ui.robot.RobotDemoDialog].
 */
@Composable
fun LiquidCustomDialog(
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val host = LocalLiquidDialogHost.current
    if (host == null) {
        Dialog(onDismissRequest = onDismissRequest) {
            Column(content = content)
        }
        return
    }
    val onDismissState by rememberUpdatedState(onDismissRequest)
    val contentState by rememberUpdatedState(content)
    val entry = remember {
        LiquidDialogEntry(Any()) {
            LiquidDialogCard(onDismissRequest = onDismissState, content = contentState)
        }
    }
    SideEffect {
        entry.content = {
            LiquidDialogCard(onDismissRequest = onDismissState, content = contentState)
        }
    }
    DisposableEffect(host, entry) {
        host.register(entry)
        onDispose { host.unregister(entry.id) }
    }
}

@Composable
private fun LiquidDialogCard(
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = ObsidianTheme.palette
    val settings = LocalGlassSettings.current

    BackHandler(onBack = onDismissRequest)

    val scrimColor = if (palette.isDark) {
        palette.scrim.copy(alpha = 0.62f)
    } else {
        palette.scrim.copy(alpha = 0.30f)
    }
    val dialogTintAlpha = max(
        settings.tintAlpha + (if (palette.isDark) 0.48f else 0.60f),
        if (palette.isDark) 0.64f else 0.74f,
    ).coerceAtMost(0.94f)
    val dialogTint = palette.card.copy(alpha = dialogTintAlpha)

    Box(
        Modifier
            .fillMaxSize()
            .imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(scrimColor)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest,
                ),
        )
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .widthIn(min = 280.dp, max = 400.dp)
                .liquidGlass(
                    shape = DialogShape,
                    tintColor = dialogTint,
                    blurScale = 0.85f,
                    refractionScale = 0.85f,
                    fallbackColor = palette.card,
                )
                .clip(DialogShape)
                .pointerInput(Unit) {}
                .padding(22.dp),
        ) {
            CompositionLocalProvider(LocalContentColor provides palette.textPrimary) {
                content()
            }
        }
    }
}
