package com.llamaport.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Boundaries of the strict phone protocol, the screen rules and the wire format that the
 * other phone tests do not reach. Everything here is data-in/data-out, so it runs on a plain JVM. */
class PhonePolicyCoverageTest {
    private fun call(name: String, args: String) = """<tool_call>{"name":"$name","arguments":$args}</tool_call>"""

    private val read = PhoneConfig("id", "test", PhoneTrust.READ_ONLY, false)
    private val full = read.copy(trust = PhoneTrust.FULL_INPUT, images = true)
    private val button = PhoneNode(1, "Button", "Envoyer", setOf("click"))
    private val draft = PhoneNode(2, "EditText", "hint", setOf("set_text"), editable = true, inputValue = "draft")
    private val recipient = PhoneNode(3, "Text", "To: Alice", emptySet())
    private val screen = PhoneScreen("s1", 4, "chat.example", "app", listOf(button, draft, recipient))
    private val click = PhoneAction("node_action", node = 1, operation = "click", stamp = "s1")

    // ---------------------------------------------------------------- parse: framing

    @Test fun `parser enforces the size block and marker limits`() {
        assertEquals(PhoneReply.Invalid, PhonePolicy.parse("x".repeat(64_001)))
        assertEquals(PhoneReply.Answer("Готово"), PhonePolicy.parse("Готово"))
        // An implicit closing thought, with or without pipes, is private, not part of the answer.
        val tOpen = "<" + "thinking" + ">"
        val tClose = "<" + "/thinking" + ">"
        val tThinkClose = "<" + "/think" + ">"
        assertEquals(PhoneReply.Answer("ok"), PhonePolicy.parse(tClose + "ok"))
        assertEquals(PhoneReply.Answer("ok"), PhonePolicy.parse("<|/thinking|>ok"))
        assertEquals(PhoneReply.Answer("ok"), PhonePolicy.parse(tOpen + " private " + tClose + " ok"))
        assertEquals(PhoneReply.Answer("ok"), PhonePolicy.parse("<|thinking|>private<|/thinking|>ok"))
        // A block that is never closed, misnamed, mismatched, empty or not at the start is refused.
        for (bad in listOf(tOpen + "private", "<|/thinking>ok", tOpen + "private" + tThinkClose,
            "hi " + tOpen + "private" + tClose, tOpen + "private" + tClose)) {
            assertEquals(bad, PhoneReply.Invalid, PhonePolicy.parse(bad))
        }
        // Format markers leak from other templates; a plain sentence that merely mentions thinking does not.
        for (bad in listOf("to=functions.read_screen", "[tool_calls]", "<tool_calls>", "<invoke>", "|DSML|", "<function=read_screen>")) {
            assertEquals(bad, PhoneReply.Invalid, PhonePolicy.parse(bad))
        }
        assertEquals(PhoneReply.Answer("Я подумаю и отвечу"), PhonePolicy.parse("Я подумаю и отвечу"))
    }

    @Test fun `parser refuses excessive blocks oversized bodies and markers inside a call`() {
        assertEquals(PhoneReply.Invalid, PhonePolicy.parse("</think>".repeat(5) + "ok"))
        val oversized = call("node_action", """{"stamp":"s","node":1,"operation":"set_text","text":"${"a".repeat(12_000)}"}""")
        assertEquals(PhoneReply.Invalid, PhonePolicy.parse(oversized))
        assertEquals(PhoneReply.Invalid, PhonePolicy.parse(call("open_app", """{"target":"<invoke>"}""")))
    }

