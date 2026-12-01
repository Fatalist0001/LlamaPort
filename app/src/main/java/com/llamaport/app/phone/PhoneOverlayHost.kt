package com.llamaport.app.phone

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.llamaport.app.ui.motion.ProvideReducedMotion
import com.llamaport.app.ui.robot.AsciiRobot
import com.llamaport.app.ui.robot.RobotState
import com.llamaport.app.ui.theme.LlamaPortTheme
import com.llamaport.app.ui.theme.ObsidianTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** All window operations (including the checks immediately before a device action) run on Main. */
internal class PhoneOverlayHost(
    private val service: AccessibilityService,
    private val coordinator: PhoneCoordinator,
) {
    private val wm get() = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var window: Panel? = null
    val editing: Boolean get() = window?.let { it.farewell == null && (it.editorRun != null || it.yieldingFocus) } == true

    private fun px(dp: Int) = (dp * service.resources.displayMetrics.density).roundToInt()

    /** Success means addView was accepted. Do not arm until ready() also succeeds after layout. */
    fun show(): Boolean {
        val old = window
        if (old != null) {
            if (old.farewell == null) return old.root.isAttachedToWindow || !old.wasReady
            remove(old)
        }
        val p = Panel()
        window = p
        return try {
            p.install()
            wm.addView(p.root, p.params)
            true
        } catch (_: RuntimeException) {
            remove(p)
            false
        }
    }

    fun ready(): Boolean {
        val p = window ?: return false
        val ok = p.farewell == null && p.fullyVisible(p.stopRect, px(48))
        if (ok) p.wasReady = true else if (p.wasReady && p.farewell == null) p.checkSoon()
        return ok
    }

    /** Full physical window, not just opaque pixels, robot or Stop. Never move it for a capture. */
    fun boundsOnScreen(): Rect? {
        val root = window?.root ?: return null
        if (!root.isAttachedToWindow || root.width <= 0 || root.height <= 0) return null
        val xy = IntArray(2)
        root.getLocationOnScreen(xy)
        return Rect(xy[0], xy[1], xy[0] + root.width, xy[1] + root.height)
    }

    fun hide() { window?.let(::remove) }

    /** FINISHED only: keep a non-interactive receipt, not the capability that produced it. */
    fun retire() {
        val p = window ?: return
        val s = coordinator.state.value
        if (s.phase != PhonePhase.FINISHED || s.bubble.isBlank() || !ready()) { hide(); return }
        p.farewell = s.bubble
        p.endEditor()
        p.rejectPreview()
        p.params.flags = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE
        if (p.relayout()) main.postDelayed(p.expire, 4_000)
    }

    private fun remove(p: Panel) {
        if (window !== p) return
        window = null // Reentrant stop/disarm and callbacks from a retired window are harmless.
        try {
            if (p.farewell == null && coordinator.state.value.active) {
                coordinator.stop("Панель управления недоступна")
            }
        } finally {
            main.removeCallbacks(p.health)
            main.removeCallbacks(p.expire)
            p.releaseEditor()
            p.rejectPreview()
            if (p.root.parent != null) runCatching { wm.removeViewImmediate(p.root) }
            p.compose.disposeComposition()
            p.owner.destroy()
        }
    }

    /** Local consent for the *same sanitized bytes* the bridge proposes to send (Android 11–13). */
    suspend fun approveImage(image: PhoneImage, active: () -> Boolean): Boolean {
        if (Build.VERSION.SDK_INT !in 30..33 || image.mime != "image/jpeg" || image.bytes.size !in 1..480 * 1024) return false
        val p = window ?: return false
        val run = coordinator.state.value.runId ?: return false
        fun valid() = window === p && !editing && ready() && coordinator.state.value.let {
            it.phase == PhonePhase.RUNNING && it.runId == run
        } && active()
        if (!valid() || p.preview != null) return false
        val originalBounds = boundsOnScreen() ?: return false
        val bytes = image.bytes.copyOf()
        try {
            val bitmap = withContext(Dispatchers.Default) { phoneDecodePreview(bytes) } ?: return false
            if (!valid() || p.preview != null || boundsOnScreen() != originalBounds) return false
            val request = PhoneFrameConsent(run, bitmap)
            p.preview = request
            try {
                val allowed = withTimeoutOrNull(60_000) { request.answer.await() } == true
                if (!allowed || !request.drawn || !valid() || !p.fullyVisible(request.pictureRect, px(80))) return false
            } finally {
                if (p.preview === request) p.preview = null
            }
            // Let WM apply the collapsed frame before the bridge revalidates the original surface.
            return withTimeoutOrNull(500) {
                while (valid() && (request.composed || boundsOnScreen() != originalBounds)) delay(16)
                valid() && !request.composed && boundsOnScreen() == originalBounds && bytes.contentEquals(image.bytes)
            } == true
        } finally {
            bytes.fill(0)
        }
    }

    private inner class Panel {
        val owner = PhoneOverlayOwner()
        val root = PhoneOverlayRoot(service)
        val compose = ComposeView(service)
        val params = LayoutParams(WRAP_CONTENT, WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT).apply {
            // TOP|START is intentionally fixed. Expansion is away from Stop, not across it.
            gravity = Gravity.TOP or Gravity.START
            x = px(6); y = px(6)
            title = "LlamaPort · Управление телефоном"
            windowAnimations = 0
            softInputMode = LayoutParams.SOFT_INPUT_ADJUST_RESIZE or LayoutParams.SOFT_INPUT_STATE_UNCHANGED
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            if (Build.VERSION.SDK_INT >= 30) {
                fitInsetsTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                setFitInsetsIgnoringVisibility(true)
            }
        }
        var editorRun by mutableStateOf<String?>(null)
        var yieldingFocus by mutableStateOf(false)
        var farewell by mutableStateOf<String?>(null)
        var preview by mutableStateOf<PhoneFrameConsent?>(null)
        var wasReady = false
        private var lost = false
        var stopRect: Rect? = null
        private var sawOwnIme = false
        private var unregisterBack: (() -> Unit)? = null
        private var healthPosted = false
        val expire = Runnable { if (window === this && farewell != null) remove(this) }
        val health = Runnable {
            healthPosted = false
            if (window === this && farewell == null && !fullyVisible(stopRect, px(48)) && wasReady) remove(this)
        }

        fun checkSoon() {
            if (!healthPosted && window === this && farewell == null) { healthPosted = true; main.post(health) }
        }

        fun install() {
            owner.start()
            root.setViewTreeLifecycleOwner(owner)
            root.setViewTreeSavedStateRegistryOwner(owner)
            root.onLost = {
                if (window === this && !lost) {
                    lost = true // Fail every capability check immediately, even inside a touch dispatch.
                    main.post { remove(this) }
                }
            }
            root.onChanged = ::checkSoon
            root.onBack = { if (editorRun != null) { endEditor(); true } else false }
            root.onFocus = { focused ->
                if (!focused) yieldingFocus = false
                if (editorRun != null) {
                    if (!focused) endEditor()
                    else if (Build.VERSION.SDK_INT >= 33 && unregisterBack == null) unregisterBack = phoneOverlayBack(root, ::endEditor)
                }
            }
            // No event subscription / window scan for anyone else's keyboard. Only *our focused
            // editor* observes its own transition; initial hidden and hardware IMEs are valid.
            ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
                if (editorRun != null && root.hasWindowFocus()) {
                    val visible = insets.isVisible(WindowInsetsCompat.Type.ime())
                    val closed = sawOwnIme && !visible
                    sawOwnIme = visible
                    if (closed) {
                        val run = editorRun
                        main.post { if (window === this && editorRun == run && !sawOwnIme) endEditor() }
                    }
                }
                checkSoon()
                insets
            }
            root.addView(compose, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> checkSoon() }
            compose.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            compose.setContent { LlamaPortTheme { ProvideReducedMotion { Contents(this@Panel) } } }
        }

        fun fullyVisible(local: Rect?, minSize: Int): Boolean {
            if (lost || local == null || local.width() < minSize || local.height() < minSize ||
                !root.isAttachedToWindow || !root.isShown || root.windowVisibility != View.VISIBLE) return false
            val visible = Rect()
            if (!root.getLocalVisibleRect(visible) || !visible.contains(local)) return false
            val bounds = boundsOnScreen() ?: return false
            val physical = Rect(local).apply { offset(bounds.left, bounds.top) }
            root.getWindowVisibleDisplayFrame(visible)
            return visible.contains(physical)
        }

        fun relayout(): Boolean = try {
            wm.updateViewLayout(root, params); true
        } catch (_: RuntimeException) { remove(this); false }

        fun robotTap(run: String?) {
            if (window !== this || farewell != null || run == null || coordinator.state.value.runId != run) return
            if (editorRun != null) { endEditor(); return }
            if (yieldingFocus || !coordinator.state.value.active) return
            // Pausing invalidates any in-flight action, capture and confirmation BEFORE focus/IME.
            coordinator.pause()
            rejectPreview()
            if (window !== this || coordinator.state.value.let { it.phase != PhonePhase.PAUSED || it.runId != run }) return
            editorRun = run
            params.flags = LayoutParams.FLAG_NOT_TOUCH_MODAL
            relayout()
        }

        fun releaseEditor() {
            unregisterBack?.let { runCatching { it() } }; unregisterBack = null
            if (editorRun != null && root.hasWindowFocus() && root.windowToken != null) {
                val imm = service.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                runCatching { imm.hideSoftInputFromWindow(root.windowToken, 0) }
            }
            editorRun = null
            sawOwnIme = false
        }

        fun endEditor() {
            if (editorRun == null) return
            // Keep bridge reads/Resume disabled until WM actually returns focus to the target.
            yieldingFocus = root.hasWindowFocus() && farewell == null
            releaseEditor()
            if (window === this) {
                params.flags = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL
                relayout()
            }
        }

        fun rejectPreview() { val pending = preview; preview = null; pending?.answer?.complete(false) }
    }

    @Composable
    private fun Contents(p: Panel) {
        val state by coordinator.state.collectAsState()
        val run = state.runId
        val editor = p.editorRun
        val request = p.preview
        val farewell = p.farewell
        LaunchedEffect(run, state.phase) {
            if (p.editorRun != null && (p.editorRun != run || state.phase != PhonePhase.PAUSED)) p.endEditor()
            if (p.preview != null && (p.preview?.run != run || state.phase != PhonePhase.RUNNING)) p.rejectPreview()
            p.checkSoon()
        }
        val confirming = state.phase == PhonePhase.CONFIRMING && state.confirmation != null
        val expanded = farewell == null && (editor != null || request != null || confirming)
        val palette = ObsidianTheme.palette
        val shape = RoundedCornerShape(12.dp)
        Column(Modifier.width(if (expanded) 312.dp else 220.dp).clip(shape).background(palette.surface)
            .border(1.dp, palette.hairlineStrong, shape).padding(4.dp)) {
            if (farewell != null) {
                PhoneBubble(farewell, lines = 2)
                return@Column
            }
            // No animated replacement, popup, sheet or scrollable ancestor for the panic control.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PhonePanelButton("Стоп", Modifier.width(64.dp).onGloballyPositioned {
                    p.stopRect = it.phoneRect(); p.checkSoon()
                }, danger = true) { if (window === p && p.farewell == null) coordinator.stop() }
                AsciiRobot(state = when (state.phase) {
                    PhonePhase.RUNNING -> RobotState.Thinking
                    PhonePhase.FAILED -> RobotState.Error
                    else -> if (state.busyQuestion) RobotState.Generating else RobotState.Idle
                }, size = 48.dp, active = state.active, onTap = { p.robotTap(run) })
                if (state.phase == PhonePhase.PAUSED && editor == null && !p.yieldingFocus && !state.busyQuestion) {
                    PhonePanelButton("Продолжить", Modifier.weight(1f)) {
                        val s = coordinator.state.value
                        if (window === p && p.farewell == null && !editing && ready() && s.runId == run && s.phase == PhonePhase.PAUSED && !s.busyQuestion) coordinator.resume()
                    }
                } else {
                    val label = if (state.busyQuestion) "Отвечаю" else when (state.phase) {
                        PhonePhase.IDLE -> "Подготовка"
                        PhonePhase.RUNNING -> "В работе"
                        PhonePhase.PAUSED -> "На паузе"
                        PhonePhase.CONFIRMING -> "Разрешение"
                        PhonePhase.FINISHED -> "Готово"
                        PhonePhase.STOPPED -> "Остановлено"
                        PhonePhase.FAILED -> "Ошибка"
                    }
                    Text(if (state.trust == PhoneTrust.AUTONOMOUS) "АВТО · $label" else label, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium,
                        color = if (state.trust == PhoneTrust.AUTONOMOUS) palette.error else palette.textSecondary)
                }
            }
            when {
                request != null && request.run == run && state.phase == PhonePhase.RUNNING -> key(request) {
                    DisposableEffect(request) { request.composed = true; onDispose { request.composed = false } }
                    PhoneBubble("Передать этот кадр облачной модели?", 2)
                    Image(request.bitmap, "Предпросмотр отправляемого кадра", Modifier.fillMaxWidth().weight(1f, fill = false)
                        .height(224.dp).onGloballyPositioned { request.pictureRect = it.phonePictureRect(request.bitmap) }
                        .drawWithContent { drawContent(); request.drawn = true }, contentScale = ContentScale.Fit)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PhonePanelButton("Без снимка", Modifier.weight(1f)) { request.answer.complete(false) }
                        PhonePanelButton("Отправить этот кадр", Modifier.weight(1.6f)) {
                            request.answer.complete(window === p && p.preview === request && request.drawn &&
                                p.fullyVisible(request.pictureRect, px(80)))
                        }
                    }
                }
                editor != null && editor == run && state.phase == PhonePhase.PAUSED -> key(editor) {
                    PhoneQuestionEditor(state.busyQuestion, p::endEditor) { text ->
                        val s = coordinator.state.value
                        if (window === p && p.editorRun == run && s.runId == run && s.phase == PhonePhase.PAUSED && !s.busyQuestion) {
                            coordinator.ask(text) // The paused question path has no device actions.
                            if (window === p) p.endEditor()
                        }
                    }
                }
                confirming -> key(run, state.approvalId) {
                    val approval = state.approvalId
                    val prompt = state.confirmation.orEmpty()
                    val scroll = rememberScrollState()
                    var readable by remember { mutableStateOf(false) }
                    Text(prompt, Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 192.dp)
                        .onGloballyPositioned { readable = it.size.height >= px(24) }
                        .verticalScroll(scroll).padding(6.dp), style = MaterialTheme.typography.bodySmall, color = palette.textPrimary)
                    fun decide(allow: Boolean) {
                        val s = coordinator.state.value
                        if (window === p && ready() && s.runId == run && s.phase == PhonePhase.CONFIRMING && s.approvalId == approval) coordinator.decide(approval, allow)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PhonePanelButton("Отказать", Modifier.weight(1f)) { decide(false) }
                        PhonePanelButton("Разрешить", Modifier.weight(1f), enabled = readable && prompt.isNotBlank()) { decide(true) }
                    }
                }
                state.bubble.isNotBlank() -> PhoneBubble(state.bubble, 1)
            }
        }
    }
}

