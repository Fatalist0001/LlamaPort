package com.llamaport.app.phone

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Branch coverage for [PhoneCoordinator]. The harness deliberately mirrors the one in
 * PhoneCoordinatorTest but is owned by this file (unique names, private helpers); the scenarios
 * here are the ones the 14 tests in that file do not reach.
 */
class PhoneCoordinatorBranchTest {
    private fun call(name: String, args: String = "{}") = "<tool_call>{\"name\":\"$name\",\"arguments\":$args}</tool_call>"
    private fun nodeClick(stamp: String, id: Int, operation: String = "click") =
        call("node_action", """{"stamp":"$stamp","node":$id,"operation":"$operation"}""")
    private fun global(operation: String) = call("global_action", """{"operation":"$operation"}""")

    private val appScreen = PhoneScreen("s1", 4, "example.chat", "app", listOf(
        PhoneNode(1, "Button", "Open", setOf("click")),
        PhoneNode(2, "Text", "Status: ready", emptySet()),
    ))
    private val config = PhoneConfig("branch-session", "model", PhoneTrust.FULL_INPUT, true)

    // ------------------------------------------------------------------ harness

    // Deliberately ignores coroutine cancellation, exactly like the production-facing fake: only
    // the coordinator's own validity checks may decide whether a late reply is still allowed to act.
    private class BranchRequest(val history: List<PhoneTurn>, val screen: PhoneScreen?, val image: PhoneImage?,
                                val tools: Boolean, val active: () -> Boolean, private val c: Continuation<String>) {
        var done = false
        fun answer(text: String) { check(!done); done = true; c.resume(text) }
    }
    private class BranchBrain : PhoneBrain {
        val requests = mutableListOf<BranchRequest>()
        val arrival = Channel<Unit>(Channel.UNLIMITED)
        val activeAtAbort = mutableListOf<Boolean>()
        /** Provider-level failure injected before any observation or dispatch happens. */
        var fail: PhoneBrainException? = null
        /** A real provider may suspend cancellably; the default fake intentionally does not. */
        var cancellable = false
        override suspend fun reply(history: List<PhoneTurn>, screen: PhoneScreen?, image: PhoneImage?,
                                   allowActions: Boolean, active: () -> Boolean): String {
            fail?.let { throw it }
            return if (cancellable) suspendCancellableCoroutine { c ->
                requests += BranchRequest(history, screen, image, allowActions, active, c); arrival.trySend(Unit)
            } else suspendCoroutine { c ->
                requests += BranchRequest(history, screen, image, allowActions, active, c); arrival.trySend(Unit)
            }
        }
        override fun abort() { activeAtAbort += requests.any { it.active() } }
    }
    private class BranchDevice(var screen: PhoneScreen) : PhoneDevice {
        var observations = 0
        var ready = true
        var show = true
        var hides = 0
        var retires = 0
        var captures = 0
        var failObserve: Throwable? = null
        val actions = mutableListOf<PhoneAction>()
        /** Screen returned by the n-th (0-based) observation, so a test can script a redraw. */
        var screenAt: (Int) -> PhoneScreen = { this.screen }
        var perform: (PhoneAction) -> PhoneResult = {
            screen = screen.copy(stamp = screen.stamp + "!")
            PhoneResult(true, "private backend result")
        }
        var pixels: suspend (() -> Boolean) -> PhoneImage? = { null }
        override fun showControls() = show
        override fun controlsReady() = ready
        override fun hideControls() { hides++ }
        override fun retireControls() { retires++ }
        override fun observe(): PhoneScreen {
            failObserve?.let { throw it }
            val index = observations++
            return screenAt(index)
        }
        override fun act(action: PhoneAction, expected: PhoneScreen): PhoneResult {
            check(ready && expected == screen)
            actions += action
            return perform(action)
        }
        override suspend fun capture(expected: PhoneScreen, active: () -> Boolean): PhoneImage? {
            captures++
            return pixels(active)
        }
    }
    private inner class BranchRig(val scope: CoroutineScope, val device: BranchDevice, barrier: suspend () -> Unit) {
        val events = mutableListOf<PhoneEvent>()
        val brain = BranchBrain()
        val coordinator = PhoneCoordinator(scope, { events += it }, barrier).also { it.attach(device) }
        val state get() = coordinator.state.value
        val requests get() = brain.requests
        fun start(c: PhoneConfig = config) = coordinator.start(c, "Visible task", brain)
    }

