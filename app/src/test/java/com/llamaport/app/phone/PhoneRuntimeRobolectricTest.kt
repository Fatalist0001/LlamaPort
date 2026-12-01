package com.llamaport.app.phone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * Robolectric coverage for [PhoneRuntime]: the process owner, its private journal
 * (`noBackupFilesDir/phone-chats`) and the coordinator's bind/unbind to a device.
 *
 * The journal is driven with an unconfined scope so its single I/O writer is the
 * only suspension point under test; this keeps the assertions deterministic and
 * independent of the Android main looper. No accessibility service is touched.
 */
@RunWith(RobolectricTestRunner::class)
class PhoneRuntimeRobolectricTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val journalDir get() = File(app.noBackupFilesDir, "phone-chats")

    @Before
    fun resetRuntimeSingleton() {
        // Robolectric keeps user static state across test methods, so the process-wide
        // runtime created by an earlier test must not leak into the next one.
        val field = PhoneRuntime::class.java.getDeclaredField("instance")
        field.isAccessible = true
        field.set(null, null)
    }

    // ---------------------------------------------------------------- helpers

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun awaitLoaded(journal: PhoneJournal, timeoutMs: Long = 10_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !journal.loaded.isCompleted) Thread.sleep(5)
        assertTrue("PhoneJournal never finished loading", journal.loaded.isCompleted)
    }

    /** Blocks until the journal's single I/O writer has committed the current snapshot. */
    private fun flush(journal: PhoneJournal) = runBlocking {
        withTimeout(10_000) { journal.checkpoint() }
    }

    private fun terminalAssistant(run: String, session: String): PhoneEvent =
        PhoneEvent(id = 2, runId = run, sessionId = session, role = "assistant", text = "Готово", terminal = true)

    private fun userEvent(run: String, session: String, text: String): PhoneEvent =
        PhoneEvent(id = 1, runId = run, sessionId = session, role = "user", text = text)

    // ------------------------------------------------------------------ journal

    @Test
    fun `journal round-trips a completed phone chat through noBackupFilesDir`() {
        val first = PhoneJournal(journalDir, scope())
        awaitLoaded(first)
        val chat = first.create("binding-a", "model-a")
        first.record(userEvent("run-1", chat.id, "Открой настройки"))
        first.record(terminalAssistant("run-1", chat.id))
        flush(first)

        assertTrue("journal must live in noBackupFilesDir", File(journalDir, "sessions.json").isFile)

        val second = PhoneJournal(journalDir, scope())
        awaitLoaded(second)
        val stored = second.state.value
        assertEquals(1, stored.sessions.size)
        val summary = stored.sessions.single()
        assertEquals(chat.id, summary.id)
        assertTrue(summary.isPhone)
        assertEquals("model-a", summary.modelName)
        assertEquals("binding-a", summary.phoneBinding)
        assertEquals(chat.id, stored.activeId)
        assertEquals(
            listOf("Открой настройки", "Готово"),
            stored.messages.getValue(chat.id).map { it.text },
        )
    }

    @Test
    fun `journal repairs an interrupted run on restart and persists the repair`() {
        val first = PhoneJournal(journalDir, scope())
        awaitLoaded(first)
        val chat = first.create("binding-a", "model-a")
        first.record(userEvent("run-9", chat.id, "Удали встречу"))
        // No terminal event: the process died mid-run.
        first.record(PhoneEvent(id = 2, runId = "run-9", sessionId = chat.id, role = "tool", text = "Действие отправлено"))
        flush(first)

        val second = PhoneJournal(journalDir, scope())
        awaitLoaded(second)
        val repaired = second.state.value.messages.getValue(chat.id)
        assertEquals(3, repaired.size)
        val note = repaired.last()
        assertTrue(note.isError)
        assertTrue(note.phoneTerminal)
        assertEquals("run-9", note.phoneRun)
        assertTrue(note.text.contains("неизвестен"))
        assertTrue(second.state.value.sessions.single().preview.contains("неизвестен"))

        // Recovery writes the transcript-only repair back, so the next boot is stable.
        flush(second)
        assertTrue(File(journalDir, "sessions.json").readText(Charsets.UTF_8).contains("неизвестен"))
    }

    @Test
    fun `journal treats a missing file as an empty transcript`() {
        val missing = File(app.noBackupFilesDir, "phone-chats-missing")
        assertFalse(missing.exists())
        val journal = PhoneJournal(missing, scope())
        awaitLoaded(journal)
        assertTrue(journal.state.value.sessions.isEmpty())
        assertTrue(journal.state.value.messages.isEmpty())
        assertNull(journal.state.value.activeId)
        assertFalse(File(missing, "sessions.json").exists())
    }

    @Test
    fun `journal quarantines a corrupt file and starts empty`() {
        journalDir.mkdirs()
        File(journalDir, "sessions.json").writeText("{ this is not json", Charsets.UTF_8)

        val journal = PhoneJournal(journalDir, scope())
        awaitLoaded(journal)
        assertTrue(journal.state.value.sessions.isEmpty())
        assertTrue("the unreadable file must be kept aside", File(journalDir, "sessions.json.bad").isFile)
    }

    @Test
    fun `journal ignores a leftover partial temp file from an interrupted write`() {
        val first = PhoneJournal(journalDir, scope())
        awaitLoaded(first)
        val chat = first.create("binding-a", "model-a")
        first.record(terminalAssistant("run-1", chat.id))
        flush(first)

        // A crash between writing the .tmp file and the atomic move leaves this behind.
        File(journalDir, "sessions.json.tmp").writeText("{ \"sessions\": [", Charsets.UTF_8)

        val second = PhoneJournal(journalDir, scope())
        awaitLoaded(second)
        assertEquals(listOf(chat.id), second.state.value.sessions.map { it.id })
        assertEquals(chat.id, second.state.value.activeId)
    }

    @Test
    fun `journal keeps chat order and points active at the most recently created chat`() {
        val first = PhoneJournal(journalDir, scope())
        awaitLoaded(first)
        val older = first.create("binding-a", "model-a")
        first.record(terminalAssistant("run-a", older.id))
        val newer = first.create("binding-b", "model-b")
        first.record(terminalAssistant("run-b", newer.id))
        flush(first)

        val second = PhoneJournal(journalDir, scope())
        awaitLoaded(second)
        assertEquals(listOf(older.id, newer.id), second.state.value.sessions.map { it.id })
        assertEquals(newer.id, second.state.value.activeId)
    }

    @Test
    fun `journal drops chats without a transcript when recovering`() {
        // A private chat that never recorded a message is scratch space, not history.
        val first = PhoneJournal(journalDir, scope())
        awaitLoaded(first)
        val withTranscript = first.create("binding-a", "model-a")
        first.record(terminalAssistant("run-a", withTranscript.id))
        first.create("binding-b", "model-b")
        flush(first)

        val second = PhoneJournal(journalDir, scope())
        awaitLoaded(second)
        assertEquals(listOf(withTranscript.id), second.state.value.sessions.map { it.id })
    }

    // ------------------------------------------------------------------ runtime

    @Test
    fun `runtime is a singleton and binds the coordinator to one device`() {
        val runtime = PhoneRuntime.of(app)
        assertSame(runtime, PhoneRuntime.of(app))
        assertFalse(runtime.coordinator.state.value.connected)

        val first = FakeDevice(ready = false)
        runtime.coordinator.attach(first)
        assertTrue(runtime.coordinator.state.value.connected)

        val second = FakeDevice(ready = false)
        runtime.coordinator.attach(second)
        assertTrue(runtime.coordinator.state.value.connected)

        // Detaching a device that is no longer bound is a no-op.
        runtime.coordinator.detach(first)
        assertTrue(runtime.coordinator.state.value.connected)

        runtime.coordinator.detach(second)
        assertFalse(runtime.coordinator.state.value.connected)
    }

    @Test
    fun `unbinding the device stops a running task and hides the controls`() {
        val runtime = PhoneRuntime.of(app)
        val device = FakeDevice(ready = false)
        runtime.coordinator.attach(device)

        val started = runtime.coordinator.start(
            PhoneConfig("session-1", "model-x", PhoneTrust.READ_ONLY, false),
            "Открой настройки",
            SilentBrain(),
        )
        assertTrue(started)
        assertTrue(runtime.coordinator.state.value.active)
        assertTrue(device.shown)

        runtime.coordinator.detach(device)

        assertFalse(runtime.coordinator.state.value.connected)
        assertEquals(PhonePhase.STOPPED, runtime.coordinator.state.value.phase)
        assertTrue("the control button must be removed on unbind", device.hidden)
    }

    // -------------------------------------------------------------------- fakes

    private class FakeDevice(private val ready: Boolean) : PhoneDevice {
        var shown = false
        var hidden = false

        override fun showControls(): Boolean {
            shown = true
            return true
        }

        override fun controlsReady(): Boolean = ready

        override fun hideControls() {
            hidden = true
        }

        override fun observe(): PhoneScreen =
            PhoneScreen(stamp = "stamp-1", windowId = 1, packageName = "com.example", surface = "app", nodes = emptyList())

        override fun act(action: PhoneAction, expected: PhoneScreen): PhoneResult = PhoneResult(true, "ok")

        override suspend fun capture(expected: PhoneScreen, active: () -> Boolean): PhoneImage? = null
    }

    /** Never consulted while [FakeDevice.controlsReady] is false. */
    private class SilentBrain : PhoneBrain {
        override suspend fun reply(
            history: List<PhoneTurn>,
            screen: PhoneScreen?,
            image: PhoneImage?,
            allowActions: Boolean,
            active: () -> Boolean,
        ): String = "Готово"

        override fun abort() = Unit
    }
}
