@file:Suppress("DEPRECATION")

package com.llamaport.app.phone

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** This service is bound exclusively by Android. Enabling it never starts a task. */
internal class PhoneAccessibilityService : AccessibilityService(), PhoneDevice {
    private val coordinator by lazy { PhoneRuntime.of(this).coordinator }
    private val reader by lazy { PhoneWindowReader(this) { coordinator.state.value.trust } }
    private var overlay: PhoneOverlayHost? = null
    private var connected = false
    private var everReady = false
    private var registered = false
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) stopSession("Экран выключен")
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (connected) disconnect()
        overlay = PhoneOverlayHost(this, coordinator)
        connected = true
        if (!registered) {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOff, filter, RECEIVER_NOT_EXPORTED)
            else registerReceiver(screenOff, filter)
            registered = true
        }
        coordinator.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!connected || !coordinator.state.value.active) return
        // Don't read event text/source, collect a screen history, or send unsolicited observations.
        if (!unlocked()) { stopSession("Телефон заблокирован"); return }
        if (everReady && overlay?.editing == false &&
            (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED || event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) &&
            !controlsReady()) stopSession("Панель Стоп недоступна")
    }

    override fun onInterrupt() = stopSession("Служба доступности прервана")
    override fun onUnbind(intent: Intent?): Boolean { disconnect(); return super.onUnbind(intent) }
    override fun onDestroy() { disconnect(); super.onDestroy() }

    private fun stopSession(reason: String) {
        if (connected && coordinator.state.value.active) coordinator.stop(reason)
        hideControls()
    }
    private fun disconnect() {
        if (!connected) return
        connected = false
        coordinator.detach(this)
        hideControls(); overlay = null
        if (registered) { runCatching { unregisterReceiver(screenOff) }; registered = false }
    }
    private fun main() = Looper.myLooper() == Looper.getMainLooper()
    private fun unlocked() = getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
    override fun showControls(): Boolean {
        if (!main() || !connected || !unlocked()) return false
        everReady = false
        return overlay?.show() == true
    }
    override fun controlsReady(): Boolean {
        val host = overlay ?: return false
        if (!main() || !connected || !unlocked() || !host.ready()) return false
        val ready = host.editing || host.boundsOnScreen()?.let { rect -> runCatching { reader.controlsExposed(rect) }.getOrDefault(false) } == true
        if (ready) everReady = true
        return ready
    }
    override fun hideControls() { everReady = false; overlay?.hide() }
    override fun retireControls() { everReady = false; overlay?.retire() }

    private fun boundsForRead(): Rect? {
        val host = overlay ?: return null
        if (!main() || !connected || !coordinator.state.value.active || host.editing || !unlocked() || !host.ready()) return null
        return host.boundsOnScreen()
    }
    override fun observe(): PhoneScreen {
        val bounds = boundsForRead() ?: return reader.unavailable()
        return runCatching { reader.snapshot(bounds) { screen, _ -> screen } }.getOrElse { reader.unavailable() }
    }
    private fun same(a: PhoneScreen, b: PhoneScreen) = !a.blocked && !b.blocked && a.stamp.isNotBlank() &&
        a.stamp == b.stamp && a.windowId == b.windowId && a.packageName == b.packageName && a.surface == b.surface
    /** Nothing was sent to Android, so the model may look again and correct itself. */
    private fun deny() = PhoneResult(false, "Действие недоступно или экран изменился; требуется новый обзор.", dispatched = false)

    override fun act(action: PhoneAction, expected: PhoneScreen): PhoneResult {
        val bounds = boundsForRead() ?: return deny()
        // Clipped labels only make an approval prompt unreliable. Autonomous mode shows no prompt,
        // so it may act on such a row; a tree that could not be read at all is still refused.
        val autonomous = coordinator.state.value.trust == PhoneTrust.AUTONOMOUS
        val safeIfClipped = action.name == "open_app" || action.name == "global_action" || (action.name == "node_action" && action.operation in setOf("scroll_forward", "scroll_backward"))
        if (coordinator.state.value.phase != PhonePhase.RUNNING || expected.blocked || (expected.truncated && !safeIfClipped && !autonomous)) return deny()
        if (action.name == "node_action" && (action.stamp.isBlank() || action.stamp != expected.stamp || expected.sensitive)) return deny()
        // Bind to an exported MAIN/LAUNCHER component, not a URI, hidden activity or arbitrary intent.
        val launch = if (action.name == "open_app") {
            resolveLaunch(action.target) ?: return PhoneResult(false, "Приложение не найдено или название неоднозначно.", dispatched = false)
        } else null
        return runCatching {
            reader.snapshot(bounds, if (action.name == "node_action") action.node else -1) { actual, node ->
                if (!same(expected, actual) || (actual.truncated && !safeIfClipped && !autonomous) || !unlocked() || coordinator.state.value.phase != PhonePhase.RUNNING || overlay?.ready() != true) return@snapshot deny()
                when (action.name) {
                    "open_app" -> {
                        if (launch == null) return@snapshot deny()
                        startActivity(Intent.makeMainActivity(launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        PhoneResult(true, launch.packageName)
                    }
                    "global_action" -> {
                        val op = when (action.operation) {
                            "back" -> GLOBAL_ACTION_BACK; "home" -> GLOBAL_ACTION_HOME; "recents" -> GLOBAL_ACTION_RECENTS
                            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS; "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
                            else -> return@snapshot deny()
                        }
                        requested(performGlobalAction(op))
                    }
                    "node_action" -> {
                        val entry = actual.nodes.singleOrNull { it.id == action.node } ?: return@snapshot deny()
                        if (node == null || actual.sensitive || action.operation !in entry.actions || node.windowId != actual.windowId || !node.isEnabled || !node.isVisibleToUser) return@snapshot deny()
                        val op = phoneNodeActions[action.operation] ?: return@snapshot deny()
                        val args = when (action.operation) {
                            "set_text" -> {
                                if (!node.isEditable || node.isPassword || action.text.length > 4096 || (node.maxTextLength >= 0 && action.text.length > node.maxTextLength)) return@snapshot deny()
                                Bundle().apply { putCharSequence(ANode.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text) }
                            }
                            "set_progress" -> {
                                val value = action.text.toFloatOrNull() ?: return@snapshot deny()
                                val range = node.rangeInfo ?: return@snapshot deny()
                                if (!value.isFinite() || value !in range.min..range.max) return@snapshot deny()
                                Bundle().apply { putFloat(ANode.ACTION_ARGUMENT_PROGRESS_VALUE, value) }
                            }
                            else -> null
                        }
                        requested(if (args == null) node.performAction(op) else node.performAction(op, args))
                    }
                    else -> deny()
                }
            }
        }.getOrElse { deny() }
    }
    private fun requested(ok: Boolean) = if (ok) {
        PhoneResult(true, "Android принял запрос; результат нужно проверить по экрану.", dispatched = true)
    } else deny()

    private fun resolveLaunch(raw: String): ComponentName? = runCatching {
        val target = raw.trim().takeIf { it.isNotEmpty() && it.length <= 128 } ?: return null
        val pm = packageManager
        val entries = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { it.activityInfo?.let { a -> a.exported && a.enabled && a.applicationInfo.enabled && a.permission.isNullOrEmpty() } == true }
        val byPackage = entries.filter { it.activityInfo.packageName == target }
        val matching = byPackage.ifEmpty { entries.filter { it.loadLabel(pm)?.toString()?.trim()?.equals(target, ignoreCase = true) == true } }
        val pkg = matching.map { it.activityInfo.packageName }.distinct().singleOrNull() ?: return null
        // LlamaPort itself is never a target. An autonomous run may open an application whose
        // package name looks protected — the policy and the reader already allow that level to
        // enter it — while the other levels keep refusing it here as well.
        if (pkg == packageName) return null
        if (coordinator.state.value.trust != PhoneTrust.AUTONOMOUS && PhoneSurfaceRules.protectedPackage(pkg)) return null
        val components = matching.map { ComponentName(pkg, it.activityInfo.name) }.distinct()
        components.singleOrNull() ?: pm.getLaunchIntentForPackage(pkg)?.component?.takeIf { it in components }
    }.getOrNull()

    override suspend fun capture(expected: PhoneScreen, active: () -> Boolean): PhoneImage? = withContext(Dispatchers.Main.immediate) {
        val eligible = expected.surface in setOf("app", "launcher") || (Build.VERSION.SDK_INT >= 34 && expected.surface == "system" && reader.platformWindowOwner(expected.packageName))
        if (Build.VERSION.SDK_INT < 30 || !eligible || expected.sensitive || expected.blocked || !expected.completeForCapture()) return@withContext null
        val host = overlay ?: return@withContext null
        fun valid() = active() && unlocked() && coordinator.state.value.phase == PhonePhase.RUNNING && host === overlay && !host.editing &&
            boundsForRead()?.let { b -> runCatching { reader.captureTargetExposed(expected.windowId, b) }.getOrDefault(false) } == true && same(expected, observe())
        if (!valid()) return@withContext null
        val capture = PhoneCapture(this@PhoneAccessibilityService, reader)
        val legacy = Build.VERSION.SDK_INT < 34
        fun fence(): LegacyFence? = boundsForRead()?.let { runCatching { capture.legacyFence(expected, it) }.getOrNull() }
        val before = if (legacy) fence() ?: return@withContext null else null
        val image = capture.read(expected.windowId, before) ?: return@withContext null
        var published = false
        try {
            if (!valid() || (legacy && before != fence())) return@withContext null
            // Android 11–13 has no per-window capture, so the exact cropped bytes are shown to the
            // user first. An autonomous run has nobody to tap that prompt, and the run-level consent
            // already covers screen transfer, so it proceeds without the per-frame confirmation.
            if (legacy && coordinator.state.value.trust != PhoneTrust.AUTONOMOUS &&
                !host.approveImage(image) { active() && connected && unlocked() && coordinator.state.value.phase == PhonePhase.RUNNING }
            ) return@withContext null
            if (!valid() || (legacy && before != fence())) return@withContext null
            published = true
            image
        } finally { if (!published) image.bytes.fill(0) }
    }
}