private class PhoneFrameConsent(val run: String, val bitmap: ImageBitmap) {
    val answer = CompletableDeferred<Boolean>()
    var pictureRect: Rect? = null
    var composed = false
    var drawn = false
}

private fun phoneDecodePreview(bytes: ByteArray): ImageBitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    if (opts.outMimeType != "image/jpeg" || opts.outWidth !in 1..960 || opts.outHeight !in 1..960) return null
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}

/** ContentScale.Fit includes letterboxing. Verify the actual image, not its larger container. */
private fun LayoutCoordinates.phonePictureRect(image: ImageBitmap): Rect {
    val box = phoneRect()
    val scale = minOf(box.width().toFloat() / image.width, box.height().toFloat() / image.height)
    val w = (image.width * scale).roundToInt(); val h = (image.height * scale).roundToInt()
    val x = box.left + (box.width() - w) / 2; val y = box.top + (box.height() - h) / 2
    return Rect(x, y, x + w, y + h)
}

private fun LayoutCoordinates.phoneRect(): Rect {
    val offset = positionInRoot()
    val x = offset.x.roundToInt(); val y = offset.y.roundToInt()
    return Rect(x, y, x + size.width, y + size.height)
}

@Composable
private fun PhoneQuestionEditor(busy: Boolean, close: () -> Unit, ask: (String) -> Unit) {
    var question by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val focused = LocalWindowInfo.current.isWindowFocused
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit() { question.trim().takeIf { !busy && it.isNotEmpty() }?.let(ask) }
    LaunchedEffect(focused) { if (focused) { focus.requestFocus(); keyboard?.show() } }
    // A floating contextual action bar normally opens just above the field — over Stop. Keep
    // the system IME (and its clipboard/shortcuts), not a second privileged window above us.
    CompositionLocalProvider(LocalTextToolbar provides PhoneOverlayTextToolbar) {
        OutlinedTextField(question, { question = it.take(2000) }, modifier = Modifier.fillMaxWidth().focusRequester(focus),
            label = { Text("Вопрос роботу") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { submit() }))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        PhonePanelButton("Свернуть", Modifier.weight(1f), onClick = close)
        PhonePanelButton("Спросить", Modifier.weight(1f), enabled = !busy && question.isNotBlank(), onClick = ::submit)
    }
}

