package com.llamaport.app

import android.app.Application
import android.os.Looper
import com.llamaport.app.cloud.CloudModelRef
import com.llamaport.app.cloud.CloudProvider
import com.llamaport.app.cloud.CloudProviderDraft
import com.llamaport.app.cloud.CloudStore
import com.llamaport.app.phone.PhoneAction
import com.llamaport.app.phone.PhoneBrain
import com.llamaport.app.phone.PhoneConfig
import com.llamaport.app.phone.PhoneDevice
import com.llamaport.app.phone.PhoneImage
import com.llamaport.app.phone.PhoneResult
import com.llamaport.app.phone.PhoneRuntime
import com.llamaport.app.phone.PhoneScreen
import com.llamaport.app.phone.PhoneTrust
import com.llamaport.app.phone.PhoneTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/**
 * Robolectric coverage for the Android-facing surface of [ChatViewModel] that works
 * without the llama.cpp bridge and without a network: session persistence, the
 * composer/UiState transitions, the cloud-provider guard rails and the phone-agent
 * integration (registration, guards, journal sync).
 *
 * Local generation, streaming and tool execution are deliberately out of scope:
 * they need the native library, which does not exist on the JVM.
 */
@RunWith(RobolectricTestRunner::class)
class ChatViewModelTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        // Robolectric keeps user static state across test methods, so the process-wide
        // PhoneRuntime created by an earlier test must not leak its file paths here.
        val field = PhoneRuntime::class.java.getDeclaredField("instance")
        field.isAccessible = true
        field.set(null, null)
    }

    // ------------------------------------------------------------- test helpers

    /** Drains the Android main looper (where viewModelScope runs) until [condition] holds. */
    private fun waitFor(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            if (System.currentTimeMillis() >= deadline) break
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("timed out waiting for $what", condition())
    }

    /** Advances the main-looper clock so debounced work (scheduleSave's 350 ms) fires. */
    private fun advanceMain(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    }

    private fun normalSession(id: String, title: String, updatedAt: Long): SessionSummary =
        SessionSummary(id, title, updatedAt - 10, updatedAt)

    private fun messagesFor(text: String): List<ChatMessage> = listOf(
        ChatMessage(id = 1L, role = "user", text = text),
        ChatMessage(id = 2L, role = "assistant", text = "ответ"),
    )

    private fun seedIndex(
        sessions: List<SessionSummary>,
        messages: Map<String, List<ChatMessage>>,
        activeId: String?,
    ) {
        ChatStore(app.filesDir).save(sessions, messages, activeId)
    }

    private fun seedPhoneArchive(
        chat: SessionSummary,
        messages: Map<String, List<ChatMessage>>,
    ) {
        ChatStore(File(app.noBackupFilesDir, "phone-chats"), privatePhoneHistory = true)
            .save(listOf(chat), messages, chat.id)
    }

    private fun privateJournal() = ChatStore(File(app.noBackupFilesDir, "phone-chats"), privatePhoneHistory = true)

    private fun seedCloud(provider: CloudProvider, active: CloudModelRef?) {
        CloudStore(app.filesDir).save(listOf(provider), active)
    }

    private fun httpsProvider(id: String = "p", models: List<String> = listOf("m")): CloudProvider =
        CloudProvider(id = id, name = "Провайдер", baseUrl = "https://api.example.com/v1", apiKey = "key", models = models)

    private fun created(): ChatViewModel {
        val vm = ChatViewModel(app)
        waitFor("sessions loaded") { vm.state.value.sessionsLoaded }
        return vm
    }

    private fun createdWithCloud(provider: CloudProvider, model: String = "m"): ChatViewModel {
        seedCloud(provider, CloudModelRef(provider.id, model))
        val vm = created()
        waitFor("providers loaded") { vm.state.value.providers.isNotEmpty() }
        waitFor("active cloud loaded") { vm.state.value.activeCloud != null }
        return vm
    }

    // ------------------------------------------------------------------ settings

    @Test
    fun `settings start from the documented defaults and updateSettings clamps the batch`() {
        val vm = ChatViewModel(app)
        val defaults = vm.state.value.settings
        assertEquals(4096, defaults.contextSize)
        assertEquals(2, defaults.threads)
        assertEquals(512, defaults.maxTokens)
        assertEquals(0.7f, defaults.temperature, 0f)
        assertEquals(ToolRegistry.DEFAULT_ENABLED_TOOLS, defaults.enabledTools)

        vm.updateSettings { it.copy(nBatch = 128, nUbatch = 512, temperature = 0.1f) }
        val clamped = vm.state.value.settings
        assertEquals(128, clamped.nBatch)
        assertEquals("ubatch must follow the smaller batch", 128, clamped.nUbatch)
        assertEquals(0.1f, clamped.temperature, 0f)
        assertEquals("unrelated defaults survive a partial update", 4096, clamped.contextSize)

        vm.updateSettings { it.copy(nBatch = 64, nUbatch = 32) }
        assertEquals(32, vm.state.value.settings.nUbatch)
    }

    @Test
    fun `input errors and transient status can be cleared`() {
        val vm = created()
        vm.onInputChange("привет")
        assertEquals("привет", vm.state.value.input)

        // Any rejected phone task sets the visible error banner.
        assertFalse(vm.startPhoneTask("задание", PhoneTrust.READ_ONLY, false))
        assertNotNull(vm.state.value.error)
        vm.clearError()
        assertNull(vm.state.value.error)
        vm.clearStatus()
        assertNull(vm.state.value.status)
    }

    // ------------------------------------------------------------------ sessions

    @Test
    fun `stored sessions load with the saved active chat and drop empty ones`() {
        val a = normalSession("a", "Чат A", 200)
        val b = normalSession("b", "Чат B", 100)
        val empty = normalSession("c", "Пустой", 300)
        seedIndex(
            listOf(a, b, empty),
            mapOf(a.id to messagesFor("вопрос A"), b.id to messagesFor("вопрос B"), empty.id to emptyList()),
            b.id,
        )

        val vm = created()
        val state = vm.state.value
        assertEquals(listOf("a", "b"), state.sessions.map { it.id })
        assertEquals("b", state.activeSessionId)
        assertEquals("Чат B", state.activeSessionTitle)
        assertEquals(messagesFor("вопрос B"), state.messages)
        assertEquals(2, state.sessions.first { it.id == "b" }.messageCount)
    }

    @Test
    fun `an unknown active id falls back to the most recently updated chat`() {
        val a = normalSession("a", "Чат A", 200)
        val b = normalSession("b", "Чат B", 100)
        seedIndex(listOf(a, b), mapOf(a.id to messagesFor("A"), b.id to messagesFor("B")), "ghost")

        val vm = created()
        assertEquals("a", vm.state.value.activeSessionId)
        assertEquals(messagesFor("A"), vm.state.value.messages)
    }

    @Test
    fun `newChat creates a fresh chat and selectSession restores the previous transcript`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("вопрос A")), a.id)

        val vm = created()
        val original = vm.state.value.messages
        vm.onInputChange("черновик")

        vm.newChat()
        val afterNew = vm.state.value
        assertEquals(2, afterNew.sessions.size)
        assertNotEquals("a", afterNew.activeSessionId)
        assertTrue(afterNew.messages.isEmpty())
        assertEquals("", afterNew.input)

        vm.selectSession("a")
        assertEquals("a", vm.state.value.activeSessionId)
        assertEquals(original, vm.state.value.messages)
    }

    @Test
    fun `newChat on an empty scratch chat only clears the composer`() {
        val vm = created()
        assertEquals(1, vm.state.value.sessions.size)
        vm.onInputChange("x")
        vm.newChat()
        assertEquals(1, vm.state.value.sessions.size)
        assertEquals("", vm.state.value.input)
    }

    @Test
    fun `renameSession trims, caps the length and ignores blank titles`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = created()

        vm.renameSession("a", "   ")
        assertEquals("Чат A", vm.state.value.activeSessionTitle)

        vm.renameSession("a", "  Новое имя  ")
        assertEquals("Новое имя", vm.state.value.activeSessionTitle)

        vm.renameSession("a", "я".repeat(100))
        assertEquals(80, vm.state.value.activeSessionTitle.length)
    }

    @Test
    fun `deleteSession switches to the most recent remaining chat and undoDelete restores it`() {
        val a = normalSession("a", "Чат A", 200)
        val b = normalSession("b", "Чат B", 100)
        seedIndex(listOf(a, b), mapOf(a.id to messagesFor("A"), b.id to messagesFor("B")), a.id)
        val vm = created()

        vm.deleteSession("a")
        assertEquals(listOf("b"), vm.state.value.sessions.map { it.id })
        assertEquals("b", vm.state.value.activeSessionId)
        assertEquals(messagesFor("B"), vm.state.value.messages)

        vm.undoDelete()
        assertEquals(setOf("a", "b"), vm.state.value.sessions.map { it.id }.toSet())
        assertEquals("a", vm.state.value.activeSessionId)
        assertEquals(messagesFor("A"), vm.state.value.messages)
    }

    @Test
    fun `deleting the last chat replaces it with a fresh empty one`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = created()

        vm.deleteSession("a")
        val state = vm.state.value
        assertEquals(1, state.sessions.size)
        assertNotEquals("a", state.sessions.single().id)
        assertEquals(state.sessions.single().id, state.activeSessionId)
        assertTrue(state.messages.isEmpty())
    }

    @Test
    fun `clearUndo drops the snapshot so the deleted chat stays gone`() {
        val a = normalSession("a", "Чат A", 200)
        val b = normalSession("b", "Чат B", 100)
        seedIndex(listOf(a, b), mapOf(a.id to messagesFor("A"), b.id to messagesFor("B")), a.id)
        val vm = created()

        vm.deleteSession("a")
        vm.clearUndo()
        vm.undoDelete()
        assertEquals(listOf("b"), vm.state.value.sessions.map { it.id })
    }

    @Test
    fun `renaming a chat is written to sessions_json after the debounce`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = created()

        vm.renameSession("a", "Сохранённое имя")
        advanceMain(400)
        waitFor("rename persisted") {
            ChatStore(app.filesDir).load().sessions.any { it.id == "a" && it.title == "Сохранённое имя" }
        }
    }

    @Test
    fun `send refuses to post into a phone transcript and keeps the composer`() {
        val provider = httpsProvider()
        seedCloud(provider, CloudModelRef("p", "m"))

        val phoneChat = SessionSummary(
            id = "phone-1",
            title = "Агент телефона",
            createdAt = 1,
            updatedAt = 2,
            messageCount = 1,
            preview = "привет",
            modelName = "m",
            isPhone = true,
            phoneBinding = "binding",
        )
        // The ordinary index only remembers the opaque phone pointer.
        ChatStore(app.filesDir).save(listOf(phoneChat), mapOf(phoneChat.id to emptyList()), phoneChat.id)
        seedPhoneArchive(phoneChat, mapOf(phoneChat.id to messagesFor("привет")))

        val vm = created()
        waitFor("providers loaded") { vm.state.value.providers.isNotEmpty() }
        waitFor("phone chat active") { vm.state.value.activeSessionId == "phone-1" }
        val before = vm.state.value.messages.size

        vm.onInputChange("ещё вопрос")
        vm.send()

        assertEquals(
            "Запустите задание через «Агент телефона» или создайте обычный чат",
            vm.state.value.status,
        )
        assertEquals(before, vm.state.value.messages.size)
        assertFalse(vm.state.value.messages.any { it.text == "ещё вопрос" })
    }

    @Test
    fun `deleting undoing and renaming a phone chat keeps the private journal in sync`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val phoneChat = SessionSummary(
            id = "phone-1",
            title = "Агент телефона",
            createdAt = 1,
            updatedAt = 2,
            messageCount = 1,
            preview = "привет",
            modelName = "m",
            isPhone = true,
            phoneBinding = "binding",
        )
        seedPhoneArchive(phoneChat, mapOf(phoneChat.id to messagesFor("привет")))

        val vm = created()
        waitFor("phone chat merged into the list") { vm.state.value.sessions.any { it.id == "phone-1" } }

        vm.deleteSession("phone-1")
        waitFor("phone chat dropped from state") { vm.state.value.sessions.none { it.id == "phone-1" } }
        waitFor("phone chat dropped from the journal") {
            privateJournal().load().sessions.none { it.id == "phone-1" }
        }

        vm.undoDelete()
        waitFor("phone chat restored to state") { vm.state.value.sessions.any { it.id == "phone-1" } }
        waitFor("phone chat restored to the journal") {
            privateJournal().load().sessions.any { it.id == "phone-1" }
        }

        vm.renameSession("phone-1", "Переименованный агент")
        waitFor("phone rename reaches the journal") {
            privateJournal().load().sessions.any { it.id == "phone-1" && it.title == "Переименованный агент" }
        }
    }

    // -------------------------------------------------------------- phone guards

    @Test
    fun `startPhoneTask rejects when no cloud model is configured`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = created()

        assertFalse(vm.startPhoneTask("Открой настройки", PhoneTrust.READ_ONLY, false))
        assertEquals("Агент телефона доступен только с облачной моделью", vm.state.value.error)
    }

    @Test
    fun `startPhoneTask rejects a provider that cannot carry the screen`() {
        val provider = CloudProvider(
            id = "p",
            name = "Провайдер",
            baseUrl = "http://api.example.com/v1",
            apiKey = "key",
            models = listOf("m"),
        )
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = createdWithCloud(provider)

        assertFalse(vm.startPhoneTask("Открой настройки", PhoneTrust.READ_ONLY, false))
        assertEquals("Агент передаёт данные экрана только по HTTPS", vm.state.value.error)
    }

    @Test
    fun `startPhoneTask requires the accessibility service to be connected`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = createdWithCloud(httpsProvider())

        assertFalse(vm.startPhoneTask("Открой настройки", PhoneTrust.READ_ONLY, false))
        assertEquals(
            "Включите службу «LlamaPort · Ассистент телефона» в настройках Android",
            vm.state.value.error,
        )
    }

    @Test
    fun `startPhoneTask validates the task length`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = createdWithCloud(httpsProvider())

        val device = FakeDevice(ready = false)
        vm.phone.attach(device)
        try {
            assertFalse(vm.startPhoneTask("   ", PhoneTrust.READ_ONLY, false))
            assertEquals("Введите задание длиной до 6000 символов", vm.state.value.error)

            assertFalse(vm.startPhoneTask("x".repeat(6001), PhoneTrust.READ_ONLY, false))
            assertEquals("Введите задание длиной до 6000 символов", vm.state.value.error)
        } finally {
            vm.phone.detach(device)
        }
    }

    @Test
    fun `startPhoneTask rejects screenshots when the model cannot see the screen`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = createdWithCloud(httpsProvider())

        val device = FakeDevice(ready = false)
        vm.phone.attach(device)
        try {
            assertFalse(vm.startPhoneTask("Открой настройки", PhoneTrust.FULL_INPUT, images = true))
            assertEquals("Для этой модели или устройства скриншоты недоступны", vm.state.value.error)
        } finally {
            vm.phone.detach(device)
        }
    }

    @Test
    fun `startPhoneTask creates a phone chat and syncs the task into it`() {
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = createdWithCloud(httpsProvider())
        val before = vm.state.value.sessions.size

        val device = FakeDevice(ready = false)
        vm.phone.attach(device)
        try {
            assertTrue(vm.startPhoneTask("Открой настройки", PhoneTrust.FULL_INPUT, false))
            waitFor("phone chat synced with the task") {
                val state = vm.state.value
                val active = state.sessions.firstOrNull { it.id == state.activeSessionId }
                state.generating &&
                    active?.isPhone == true &&
                    state.messages.any { it.text == "Открой настройки" }
            }
            val state = vm.state.value
            assertEquals(before + 1, state.sessions.size)
            val phoneChat = state.sessions.first { it.id == state.activeSessionId }
            // The first user task derives the chat title from the task text.
            assertEquals("Агент · Открой настройки", phoneChat.title)
            assertTrue("a changed account/model must get its own binding", phoneChat.phoneBinding.isNotBlank())
            assertEquals("Агент телефона", state.status)
        } finally {
            vm.phone.stop()
        }
        waitFor("phone run stopped") { !vm.state.value.generating }

        waitFor("phone journal written") {
            ChatStore(File(app.noBackupFilesDir, "phone-chats"), privatePhoneHistory = true)
                .load().sessions.any { it.isPhone && it.phoneBinding.isNotBlank() }
        }
    }

    @Test
    fun `startPhoneTask is rejected while a run is already active`() {
        val a = normalSession("a", "Чат A", 200)
        val b = normalSession("b", "Чат B", 100)
        seedIndex(listOf(a, b), mapOf(a.id to messagesFor("A"), b.id to messagesFor("B")), a.id)
        val vm = createdWithCloud(httpsProvider())

        val device = FakeDevice(ready = false)
        vm.phone.attach(device)
        try {
            assertTrue(
                vm.phone.start(
                    PhoneConfig("other-session", "m", PhoneTrust.READ_ONLY, false),
                    "задача",
                    SilentBrain(),
                ),
            )
            waitFor("generating flag follows the phone run") { vm.state.value.generating }

            assertFalse(vm.startPhoneTask("новая задача", PhoneTrust.READ_ONLY, false))
            assertNull("a busy run is a silent no-op, not an error", vm.state.value.error)

            // Session switching is frozen while the agent owns the device.
            vm.selectSession("b")
            assertEquals("a", vm.state.value.activeSessionId)
        } finally {
            vm.phone.stop()
        }
    }

    @Test
    fun `saveCloudProvider refuses to edit the provider pinned to an active run`() {
        val provider = httpsProvider()
        val a = normalSession("a", "Чат A", 200)
        seedIndex(listOf(a), mapOf(a.id to messagesFor("A")), a.id)
        val vm = createdWithCloud(provider)

        val device = FakeDevice(ready = false)
        vm.phone.attach(device)
        try {
            assertTrue(
                vm.phone.start(
                    PhoneConfig("s", "m", PhoneTrust.READ_ONLY, false),
                    "задача",
                    SilentBrain(),
                ),
            )
            vm.saveCloudProvider(
                CloudProviderDraft(id = "p", name = "Переименован", baseUrl = provider.baseUrl, apiKey = "key", models = listOf("m")),
            )
            assertEquals(
                "Сначала остановите агента: провайдер закреплён за текущим запуском",
                vm.state.value.status,
            )
            assertEquals("Провайдер", vm.state.value.providers.single().name)
        } finally {
            vm.phone.stop()
        }
    }

    // ------------------------------------------------------------ cloud settings

    @Test
    fun `saveCloudProvider validates the name and the endpoint`() {
        val vm = created()

        vm.saveCloudProvider(CloudProviderDraft(name = "   "))
        assertEquals("Укажите название провайдера", vm.state.value.error)

        vm.saveCloudProvider(CloudProviderDraft(name = "N", baseUrl = "not a url"))
        assertEquals("В адресе не должно быть пробелов", vm.state.value.error)

        vm.saveCloudProvider(
            CloudProviderDraft(name = "Валидный", baseUrl = "https://api.example.com/v1", models = listOf("m")),
        )
        val providers = vm.state.value.providers
        assertEquals(1, providers.size)
        assertEquals("Валидный", providers.single().name)
        assertTrue(vm.state.value.status?.contains("сохранён") == true)
    }

    // -------------------------------------------------------------------- fakes

    private class FakeDevice(private val ready: Boolean) : PhoneDevice {
        override fun showControls(): Boolean = true

        override fun controlsReady(): Boolean = ready

        override fun hideControls() = Unit

        override fun observe(): PhoneScreen =
            PhoneScreen(stamp = "stamp-1", windowId = 1, packageName = "com.example", surface = "app", nodes = emptyList())

        override fun act(action: PhoneAction, expected: PhoneScreen): PhoneResult = PhoneResult(true, "ok")

        override suspend fun capture(expected: PhoneScreen, active: () -> Boolean): PhoneImage? = null
    }

    /** Used only to make the coordinator believe a run is in flight. */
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
