package com.llamaport.app

import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.llamaport.app.ui.AppIcons
import com.llamaport.app.cloud.CloudProviderDraft
import com.llamaport.app.ui.chat.JumpToLatestButton
import com.llamaport.app.ui.chat.MessageList
import com.llamaport.app.ui.chat.decodeSampledBitmap
import com.llamaport.app.ui.glass.LiquidBottomSheet
import com.llamaport.app.ui.glass.LiquidDialog
import com.llamaport.app.ui.glass.LocalGlassSettings
import com.llamaport.app.ui.glass.ProvideLiquidBackdrop
import com.llamaport.app.ui.glass.liquidGlass
import com.llamaport.app.ui.glass.rememberLiquidPressState
import com.llamaport.app.ui.models.ModelsSheet
import com.llamaport.app.ui.models.ProviderEditorPage
import com.llamaport.app.ui.phone.PhoneIdleBar
import com.llamaport.app.ui.phone.PhoneRunDock
import com.llamaport.app.ui.phone.PhoneRunHeader
import com.llamaport.app.ui.phone.PhoneStartRequest
import com.llamaport.app.ui.phone.PhoneStartSheet
import com.llamaport.app.ui.phone.phoneProvider
import com.llamaport.app.ui.robot.RobotDemoDialog
import com.llamaport.app.ui.robot.RobotEvent
import com.llamaport.app.ui.robot.RobotEventBus
import com.llamaport.app.ui.sandbox.SandboxSheet
import com.llamaport.app.ui.components.ObsidianBackground
import com.llamaport.app.ui.components.ObsidianButton
import com.llamaport.app.ui.components.ObsidianButtonStyle
import com.llamaport.app.ui.components.ObsidianDialogButton
import com.llamaport.app.ui.components.ObsidianIconButton
import com.llamaport.app.ui.components.ObsidianProgressLine
import com.llamaport.app.ui.components.SilverPulseOverlay
import com.llamaport.app.ui.components.SilverShimmerLine
import com.llamaport.app.ui.components.StateDot
import com.llamaport.app.ui.motion.LocalReducedMotion
import com.llamaport.app.ui.motion.MotionTokens
import com.llamaport.app.ui.motion.pressable
import com.llamaport.app.ui.settings.GenerationSettingsSheet
import com.llamaport.app.ui.settings.SettingsSheet
import com.llamaport.app.ui.theme.EyebrowStyle
import com.llamaport.app.ui.theme.MonoNumeric
import com.llamaport.app.ui.theme.MonoSmall
import com.llamaport.app.ui.theme.ObsidianTheme
import com.llamaport.app.ui.theme.PillShape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/** Only one settings destination can be visible at a time. */
private enum class SettingsScreen { Model, Generation }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LlamaPortApp(viewModel: ChatViewModel) {
    val state by viewModel.state.collectAsState()
    val phone = viewModel.phone.state.collectAsState()
    val phoneActive by remember(phone) { derivedStateOf { phone.value.active } }
    val shownId = state.activeSessionId
    val chat = remember(shownId, state.sessions) { state.sessions.firstOrNull { it.id == shownId } }
    val phoneChat = chat?.isPhone == true
    val cloudAvailable = remember(state.activeCloud, state.providers) { state.phoneProvider() != null }
    // This capability and its editor are intentionally not rememberSaveable.
    var phoneRequest by remember { mutableStateOf<PhoneStartRequest?>(null) }
    fun ordinaryChatIsCurrent(): Boolean {
        val now = viewModel.state.value
        return !viewModel.phone.state.value.active && phoneRequest == null && now.sessionsLoaded && now.activeSessionId == shownId &&
            now.sessions.any { it.id == shownId && !it.isPhone }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    var settingsScreen by remember { mutableStateOf<SettingsScreen?>(null) }
    var lastSettingsScreen by remember { mutableStateOf(SettingsScreen.Model) }
    settingsScreen?.let { lastSettingsScreen = it }
    var showModels by remember { mutableStateOf(false) }
    var showSandbox by remember { mutableStateOf(false) }
    var sandboxInitialPath by remember { mutableStateOf<String?>(null) }
    var pendingSandboxImportDir by remember { mutableStateOf(".") }
    var pendingSandboxExportPath by remember { mutableStateOf<String?>(null) }
    var providerDraft by remember { mutableStateOf<CloudProviderDraft?>(null) }
    var sheetLoadName by remember { mutableStateOf<String?>(null) }
    var emptyShakeTick by remember { mutableIntStateOf(0) }
    // Hidden robot state demo (debug): long-press the home hero or the dock
    // robot. Owned here so both entry points share one dialog.
    var showRobotDemo by remember { mutableStateOf(false) }
    // One stable lambda for every robot entry point: a fresh lambda on each
    // recomposition would invalidate the message list (and every bubble) on
    // every state change, even ones unrelated to the conversation.
    val openRobotDemo: () -> Unit = remember(viewModel) {
        { if (!viewModel.phone.state.value.active && phoneRequest == null) showRobotDemo = true }
    }
    val openSandboxAt: (String?) -> Unit = remember(viewModel) {
        { path ->
            if (!viewModel.phone.state.value.active && phoneRequest == null) {
                settingsScreen = null
                showModels = false
                sandboxInitialPath = path
                showSandbox = true
            }
        }
    }
    val robotEvents = remember { RobotEventBus() }
    var stoppedManually by remember { mutableStateOf(false) }
    val ordinaryGenerating = state.generating && !phoneActive && !phoneChat
    var wasGenerating by remember { mutableStateOf(ordinaryGenerating) }
    var wasLoadingModel by remember { mutableStateOf(state.loadingModel) }
    var lastTypingEmitMs by remember { mutableLongStateOf(0L) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    LaunchedEffect(phoneActive) {
        if (phoneActive) {
            phoneRequest = null
            showModels = false
            showSandbox = false
            settingsScreen = null
            showRobotDemo = false
            if (!drawerState.isClosed) drawerState.close()
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (!viewModel.phone.state.value.active) uri?.let(viewModel::importModel)
    }
    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (ordinaryChatIsCurrent() && uris.isNotEmpty()) {
            robotEvents.emit(RobotEvent.UserTyping)
            viewModel.attachMedia(uris)
        }
    }
    val sandboxImportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importSandboxFiles(uris, pendingSandboxImportDir) { count ->
                scope.launch {
                    snackbarHostState.showSnackbar("Импортировано в песочницу: $count")
                }
            }
        }
    }
    val sandboxExportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val rel = pendingSandboxExportPath
        pendingSandboxExportPath = null
        if (uri != null && rel != null) {
            viewModel.exportSandboxFile(rel, uri) { ok ->
                scope.launch {
                    snackbarHostState.showSnackbar(
                        if (ok) "Файл сохранён на устройство" else "Не удалось экспортировать файл",
                    )
                }
            }
        }
    }

    LaunchedEffect(ordinaryGenerating) {
        if (wasGenerating && !ordinaryGenerating) {
            when {
                stoppedManually -> stoppedManually = false
                state.error != null ||
                    state.serviceDead ||
                    state.messages.lastOrNull()?.isError == true -> {
                    robotEvents.emit(RobotEvent.ErrorOccurred)
                }
                else -> robotEvents.emit(RobotEvent.GenerationCompleted)
            }
        }
        wasGenerating = ordinaryGenerating
    }

    LaunchedEffect(state.loadingModel, state.modelLoaded) {
        if (wasLoadingModel && !state.loadingModel && state.modelLoaded) {
            robotEvents.emit(RobotEvent.ModelLoaded)
        }
        wasLoadingModel = state.loadingModel
    }

    LaunchedEffect(state.error) {
        state.error?.let {
            robotEvents.emit(RobotEvent.ErrorOccurred)
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    LaunchedEffect(state.serviceDead, emptyShakeTick) {
        if (state.serviceDead || emptyShakeTick > 0) {
            robotEvents.emit(RobotEvent.ErrorOccurred)
        }
    }

    // Keep the model sheet visible during loading so the selection, the dimmed
    // siblings and the progress line are actually seen. Close it one short
    // pulse after a successful load.
    LaunchedEffect(showModels, state.loadingModel, state.modelLoaded, state.modelName) {
        if (!showModels) {
            sheetLoadName = null
            return@LaunchedEffect
        }
        val name = sheetLoadName ?: return@LaunchedEffect
        if (!state.loadingModel && state.modelLoaded && state.modelName == name) {
            delay(1000)
            showModels = false
            sheetLoadName = null
        }
    }
    LaunchedEffect(state.memoryWarning) {
        if (state.memoryWarning != null) {
            showModels = false
            sheetLoadName = null
        }
    }

    // "+" on an empty chat does not create another one: it shakes the
    // current one so the user sees where they are.
    val onNewChat: () -> Unit = {
        if (!viewModel.phone.state.value.active && phoneRequest == null) {
            if (state.messages.isEmpty() && !phoneChat) {
                emptyShakeTick++
            } else if (!state.generating) {
                viewModel.newChat()
            }
        }
    }
    val openPhoneStart: () -> Unit = {
        val now = viewModel.state.value
        if (!viewModel.phone.state.value.active && phoneRequest == null && now.activeSessionId == shownId) {
            phoneRequest = PhoneStartRequest.open(now)
        }
    }

    val palette = ObsidianTheme.palette
    val onOpenModels: () -> Unit = {
        if (!viewModel.phone.state.value.active && phoneRequest == null) {
            settingsScreen = null
            showSandbox = false
            providerDraft = null
            showModels = true
        }
    }
    val onOpenSettings: (SettingsScreen) -> Unit = { destination ->
        if (!viewModel.phone.state.value.active && phoneRequest == null) {
            showModels = false
            showSandbox = false
            settingsScreen = destination
        }
    }

    val density = LocalDensity.current
    var topOverlayHeightPx by remember { mutableIntStateOf(0) }
    var bottomOverlayHeightPx by remember { mutableIntStateOf(0) }
    val topPaddingDp = with(density) { topOverlayHeightPx.toDp() }
    val bottomPaddingDp = with(density) { bottomOverlayHeightPx.toDp() }
    val runSessionId by remember(phone) { derivedStateOf { phone.value.sessionId } }
    val showTranscript = state.messages.isNotEmpty() && (!phoneActive || (phoneChat && shownId == runSessionId))
    val showHome = state.sessionsLoaded && state.messages.isEmpty() && !phoneActive && !phoneChat
    val autoFollow = remember { mutableStateOf(true) }
    var jumpTrigger by remember { mutableIntStateOf(0) }

    ProvideLiquidBackdrop(useFullScreenBlur = showHome) { backdropModifier, dialogOverlay ->
        Box(Modifier.fillMaxSize()) {
            ModalNavigationDrawer(
                drawerState = drawerState,
                gesturesEnabled = !phoneActive && phoneRequest == null,
                scrimColor = if (palette.isDark) {
                    palette.scrim.copy(alpha = 0.62f)
                } else {
                    palette.scrim.copy(alpha = 0.30f)
                },
                drawerContent = {
                    if (!phoneActive) AppDrawer(
                        state = state,
                        // Drawer content stays composed while closed — pass visibility
                        // so the header robot does not animate offscreen.
                        drawerActive = drawerState.targetValue == DrawerValue.Open ||
                            drawerState.isAnimationRunning,
                        snackbarHostState = snackbarHostState,
                        onSelectSession = { id ->
                            viewModel.selectSession(id)
                            scope.launch { drawerState.close() }
                        },
                        onNewChat = {
                            scope.launch { drawerState.close() }
                            onNewChat()
                        },
                        onDeleteSession = { id ->
                            viewModel.deleteSession(id)
                            scope.launch {
                                // One undo level: a newer deletion replaces the pending one.
                                snackbarHostState.currentSnackbarData?.dismiss()
                                val result = snackbarHostState.showSnackbar(
                                    message = "Чат удалён",
                                    actionLabel = "Отменить",
                                    duration = SnackbarDuration.Short,
                                )
                                if (result == SnackbarResult.ActionPerformed) {
                                    viewModel.undoDelete()
                                } else {
                                    viewModel.clearUndo()
                                }
                            }
                        },
                        onRenameSession = viewModel::renameSession,
                        onOpenSandbox = {
                            scope.launch { drawerState.close() }
                            openSandboxAt(null)
                        },
                        onOpenSettings = {
                            scope.launch { drawerState.close() }
                            onOpenSettings(SettingsScreen.Model)
                        },
                    )
                },
            ) {
                Box(Modifier.fillMaxSize()) {
                    // Layer 0 (recorded into shared backdropLayer): textured background, plus
                    // solid scrolling messages when a conversation is active.
                    Box(Modifier.fillMaxSize().then(backdropModifier)) {
                        ObsidianBackground(Modifier.fillMaxSize()) {
                            if (showTranscript) {
                                MessageList(
                                    messages = state.messages,
                                    live = viewModel.live,
                                    activeSessionId = state.activeSessionId,
                                    scrollRequest = state.scrollRequest,
                                    robotState = robotStateFor(state),
                                    loadingModel = state.loadingModel,
                                    robotEvents = robotEvents,
                                    onRobotLongPress = openRobotDemo,
                                    onOpenSandbox = openSandboxAt,
                                    topPadding = topPaddingDp,
                                    bottomPadding = bottomPaddingDp,
                                    autoFollow = autoFollow,
                                    jumpTrigger = jumpTrigger,
                                )
                            }
                        }
                    }

                    // On an empty chat, HomeEmptyState sits above the recorded ObsidianBackground
                    // so its CTA button and QuickActionCards refract the background waves cleanly.
                    if (showHome) {
                        HomeEmptyState(
                            state = state,
                            shakeTick = emptyShakeTick,
                            robotEvents = robotEvents,
                            onChooseModel = onOpenModels,
                            onSuggestion = { suggestion ->
                                robotEvents.emit(RobotEvent.UserTyping)
                                viewModel.onInputChange(suggestion)
                            },
                            onOpenRobotDemo = openRobotDemo,
                            topPadding = topPaddingDp,
                            bottomPadding = bottomPaddingDp,
                        )
                    } else if (showTranscript) {
                        JumpToLatestButton(
                            autoFollow = autoFollow,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 14.dp, bottom = bottomPaddingDp + 12.dp),
                            onClick = {
                                autoFollow.value = true
                                robotEvents.emit(RobotEvent.ScrollFinished)
                                jumpTrigger++
                            },
                        )
                    }

                    // Layer 1 (floating above backdropLayer): TopBar, status pill, progress, service alert.
                    Column(
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .onSizeChanged { topOverlayHeightPx = it.height },
                    ) {
                        if (phoneActive) {
                            PhoneRunHeader(chat?.takeIf { it.isPhone && it.id == runSessionId }?.modelName)
                        } else {
                            ObsidianTopBar(
                                state = state,
                                onMenu = { if (phoneRequest == null) scope.launch { drawerState.open() } },
                                onModelClick = onOpenModels,
                                onSandbox = { openSandboxAt(null) },
                                onGenerationSettings = { onOpenSettings(SettingsScreen.Generation) },
                                onNewChat = onNewChat,
                            )
                            StatusStrip(state, onFreeMemory = viewModel::freeMemory)
                        }
                        val promptProgress = state.progress?.takeIf { !phoneActive && it.phase == GenerationPhase.PROMPT }
                        when {
                            !phoneActive && state.loadingModel -> ObsidianProgressLine(
                                progress = null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp)
                                    .height(3.dp),
                                trackColor = palette.elevated.copy(alpha = 0.65f),
                                accent = palette.silver,
                            )
                            promptProgress != null -> ObsidianProgressLine(
                                progress = if (promptProgress.total > 0) {
                                    promptProgress.processed.toFloat() / promptProgress.total
                                } else {
                                    0f
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp)
                                    .height(3.dp),
                                trackColor = palette.elevated.copy(alpha = 0.65f),
                                accent = palette.silver,
                            )
                        }

                        if (!phoneActive && state.serviceDead) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .liquidGlass(
                                        shape = MaterialTheme.shapes.medium,
                                        tintColor = palette.error.copy(alpha = 0.16f),
                                        fallbackColor = palette.card,
                                    )
                                    .clip(MaterialTheme.shapes.medium)
                                    .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                StateDot(color = palette.error, size = 6.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Процесс инференса остановлен",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = palette.textPrimary,
                                    )
                                    Text(
                                        "Модель выгружена. Можно загрузить её снова.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.textSecondary,
                                    )
                                }
                                val reloadEnabled = state.modelName != null && !state.loadingModel
                                Box(
                                    Modifier
                                        .heightIn(min = 38.dp)
                                        .graphicsLayer { alpha = if (reloadEnabled) 1f else 0.4f }
                                        .clip(PillShape)
                                        .background(palette.nested)
                                        .border(1.dp, palette.silver.copy(alpha = 0.35f), PillShape)
                                        .pressable(enabled = reloadEnabled, onClick = viewModel::reloadModel)
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        "Перезапустить",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.silver,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    // Measure the entire dock, including wrapped actions, snackbar and consumed insets.
                    Column(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .onSizeChanged { bottomOverlayHeightPx = it.height }
                            .navigationBarsPadding()
                            .imePadding(),
                    ) {
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                        if (phoneActive) {
                            PhoneRunDock(viewModel.phone, phone, chat?.takeIf { it.isPhone }?.id)
                        } else if (state.sessionsLoaded && chat != null) {
                            PhoneIdleBar(
                                phoneChat = phoneChat,
                                cloud = cloudAvailable,
                                enabled = !state.generating && !state.loadingModel,
                                onStart = openPhoneStart,
                                onNewChat = onNewChat,
                                onChooseModel = onOpenModels,
                            )
                            if (!phoneChat && (state.modelLoaded || state.messages.isNotEmpty())) {
                                ChatInputBar(
                                    state = state,
                                    onInput = { text ->
                                        if (ordinaryChatIsCurrent()) {
                                            viewModel.onInputChange(text)
                                            val now = android.os.SystemClock.uptimeMillis()
                                            if (text.isNotEmpty() && now - lastTypingEmitMs >= 1300L) {
                                                lastTypingEmitMs = now
                                                robotEvents.emit(RobotEvent.UserTyping)
                                            }
                                        }
                                    },
                                    onSend = {
                                        if (ordinaryChatIsCurrent()) {
                                            robotEvents.emit(RobotEvent.MessageSent)
                                            viewModel.send()
                                        }
                                    },
                                    onStop = {
                                        if (ordinaryChatIsCurrent()) {
                                            stoppedManually = true
                                            robotEvents.emit(RobotEvent.GenerationStopped)
                                            viewModel.stop()
                                        }
                                    },
                                    onAttach = {
                                        if (ordinaryChatIsCurrent()) mediaPicker.launch(mediaMimeTypes(state))
                                    },
                                    onRemoveAttachment = viewModel::removePendingAttachment,
                                )
                            }
                        }
                    }
                }
            }

            PhoneStartSheet(
                request = phoneRequest,
                ui = state,
                phoneState = phone,
                onDismiss = { phoneRequest = null },
                onStart = { request, task, trust, images ->
                    if (phoneRequest === request) {
                        // Consume before dispatch (including failures). A second tap cannot start a run.
                        phoneRequest = null
                        val now = viewModel.state.value
                        val agent = viewModel.phone.state.value
                        val problem = when {
                            !request.matches(now) -> "Получатель изменился. Откройте задачу и дайте согласие заново."
                            agent.active || now.generating || now.loadingModel -> "Уже выполняется другая задача."
                            !agent.connected -> "Служба отключена. Включите её в специальных возможностях Android."
                            !viewModel.startPhoneTask(task, trust, images) && viewModel.state.value.error == null ->
                                "Не удалось запустить задачу. Проверьте, доступна ли служба и её кнопка «Стоп»."
                            else -> null
                        }
                        if (problem != null) scope.launch { snackbarHostState.showSnackbar(problem) }
                    }
                },
            )

            LiquidBottomSheet(
                visible = showModels && !phoneActive,
                onDismissRequest = {
                    // While the provider form is open, the first dismiss returns to
                    // the list; the second one closes the sheet.
                    if (providerDraft != null) {
                        providerDraft = null
                        viewModel.clearCloudEditor()
                    } else {
                        showModels = false
                        sheetLoadName = null
                    }
                },
            ) {
                val draft = providerDraft
                if (draft == null) {
                    ModelsSheet(
                        state = state,
                        onPick = { picker.launch(arrayOf("*/*")) },
                        onLoad = { file ->
                            sheetLoadName = file.name
                            viewModel.loadModel(file)
                        },
                        onDelete = viewModel::deleteModel,
                        onUnload = viewModel::unloadModel,
                        onMmproj = viewModel::matchedMmproj,
                        onSelectCloud = { providerId, modelId ->
                            sheetLoadName = modelId
                            viewModel.selectCloudModel(providerId, modelId)
                        },
                        onAddProvider = {
                            viewModel.clearCloudEditor()
                            providerDraft = CloudProviderDraft()
                        },
                        onEditProvider = { provider ->
                            viewModel.clearCloudEditor()
                            providerDraft = CloudProviderDraft(
                                id = provider.id,
                                name = provider.name,
                                baseUrl = provider.baseUrl,
                                apiKey = provider.apiKey,
                                models = provider.models,
                            )
                        },
                        onDeleteProvider = viewModel::deleteCloudProvider,
                    )
                } else {
                    ProviderEditorPage(
                        draft = draft,
                        editor = state.cloudEditor,
                        savedProvider = state.providers.firstOrNull { it.id == draft.id },
                        onDraftChange = { next ->
                            viewModel.onCloudDraftChanged(draft, next)
                            providerDraft = next
                        },
                        onFetch = viewModel::fetchCloudModels,
                        onProbe = { modelId -> viewModel.probeCloud(draft, modelId) },
                        onSave = { saved ->
                            viewModel.saveCloudProvider(saved)
                            providerDraft = null
                            viewModel.clearCloudEditor()
                        },
                        onCancel = {
                            providerDraft = null
                            viewModel.clearCloudEditor()
                        },
                    )
                }
            }

            LiquidBottomSheet(
                visible = settingsScreen != null,
                onDismissRequest = { settingsScreen = null },
            ) {
                // Both destinations edit the same Settings value. A key prevents
                // local draft/focus/disclosure state leaking between their UIs.
                androidx.compose.runtime.key(lastSettingsScreen) {
                    when (lastSettingsScreen) {
                        SettingsScreen.Model -> SettingsSheet(
                            state = state,
                            onUpdate = viewModel::updateSettings,
                            onReload = viewModel::reloadModel,
                            onUpdateGlass = viewModel::updateGlassSettings,
                        )
                        SettingsScreen.Generation -> GenerationSettingsSheet(
                            state = state,
                            onUpdate = viewModel::updateSettings,
                            onUpdateCloudCompat = viewModel::updateCloudCompat,
                            onProbeCloud = viewModel::probeActiveCloudModel,
                            onUpdateGlass = viewModel::updateGlassSettings,
                        )
                    }
                }
            }

            LiquidBottomSheet(
                visible = showSandbox,
                onDismissRequest = {
                    showSandbox = false
                    sandboxInitialPath = null
                },
            ) {
                val activeSandbox = remember(state.activeSessionId) {
                    viewModel.activeSandbox()
                }
                SandboxSheet(
                    state = state,
                    sandbox = activeSandbox,
                    initialPath = sandboxInitialPath,
                    onToggleTools = { enabled ->
                        viewModel.updateSettings { it.copy(toolsEnabled = enabled) }
                    },
                    onRefreshSummary = viewModel::refreshSandboxSummary,
                    onRunPython = viewModel::runSandboxPython,
                    onStopPython = viewModel::stopSandboxPython,
                    onRequestImport = { targetDir ->
                        pendingSandboxImportDir = targetDir
                        sandboxImportPicker.launch(arrayOf("*/*"))
                    },
                    onRequestExport = { fileRel, suggestedName ->
                        pendingSandboxExportPath = fileRel
                        sandboxExportPicker.launch(suggestedName)
                    },
                )
            }

            if (showRobotDemo) {
                RobotDemoDialog { showRobotDemo = false }
            }

            state.memoryWarning?.let { warning ->
                MemoryWarningDialog(
                    warning = warning,
                    busy = state.freeMemoryBusy,
                    onFreeMemory = viewModel::freeMemory,
                    onReduce = viewModel::applySuggestedAndLoad,
                    onLoadAnyway = viewModel::loadAnyway,
                    onCancel = viewModel::dismissMemoryWarning,
                )
            }

            dialogOverlay()
        }
    }
}

