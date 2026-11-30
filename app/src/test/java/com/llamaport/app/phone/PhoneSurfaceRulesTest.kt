package com.llamaport.app.phone

import org.junit.Assert.*
import org.junit.Test

class PhoneSurfaceRulesTest {
    @Test fun `manual gates are not an app allowlist`() {
        assertFalse(PhoneSurfaceRules.protectedPackage("net.example.reader"))
        assertFalse(PhoneSurfaceRules.protectedPackage("com.android.settings"))
        assertFalse(PhoneSurfaceRules.protectedPackage("com.android.systemui"))
        for (p in listOf("com.android.permissioncontroller", "com.google.android.packageinstaller", "dev.test.bank.mobile", "com.android.keychain")) {
            assertTrue(p, PhoneSurfaceRules.protectedPackage(p))
        }
        for (label in listOf("Код подтверждения", "CVV", "Введите пароль", "One-time code", "Card number", "Verification code")) {
            assertTrue(label, PhoneSurfaceRules.sensitiveMarker(label))
        }
        for (label in listOf("Разрешить", "USB debugging", "Developer options", "Only this time", "MediaProjectionPermissionActivity")) {
            assertTrue(label, PhoneSurfaceRules.forbiddenControl(label))
        }
    }

    @Test fun `arbitrary clickability or an editable home is not known navigation`() {
        assertFalse(PhoneSurfaceRules.navigation("example:id/send", "Button", true, false, false))
        assertFalse(PhoneSurfaceRules.navigation("example:id/home", "ImageButton", true, false, false))
        assertFalse(PhoneSurfaceRules.navigation("android:id/home", "ImageButton", true, true, false))
        assertFalse(PhoneSurfaceRules.navigation("android:id/home", "ImageButton", true, false, true))
        assertTrue(PhoneSurfaceRules.navigation("android:id/home", "ImageButton", true, false, false))
    }

    @Test fun `semantic navigation requires a real role container or structural collection row`() {
        fun role(surface: String = "app", cls: String = "android.view.View", id: String = "", hint: String = "",
                 parent: String = "", item: Boolean = false, ops: Set<String> = setOf("click"), checkable: Boolean = false) =
            PhoneSurfaceRules.navRole(surface, cls, id, hint, parent, item, ops, editable = false, checkable = checkable)
        assertEquals("NavigationTab", role(hint = "Вкладка"))
        assertEquals("NavigationTab", role(parent = PhoneSurfaceRules.navContext("android.widget.TabWidget", "", true, ""), item = true))
        assertEquals("NavigationDestination", role(cls = "x.NavigationRailItemView", parent = "destinations"))
        assertEquals("Disclosure", role(ops = setOf("expand")))
        assertEquals("NotificationEntry", role(surface = "system", cls = "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow"))
        assertNull(role(surface = "system", cls = "android.widget.Button", parent = "notification"))
        assertEquals("ConversationEntry", role(parent = "collection", id = "any:id/conversation_row", item = true))
        assertNull(role(parent = "collection", id = "any:id/delete_all", item = true))
        assertNull(role(parent = "", id = "any:id/conversation_row"))
        assertEquals("LauncherEntry", role(surface = "launcher", parent = "drawer", cls = "x.BubbleTextView"))
        assertNull(role(surface = "launcher", parent = "desktop", cls = "x.BubbleTextView"))
        assertNull(role(hint = "tab", checkable = true))
    }

    @Test fun `a generic title is not evidence of the message recipient`() {
        assertEquals("ConversationTitle", PhoneSurfaceRules.recipientRole("foreign.app:id/chat_title", "TextView", false))
        assertNull(PhoneSurfaceRules.recipientRole("foreign.app:id/title", "TextView", false))
        assertNull(PhoneSurfaceRules.recipientRole("foreign.app:id/recipient_name", "Button", true))
    }

    @Test fun `legacy crop accepts only edge chrome and rejects central floating or full shade`() {
        assertEquals(PhoneBarEdge.TOP, systemBarEdge(1000, 2000, 0, 0, 1000, 72))
        assertEquals(PhoneBarEdge.BOTTOM, systemBarEdge(1000, 2000, 0, 1920, 1000, 2000))
        assertEquals(PhoneBarEdge.RIGHT, systemBarEdge(2000, 1000, 1880, 0, 2000, 1000))
        assertNull(systemBarEdge(1000, 2000, 0, 0, 1000, 2000))
        assertNull(systemBarEdge(1000, 2000, 100, 800, 900, 880))
        assertNull(systemBarEdge(1000, 2000, -20, 0, 1000, 70))
        val incomplete = PhoneScreen("s", 7, "p", "app", emptyList(), truncated = true)
        assertFalse(incomplete.completeForCapture())
        assertTrue(incomplete.copy(nodes = listOf(PhoneNode(0, "Text", "clipped", emptySet()))).completeForCapture())
    }

    @Test fun `expanding own controls cannot renumber target nodes but a foreground IME or other window can`() {
        data class Window(val id: Int, val layer: Int, val covers: Set<Int>)
        val app = Window(6, 2, setOf(0, 1, 2)); val overlay = Window(9, 5, setOf(0))
        val ime = Window(8, 4, setOf(2))
        fun visible(controls: Window, vararg extra: Window) = (0..2).filter { node ->
            (listOf(app, controls) + extra).none { w -> isExternalCover(w.id, w.layer, app.id, app.layer, controls.id) && node in w.covers }
        }
        assertEquals(listOf(0, 1, 2), visible(overlay))
        assertEquals(visible(overlay), visible(overlay.copy(covers = setOf(0, 1, 2))))
        assertEquals(listOf(0, 1), visible(overlay, ime))
        assertEquals(visible(overlay), visible(overlay, ime.copy(layer = 1)))
    }

    @Test fun `snapshot hash binds full draft recipient structure and service connection`() {
        fun stamp(vararg fields: String, seed: Byte = 1): String = PhoneStamp(byteArrayOf(seed)).apply { add(*fields) }.finish()
        val long = "a".repeat(200)
        assertEquals(stamp("mail", "To: Ann", long), stamp("mail", "To: Ann", long))
        assertNotEquals(stamp("mail", "To: Ann", long), stamp("mail", "To: Bob", long))
        assertNotEquals(stamp("mail", long + "x"), stamp("mail", long + "y"))
        assertNotEquals(stamp("a", "bc"), stamp("ab", "c"))
        assertNotEquals(stamp("same", seed = 1), stamp("same", seed = 2))
    }
}
