package com.llamaport.app.phone

import android.content.Context
import com.llamaport.app.ChatMessage
import com.llamaport.app.ChatStore
import com.llamaport.app.SessionSummary
import com.llamaport.app.StoredChats
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Process owner. Destroying the activity does not destroy a running task or its journal. */
internal class PhoneRuntime private constructor(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val journal = PhoneJournal(File(context.noBackupFilesDir, "phone-chats"), scope)
    val coordinator = PhoneCoordinator(scope, journal::record, journal::checkpoint) { message ->
        android.util.Log.i("PhoneA11y", message)
    }

    companion object {
        @Volatile private var instance: PhoneRuntime? = null
        fun of(context: Context): PhoneRuntime = instance ?: synchronized(this) {
            instance ?: PhoneRuntime(context.applicationContext).also { instance = it }
        }
    }
}

/** Main-thread reducer; a single I/O writer also handles barriers before Android dispatches. */
internal class PhoneJournal(privateDir: File, scope: CoroutineScope) {
    private val store = ChatStore(privateDir, privatePhoneHistory = true)
    private val mutable = MutableStateFlow(StoredChats(emptyList(), emptyMap(), null))
    val state = mutable.asStateFlow()
    val loaded = CompletableDeferred<Unit>()
    private data class Write(val snapshot: StoredChats, val done: CompletableDeferred<Unit>? = null)
    private val writes = Channel<Write>(Channel.UNLIMITED)

    init {
        scope.launch {
            val stored = withContext(Dispatchers.IO) { store.load() }
            val restored = recoverPhoneHistory(stored)
            mutable.value = restored
            if (stored !== restored) writes.trySend(Write(restored))
            loaded.complete(Unit)
        }
        scope.launch(Dispatchers.IO) {
            for (request in writes) {
                // Coalesce ordinary events but never skip a durability barrier.
                var latest = request
                while (latest.done == null) latest = writes.tryReceive().getOrNull() ?: break
                val snap = latest.snapshot
                val saved = store.save(snap.sessions, snap.messages, snap.activeId)
                saved.fold({ latest.done?.complete(Unit) }, { latest.done?.completeExceptionally(it) })
            }
        }
    }

    suspend fun checkpoint() {
        val done = CompletableDeferred<Unit>()
        writes.send(Write(mutable.value, done))
        done.await()
    }

    fun create(binding: String, modelLabel: String): SessionSummary {
        check(loaded.isCompleted)
        val now = System.currentTimeMillis()
        val summary = SessionSummary(UUID.randomUUID().toString(), "Агент телефона", now, now,
            modelName = modelLabel, isPhone = true, phoneBinding = binding)
        restore(summary, emptyList())
        return summary
    }

    fun restore(summary: SessionSummary, messages: List<ChatMessage>) {
        val current = mutable.value
        change(StoredChats(current.sessions.filterNot { it.id == summary.id } + summary,
            current.messages + (summary.id to messages), summary.id))
    }

    fun rename(id: String, title: String) {
        val current = mutable.value
        change(current.copy(sessions = current.sessions.map { if (it.id == id) it.copy(title = title) else it }))
    }

    fun remove(id: String) {
        val current = mutable.value
        change(StoredChats(current.sessions.filterNot { it.id == id }, current.messages - id, current.activeId?.takeUnless { it == id }))
    }

    fun record(event: PhoneEvent) {
        val current = mutable.value
        val summary = current.sessions.firstOrNull { it.id == event.sessionId } ?: return
        val previous = current.messages[summary.id].orEmpty()
        val msg = ChatMessage(id = event.id, role = event.role, text = event.text, toolName = event.tool,
            isError = event.failed, phoneRun = event.runId, phoneTerminal = event.terminal)
        val messages = previous + msg
        val next = summary.copy(
            title = if (summary.messageCount == 0 && event.role == "user") "Агент · " + event.text.lineSequence().first().take(48) else summary.title,
            preview = if (event.role == "assistant") event.text.lineSequence().firstOrNull().orEmpty().take(80) else summary.preview,
            messageCount = summary.messageCount + if (event.role in setOf("user", "assistant")) 1 else 0,
            updatedAt = System.currentTimeMillis(),
        )
        change(StoredChats(current.sessions.map { if (it.id == summary.id) next else it }, current.messages + (summary.id to messages), summary.id))
    }

    private fun change(next: StoredChats) {
        mutable.value = next
        writes.trySend(Write(next))
    }
}

/** Recovery restores a transcript, not a capability or a replayable action. */
internal fun recoverPhoneHistory(input: StoredChats): StoredChats {
    val kept = input.sessions.filter { it.isPhone && input.messages[it.id].orEmpty().isNotEmpty() }
    val result = input.messages.filterKeys { id -> kept.any { it.id == id } }.toMutableMap()
    var changed = kept.size != input.sessions.size
    val sessions = kept.map { summary ->
        val list = result[summary.id].orEmpty()
        val last = list.lastOrNull()
        if (last?.phoneRun == null || last.phoneTerminal) return@map summary
        changed = true
        val note = "Прервано системой. Результат последнего незавершённого шага неизвестен; действие не повторялось."
        result[summary.id] = list + ChatMessage(role = "assistant", text = note, isError = true, phoneRun = last.phoneRun, phoneTerminal = true)
        summary.copy(preview = note, messageCount = summary.messageCount + 1)
    }
    return if (!changed) input else StoredChats(sessions, result, input.activeId?.takeIf { it in result })
}