    /** A dispatcher whose delay() completes instantly, so the 40-attempt Stop-control wait can be
     * exercised without spending two real seconds. The queue keeps resumption flat (no reentrancy). */
    @OptIn(InternalCoroutinesApi::class)
    private class InstantDispatcher : CoroutineDispatcher(), Delay {
        private val queue = ArrayDeque<Runnable>()
        private var draining = false
        override fun dispatch(context: CoroutineContext, block: Runnable) = enqueue(block)
        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
            enqueue(Runnable { if (continuation.isActive) continuation.resumeWith(Result.success(Unit)) })
        }
        private fun enqueue(block: Runnable) {
            queue.addLast(block)
            if (draining) return
            draining = true
            try {
                while (true) (queue.removeFirstOrNull() ?: break).run()
            } finally {
                draining = false
            }
        }
    }

    private val cleanup = mutableListOf<BranchRig>()
    private val extraScopes = mutableListOf<CoroutineScope>()
    private fun rig(s: PhoneScreen = appScreen, dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
                    barrier: suspend () -> Unit = {}): BranchRig =
        BranchRig(CoroutineScope(SupervisorJob() + dispatcher), BranchDevice(s), barrier).also { cleanup += it }

    /** The dispatch confirmation loop really sleeps 90 ms between observations, and those resumes
     * land on the delay executor thread, so the exhaustion path must be awaited, not assumed. */
    private fun awaitPhase(r: BranchRig, phase: PhonePhase, timeoutMs: Long = 5000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (r.state.phase != phase && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(phase, r.state.phase)
    }

    @After fun dispose() {
        cleanup.forEach { r ->
            r.coordinator.stop()
            r.requests.toList().filterNot { it.done }.forEach { runCatching { it.answer("late") } }
            r.scope.cancel()
        }
        extraScopes.forEach { it.cancel() }
    }

    // ------------------------------------------------------------ A) start()

    @Test fun `start without an attached device is refused and changes nothing`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        extraScopes += scope
        val events = mutableListOf<PhoneEvent>()
        val coordinator = PhoneCoordinator(scope, { events += it })
        assertFalse(coordinator.start(config, "Visible task", BranchBrain()))
        assertEquals(PhonePhase.IDLE, coordinator.state.value.phase)
        assertFalse(coordinator.state.value.connected)
        assertTrue(events.isEmpty())
    }

    @Test fun `start refuses a blank task or a blank session id`() {
        val r = rig()
        assertFalse(r.coordinator.start(config, "   ", r.brain))
        assertFalse(r.coordinator.start(config.copy(sessionId = " "), "Visible task", r.brain))
        assertEquals(PhonePhase.IDLE, r.state.phase)
        assertTrue(r.requests.isEmpty())
        assertEquals(0, r.device.observations)
    }

    @Test fun `a Stop control that cannot be shown fails the run`() {
        val r = rig()
        r.device.show = false
        assertFalse(r.start())
        assertEquals(PhonePhase.FAILED, r.state.phase)
        assertEquals("Не удалось показать кнопку «Стоп».", r.state.bubble)
        assertEquals(1, r.device.hides)
        assertTrue(r.requests.isEmpty())
        assertTrue(r.events.last().terminal)
        assertTrue(r.events.last().failed)
    }

    @Test fun `a Stop control that never draws fails after all forty checks`() {
        val r = rig(dispatcher = InstantDispatcher())
        r.device.ready = false
        assertTrue(r.start())
        assertEquals(PhonePhase.FAILED, r.state.phase)
        assertEquals("Кнопка «Стоп» недоступна.", r.state.bubble)
        assertTrue(r.requests.isEmpty())
        assertEquals(0, r.device.observations)
        assertTrue(r.events.last().failed)
    }

    // -------------------------------------------------- B) pause / resume / ask / decide

    @Test fun `pause is a no-op when already paused and disarms a confirmation`() {
        val r = rig()
        assertTrue(r.start())
        r.coordinator.pause()
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        val eventsAfterFirstPause = r.events.size
        r.coordinator.pause()
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertEquals(eventsAfterFirstPause, r.events.size)

        val confirming = rig()
        assertTrue(confirming.start())
        confirming.requests.single().answer(nodeClick("s1", 1))
        assertEquals(PhonePhase.CONFIRMING, confirming.state.phase)
        confirming.coordinator.pause()
        assertEquals(PhonePhase.PAUSED, confirming.state.phase)
        assertNull(confirming.state.confirmation)
        assertEquals(0L, confirming.state.approvalId)
    }

    @Test fun `resume only continues a paused run`() {
        val idle = rig()
        idle.coordinator.resume()
        assertEquals(PhonePhase.IDLE, idle.state.phase)
        assertTrue(idle.requests.isEmpty())

        val running = rig()
        assertTrue(running.start())
        val before = running.requests.size
        running.coordinator.resume()
        assertEquals(PhonePhase.RUNNING, running.state.phase)
        assertEquals(before, running.requests.size)

        val confirming = rig()
        assertTrue(confirming.start())
        confirming.requests.single().answer(nodeClick("s1", 1))
        assertEquals(PhonePhase.CONFIRMING, confirming.state.phase)
        confirming.coordinator.resume()
        assertEquals(PhonePhase.CONFIRMING, confirming.state.phase)
        assertEquals(1, confirming.requests.size)
    }

    @Test fun `a blank question is ignored`() {
        val r = rig()
        assertTrue(r.start())
        r.coordinator.pause()
        val requests = r.requests.size
        val events = r.events.size
        r.coordinator.ask("   ")
        assertEquals(requests, r.requests.size)
        assertEquals(events, r.events.size)
        assertFalse(r.state.busyQuestion)
        assertEquals(PhonePhase.PAUSED, r.state.phase)
    }

    @Test fun `a question sent while one is already in flight is ignored`() {
        val r = rig()
        assertTrue(r.start())
        r.coordinator.pause()
        r.coordinator.ask("First question?")
        assertTrue(r.state.busyQuestion)
        val question = r.requests.last()
        val requests = r.requests.size
        r.coordinator.ask("Second question?")
        assertEquals(requests, r.requests.size)
        assertTrue(r.state.busyQuestion)
        assertEquals(1, r.events.count { it.text == "First question?" })
        question.answer("A text answer.")
        assertFalse(r.state.busyQuestion)
        assertTrue(r.events.any { it.text == "A text answer." })
        assertEquals(PhonePhase.PAUSED, r.state.phase)
    }

    @Test fun `decide with no pending approval is ignored`() {
        val r = rig()
        assertTrue(r.start())
        val events = r.events.size
        r.coordinator.decide(999L, true)
        r.coordinator.decide(999L, false)
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals(events, r.events.size)
        assertTrue(r.device.actions.isEmpty())
    }

    @Test fun `declining a confirmation pauses the run without touching the device`() {
        val r = rig()
        assertTrue(r.start())
        r.requests.single().answer(nodeClick("s1", 1))
        assertEquals(PhonePhase.CONFIRMING, r.state.phase)
        assertTrue(r.state.confirmation != null)
        r.coordinator.decide(r.state.approvalId, false)
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertTrue(r.state.bubble.contains("Действие отменено"))
        assertNull(r.state.confirmation)
        assertEquals(0L, r.state.approvalId)
        assertTrue(r.device.actions.isEmpty())
    }

    @Test fun `a provider failure while answering a question keeps the run paused`() {
        val r = rig()
        assertTrue(r.start())
        r.coordinator.pause()
        r.brain.fail = PhoneBrainException("Провайдер недоступен")
        r.coordinator.ask("Any question?")
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertFalse(r.state.busyQuestion)
        assertTrue(r.state.bubble.contains("Вопрос не отправлен"))
        assertTrue(r.events.any { it.role == "assistant" && it.text.contains("Вопрос не отправлен") })
        assertTrue(r.device.actions.isEmpty())
    }

    // ------------------------------------------------------------- C) drive()

    @Test fun `a provider failure pauses the run with the provider reason`() {
        val r = rig()
        r.brain.fail = PhoneBrainException("Провайдер недоступен")
        assertTrue(r.start())
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertTrue(r.state.bubble.startsWith("Провайдер недоступен"))
        assertTrue(r.state.bubble.contains("Продолжить"))
        assertTrue(r.requests.isEmpty())
        assertTrue(r.device.actions.isEmpty())
        assertEquals(1, r.device.observations)
    }

    @Test fun `a live surface redrawn while the model thinks is handed back instead of dispatched`() {
        val r = rig()
        r.device.screenAt = { n -> if (n == 1) appScreen.copy(stamp = "s2") else r.device.screen }
        assertTrue(r.start())
        r.requests.single().answer(nodeClick("s1", 1))
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals(2, r.requests.size)
        assertTrue(r.device.actions.isEmpty())
        val feedback = r.requests.last().history
        assertTrue(feedback.any { it.role == "tool" && it.text.contains("Экран изменился за время размышления") })
        assertTrue(feedback.any { it.role == "assistant" && it.text.contains("\"node\":1") })
        r.requests.last().answer("Done")
        assertEquals(PhonePhase.FINISHED, r.state.phase)
    }

    @Test fun `a captured screenshot reaches the next request and is wiped afterwards`() {
        val bytes = byteArrayOf(1, 2, 3)
        val r = rig()
        r.device.pixels = { PhoneImage("image/png", bytes) }
        assertTrue(r.start())
        r.requests.single().answer(call("take_screenshot"))
        assertEquals(2, r.requests.size)
        assertEquals(1, r.device.captures)
        val image = requireNotNull(r.requests.last().image)
        assertEquals("image/png", image.mime)
        assertArrayEquals(byteArrayOf(1, 2, 3), image.bytes)
        assertTrue(r.requests.last().history.any { it.role == "tool" && it.text.contains("Снимок получен") })
        r.requests.last().answer("Done")
        assertEquals(PhonePhase.FINISHED, r.state.phase)
        assertArrayEquals(ByteArray(3), bytes)
    }

    @Test fun `a model that repeats the same step pauses on the fifth attempt`() {
        val r = rig()
        assertTrue(r.start())
        repeat(4) { r.requests.last().answer(call("read_screen")) }
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals(5, r.requests.size)
        r.requests.last().answer(call("read_screen"))
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertTrue(r.state.bubble.contains("Модель повторяет тот же шаг"))
        assertTrue(r.device.actions.isEmpty())
    }

    @Test fun `a package switch between the observation and the re-read pauses as unexpected`() {
        val r = rig()
        r.device.screenAt = { n -> if (n == 1) appScreen.copy(packageName = "other.package") else r.device.screen }
        assertTrue(r.start())
        r.requests.single().answer(nodeClick("s1", 1))
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertTrue(r.state.bubble.contains("сменилось неожиданно"))
        assertTrue(r.device.actions.isEmpty())
        assertEquals(1, r.requests.size)
    }

    // ---------------------------------------------------------- D) dispatch()

    @Test fun `an action that never reached Android is reported and the model may continue`() {
        val r = rig()
        r.device.perform = { PhoneResult(false, "app not found", dispatched = false) }
        assertTrue(r.start())
        r.requests.single().answer(call("open_app", """{"target":"com.missing.app"}"""))
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals("Шаг не выполнен — пробую иначе", r.state.bubble)
        assertEquals(1, r.device.actions.size)
        assertEquals(2, r.requests.size)
        assertTrue(r.requests.last().history.any { it.role == "tool" && it.text.contains("app not found") })
        r.requests.last().answer("Done")
        assertEquals(PhonePhase.FINISHED, r.state.phase)
    }

    @Test fun `a dispatch that lands somewhere else pauses as unexpected`() {
        val r = rig()
        r.device.perform = {
            r.device.screen = appScreen.copy(packageName = "third.party", stamp = "s2")
            PhoneResult(true, "com.missing.app")
        }
        assertTrue(r.start())
        r.requests.single().answer(call("open_app", """{"target":"com.missing.app"}"""))
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertTrue(r.state.bubble.contains("сменилось неожиданно"))
        assertEquals(1, r.device.actions.size)
        assertEquals(1, r.requests.size)
    }

    @Test fun `global navigation actions are accepted on the surface they own`() {
        globalAccepted("home", "launcher")
        globalAccepted("recents", "launcher")
        globalAccepted("recents", "system")
        globalAccepted("notifications", "system")
        globalAccepted("quick_settings", "system")
    }

    private fun globalAccepted(operation: String, surface: String) {
        val r = rig()
        r.device.perform = {
            r.device.screen = r.device.screen.copy(surface = surface, stamp = "g2")
            PhoneResult(true, operation)
        }
        assertTrue(r.start())
        r.requests.single().answer(global(operation))
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals(surface, r.requests.last().screen?.surface)
        assertEquals(1, r.device.actions.size)
    }

    @Test fun `a back action is accepted on the same surface or on the launcher`() {
        backAccepted(null)
        backAccepted("launcher")
    }

    private fun backAccepted(surface: String?) {
        val r = rig()
        if (surface != null) {
            r.device.perform = {
                r.device.screen = r.device.screen.copy(surface = surface, stamp = "b2")
                PhoneResult(true, "back")
            }
        }
        assertTrue(r.start())
        r.requests.single().answer(global("back"))
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        val last = requireNotNull(r.requests.last().screen)
        if (surface == null) assertEquals("s1!", last.stamp) else assertEquals(surface, last.surface)
    }

    @Test fun `a back action can return to the recorded destination`() {
        val system = PhoneScreen("y1", 4, "vendor.shell", "system", listOf(
            PhoneNode(1, "NavigationDestination", "Inbox", setOf("click"), navigation = true)))
        val app = PhoneScreen("a1", 4, "chat.app", "app", emptyList())
        val r = rig(system)
        r.device.perform = { r.device.screen = app; PhoneResult(true, "opened") }
        assertTrue(r.start())
        r.requests.single().answer(nodeClick("y1", 1))
        assertEquals(app, r.requests.last().screen)

        r.device.perform = { r.device.screen = system.copy(stamp = "y2"); PhoneResult(true, "back") }
        r.requests.last().answer(global("back"))
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals("vendor.shell", r.requests.last().screen?.packageName)
        assertEquals("system", r.requests.last().screen?.surface)
    }

    @Test fun `a launcher entry click is accepted when it opens an app`() {
        val launcher = PhoneScreen("l1", 4, "com.android.launcher", "launcher", listOf(
            PhoneNode(1, "LauncherEntry", "Chat", setOf("click"), navigation = true)))
        val opened = PhoneScreen("a1", 4, "chat.app", "app", emptyList())
        val r = rig(launcher)
        r.device.perform = { r.device.screen = opened; PhoneResult(true, "launched") }
        assertTrue(r.start())
        r.requests.single().answer(nodeClick("l1", 1))
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals(opened, r.requests.last().screen)
    }

    @Test fun `a system navigation destination click is accepted`() {
        val system = PhoneScreen("y1", 4, "vendor.shell", "system", listOf(
            PhoneNode(1, "NavigationDestination", "Inbox", setOf("click"), navigation = true)))
        val opened = PhoneScreen("a1", 4, "mail.app", "app", emptyList())
        val r = rig(system)
        r.device.perform = { r.device.screen = opened; PhoneResult(true, "opened") }
        assertTrue(r.start())
        r.requests.single().answer(nodeClick("y1", 1))
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals(opened, r.requests.last().screen)
    }

    @Test fun `a navigation up click is accepted towards the recorded destination or the launcher`() {
        val system = PhoneScreen("y1", 4, "vendor.shell", "system", listOf(
            PhoneNode(1, "NavigationDestination", "Inbox", setOf("click"), navigation = true)))
        val app = PhoneScreen("a1", 4, "chat.app", "app", listOf(
            PhoneNode(2, "NavigationUp", "Back", setOf("click"), navigation = true)))
        val r = rig(system)
        r.device.perform = { r.device.screen = app; PhoneResult(true, "opened") }
        assertTrue(r.start())
        r.requests.single().answer(nodeClick("y1", 1))
        val returned = system.copy(stamp = "y2")
        r.device.perform = { r.device.screen = returned; PhoneResult(true, "up") }
        r.requests.last().answer(nodeClick("a1", 2))
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals(returned, r.requests.last().screen)

        val onlyApp = PhoneScreen("p1", 4, "chat.app", "app", listOf(
            PhoneNode(1, "NavigationUp", "Back", setOf("click"), navigation = true)))
        val launcher = PhoneScreen("l1", 4, "com.android.launcher", "launcher", emptyList())
        val second = rig(onlyApp)
        second.device.perform = { second.device.screen = launcher; PhoneResult(true, "up") }
        assertTrue(second.start())
        second.requests.single().answer(nodeClick("p1", 1))
        assertEquals(PhonePhase.RUNNING, second.state.phase)
        assertEquals(launcher, second.requests.last().screen)
    }

    @Test fun `a navigation click that lands on an unrelated package pauses`() {
        val app = PhoneScreen("p1", 4, "chat.app", "app", listOf(
            PhoneNode(1, "NavigationUp", "Back", setOf("click"), navigation = true)))
        val r = rig(app)
        r.device.perform = {
            r.device.screen = PhoneScreen("z1", 4, "third.unrelated", "app", emptyList())
            PhoneResult(true, "up")
        }
        assertTrue(r.start())
        r.requests.single().answer(nodeClick("p1", 1))
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertTrue(r.state.bubble.contains("сменилось неожиданно"))
        assertEquals(1, r.requests.size)
    }

    @Test fun `an open app that is already the current package is accepted after the settle attempts`() {
        val current = PhoneScreen("s1", 4, "chat.app", "app", emptyList())
        val r = rig(current)
        // The reported destination is already on screen and nothing redraws: only the attempt
        // counter can let this accepted transition out of the loop.
        r.device.perform = { PhoneResult(true, current.packageName) }
        assertTrue(r.start())
        assertTrue(r.brain.arrival.tryReceive().isSuccess)
        r.requests.single().answer(call("open_app", """{"target":"chat.app"}"""))
        runBlocking { withTimeout(3000) { r.brain.arrival.receive() } }
        assertEquals(2, r.requests.size)
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals(current, r.requests.last().screen)
        assertEquals(1, r.device.actions.size)
    }

    @Test fun `a scroll whose surface changes is treated as an unexpected switch`() {
        val list = PhoneScreen("s1", 4, "example.chat", "app", listOf(
            PhoneNode(1, "List", "Items", setOf("scroll_forward"))))
        val r = rig(list)
        r.device.perform = {
            r.device.screen = PhoneScreen("s2", 4, "third.party", "app", emptyList())
            PhoneResult(true, "scrolled")
        }
        assertTrue(r.start())
        r.requests.single().answer(nodeClick("s1", 1, "scroll_forward"))
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertTrue(r.state.bubble.contains("сменилось неожиданно"))
        assertEquals(1, r.requests.size)
    }

    @Test fun `a transition that never confirms pauses after all sixteen observations`() {
        val r = rig()
        r.device.perform = { PhoneResult(true, "home") }
        assertTrue(r.start())
        r.requests.single().answer(global("home"))
        awaitPhase(r, PhonePhase.PAUSED)
        assertTrue(r.state.bubble.contains("Переход не подтверждён"))
        assertEquals(1, r.requests.size)
        assertEquals(1, r.device.actions.size)
    }

    // --------------------------------------------------- E) resume continues the run

    @Test fun `resume re-observes the screen keeps the run and clears the back destination`() {
        val system = PhoneScreen("y1", 4, "vendor.shell", "system", listOf(
            PhoneNode(1, "NavigationDestination", "Inbox", setOf("click"), navigation = true)))
        val app = PhoneScreen("a1", 4, "chat.app", "app", listOf(
            PhoneNode(1, "NavigationUp", "Back", setOf("click"), navigation = true)))
        val third = PhoneScreen("t1", 4, "third.unrelated", "app", listOf(
            PhoneNode(1, "NavigationUp", "Back", setOf("click"), navigation = true)))
        val recorded = system.copy(stamp = "y2")
        val r = rig(system)
        r.device.perform = { r.device.screen = app; PhoneResult(true, "opened") }
        assertTrue(r.start())
        val runId = r.state.runId
        r.requests.single().answer(nodeClick("y1", 1))
        assertEquals(app, r.requests.last().screen)

        // This records ("vendor.shell", "system") as the back destination, then an unrelated
        // package pauses the run before anything else is dispatched.
        r.device.perform = { r.device.screen = third; PhoneResult(true, "up") }
        r.requests.last().answer(nodeClick("a1", 1))
        assertEquals(PhonePhase.PAUSED, r.state.phase)

        val observedBeforeResume = r.device.observations
        r.coordinator.resume()
        assertEquals(PhonePhase.RUNNING, r.state.phase)
        assertEquals(runId, r.state.runId)
        assertTrue(r.device.observations > observedBeforeResume)
        val afterResume = r.requests.last()
        assertEquals(third, afterResume.screen)

        // The recorded destination was forgotten by resume: a NavigationUp back to it is now an
        // unexpected context switch and pauses the run again.
        r.device.perform = { r.device.screen = recorded; PhoneResult(true, "back") }
        afterResume.answer(nodeClick("t1", 1))
        assertEquals(PhonePhase.PAUSED, r.state.phase)
        assertTrue(r.state.bubble.contains("сменилось неожиданно"))
    }

    // ------------------------------------------------- F) launchWork error handling

    @Test fun `a device failure during observe or act fails the run safely`() {
        val observing = rig()
        observing.device.failObserve = IllegalStateException("observe failed")
        assertTrue(observing.start())
        assertEquals(PhonePhase.FAILED, observing.state.phase)
        assertEquals("Не удалось безопасно продолжить. Проверьте телефон.", observing.state.bubble)
        assertTrue(observing.events.last().failed)

        val acting = rig()
        acting.device.perform = { throw IllegalStateException("act failed") }
        assertTrue(acting.start())
        acting.requests.single().answer(call("open_app", """{"target":"com.target.app"}"""))
        assertEquals(PhonePhase.FAILED, acting.state.phase)
        assertEquals("Не удалось безопасно продолжить. Проверьте телефон.", acting.state.bubble)
        assertTrue(acting.events.last().failed)
    }

    @Test fun `a work job cancelled in mid flight fails the run as interrupted`() {
        val r = rig()
        r.brain.cancellable = true
        assertTrue(r.start())
        val pending = r.requests.single()
        assertTrue(pending.active())
        val jobs = r.scope.coroutineContext[Job]?.children?.toList().orEmpty()
        assertFalse(jobs.isEmpty())
        runCatching { jobs.forEach { it.cancel() } }
        pending.done = true
        assertEquals(PhonePhase.FAILED, r.state.phase)
        assertTrue(r.state.bubble.contains("Операция прервана"))
        assertTrue(r.events.last().failed)
    }
}
