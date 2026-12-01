package com.llamaport.app.phone

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.graphics.Rect
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Robolectric coverage for [PhoneWindowReader]: every early return here is a security boundary. */
@RunWith(RobolectricTestRunner::class)
class PhoneReaderRobolectricTest {

    private lateinit var service: AccessibilityService
    private lateinit var reader: PhoneWindowReader
    private var trust: PhoneTrust = PhoneTrust.READ_ONLY

    private val screen: Rect
        get() = Rect(0, 0, service.resources.displayMetrics.widthPixels, service.resources.displayMetrics.heightPixels)

    @Before
    fun setUp() {
        service = Robolectric.buildService(PhoneAccessibilityService::class.java).get()
        reader = PhoneWindowReader(service) { trust }
    }

    // ---------- builders ----------

    private fun newWindow(
        id: Int,
        type: Int,
        layer: Int,
        rect: Rect,
        title: String? = null,
        active: Boolean = false,
        focused: Boolean = false,
        pip: Boolean = false,
    ): AccessibilityWindowInfo {
        val w = AccessibilityWindowInfo.obtain()
        shadowOf(w).apply {
            setId(id)
            setType(type)
            setLayer(layer)
            setBoundsInScreen(Rect(rect))
            setActive(active)
            setFocused(focused)
            setPictureInPicture(pip)
            if (title != null) setTitle(title)
        }
        return w
    }