    @Test fun `parser requires one strict call object`() {
        for (bad in listOf(
            """<tool_call>{"name":"read_screen"}</tool_call>""",
            """<tool_call>{}</tool_call>""",
            call("read_screen", """[]"""),
            call("read_screen", """{"x":1}"""),
            call("read_screen", """{"a":1}"""),
            """<tool_call>{"name":"read_screen","arguments":{},"a":1,"b":2,"c":3,"d":4}</tool_call>""",
            """<tool_call>{"name":"read_screen","arguments":{}}junk</tool_call>""",
            call("read_screen", """{"stamp":"s","stamp":"t",}"""),
            """<tool_call>{"name" "read_screen","arguments":{}}</tool_call>""",
            """<tool_call>{"name":"read_screen","arguments":{""",
            call("node_action", """{"stamp":"s","node":1,"operation":"click","x":true}"""),
            call("node_action", """{"stamp":"s","node":-1,"operation":"click"}"""),
            call("node_action", """{"stamp":"s","node":1.5,"operation":"click"}"""),
        )) assertEquals(bad, PhoneReply.Invalid, PhonePolicy.parse(bad))
        assertEquals(PhoneReply.Call(PhoneAction("take_screenshot"), call("take_screenshot", "{}")), PhonePolicy.parse(call("take_screenshot", "{}")))
        assertEquals(PhoneReply.Call(PhoneAction("read_screen"), call("read_screen", "{}")), PhonePolicy.parse(call("read_screen", "{}")))
    }

    @Test fun `parser validates every argument of each tool`() {
        assertEquals(PhoneAction("open_app", target = "A".repeat(180)), (PhonePolicy.parse(call("open_app", """{"target":"${"A".repeat(180)}"}""")) as PhoneReply.Call).action)
        assertTrue(PhonePolicy.parse(call("open_app", """{"target":"${"A".repeat(181)}"}""")) is PhoneReply.Invalid)
        for (bad in listOf("", "  ", "a\u0007b")) {
            assertEquals(bad, PhoneReply.Invalid, PhonePolicy.parse(call("open_app", """{"target":"${bad.replace("\u0007", "\\u0007")}"}""")))
        }
        assertTrue(PhonePolicy.parse(call("global_action", """{"operation":"reboot"}""")) is PhoneReply.Invalid)
        assertEquals(PhoneAction("global_action", operation = "notifications"), (PhonePolicy.parse(call("global_action", """{"operation":"notifications"}""")) as PhoneReply.Call).action)
        assertTrue(PhonePolicy.parse(call("node_action", """{"stamp":"s","node":1,"operation":"submit"}""")) is PhoneReply.Invalid)
        assertTrue(PhonePolicy.parse(call("node_action", """{"stamp":"s","node":1,"operation":"set_text"}""")) is PhoneReply.Invalid)
        assertTrue(PhonePolicy.parse(call("node_action", """{"stamp":"s","node":1,"operation":"set_text","text":"${"a".repeat(2001)}"}""")) is PhoneReply.Invalid)
        assertTrue(PhonePolicy.parse(call("node_action", """{"stamp":"","node":1,"operation":"click"}""")) is PhoneReply.Invalid)
        assertTrue(PhonePolicy.parse(call("node_action", """{"stamp":"${"s".repeat(257)}","node":1,"operation":"click"}""")) is PhoneReply.Invalid)
        assertTrue(PhonePolicy.parse(call("node_action", """{"stamp":"${"s".repeat(256)}","node":1,"operation":"click"}""")) is PhoneReply.Call)
        for (bad in listOf("abc", "1e999", "")) {
            assertTrue(bad, PhonePolicy.parse(call("node_action", """{"stamp":"s","node":1,"operation":"set_progress","text":"$bad"}""")) is PhoneReply.Invalid)
        }
        assertEquals("0.5", (PhonePolicy.parse(call("node_action", """{"stamp":"s","node":1,"operation":"set_progress","text":"0.5"}""")) as PhoneReply.Call).action.text)
        assertEquals("", (PhonePolicy.parse(call("node_action", """{"stamp":"s","node":1,"operation":"set_text","text":""}""")) as PhoneReply.Call).action.text)
    }