@Composable
private fun MemoryWarningDialog(
    warning: MemoryWarning,
    busy: Boolean,
    onFreeMemory: () -> Unit,
    onReduce: () -> Unit,
    onLoadAnyway: () -> Unit,
    onCancel: () -> Unit,
) {
    val palette = ObsidianTheme.palette
    LiquidDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                "Памяти может не хватить",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary,
            )
        },
        text = {
            Column {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(palette.surface)
                        .border(1.dp, palette.hairline, MaterialTheme.shapes.small)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("НУЖНО", style = EyebrowStyle, color = palette.textMuted)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "≈ ${formatRam(warning.needMb)}",
                            style = MonoNumeric.copy(color = palette.textPrimary),
                        )
                    }
                    Box(
                        Modifier
                            .width(1.dp)
                            .height(30.dp)
                            .background(palette.hairline),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("СВОБОДНО", style = EyebrowStyle, color = palette.textMuted)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            formatRam(warning.availMb),
                            style = MonoNumeric.copy(color = palette.error),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Для этой модели нужно примерно ${formatRam(warning.needMb)} " +
                        "(файл + KV-кэш + запас). С mmap модель может загрузиться, " +
                        "но система может её выгрузить.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                )
                Spacer(Modifier.height(14.dp))
                ObsidianButton(
                    text = if (busy) "Освобождаю память…" else "Освободить память",
                    onClick = onFreeMemory,
                    enabled = !busy,
                )
                Spacer(Modifier.height(7.dp))
                ObsidianButton(
                    text = "Уменьшить контекст до ${warning.suggestedCtx} и KV q8_0",
                    onClick = onReduce,
                    enabled = !busy,
                    style = ObsidianButtonStyle.Secondary,
                )
                Spacer(Modifier.height(7.dp))
                ObsidianButton(
                    text = "Всё равно загрузить (mmap)",
                    onClick = onLoadAnyway,
                    enabled = !busy,
                    style = ObsidianButtonStyle.Ghost,
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            ObsidianDialogButton(
                text = "Отмена",
                onClick = onCancel,
                enabled = !busy,
            )
        },
    )
}

