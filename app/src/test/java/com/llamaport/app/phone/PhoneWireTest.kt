package com.llamaport.app.phone

import com.llamaport.app.cloud.CloudProvider
import org.junit.Assert.*
import org.junit.Test

class PhoneWireTest {
    private val screen = PhoneScreen("frame", 7, "third.party", "app", listOf(PhoneNode(0,"Tab","Встречи",setOf("click"), navigation = true)))
    private val jpeg = PhoneImage("image/jpeg", byteArrayOf(1, 2, 3, 4))
    private val turns = listOf(PhoneTurn("user", "Открой календарь"), PhoneTurn("assistant", "<tool_call>{\"name\":\"read_screen\",\"arguments\":{}}</tool_call>"), PhoneTurn("tool", "Прочитано"))

    @Test fun onlyOneCurrentImageAndNeverForQuestionsOrSensitiveSurfaces() {
        val seen = PhoneWire.messages(turns, screen, jpeg, true, true, PhoneTrust.READ_ONLY)
        assertEquals(5, seen.length())
        assertEquals("user", seen.getJSONObject(3).getString("role"))
        assertEquals("image_url", seen.getJSONObject(4).getJSONArray("content").getJSONObject(1).getString("type"))
        for (variant in listOf(
            PhoneWire.messages(turns, screen, jpeg, true, false, PhoneTrust.FULL_INPUT),
            PhoneWire.messages(turns, screen, jpeg, false, true, PhoneTrust.READ_ONLY),
            PhoneWire.messages(turns, screen.copy(blocked=true), jpeg, true, true, PhoneTrust.READ_ONLY),
            PhoneWire.messages(turns, screen.copy(sensitive=true), jpeg, true, true, PhoneTrust.READ_ONLY),
            PhoneWire.messages(turns, screen.copy(surface="own"), jpeg, true, true, PhoneTrust.READ_ONLY),
        )) assertFalse(variant.toString().contains("base64,"))
        val paused = PhoneWire.messages(turns, screen, jpeg, false, true, PhoneTrust.READ_ONLY)
        assertFalse(paused.toString().contains(screen.packageName))
        assertFalse(PhoneWire.messages(turns,screen.copy(blocked=true),null,true,false,PhoneTrust.READ_ONLY).toString().contains("Встречи"))
    }

    @Test fun olderTasksCannotReplaceCurrentTaskWhenHistoryIsTrimmed() {
        val task = "Скажи время ближайшей встречи"
        val history = listOf(PhoneTurn("user", "Завершённое старое задание"), PhoneTurn("assistant", "Готово"),
            PhoneTurn("user", task, isCurrentTask = true)) + List(30) { PhoneTurn("assistant", "A".repeat(1500)) }
        val messages = PhoneWire.messages(history, screen, null, true, false, PhoneTrust.READ_ONLY)
        val turns = (0 until messages.length()).map { messages.getJSONObject(it).optString("content") }
        assertTrue(turns.contains(task)); assertFalse(turns.contains("Завершённое старое задание"))
    }

    @Test fun noOrdinarySandboxToolsOrImageToolWithoutConsent() {
        val schema = PhoneWire.tools(false).toString()
        for (name in listOf("open_app", "global_action", "read_screen", "node_action")) assertTrue(schema.contains(name))
        for (name in listOf("run_python", "http_get", "take_screenshot")) assertFalse(schema.contains(name))
        assertTrue(PhoneWire.tools(true).toString().contains("take_screenshot"))
    }

    @Test fun endpointOrAccountChangeNeverInheritsPrivateHistory() {
        val p = CloudProvider("provider", "name", "https://example.com/v1", "key")
        assertNull(phoneEndpoint("http://server.local/v1")); assertNull(phoneEndpoint("https://user:pass@example.com"))
        assertNotNull(phoneEndpoint(p.baseUrl))
        val binding = phoneBinding(p, "A")
        assertEquals(binding, phoneBinding(p.copy(name="renamed"), "A"))
        assertNotEquals(binding, phoneBinding(p.copy(baseUrl="https://different.example/v1"), "A"))
        assertNotEquals(binding, phoneBinding(p.copy(apiKey="rotated"), "A"))
        assertNotEquals(binding, phoneBinding(p, "B"))
    }
}
