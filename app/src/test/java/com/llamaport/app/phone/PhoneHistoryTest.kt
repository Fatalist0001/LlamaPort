package com.llamaport.app.phone

import com.llamaport.app.ChatMessage
import com.llamaport.app.ChatStore
import com.llamaport.app.SessionSummary
import com.llamaport.app.StoredChats
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PhoneHistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val thread = SessionSummary("opaque-id", "Заголовок с перепиской", 101, 102, 2, "секретное превью", "hidden-model", true, "private-binding")
    private val last = ChatMessage(id = 77L, role = "tool", text = "Готовится действие", toolName = "node_action", phoneRun = "test-run")
    private val user = ChatMessage(id = 76L, role = "user", text = "Вопрос про встречу", phoneRun = "test-run")

    @Test fun backedUpIndexContainsOnlyOpaqueReference() {
        val dir = tmp.newFolder("index")
        val store = ChatStore(dir)
        val normal = SessionSummary("regular", "Обычный чат", 0, 0)
        store.save(listOf(thread, normal), mapOf(thread.id to listOf(user, last), normal.id to listOf(ChatMessage(role = "user", text = "обычный текст"))), thread.id).getOrThrow()
        val raw = File(dir, "sessions.json").readText()
        listOf(thread.title, thread.preview, thread.modelName, thread.phoneBinding, user.text, last.text, last.phoneRun!!).forEach { assertFalse(it, raw.contains(it)) }
        val stub = JSONObject(raw).getJSONArray("sessions").getJSONObject(0)
        assertEquals(setOf("id", "kind"), stub.keys().asSequence().toSet())
        assertTrue(store.load().messages[thread.id].orEmpty().isEmpty())
        assertTrue(store.load().sessions.first().isPhone)
        assertEquals("обычный текст", store.load().messages[normal.id]?.single()?.text)
    }

    @Test fun privateJournalSurvivesRestartButNeverRestoresAuthorization() {
        val store = ChatStore(tmp.newFolder("private"), privatePhoneHistory = true)
        store.save(listOf(thread), mapOf(thread.id to listOf(user, last)), thread.id).getOrThrow()
        val disk = store.load()
        assertEquals(thread, disk.sessions.single())
        assertEquals(last, disk.messages[thread.id]?.last())
        val restored = recoverPhoneHistory(disk)
        val msgs = restored.messages.getValue(thread.id)
        assertEquals(3, msgs.size)
        assertTrue(msgs.last().phoneTerminal)
        assertEquals(last.phoneRun, msgs.last().phoneRun)
        assertTrue(msgs.last().text.contains("неизвестен"))
        assertSame(restored, recoverPhoneHistory(restored))
    }

    @Test fun neverReviveAnEmptyOrFinishedTask() {
        val done = last.copy(phoneTerminal = true)
        val complete = StoredChats(listOf(thread), mapOf(thread.id to listOf(user, done)), thread.id)
        assertSame(complete, recoverPhoneHistory(complete))
        val empty = recoverPhoneHistory(complete.copy(messages = emptyMap()))
        assertTrue(empty.sessions.isEmpty()); assertNull(empty.activeId)
    }
}