/** Status line shared by the home strip and the conversation avatar header. */
private data class StatusLine(
    val text: String?,
    val active: Boolean,
    val accent: Color,
)

@Composable
private fun statusLineFor(state: UiState): StatusLine {
    val palette = ObsidianTheme.palette
    val progress = state.progress
    val text = when {
        progress != null && progress.phase == GenerationPhase.PROMPT ->
            if (progress.total > 0) {
                "промпт ${progress.processed}/${progress.total}"
            } else {
                "промпт ${progress.processed}"
            }
        // While a tool runs there is no generation in flight: show which
        // step is executing instead of the generic label.
        state.generating && state.status != null -> state.status
        state.generating -> "генерация"
        else -> state.status
    }
    val accent = when {
        state.serviceDead -> palette.error
        progress != null || state.generating -> palette.silver
        else -> palette.textMuted
    }
    return StatusLine(text, state.generating || progress != null, accent)
}

@Composable
private fun StatusStrip(state: UiState, onFreeMemory: () -> Unit) {
    val palette = ObsidianTheme.palette
    val status = statusLineFor(state)
    val visible = status.text != null || state.showFreeMemory

    AnimatedVisibility(visible = visible) {
        val glassEnabled = LocalGlassSettings.current.enabled
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .then(
                    if (glassEnabled) {
                        Modifier
                            .liquidGlass(
                                shape = PillShape,
                                fallbackColor = palette.card,
                            )
                            .clip(PillShape)
                    } else {
                        Modifier
                    },
                ),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StateDot(
                    color = status.accent,
                    size = 5.dp,
                    pulse = state.loadingModel,
                )
                Spacer(Modifier.width(8.dp))
                if (status.text != null) {
                    Text(
                        text = status.text,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 0.2.sp,
                        ),
                        color = if (status.active) palette.silver else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (state.showFreeMemory) {
                    Box(
                        Modifier
                            .heightIn(min = 34.dp)
                            .graphicsLayer { alpha = if (!state.freeMemoryBusy) 1f else 0.45f }
                            .clip(PillShape)
                            .background(palette.card)
                            .border(1.dp, palette.silver.copy(alpha = 0.35f), PillShape)
                            .pressable(enabled = !state.freeMemoryBusy, onClick = onFreeMemory)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            if (state.freeMemoryBusy) "…" else "Освободить",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.silver,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (state.generating) {
                SilverShimmerLine(
                    modifier = Modifier.fillMaxWidth().height(1.dp),
                    color = palette.silver,
                )
            }
        }
    }
}

@Composable
private fun PendingAttachmentChip(attachment: Attachment, onRemove: () -> Unit) {
    val palette = ObsidianTheme.palette
    Row(
        Modifier
            .liquidGlass(
                shape = PillShape,
                fallbackColor = palette.card,
            )
            .clip(PillShape)
            .padding(start = 6.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (attachment.kind == "image") {
            val bitmap by produceState<ImageBitmap?>(null, attachment.path) {
                value = withContext(Dispatchers.IO) { decodeSampledBitmap(attachment.path) }
            }
            val image = bitmap
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = attachment.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape),
                )
            } else {
                Icon(
                    AppIcons.Image,
                    contentDescription = null,
                    tint = palette.textSecondary,
                    modifier = Modifier.size(26.dp),
                )
            }
        } else {
            Icon(
                AppIcons.Audio,
                contentDescription = null,
                tint = palette.textSecondary,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(7.dp))
        Column(Modifier.widthIn(max = 150.dp)) {
            Text(
                attachment.name,
                style = MaterialTheme.typography.labelMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (attachment.kind == "image") "изображение" else "аудио",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textMuted,
            )
        }
        Spacer(Modifier.width(6.dp))
        ObsidianIconButton(
            icon = Icons.Filled.Close,
            contentDescription = "Убрать",
            onClick = onRemove,
            container = palette.nested,
            borderColor = palette.hairline,
            tint = palette.textSecondary,
            size = 34.dp,
            iconSize = 16.dp,
            shape = CircleShape,
        )
    }
}

@Composable
private fun ChatInputBar(
    state: UiState,
    modifier: Modifier = Modifier,
    onInput: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onAttach: () -> Unit,
    onRemoveAttachment: (Attachment) -> Unit,
) {
    val palette = ObsidianTheme.palette
    val glassEnabled = LocalGlassSettings.current.enabled
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val fieldShape = RoundedCornerShape(24.dp)
    val border by animateColorAsState(
        targetValue = when {
            focused -> palette.silver.copy(alpha = 0.55f)
            else -> palette.hairline
        },
        animationSpec = if (reduced) snap() else tween(MotionTokens.Durations.MICRO),
        label = "inputBorder",
    )

    var completionTick by remember { mutableIntStateOf(0) }
    var wasGenerating by remember { mutableStateOf(state.generating) }
    LaunchedEffect(state.generating) {
        if (wasGenerating && !state.generating) completionTick++
        wasGenerating = state.generating
    }
    val canSend = state.modelLoaded &&
        (state.input.isNotBlank() || state.pendingAttachments.isNotEmpty())

    Column(
        modifier
            .fillMaxWidth()
            .then(
                if (glassEnabled) {
                    Modifier.background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                palette.background.copy(alpha = 0.42f),
                            ),
                        ),
                    )
                } else {
                    Modifier.background(palette.surface)
                },
            ),
    ) {
        if (!glassEnabled) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(
                                palette.hairline.copy(alpha = 0f),
                                palette.hairlineStrong,
                                palette.hairline.copy(alpha = 0f),
                            ),
                        ),
                    ),
            )
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            if (state.pendingAttachments.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp, start = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    for (attachment in state.pendingAttachments) {
                        PendingAttachmentChip(attachment) {
                            onRemoveAttachment(attachment)
                        }
                    }
                }
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Row(
                    Modifier
                        .weight(1f)
                        .liquidGlass(
                            shape = fieldShape,
                            fallbackColor = palette.card,
                        )
                        .then(
                            if (focused) {
                                Modifier.border(1.dp, border, fieldShape)
                            } else {
                                Modifier
                            },
                        )
                        .clip(fieldShape)
                        .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (state.modelLoaded && (state.supportsVision || state.supportsAudio)) {
                        ObsidianIconButton(
                            icon = AppIcons.Attach,
                            contentDescription = "Прикрепить изображение или аудио",
                            onClick = onAttach,
                            enabled = !state.generating,
                            tint = palette.textSecondary,
                            size = 42.dp,
                            iconSize = 20.dp,
                            shape = CircleShape,
                        )
                    }
                    BasicTextField(
                        value = state.input,
                        onValueChange = onInput,
                        modifier = Modifier
                            .weight(1f)
                            .padding(
                                start = if (state.supportsVision || state.supportsAudio) 2.dp else 10.dp,
                                end = 8.dp,
                                top = 10.dp,
                                bottom = 10.dp,
                            ),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = palette.textPrimary,
                        ),
                        maxLines = 5,
                        cursorBrush = SolidColor(palette.silver),
                        interactionSource = interaction,
                        decorationBox = { inner ->
                            Box {
                                if (state.input.isEmpty()) {
                                    Text(
                                        text = if (state.modelLoaded) {
                                            "Сообщение…"
                                        } else {
                                            "Сначала загрузите модель"
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }
                Spacer(Modifier.width(8.dp))
                SendStopButton(
                    generating = state.generating,
                    enabled = canSend,
                    completionTick = completionTick,
                    onSend = onSend,
                    onStop = onStop,
                )
            }
        }
    }
}

/**
 * Circular morph between send and stop: the silver disc transitions into a
 * dark bordered circle while generating, and a single silver pulse confirms
 * the end of the answer.
 */
@Composable
private fun SendStopButton(
    generating: Boolean,
    enabled: Boolean,
    completionTick: Int,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    val palette = ObsidianTheme.palette
    val reduced = LocalReducedMotion.current
    val background by animateColorAsState(
        targetValue = when {
            generating -> palette.nested
            enabled -> palette.silver
            else -> palette.elevated
        },
        animationSpec = tween(MotionTokens.Durations.MICRO),
        label = "sendStopBackground",
    )
    val foreground = when {
        generating -> palette.error
        palette.isDark -> palette.onSilver
        else -> palette.onSilver
    }
    val interactive = generating || enabled
    val shape = CircleShape
    val glassEnabled = LocalGlassSettings.current.enabled
    val pressState = rememberLiquidPressState()
    val glassTint = when {
        generating -> palette.error.copy(alpha = 0.22f)
        enabled -> palette.silver.copy(alpha = if (glassEnabled) 0.28f else 1f)
        else -> palette.elevated.copy(alpha = 0.18f)
    }
    val iconTint = when {
        generating -> palette.error
        glassEnabled -> palette.textPrimary
        else -> foreground
    }
    Box(
        Modifier
            .size(48.dp)
            .graphicsLayer { alpha = if (interactive) 1f else 0.4f }
            .liquidGlass(
                shape = shape,
                tintColor = glassTint,
                pressState = pressState,
                fallbackColor = background,
            )
            .clip(shape)
            .clickable(enabled = interactive) {
                if (generating) onStop() else onSend()
            },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = generating,
            transitionSpec = {
                if (reduced) {
                    fadeIn(tween(MotionTokens.Durations.FADE_REDUCED)) togetherWith
                        fadeOut(tween(MotionTokens.Durations.FADE_REDUCED))
                } else {
                    (
                        fadeIn(tween(MotionTokens.Durations.MICRO)) +
                            scaleIn(
                                initialScale = 0.45f,
                                animationSpec = MotionTokens.Springs.Press,
                            )
                        ) togetherWith (
                        fadeOut(tween(MotionTokens.Durations.FADE_REDUCED)) +
                            scaleOut(targetScale = 0.45f)
                        )
                }
            },
            label = "sendStopMorph",
        ) { isGenerating ->
            Icon(
                imageVector = if (isGenerating) AppIcons.Stop else Icons.AutoMirrored.Filled.Send,
                contentDescription = if (isGenerating) "Остановить" else "Отправить",
                tint = iconTint,
                modifier = Modifier.size(if (isGenerating) 17.dp else 21.dp),
            )
        }
        SilverPulseOverlay(
            trigger = completionTick,
            color = palette.silver,
            modifier = Modifier.matchParentSize(),
            maxScale = 1.5f,
        )
    }
}

