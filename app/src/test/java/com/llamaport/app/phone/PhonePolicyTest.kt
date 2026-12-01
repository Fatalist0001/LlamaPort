package com.llamaport.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePolicyTest {
    private val read = PhoneConfig("id", "test", PhoneTrust.READ_ONLY, false)
    private val full = read.copy(trust = PhoneTrust.FULL_INPUT, images = true)
    private val button = PhoneNode(1, "Button", "Envoyer", setOf("click", "long_click"))
    private val draft = PhoneNode(2, "EditText", "editor display hint", setOf("set_text"), editable = true, inputValue = "draft from phone")
    private val recipient = PhoneNode(3, "Text", "To: Alice", emptySet())
    private val screen = PhoneScreen("fresh", 3, "chat.example", "app", listOf(button, draft, recipient))
    private val click = PhoneAction("node_action", node = 1, operation = "click", stamp = "fresh")
    private val marked = """<tool_call>{"name":"read_screen","arguments":{}}</tool_call>"""

    @Test fun `only one complete marked response can dispatch`() {
        assertEquals(PhoneAction("read_screen"), (PhonePolicy.parse(marked) as PhoneReply.Call).action)
        assertEquals(PhoneReply.Answer("Готово"), PhonePolicy.parse("<think>$marked</think> Готово"))
        assertEquals(PhoneReply.Answer("Готово"), PhonePolicy.parse("$marked</think>Готово"))
        assertEquals(marked, (PhonePolicy.parse("<|thinking|>$marked<|/thinking|>$marked") as PhoneReply.Call).marked)
        for (bad in listOf(marked + marked, marked.dropLast(1), "текст $marked", "$marked текст", "```$marked```", "<think>$marked", "<think>$marked</think>", "<think><think>$marked", "<think>$marked</thinking>$marked")) {
            assertEquals(bad, PhoneReply.Invalid, PhonePolicy.parse(bad))
        }
    }

    @Test fun `strict JSON rejects arrays duplicates alternate names extras coerced nodes and trailing junk`() {
        val good = """{"name":"node_action","arguments":{"stamp":"fresh","node":1,"operation":"click"}}"""
        assertEquals(click, (PhonePolicy.parse("<tool_call>$good</tool_call>") as PhoneReply.Call).action)
        for (bad in listOf("[$good]", "$good {}", good.replace("\"node\":1", "\"node\":\"1\""), good.replace("\"node\":1", "\"node\":01"), good.replace("\"node\":1", "\"node\":0,\"node\":1"), good.replace("\"node\":1", "\"node\":1,\"recipient\":\"Bob\""), good.replace("\"node\":1", "node:1"), good.replace("click", "submit"), good.replace("node_action", "run_python"), good.replace("\"stamp\"", "\"screen\""))) {
            assertEquals(bad, PhoneReply.Invalid, PhonePolicy.parse("<tool_call>$bad</tool_call>"))
        }
    }

    @Test fun `generic navigation requires local semantic evidence regardless of language`() {
        val generic = screen.copy(nodes = listOf(button.copy(label = "次へ", navigation = true)))
        assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(read, click, generic))
        for (node in listOf(button.copy(label = "Назад"), button.copy(navigation = true, checked = false), button.copy(navigation = true, editable = true))) {
            assertTrue(PhonePolicy.evaluate(read, click, screen.copy(nodes = listOf(node))) is PhoneRule.Manual)
        }
        assertTrue(PhonePolicy.evaluate(full, click.copy(node = 99), screen) is PhoneRule.Manual)
        assertTrue(PhonePolicy.evaluate(full, click.copy(stamp = "old"), screen) is PhoneRule.Manual)
    }

    @Test fun `confirmation shows local target actual context and complete editor content`() {
        val prompt = (PhonePolicy.evaluate(full, click, screen) as PhoneRule.Confirm).prompt
        listOf("Envoyer", "chat.example", "To: Alice", "draft from phone").forEach { assertTrue(prompt, prompt.contains(it)) }
        assertTrue(PhonePolicy.evaluate(read, click, screen) is PhoneRule.Manual)
        val update = click.copy(operation = "set_text", node = 2, text = "proposed text")
        val edit = (PhonePolicy.evaluate(full, update, screen) as PhoneRule.Confirm).prompt
        assertTrue(edit.contains("proposed text")); assertTrue(edit.contains(draft.label))
        assertTrue(PhonePolicy.evaluate(full, click, screen.copy(truncated = true)) is PhoneRule.Manual)
        assertTrue(PhonePolicy.evaluate(full, click, screen.copy(nodes = listOf(button, draft.copy(label = "x".repeat(3000))))) is PhoneRule.Manual)
    }

    @Test fun `send requires independently observed recipient context and actual nonempty draft`() {
        for (caption in listOf("Send", "Reply", "Отправить сообщение", "Ответить", "Envoyer")) {
            val send = button.copy(label = caption, navigation = true)
            for (missing in listOf(emptyList(), listOf(draft), listOf(recipient), listOf(draft.copy(inputValue = null), recipient),
                listOf(draft.copy(inputValue = "   "), recipient),
                listOf(draft, recipient.copy(label = "Cancel")), listOf(draft, recipient.copy(label = "To:")),
                listOf(draft, draft.copy(id = 4, label = "ambiguous field"), recipient))) {
                assertTrue(caption, PhonePolicy.evaluate(full, click, screen.copy(nodes = listOf(send) + missing)) is PhoneRule.Manual)
            }
            val observed = screen.copy(nodes = listOf(send, draft, recipient))
            assertTrue(PhonePolicy.evaluate(read, click, observed) is PhoneRule.Manual)
            val prompt = (PhonePolicy.evaluate(full, click, observed) as PhoneRule.Confirm).prompt
            assertTrue(prompt.contains("To: Alice")); assertTrue(prompt.contains("draft from phone")); assertFalse(prompt.contains(draft.label))
        }
    }


    @Test fun `autonomous mode never asks and never limits the level`() {
        val auto = read.copy(trust = PhoneTrust.AUTONOMOUS)
        // The very action read-only refuses, and the one full input would confirm, are both free.
        assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(auto, click, screen))
        assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(auto, click.copy(operation = "set_text", node = 2, text = "готоtext"), screen))
        val send = button.copy(label = "Отправить")
        assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(auto, click, screen.copy(nodes = listOf(send, draft, recipient))))
        for (action in listOf(PhoneAction("read_screen"), PhoneAction("take_screenshot"), PhoneAction("open_app", target = "com.example.bank"))) {
            assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(auto, action, screen))
        }
        // An unreadable window and a screen that actually holds secrets still stop the step.
        assertTrue(PhonePolicy.evaluate(auto, click, screen.copy(blocked = true)) is PhoneRule.Manual)
        assertTrue(PhonePolicy.evaluate(auto, click, screen.copy(sensitive = true)) is PhoneRule.Manual)
    }

    @Test fun `blocked and sensitive screens cannot be read navigated or captured`() {
        for (bad in listOf(screen.copy(blocked = true), screen.copy(sensitive = true), screen.copy(surface = "protected"), screen.copy(packageName = "com.android.permissioncontroller"))) {
            assertFalse(PhonePolicy.safe(bad))
            for (action in listOf(click, PhoneAction("open_app", target = "other"), PhoneAction("read_screen"), PhoneAction("take_screenshot"))) {
                assertTrue(PhonePolicy.evaluate(full, action, bad) is PhoneRule.Manual)
            }
        }
        // One label naming a secret is not a screen-level verdict: the reader censors that node,
        // and the target itself still cannot be acted on.
        val withSecretLabel = screen.copy(nodes = listOf(button, draft, recipient.copy(label = "Одноразовый код")))
        assertTrue(PhonePolicy.safe(withSecretLabel))
        assertTrue(PhonePolicy.evaluate(full, click.copy(node = 3), withSecretLabel) is PhoneRule.Manual)
        assertTrue(PhonePolicy.evaluate(read, PhoneAction("take_screenshot"), screen) is PhoneRule.Manual)
        assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(full, PhoneAction("take_screenshot"), screen))
    }

    @Test fun `neutral own shell has no phone content and can only navigate away`() {
        val own = screen.copy(packageName = "com.llamaport.app", surface = "own", nodes = emptyList(), sensitive = true)
        assertTrue(PhonePolicy.safe(own)); assertFalse(PhonePolicy.safe(own.copy(nodes = listOf(draft))))
        assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(read, PhoneAction("global_action", operation = "home"), own))
        assertEquals(PhoneRule.Allow, PhonePolicy.evaluate(read, PhoneAction("open_app", target = "Maps"), own))
        assertTrue(PhonePolicy.evaluate(full, PhoneAction("read_screen"), own) is PhoneRule.Manual)
        assertTrue(PhonePolicy.evaluate(full, PhoneAction("take_screenshot"), own) is PhoneRule.Manual)
    }
}