    private fun node(
        w: AccessibilityWindowInfo,
        pkg: String? = "com.example.app",
        clazz: String = "android.widget.TextView",
        text: String? = null,
        description: String? = null,
        hint: String? = null,
        viewId: String? = null,
        bounds: Rect = Rect(0, 0, 200, 40),
        visible: Boolean = true,
        enabled: Boolean = true,
        click: Boolean = false,
        scrollForward: Boolean = false,
        scrollBackward: Boolean = false,
        editable: Boolean = false,
        checkable: Boolean = false,
        checked: Boolean = false,
        password: Boolean = false,
        inputType: Int = 0,
        heading: Boolean = false,
        showingHint: Boolean = false,
        dataSensitive: Boolean = false,
        range: Boolean = false,
    ): AccessibilityNodeInfo {
        val n = AccessibilityNodeInfo.obtain()
        if (pkg != null) n.packageName = pkg
        n.className = clazz
        if (text != null) n.text = text
        if (description != null) n.contentDescription = description
        if (hint != null) n.hintText = hint
        if (viewId != null) n.viewIdResourceName = viewId
        n.setBoundsInScreen(Rect(bounds))
        n.isVisibleToUser = visible
        n.isEnabled = enabled
        n.isEditable = editable
        n.isCheckable = checkable
        n.isChecked = checked
        n.isPassword = password
        n.isHeading = heading
        n.isShowingHintText = showingHint
        n.isAccessibilityDataSensitive = dataSensitive
        if (inputType != 0) n.inputType = inputType
        if (click) n.addAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (scrollForward) n.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        if (scrollBackward) n.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        if (range) {
            n.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, 0f, 100f, 50f,
            )
            n.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        }
        shadowOf(n).setAccessibilityWindowInfo(w)
        return n
    }

    private fun attachRoot(w: AccessibilityWindowInfo, root: AccessibilityNodeInfo) = shadowOf(w).setRoot(root)

    private fun overlayWindow(
        id: Int = 90,
        layer: Int = 100,
        rect: Rect = Rect(0, 0, screen.width(), 100),
        rootPkg: String? = "com.llamaport.app",
    ): AccessibilityWindowInfo {
        val w = newWindow(id, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, layer, rect)
        if (rootPkg != null) attachRoot(w, node(w, pkg = rootPkg, clazz = "android.widget.FrameLayout", bounds = rect))
        return w
    }

    private fun appWindow(
        id: Int = 1,
        layer: Int = 0,
        rect: Rect = screen,
        pkg: String = "com.example.app",
        active: Boolean = true,
        focused: Boolean = false,
        type: Int = AccessibilityWindowInfo.TYPE_APPLICATION,
        title: String? = null,
        pip: Boolean = false,
        content: (AccessibilityWindowInfo, AccessibilityNodeInfo) -> Unit = { _, _ -> },
    ): AccessibilityWindowInfo {
        val w = newWindow(id, type, layer, rect, title = title, active = active, focused = focused, pip = pip)
        val root = node(w, pkg = pkg, clazz = "android.widget.FrameLayout", bounds = rect)
        content(w, root)
        attachRoot(w, root)
        return w
    }

    private fun install(vararg windows: AccessibilityWindowInfo) {
        shadowOf(service).setWindows(listOf(*windows))
    }

    private fun snap(bounds: Rect = screen, wantedId: Int = -1): PhoneScreen =
        reader.snapshot(bounds, wantedId) { s, _ -> s }

    private fun PhoneScreen.byLabel(label: String) = nodes.firstOrNull { it.label == label }

    private fun assertProtected(s: PhoneScreen) {
        assertEquals("protected", s.surface)
        assertTrue("blocked", s.blocked)
        assertTrue("sensitive", s.sensitive)
        assertTrue("no nodes published", s.nodes.isEmpty())
    }

    private fun installPackage(pkg: String, signature: Signature, system: Boolean) {
        val info = PackageInfo()
        info.packageName = pkg
        @Suppress("DEPRECATION")
        info.signatures = arrayOf(signature)
        info.applicationInfo = ApplicationInfo().apply {
            packageName = pkg
            flags = if (system) ApplicationInfo.FLAG_SYSTEM else 0
        }
        shadowOf(service.packageManager).addPackage(info)
    }

    /** One app window with a single labelled child; used for stamp-stability checks. */
    private fun simpleScene(label: String, editable: Boolean = false): Array<AccessibilityWindowInfo> {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(
                node(
                    w, text = label, editable = editable, viewId = "com.example.app:id/field",
                    bounds = Rect(0, 100, 300, 140),
                ),
            )
        })
        return arrayOf(overlayWindow(), app)
    }

    // ---------- unavailable ----------

    @Test
    fun `unavailable screen carries the fail-closed shape`() {
        val s = reader.unavailable()
        assertEquals("", s.stamp)
        assertEquals(-1, s.windowId)
        assertEquals("", s.packageName)
        assertEquals("unavailable", s.surface)
        assertTrue(s.blocked)
        assertTrue(s.sensitive)
        assertTrue(s.nodes.isEmpty())
    }

    @Test
    fun `no windows at all is unavailable`() {
        install()
        assertTrue(snap().blocked)
        assertEquals("unavailable", snap().surface)
    }

    @Test
    fun `overlay without a root cannot be matched and the read is unavailable`() {
        install(overlayWindow(rootPkg = null), appWindow())
        assertEquals("unavailable", snap().surface)
    }

    // ---------- normal third-party window ----------

    @Test
    fun `normal third party app window is read with its nodes`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(
                node(w, text = "Settings", viewId = "com.example.app:id/title", bounds = Rect(0, 100, 300, 140), click = true),
            )
        })
        install(overlayWindow(), app)

        val s = snap()
        assertEquals("app", s.surface)
        assertEquals("com.example.app", s.packageName)
        assertEquals(1, s.windowId)
        assertFalse(s.blocked)
        assertFalse(s.sensitive)
        assertEquals(1, s.nodes.size)
        val row = s.nodes.single()
        assertEquals("Settings", row.label)
        assertEquals(setOf("click"), row.actions)
        assertEquals("TextView", row.role)
    }

    @Test
    fun `own LlamaPort window is surface own and sensitive`() {
        val app = appWindow(pkg = "com.llamaport.app")
        install(overlayWindow(), app)
        val s = snap()
        assertEquals("own", s.surface)
        assertEquals("com.llamaport.app", s.packageName)
        assertTrue(s.sensitive)
        assertFalse(s.blocked)
        assertTrue(s.nodes.isEmpty())
    }

    @Test
    fun `launcher package gets the launcher surface`() {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val info = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.example.launcher"
                name = "com.example.launcher.HomeActivity"
                applicationInfo = ApplicationInfo().apply { packageName = "com.example.launcher" }
            }
        }
        shadowOf(service.packageManager).addResolveInfoForIntent(home, info)
        reader = PhoneWindowReader(service) { trust }
        install(overlayWindow(), appWindow(pkg = "com.example.launcher"))
        assertEquals("launcher", snap().surface)
    }

    // ---------- trusted overlay / controls ----------

    @Test
    fun `controls are exposed when the trusted overlay is topmost`() {
        install(overlayWindow(), appWindow())
        assertTrue(reader.controlsExposed(screen))
    }

    @Test
    fun `a foreign window above the trusted overlay hides controls and blocks the read`() {
        val above = newWindow(70, AccessibilityWindowInfo.TYPE_APPLICATION, 200, screen)
        attachRoot(above, node(above, pkg = "com.other.app", clazz = "android.widget.FrameLayout", bounds = screen))
        install(overlayWindow(), appWindow(), above)
        assertFalse(reader.controlsExposed(screen))
        assertEquals("unavailable", snap().surface)
    }

    @Test
    fun `controls are not exposed without the trusted overlay`() {
        install(appWindow())
        assertFalse(reader.controlsExposed(screen))
    }

    // ---------- protected packages / trust ----------

    @Test
    fun `protected package is blocked in read only mode`() {
        install(overlayWindow(), appWindow(pkg = "com.example.bank.app"))
        assertProtected(snap())
    }

    @Test
    fun `autonomous trust relaxes the package name rule`() {
        trust = PhoneTrust.AUTONOMOUS
        install(overlayWindow(), appWindow(pkg = "com.example.bank.app"))
        val s = snap()
        assertEquals("app", s.surface)
        assertFalse(s.blocked)
        assertFalse(s.sensitive)
    }

    @Test
    fun `autonomous trust still refuses a window title naming a secret`() {
        trust = PhoneTrust.AUTONOMOUS
        install(overlayWindow(), appWindow(title = "Enter password"))
        assertProtected(snap())
    }

    @Test
    fun `a system window without a verified platform owner is protected`() {
        val vendor = appWindow(pkg = "com.vendor.panel", type = AccessibilityWindowInfo.TYPE_SYSTEM, title = "com.vendor.panel")
        install(overlayWindow(), vendor)
        assertProtected(snap())
    }

    // ---------- target selection ----------

    @Test
    fun `active window wins over a focused one`() {
        val active = appWindow(id = 3, layer = 0, rect = Rect(0, 0, 160, 160), pkg = "com.active.app")
        val focused = appWindow(id = 4, layer = 10, rect = Rect(200, 200, 320, 470), pkg = "com.focused.app", active = false, focused = true)
        install(overlayWindow(), active, focused)
        val s = snap()
        assertEquals(3, s.windowId)
        assertEquals("com.active.app", s.packageName)
    }

    @Test
    fun `focused window is used when nothing is active`() {
        val focused = appWindow(id = 5, pkg = "com.focused.app", active = false, focused = true)
        install(overlayWindow(), focused)
        assertEquals(5, snap().windowId)
    }

    @Test
    fun `two active windows fall back to the focused one`() {
        val a = appWindow(id = 6, layer = 0, rect = Rect(0, 0, 160, 160), pkg = "com.a.app")
        val b = appWindow(id = 7, layer = 10, rect = Rect(200, 200, 320, 470), pkg = "com.b.app", focused = true)
        install(overlayWindow(), a, b)
        val s = snap()
        assertEquals(7, s.windowId)
        assertEquals("com.b.app", s.packageName)
    }

    @Test
    fun `picture in picture target is unavailable`() {
        install(overlayWindow(), appWindow(pip = true))
        assertEquals("unavailable", snap().surface)
    }

    // ---------- covers: IME and chrome ----------

    @Test
    fun `input method cover clips only the area it covers`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "Scrolling list", scrollForward = true, bounds = Rect(0, 150, 300, 250)))
            shadowOf(root).addChild(node(w, text = "Keyboard", bounds = Rect(0, 0, 300, 100)))
        })
        val ime = newWindow(60, AccessibilityWindowInfo.TYPE_INPUT_METHOD, 5, Rect(0, 0, 320, 200))
        install(overlayWindow(), app, ime)

        val s = snap()
        assertEquals("app", s.surface)
        assertEquals(1, s.nodes.size)
        val clipped = s.nodes.single()
        assertEquals("", clipped.label)
        assertEquals(setOf("scroll_forward"), clipped.actions)
        assertFalse(clipped.navigation)
    }

    @Test
    fun `horizontal chrome strip hides fully covered nodes but keeps the rest`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "Hidden", bounds = Rect(0, 0, 300, 30)))
            shadowOf(root).addChild(node(w, text = "Visible", bounds = Rect(0, 100, 300, 140)))
            shadowOf(root).addChild(node(w, text = "Partial", bounds = Rect(0, 30, 300, 90)))
        })
        val stripRect = Rect(0, 0, screen.width(), screen.height() / 10)
        val strip = newWindow(50, AccessibilityWindowInfo.TYPE_SYSTEM, 5, stripRect)
        attachRoot(strip, node(strip, pkg = "com.vendor.gesture", clazz = "android.widget.FrameLayout", bounds = stripRect))
        install(overlayWindow(), app, strip)

        val s = snap()
        assertEquals("app", s.surface)
        assertEquals(setOf("Visible", "Partial"), s.nodes.map { it.label }.toSet())
    }

    @Test
    fun `vertical chrome strip is treated as chrome too`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "Hidden", bounds = Rect(0, 100, 20, 200)))
            shadowOf(root).addChild(node(w, text = "Visible", bounds = Rect(60, 100, 300, 140)))
        })
        val strip = newWindow(51, AccessibilityWindowInfo.TYPE_SYSTEM, 5, Rect(0, 0, screen.width() / 10, screen.height()))
        install(overlayWindow(), app, strip)

        val s = snap()
        assertEquals(listOf("Visible"), s.nodes.map { it.label })
    }

    @Test
    fun `notification shade is targeted instead of the app below it`() {
        val app = appWindow()
        val shade = newWindow(55, AccessibilityWindowInfo.TYPE_SYSTEM, 5, screen, title = "NotificationShade")
        val shadeRoot = node(shade, pkg = "com.android.systemui", clazz = "android.widget.FrameLayout", bounds = screen)
        shadowOf(shadeRoot).addChild(node(shade, pkg = "com.android.systemui", text = "Wi-Fi", bounds = Rect(0, 100, 300, 140), click = true))
        attachRoot(shade, shadeRoot)
        install(overlayWindow(), app, shade)

        val s = snap()
        assertEquals(55, s.windowId)
        assertEquals("com.android.systemui", s.packageName)
        assertEquals("system", s.surface)
        assertEquals(listOf("Wi-Fi"), s.nodes.map { it.label })
    }

    @Test
    fun `unknown system cover is refused`() {
        val charm = newWindow(56, AccessibilityWindowInfo.TYPE_SYSTEM, 5, screen, title = "")
        attachRoot(charm, node(charm, pkg = "com.vendor.charm", clazz = "android.widget.FrameLayout", bounds = screen))
        install(overlayWindow(), appWindow(), charm)
        assertEquals("unavailable", snap().surface)
    }

    // ---------- captureTargetExposed ----------

    @Test
    fun `capture target is exposed only for the matching uncovered window`() {
        val app = appWindow(id = 8)
        install(overlayWindow(), app)
        assertTrue(reader.captureTargetExposed(8, screen))
        assertFalse(reader.captureTargetExposed(99, screen))
    }

    @Test
    fun `capture target ignores input method and chrome covers`() {
        val app = appWindow(id = 9)
        val ime = newWindow(61, AccessibilityWindowInfo.TYPE_INPUT_METHOD, 5, Rect(0, 0, 320, 200))
        val strip = newWindow(62, AccessibilityWindowInfo.TYPE_SYSTEM, 6, Rect(0, 0, screen.width(), screen.height() / 10))
        install(overlayWindow(), app, ime, strip)
        assertTrue(reader.captureTargetExposed(9, screen))
    }

    @Test
    fun `capture target is not exposed under a foreign app window`() {
        val app = appWindow(id = 10)
        val cover = newWindow(63, AccessibilityWindowInfo.TYPE_APPLICATION, 5, screen)
        install(overlayWindow(), app, cover)
        assertFalse(reader.captureTargetExposed(10, screen))
    }

    // ---------- platformWindowOwner ----------

    @Test
    fun `platform owner accepts android and systemui and rejects blanks`() {
        assertTrue(reader.platformWindowOwner("android"))
        assertTrue(reader.platformWindowOwner("com.android.systemui"))
        assertFalse(reader.platformWindowOwner(""))
        assertFalse(reader.platformWindowOwner("   "))
        assertFalse(reader.platformWindowOwner("com.example.app"))
    }

    @Test
    fun `platform owner verifies a system signed package`() {
        val sig = Signature(byteArrayOf(1, 2, 3, 4))
        installPackage("android", sig, system = true)
        installPackage("com.vendor.panel", sig, system = true)
        assertTrue(reader.platformWindowOwner("com.vendor.panel"))
        // Cached on the second call as well.
        assertTrue(reader.platformWindowOwner("com.vendor.panel"))
    }

    @Test
    fun `platform owner rejects a system package with a different signature`() {
        installPackage("android", Signature(byteArrayOf(1, 2, 3, 4)), system = true)
        installPackage("com.vendor.other", Signature(byteArrayOf(9, 9, 9, 9)), system = true)
        assertFalse(reader.platformWindowOwner("com.vendor.other"))
    }

    @Test
    fun `platform owner rejects a matching signature without the system flag`() {
        val sig = Signature(byteArrayOf(1, 2, 3, 4))
        installPackage("android", sig, system = true)
        installPackage("com.example.app", sig, system = false)
        assertFalse(reader.platformWindowOwner("com.example.app"))
    }

    // ---------- node labels / roles ----------

    @Test
    fun `label is backfilled from a clickable container's static children`() {
        val app = appWindow(content = { w, root ->
            val row = node(w, clazz = "android.widget.LinearLayout", viewId = "com.example.app:id/row", bounds = Rect(0, 100, 300, 150), click = true)
            shadowOf(row).addChild(node(w, text = "Wi-Fi", bounds = Rect(0, 100, 200, 150)))
            shadowOf(root).addChild(row)
        })
        install(overlayWindow(), app)

        val s = snap()
        val entry = s.byLabel("Wi-Fi")
        assertNotNull(entry)
        assertEquals("LinearLayout", entry!!.role)
        assertEquals(setOf("click"), entry.actions)
    }

    @Test
    fun `recipient resource gets the recipient role`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "Alice", viewId = "com.example.app:id/conversation_title", bounds = Rect(0, 100, 300, 140)))
        })
        install(overlayWindow(), app)
        val entry = snap().nodes.single()
        assertEquals("ConversationTitle", entry.role)
        assertEquals("Alice", entry.label)
    }

    @Test
    fun `set text and set progress actions are gated by node kind`() {
        val app = appWindow(content = { w, root ->
            val editor = node(w, text = "draft", editable = true, viewId = "com.example.app:id/input", bounds = Rect(0, 100, 300, 140))
            editor.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
            shadowOf(root).addChild(editor)
            val plain = node(w, text = "plain", bounds = Rect(0, 160, 300, 200))
            plain.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
            shadowOf(root).addChild(plain)
            shadowOf(root).addChild(node(w, text = "volume", bounds = Rect(0, 220, 300, 260), range = true))
        })
        install(overlayWindow(), app)

        val s = snap()
        assertTrue(s.byLabel("draft")!!.actions.contains("set_text"))
        assertFalse(s.byLabel("plain")!!.actions.contains("set_text"))
        assertTrue(s.byLabel("volume")!!.actions.contains("set_progress"))
    }

    // ---------- censoring / sensitive boundaries ----------

    @Test
    fun `a secret label censors only that node`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "Enter password", bounds = Rect(0, 100, 300, 140), click = true))
            shadowOf(root).addChild(node(w, text = "Settings", bounds = Rect(0, 160, 300, 200), click = true))
        })
        install(overlayWindow(), app)

        val s = snap()
        assertFalse(s.blocked)
        assertFalse(s.sensitive)
        assertEquals(listOf("Settings"), s.nodes.map { it.label })
    }

    @Test
    fun `actions of a child under a secret parent are stripped`() {
        val app = appWindow(content = { w, root ->
            val confirm = node(w, text = "Confirm payment", clazz = "android.widget.LinearLayout", bounds = Rect(0, 100, 300, 150))
            shadowOf(confirm).addChild(node(w, text = "Pay", bounds = Rect(0, 100, 300, 150), click = true))
            shadowOf(root).addChild(confirm)
        })
        install(overlayWindow(), app)

        val s = snap()
        val pay = s.byLabel("Pay")
        assertNotNull(pay)
        assertTrue(pay!!.actions.isEmpty())
        assertFalse(pay.navigation)
    }

    @Test
    fun `invisible nodes are not published`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "Hidden", bounds = Rect(0, 100, 300, 140), visible = false))
        })
        install(overlayWindow(), app)
        assertTrue(snap().nodes.isEmpty())
    }

    @Test
    fun `a node from another package closes the whole window`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, pkg = "com.other.app", text = "Foreign", bounds = Rect(0, 100, 300, 140)))
        })
        install(overlayWindow(), app)
        assertProtected(snap())
    }

    @Test
    fun `a password node closes the whole window`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "pin", bounds = Rect(0, 100, 300, 140), password = true))
        })
        install(overlayWindow(), app)
        assertProtected(snap())
    }

    @Test
    fun `a password input variation closes the whole window`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(
                node(
                    w, text = "pin", bounds = Rect(0, 100, 300, 140),
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                ),
            )
        })
        install(overlayWindow(), app)
        assertProtected(snap())
    }

    @Test
    fun `a data sensitive node closes the whole window`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "secret", bounds = Rect(0, 100, 300, 140), dataSensitive = true))
        })
        install(overlayWindow(), app)
        assertProtected(snap())
    }

    @Test
    fun `a forbidden heading on a system window protects it`() {
        val app = appWindow(pkg = "com.android.settings", content = { w, root ->
            shadowOf(root).addChild(node(w, text = "Grant permission", bounds = Rect(0, 100, 300, 140), heading = true))
        })
        install(overlayWindow(), app)
        assertProtected(snap())
    }

    @Test
    fun `an oversized text truncates the tree without publishing nodes`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "y".repeat(9000), bounds = Rect(0, 100, 300, 140)))
        })
        install(overlayWindow(), app)
        val s = snap()
        assertTrue(s.truncated)
        assertTrue(s.nodes.isEmpty())
        assertFalse(s.blocked)
    }

    @Test
    fun `an oversized label marks the screen truncated but keeps nodes`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "x".repeat(400), bounds = Rect(0, 100, 300, 140), click = true))
        })
        install(overlayWindow(), app)
        val s = snap()
        assertTrue(s.truncated)
        assertEquals(1, s.nodes.size)
        assertEquals(320, s.nodes.single().label.length)
    }

    // ---------- candidate node ----------

    @Test
    fun `candidate node is returned only for the wanted id`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(node(w, text = "Settings", bounds = Rect(0, 100, 300, 140), click = true))
        })
        install(overlayWindow(), app)
        assertTrue(reader.snapshot(screen, 0) { _, node -> node != null })
        assertFalse(reader.snapshot(screen, 7) { _, node -> node != null })
        assertNull(reader.snapshot(screen, -1) { _, node -> node })
    }

    // ---------- extra fail-closed gates ----------

    @Test
    fun `a system gate resource id closes the whole window`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(
                node(w, text = "123456", viewId = "android:id/notification_otp", bounds = Rect(0, 100, 300, 140)),
            )
        })
        install(overlayWindow(), app)
        assertProtected(snap())
    }

    @Test
    fun `a system gate class name closes the whole window`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(
                node(w, clazz = "android.credentials.CredentialPicker", text = "Pick", bounds = Rect(0, 100, 300, 140)),
            )
        })
        install(overlayWindow(), app)
        assertProtected(snap())
    }

    @Test
    fun `a secret in the state description censors only that node`() {
        val app = appWindow(content = { w, root ->
            val locked = node(w, text = "Unlock", bounds = Rect(0, 100, 300, 140), click = true)
            locked.stateDescription = "Biometric required"
            shadowOf(root).addChild(locked)
            shadowOf(root).addChild(node(w, text = "Other", bounds = Rect(0, 160, 300, 200)))
        })
        install(overlayWindow(), app)
        val s = snap()
        assertFalse(s.sensitive)
        assertEquals(listOf("Other"), s.nodes.map { it.label })
    }

    @Test
    fun `a numeric password variation closes the whole window`() {
        val app = appWindow(content = { w, root ->
            shadowOf(root).addChild(
                node(
                    w, text = "1234", bounds = Rect(0, 100, 300, 140),
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                ),
            )
        })
        install(overlayWindow(), app)
        assertProtected(snap())
    }

    @Test
    fun `a forbidden page title resource protects a system window`() {
        val app = appWindow(pkg = "com.android.settings", content = { w, root ->
            shadowOf(root).addChild(
                node(
                    w, text = "Allow access", viewId = "com.android.settings:id/action_bar_title",
                    bounds = Rect(0, 100, 300, 140),
                ),
            )
        })
        install(overlayWindow(), app)
        assertProtected(snap())
    }

    @Test
    fun `a clickable row in a collection becomes a navigation entry`() {
        val app = appWindow(content = { w, root ->
            val list = node(w, clazz = "android.widget.ListView", viewId = "com.example.app:id/list", bounds = Rect(0, 100, 300, 400))
            list.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(3, 1, false)
            shadowOf(list).addChild(
                node(w, clazz = "android.widget.LinearLayout", text = "Wi-Fi", viewId = "com.example.app:id/row", bounds = Rect(0, 100, 300, 150), click = true),
            )
            shadowOf(root).addChild(list)
        })
        install(overlayWindow(), app)
        val row = snap().byLabel("Wi-Fi")
        assertNotNull(row)
        assertEquals("ListEntry", row!!.role)
        assertTrue(row.navigation)
    }

    @Test
    fun `a base window that is not an app or system window is unavailable`() {
        val magnifier = newWindow(80, AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY, 0, screen, active = true)
        attachRoot(magnifier, node(magnifier, clazz = "android.widget.FrameLayout", bounds = screen))
        install(overlayWindow(), magnifier)
        assertEquals("unavailable", snap().surface)
    }

    @Test
    fun `a system cover without a root is refused`() {
        val cover = newWindow(81, AccessibilityWindowInfo.TYPE_SYSTEM, 5, screen)
        install(overlayWindow(), appWindow(), cover)
        assertEquals("unavailable", snap().surface)
    }

    // ---------- root identity ----------

    @Test
    fun `a root whose window id does not match the window is unavailable`() {
        val app = newWindow(1, AccessibilityWindowInfo.TYPE_APPLICATION, 0, screen, active = true)
        val other = newWindow(2, AccessibilityWindowInfo.TYPE_APPLICATION, 0, screen)
        attachRoot(app, node(other, clazz = "android.widget.FrameLayout", bounds = screen))
        install(overlayWindow(), app)
        assertEquals("unavailable", snap().surface)
    }

    @Test
    fun `a root without a package name is unavailable`() {
        val app = newWindow(1, AccessibilityWindowInfo.TYPE_APPLICATION, 0, screen, active = true)
        attachRoot(app, node(app, pkg = null, clazz = "android.widget.FrameLayout", bounds = screen))
        install(overlayWindow(), app)
        assertEquals("unavailable", snap().surface)
    }

    // ---------- digest stability ----------

    @Test
    fun `two identical trees give the same stamp and a changed label does not`() {
        install(*simpleScene("Settings"))
        val first = snap().stamp
        install(*simpleScene("Settings"))
        assertEquals(first, snap().stamp)

        install(*simpleScene("Settings!"))
        assertNotEquals(first, snap().stamp)
    }

    @Test
    fun `digest ignores ticking digits outside editors`() {
        install(*simpleScene("Call 1234"))
        val first = snap().stamp
        install(*simpleScene("Call 5678"))
        assertEquals(first, snap().stamp)
    }

    @Test
    fun `digest keeps the exact draft of an editor`() {
        install(*simpleScene("1234", editable = true))
        val first = snap().stamp
        install(*simpleScene("5678", editable = true))
        assertNotEquals(first, snap().stamp)
    }

    @Test
    fun `different reader instances stamp the same screen differently`() {
        install(*simpleScene("Settings"))
        val first = snap().stamp
        val other = PhoneWindowReader(service) { trust }
        install(*simpleScene("Settings"))
        val second = other.snapshot(screen) { s, _ -> s }.stamp
        assertNotEquals(first, second)
    }
}