    @Test fun `call strings decode every escape and reject malformed ones`() {
        val escaped = """<tool_call>{"name":"node_action","arguments":{"stamp":"s","node":1,"operation":"set_text","text":"a\nb\t\\\"\/\u0041\b\f"}}</tool_call>"""
        assertEquals("a\nb\t\\\"/A\b\u000c", (PhonePolicy.parse(escaped) as PhoneReply.Call).action.text)
        val rawNewline = "<tool_call>{\"name\":\"open_app\",\"arguments\":{\"target\":\"a\nb\"}}</tool_call>"
        for (bad in listOf(
            rawNewline,
            call("open_app", """{"target":"a\x"}"""),
            call("open_app", """{"target":"\u12"}"""),
            call("open_app", """{"target":"unterminated}"""),
        )) assertEquals(bad, PhoneReply.Invalid, PhonePolicy.parse(bad))
    }

    // ---------------------------------------------------------------- evaluate

    @Test fun `evaluate refuses protected applications unknown tools and unsafe targets`() {
        val bad = listOf(
            PhoneAction("open_app", target = "com.android.permissioncontroller"),
            PhoneAction("open_app", target = "Пароль от банка"),
            PhoneAction("global_action", operation = "reboot"),
            PhoneAction("run_python"),
        )
        for (action in bad) assertTrue(action.toString(), PhonePolicy.evaluate(full, action, screen) is PhoneRule.Manual)
        val secretControl = screen.copy(nodes = listOf(button.copy(label = "Разрешить доступ"), draft, recipient))
        assertTrue(PhonePolicy.evaluate(full, click, secretControl) is PhoneRule.Manual)
        val secretText = click.copy(operation = "set_text", node = 2, text = "код подтверждения")
        assertTrue(PhonePolicy.evaluate(full, secretText, screen) is PhoneRule.Manual)
    }