private object PhoneOverlayTextToolbar : TextToolbar {
    override val status = TextToolbarStatus.Hidden
    override fun hide() = Unit
    override fun showMenu(rect: androidx.compose.ui.geometry.Rect, onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?, onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?) = Unit
}

@Composable
private fun PhoneBubble(message: String, lines: Int) {
    Text(message, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.padding(6.dp),
        maxLines = lines, overflow = TextOverflow.Ellipsis, color = ObsidianTheme.palette.textPrimary,
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun PhonePanelButton(text: String, modifier: Modifier, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val palette = ObsidianTheme.palette
    val colors = MaterialTheme.colorScheme
    Box(modifier.height(48.dp).clip(RoundedCornerShape(8.dp)).background(if (danger) colors.errorContainer else palette.nested)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
        Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
            color = if (!enabled) palette.textMuted else if (danger) colors.onErrorContainer else palette.textPrimary)
    }
}

private class PhoneOverlayOwner : SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    fun start() { saved.performAttach(); saved.performRestore(null); registry.currentState = Lifecycle.State.RESUMED }
    fun destroy() { if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) registry.currentState = Lifecycle.State.DESTROYED }
}

private class PhoneOverlayRoot(context: Context) : FrameLayout(context) {
    var onLost: (() -> Unit)? = null
    var onChanged: (() -> Unit)? = null
    var onFocus: ((Boolean) -> Unit)? = null
    var onBack: (() -> Boolean)? = null
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); onLost?.invoke() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); onChanged?.invoke() }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) { super.onWindowFocusChanged(hasWindowFocus); onFocus?.invoke(hasWindowFocus) }
    override fun dispatchKeyEventPreIme(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && !event.isCanceled && onBack?.invoke() == true) return true
        return super.dispatchKeyEventPreIme(event)
    }
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Even a *partially* covered preview could misrepresent what is being sent.
        val partial = if (Build.VERSION.SDK_INT >= 29) MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED else 0
        if (ev.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or partial) != 0) { onLost?.invoke(); return true }
        return super.dispatchTouchEvent(ev)
    }
}

@RequiresApi(33)
private fun phoneOverlayBack(view: View, onBack: () -> Unit): (() -> Unit)? {
    val dispatcher = view.findOnBackInvokedDispatcher() ?: return null
    val callback = OnBackInvokedCallback { onBack() }
    dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
    return { dispatcher.unregisterOnBackInvokedCallback(callback) }
}