@Composable
internal fun SessionRow(
    session: SessionSummary,
    active: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = ObsidianTheme.palette
    val background by animateColorAsState(
        targetValue = if (active) palette.nested else palette.card,
        animationSpec = tween(MotionTokens.Durations.SHORT),
        label = "sessionBackground",
    )
    val borderColor by animateColorAsState(
        targetValue = if (active) palette.silver.copy(alpha = 0.42f) else palette.hairline,
        animationSpec = tween(MotionTokens.Durations.SHORT),
        label = "sessionBorder",
    )

    val rowShape = MaterialTheme.shapes.medium
    Box(modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            androidx.compose.material3.Surface(
                onClick = onSelect,
                enabled = enabled,
                shape = rowShape,
                color = background,
                contentColor = palette.textPrimary,
                border = BorderStroke(1.dp, borderColor),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(start = 14.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (session.isPhone) {
                                SessionModelBadge("АГЕНТ")
                                Spacer(Modifier.width(5.dp))
                            }
                            Text(
                                session.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) palette.textPrimary else palette.textPrimary.copy(alpha = 0.92f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val preview = session.preview.ifBlank {
                            if (session.messageCount > 0) "Думает…" else ""
                        }
                        if (preview.isNotBlank()) {
                            Text(
                                preview,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 5.dp),
                        ) {
                            Text(
                                "${session.messageCount} сообщ. · " + shortRelativeTime(session.updatedAt),
                                style = MonoSmall,
                                color = palette.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (session.modelName.isNotBlank()) {
                                SessionModelBadge(session.modelName)
                            }
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    ObsidianIconButton(
                        icon = Icons.Outlined.Create,
                        contentDescription = "Переименовать",
                        onClick = onRename,
                        enabled = enabled,
                        container = palette.nested,
                        borderColor = palette.hairline,
                        tint = palette.textSecondary,
                        size = 38.dp,
                        iconSize = 17.dp,
                        shape = CircleShape,
                        // Keep list actions lightweight: no per-button press
                        // animation state or graphics layer during flings.
                        pressEffect = false,
                    )
                    Spacer(Modifier.width(5.dp))
                    ObsidianIconButton(
                        icon = Icons.Outlined.Delete,
                        contentDescription = "Удалить чат",
                        onClick = onDelete,
                        enabled = enabled,
                        container = palette.nested,
                        borderColor = palette.hairline,
                        tint = if (active) palette.error.copy(alpha = 0.85f) else palette.textMuted,
                        size = 38.dp,
                        iconSize = 17.dp,
                        shape = CircleShape,
                        pressEffect = false,
                    )
                }
            }
            if (active) {
                androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                    drawRoundRect(
                        color = palette.silver.copy(alpha = 0.8f),
                        topLeft = androidx.compose.ui.geometry.Offset(1.dp.toPx(), 11.dp.toPx()),
                        size = androidx.compose.ui.geometry.Size(
                            2.dp.toPx(),
                            size.height - 22.dp.toPx(),
                        ),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                            1.dp.toPx(),
                            1.dp.toPx(),
                        ),
                    )
                }
            }
    }
}

/** Compact "1 мин / 3 ч / 4 дн" label for the chat list. */
private fun shortRelativeTime(timestamp: Long): String {
    val minutes = ((System.currentTimeMillis() - timestamp) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "сейчас"
        minutes < 60 -> "$minutes мин"
        minutes < 1440 -> "${minutes / 60} ч"
        minutes < 1440 * 7 -> "${minutes / 1440} дн"
        minutes < 1440 * 30 -> "${minutes / (1440 * 7)} нед"
        else -> "${minutes / (1440 * 30)} мес"
    }
}

/** Tiny technical badge naming the model the chat was held with. */
@Composable
private fun SessionModelBadge(name: String) {
    val palette = ObsidianTheme.palette
    Box(
        Modifier
            .widthIn(max = 108.dp)
            .clip(PillShape)
            .background(palette.elevated.copy(alpha = 0.6f))
            .border(1.dp, palette.hairline, PillShape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            name.removeSuffix(".gguf").removeSuffix(".GGUF").take(18),
            style = MonoSmall.copy(fontSize = 9.sp),
            color = palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun formatSize(bytes: Long): String {
    val mb = bytes / 1024.0 / 1024.0
    return if (mb >= 1024) {
        String.format(Locale.ROOT, "%.2f ГБ", mb / 1024)
    } else {
        String.format(Locale.ROOT, "%.0f МБ", mb)
    }
}

internal fun formatRam(mb: Long): String =
    if (mb >= 1024) {
        String.format(Locale.ROOT, "%.1f ГБ", mb / 1024.0)
    } else {
        "$mb МБ"
    }



private fun mediaMimeTypes(state: UiState): Array<String> = when {
    state.supportsVision && state.supportsAudio -> arrayOf("image/*", "audio/*")
    state.supportsVision -> arrayOf("image/*")
    state.supportsAudio -> arrayOf("audio/*")
    else -> arrayOf("image/*", "audio/*")
}