    @Test fun `evaluate allows navigation disclosure and labels the operation verb`() {
        val expand = PhoneNode(1, "Button", "Далее", setOf("expand"), navigation = true)
        assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(full, click.copy(operation = "expand"), screen.copy(nodes = listOf(expand))))
        val collapse = expand.copy(actions = setOf("collapse"))
        assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(full, click.copy(operation = "collapse"), screen.copy(nodes = listOf(collapse))))
        // A disclosure click is not navigation authority: it still needs a confirmation.
        val disclosure = PhoneNode(1, "Disclosure", "Подробнее", setOf("click"), navigation = true)
        val prompt = PhonePolicy.evaluate(full, click, screen.copy(nodes = listOf(disclosure))) as PhoneRule.Confirm
        assertTrue(prompt.prompt.contains("Нажать"))
        val dismiss = PhoneNode(1, "Button", "Скрыть", setOf("dismiss"))
        assertTrue((PhonePolicy.evaluate(full, click.copy(operation = "dismiss"), screen.copy(nodes = listOf(dismiss))) as PhoneRule.Confirm).prompt.contains("Закрыть"))
        val progress = PhoneNode(1, "SeekBar", "Громкость", setOf("set_progress"))
        val set = PhonePolicy.evaluate(full, click.copy(operation = "set_progress", text = "0.5"), screen.copy(nodes = listOf(progress))) as PhoneRule.Confirm
        assertTrue(set.prompt.contains("Изменить значение"))
        assertTrue(set.prompt.contains("Новое значение"))
    }

    @Test fun `evaluate refuses unverifiable targets and oversized confirmations`() {
        val blank = PhoneNode(1, "Button", "", setOf("click"))
        assertTrue(PhonePolicy.evaluate(full, click, screen.copy(nodes = listOf(blank))) is PhoneRule.Manual)
        val notEditable = PhoneNode(1, "Button", "Поле", setOf("set_text"))
        assertTrue(PhonePolicy.evaluate(full, click.copy(operation = "set_text", text = "x"), screen.copy(nodes = listOf(notEditable))) is PhoneRule.Manual)
        val many = (1..20).map { PhoneNode(it, "Text", "Пункт $it ${"я".repeat(180)}", if (it == 1) setOf("click") else emptySet()) }
        assertTrue(PhonePolicy.evaluate(full, click, screen.copy(nodes = many)) is PhoneRule.Manual)
    }

    @Test fun `confirmation text escapes control format and quote characters`() {
        val weird = PhoneNode(1, "Button", "A\u200bB «quoted»", setOf("click"))
        val prompt = (PhonePolicy.evaluate(full, click, screen.copy(nodes = listOf(weird))) as PhoneRule.Confirm).prompt
        assertTrue(prompt, prompt.contains("\\u200b"))
        assertTrue(prompt, prompt.contains("\\u00ab"))
        assertTrue(prompt, prompt.contains("\\u00bb"))
    }

    // ---------------------------------------------------------------- surface rules

    @Test fun `recipient roles come only from chat-specific resources`() {
        assertNull(PhoneSurfaceRules.recipientRole("pkg:id/conversation_title", "TextView", true))
        assertNull(PhoneSurfaceRules.recipientRole("pkg:id/conversation_title", "ImageView", false))
        assertNull(PhoneSurfaceRules.recipientRole("pkg:id/other", "TextView", false))
        assertNull(PhoneSurfaceRules.recipientRole("", "TextView", false))
        for (id in listOf("conversation_title", "conversation_name", "chat_title", "thread_title")) {
            assertEquals("ConversationTitle", PhoneSurfaceRules.recipientRole("pkg:id/$id", "TextView", false))
        }
        assertEquals("ConversationTitle", PhoneSurfaceRules.recipientRole("pkg:id/CHAT_TITLE", "View", false))
        for (id in listOf("recipient_name", "recipient_address", "chat_peer_name")) {
            assertEquals("Recipient", PhoneSurfaceRules.recipientRole("pkg:id/$id", "TextView", false))
        }
    }

    @Test fun `navigation context prefers structural container hints`() {
        assertEquals("tabs", PhoneSurfaceRules.navContext("android.widget.TabWidget", "", false, "none"))
        assertEquals("tabs", PhoneSurfaceRules.navContext("View", "pkg:id/tab_layout", false, "none"))
        assertEquals("tabs", PhoneSurfaceRules.navContext("View", "", true, "tabs"))
        assertEquals("destinations", PhoneSurfaceRules.navContext("android.support.BottomNavigationView", "", false, "none"))
        assertEquals("destinations", PhoneSurfaceRules.navContext("View", "pkg:id/navigation_rail", false, "none"))
        assertEquals("drawer", PhoneSurfaceRules.navContext("View", "pkg:id/apps_list_view", false, "none"))
        assertEquals("collection", PhoneSurfaceRules.navContext("View", "", true, "none"))
        assertEquals("none", PhoneSurfaceRules.navContext("View", "", false, "none"))
    }

    @Test fun `navigation roles need structural evidence`() {
        fun role(surface: String = "app", clazz: String = "android.widget.Button", id: String = "", hint: String = "",
                 parent: String = "none", item: Boolean = false, actions: Set<String> = setOf("click"),
                 editable: Boolean = false, checkable: Boolean = false) =
            PhoneSurfaceRules.navRole(surface, clazz, id, hint, parent, item, actions, editable, checkable)

        assertNull(role(editable = true))
        assertNull(role(checkable = true))
        assertNull(role(actions = emptySet()))
        assertNull(role(actions = setOf("focusable")))
        assertEquals("NavigationUp", role(clazz = "android.widget.ImageButton", id = "android:id/home"))
        assertEquals("NotificationEntry", role(surface = "system", clazz = "android.widget.ExpandableNotificationRow"))
        assertEquals("NotificationEntry", role(surface = "system", id = "pkg:id/notification_row"))
        assertEquals("NavigationTab", role(hint = "Вкладка"))
        assertEquals("NavigationTab", role(clazz = "android.widget.TabLayout\$TabView"))
        assertEquals("NavigationTab", role(parent = "tabs", clazz = "android.widget.TextView", item = true))
        assertEquals("NavigationDestination", role(parent = "destinations", clazz = "android.widget.BottomNavigationItemView"))
        assertEquals("NavigationDestination", role(parent = "destinations", clazz = "android.widget.FrameLayout", item = true))
        assertEquals("LauncherEntry", role(surface = "launcher", clazz = "android.widget.BubbleTextView", parent = "drawer"))
        assertEquals("LauncherEntry", role(surface = "launcher", id = "pkg:id/app_icon", parent = "drawer", item = true))
        assertEquals("ConversationEntry", role(parent = "collection", item = true, id = "pkg:id/conversation_item"))
        assertEquals("NavigationDestination", role(parent = "collection", item = true, id = "pkg:id/folder_item"))
        assertEquals("Disclosure", role(actions = setOf("expand")))
        assertEquals("Disclosure", role(actions = setOf("click", "collapse")))
        assertTrue(PhoneSurfaceRules.navigation("android:id/home", "Button", true, false, false))
        assertFalse(PhoneSurfaceRules.navigation("android:id/home", "Button", false, false, false))
        assertFalse(PhoneSurfaceRules.navigation("android:id/home", "TextView", true, false, false))
        assertFalse(PhoneSurfaceRules.navigation("other", "Button", true, false, false))
    }

    @Test fun `secret markers protected packages and system bars are recognised`() {
        assertTrue(PhoneSurfaceRules.protectedPackage("com.android.permissioncontroller"))
        assertTrue(PhoneSurfaceRules.protectedPackage("com.example.banking.app"))
        assertTrue(PhoneSurfaceRules.protectedPackage("com.google.android.apps.walletnfcrel"))
        assertTrue(PhoneSurfaceRules.protectedPackage("com.google.android.apps.authenticator2"))
        assertFalse(PhoneSurfaceRules.protectedPackage("com.example.chat"))
        assertFalse(PhoneSurfaceRules.protectedPackage("com.example.mybanking"))
        assertTrue(PhoneSurfaceRules.sensitiveMarker("Введите пароль"))
        assertTrue(PhoneSurfaceRules.sensitiveMarker("Оплатить картой"))
        assertFalse(PhoneSurfaceRules.sensitiveMarker("Проверьте почту"))
        assertTrue(PhoneSurfaceRules.systemGate("allow_permission_dialog"))
        assertFalse(PhoneSurfaceRules.systemGate("Открыть настройки"))
        assertTrue(PhoneSurfaceRules.forbiddenControl("grant permission"))
        assertFalse(PhoneSurfaceRules.forbiddenControl("Обычная кнопка"))
        assertEquals(PhoneBarEdge.TOP, systemBarEdge(1000, 2000, 0, 0, 1000, 100))
        assertEquals(PhoneBarEdge.BOTTOM, systemBarEdge(1000, 2000, 0, 1900, 1000, 2000))
        assertEquals(PhoneBarEdge.LEFT, systemBarEdge(1000, 2000, 0, 100, 100, 1900))
        assertEquals(PhoneBarEdge.RIGHT, systemBarEdge(1000, 2000, 900, 100, 1000, 1900))
        assertNull(systemBarEdge(1000, 2000, 500, 500, 500, 500))
        assertNull(systemBarEdge(1000, 2000, -1, 0, 100, 100))
        assertNull(systemBarEdge(1000, 2000, 0, 0, 1001, 100))
        assertNull(systemBarEdge(1000, 2000, 0, 0, 1000, 1000))
        assertTrue(isExternalCover(9, 5, 1, 3, 2))
        assertFalse(isExternalCover(1, 5, 1, 3, 2))
        assertFalse(isExternalCover(2, 5, 1, 3, 2))
        assertFalse(isExternalCover(9, 2, 1, 3, 2))
        assertTrue(screen.completeForCapture())
        assertTrue(screen.copy(truncated = true).completeForCapture())
        assertFalse(screen.copy(truncated = true, nodes = emptyList()).completeForCapture())
    }

    @Test fun `stamp is boundary sensitive and stable`() {
        fun stamp(seed: String, build: PhoneStamp.() -> Unit) = PhoneStamp(seed.toByteArray()).apply(build).finish()
        assertEquals(stamp("seed") { add("x", 1, null) }, stamp("seed") { add("x", 1, null) })
        assertEquals(32, stamp("seed") { add("x") }.length)
        assertNotEquals(stamp("seed") { add("x1") }, stamp("seed") { add("x", "1") })
        assertNotEquals(stamp("seed") { add("x") }, stamp("other") { add("x") })
    }

    // ---------------------------------------------------------------- wire format

    @Test fun `usable keeps the own window exemption in autonomous mode`() {
        val own = screen.copy(packageName = "com.llamaport.app", surface = "own", nodes = emptyList(), sensitive = true)
        assertTrue(PhonePolicy.usable(own, PhoneTrust.FULL_INPUT))
        // The own window is marked sensitive only because it has no readable content. Starting a
        // task inside LlamaPort is the normal case, so this must not end an autonomous run.
        assertTrue(PhonePolicy.usable(own, PhoneTrust.AUTONOMOUS))
        assertFalse(PhonePolicy.usable(own.copy(nodes = listOf(button)), PhoneTrust.AUTONOMOUS))
        assertFalse(PhonePolicy.usable(screen.copy(blocked = true), PhoneTrust.AUTONOMOUS))
        assertFalse(PhonePolicy.usable(screen.copy(sensitive = true), PhoneTrust.AUTONOMOUS))
        assertTrue(PhonePolicy.usable(screen, PhoneTrust.AUTONOMOUS))
        // A protected package name is no wall for an autonomous run, but it still is for the others.
        val bank = screen.copy(packageName = "com.example.banking.app")
        assertTrue(PhonePolicy.usable(bank, PhoneTrust.AUTONOMOUS))
        assertFalse(PhonePolicy.usable(bank, PhoneTrust.FULL_INPUT))
    }

    @Test fun `wire marks the autonomous level and reports checked and truncated nodes`() {
        val task = listOf(PhoneTurn("user", "Задача", isCurrentTask = true))
        val auto = PhoneWire.messages(task, screen, null, true, false, PhoneTrust.AUTONOMOUS)
        assertTrue(auto.getJSONObject(0).getString("content").contains("No confirmation will be requested"))
        val rich = screen.copy(truncated = true, nodes = listOf(PhoneNode(1, "Switch", "Wi-Fi", setOf("click"), checked = true)))
        val seen = PhoneWire.messages(task, rich, null, true, false, PhoneTrust.READ_ONLY)
        val content = seen.getJSONObject(seen.length() - 1).getString("content")
        assertTrue(content, content.contains("\"checked\":true"))
        assertTrue(content, content.contains("\"truncated\":true"))
    }

    @Test fun `wire archives old turns and bounds the observation by size`() {
        val noAnchor = listOf(PhoneTurn("assistant", "старый ответ"), PhoneTurn("user", "новая задача"))
        val archived = PhoneWire.messages(noAnchor, screen, null, true, false, PhoneTrust.READ_ONLY)
        val texts = (0 until archived.length()).map { archived.getJSONObject(it).optString("content") }
        assertTrue(texts.any { it.contains("Past conversation") })
        assertTrue(texts.any { it == "новая задача" })
        val many = (1..120).map { PhoneNode(it, "Text", "L".repeat(400), emptySet()) }
        val bounded = PhoneWire.messages(listOf(PhoneTurn("user", "t", isCurrentTask = true)), screen.copy(nodes = many), null, true, false, PhoneTrust.READ_ONLY)
        val content = bounded.getJSONObject(bounded.length() - 1).getString("content")
        assertTrue(content, content.contains("\"truncated\":true"))
        assertTrue(Regex("\"id\":").findAll(content).count() in 1..60)
        // A paused run has no tools and no observation at all.
        val paused = PhoneWire.messages(listOf(PhoneTurn("user", "вопрос")), screen, null, false, false, PhoneTrust.READ_ONLY)
        assertEquals(2, paused.length())
        assertFalse(paused.toString().contains("chat.example"))
        assertTrue(paused.getJSONObject(0).getString("content").startsWith("You are paused."))
    }
}
