package com.llamaport.app.phone

import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Robolectric coverage for the service/capture layer.
 *
 * The dispatch paths beyond the first bounds lookup need a laid-out Compose overlay window, which
 * Robolectric cannot attach; those branches are reported as unreachable instead of being faked.
 * [PhoneCapture.legacyFence] is a pure geometry gate and is covered in full here.
 */
@RunWith(RobolectricTestRunner::class)
class PhoneServiceRobolectricTest {

    private lateinit var service: PhoneAccessibilityService
    private lateinit var reader: PhoneWindowReader

    @Before
    fun setUp() {
        service = Robolectric.buildService(PhoneAccessibilityService::class.java).get()
        reader = PhoneWindowReader(service)
        val display = display()
        shadowOf(display).setWidth(DISPLAY_WIDTH)
        shadowOf(display).setHeight(DISPLAY_HEIGHT)
        shadowOf(display).setRealWidth(DISPLAY_WIDTH)
        shadowOf(display).setRealHeight(DISPLAY_HEIGHT)
    }

    private fun display(): Display =
        service.getSystemService(DisplayManager::class.java)!!.getDisplay(Display.DEFAULT_DISPLAY)!!

    private fun realSize(): Point = Point().also { display().getRealSize(it) }

    // ---------- service early returns ----------

    @Test
    fun `node action is refused without a dispatch when the panel is absent`() {
        val action = PhoneAction(name = "node_action", node = 0, operation = "click", stamp = "stamp")
        val result = service.act(action, PhoneScreen("stamp", 1, "com.example.app", "app", emptyList()))
        assertFalse(result.ok)
        assertFalse(result.dispatched)
        assertTrue(result.message.isNotBlank())
    }

    @Test
    fun `open app is refused without a dispatch when the panel is absent`() {
        val action = PhoneAction(name = "open_app", target = "com.example.app")
        val result = service.act(action, PhoneScreen("stamp", 1, "com.example.app", "app", emptyList()))
        assertFalse(result.ok)
        assertFalse(result.dispatched)
    }

    @Test
    fun `observe reports unavailable while the panel is not shown`() {
        val s = service.observe()
        assertEquals("unavailable", s.surface)
        assertTrue(s.blocked)
        assertTrue(s.sensitive)
        assertTrue(s.nodes.isEmpty())
    }

    @Test
    fun `controls are not ready and cannot be shown before the service connects`() {
        assertFalse(service.controlsReady())
        assertFalse(service.showControls())
    }

    @Test
    fun `hiding and retiring controls before connect is safe`() {
        service.hideControls()
        service.retireControls()
        assertFalse(service.controlsReady())
    }

    @Test
    fun `capture returns null while the panel is absent`() {
        val expected = PhoneScreen("stamp", 1, "com.example.app", "app", emptyList())
        val image = runBlocking { service.capture(expected) { true } }
        assertNull(image)
    }

    @Test
    fun `accessibility events are ignored before connect`() {
        service.onAccessibilityEvent(null)
        service.onAccessibilityEvent(android.view.accessibility.AccessibilityEvent.obtain())
        assertFalse(service.controlsReady())
    }

    @Test
    fun `service callbacks are safe while detached`() {
        service.onInterrupt()
        service.onUnbind(null)
        service.onDestroy()
        assertFalse(service.controlsReady())
    }

    // ---------- PhoneCapture.legacyFence ----------

    private fun newWindow(
        id: Int,
        type: Int,
        layer: Int,
        rect: Rect,
        active: Boolean = false,
        focused: Boolean = false,
    ): AccessibilityWindowInfo {
        val w = AccessibilityWindowInfo.obtain()
        shadowOf(w).apply {
            setId(id)
            setType(type)
            setLayer(layer)
            setBoundsInScreen(Rect(rect))
            setActive(active)
            setFocused(focused)
        }
        return w
    }

    private fun attachRoot(w: AccessibilityWindowInfo, pkg: String) {
        val n = AccessibilityNodeInfo.obtain()
        n.packageName = pkg
        n.className = "android.widget.FrameLayout"
        n.isVisibleToUser = true
        shadowOf(n).setAccessibilityWindowInfo(w)
        shadowOf(w).setRoot(n)
    }

    private fun install(vararg windows: AccessibilityWindowInfo) {
        shadowOf(service).setWindows(listOf(*windows))
    }

    private fun appWindow(id: Int = 1, rect: Rect = Rect(0, 0, DISPLAY_WIDTH, DISPLAY_HEIGHT)): AccessibilityWindowInfo {
        val w = newWindow(id, AccessibilityWindowInfo.TYPE_APPLICATION, 0, rect, active = true)
        attachRoot(w, "com.example.app")
        return w
    }

    private fun ownOverlay(rect: Rect = Rect(0, 0, DISPLAY_WIDTH, 200)): AccessibilityWindowInfo {
        val w = newWindow(90, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, 5, rect)
        attachRoot(w, "com.llamaport.app")
        return w
    }

    private fun target(windowId: Int = 1) = PhoneScreen("stamp", windowId, "com.example.app", "app", emptyList())

    private fun fence(): LegacyFence? = PhoneCapture(service, reader).legacyFence(target(), Rect(0, 0, DISPLAY_WIDTH, 200))

    private fun safeRect(): Rect {
        val margin = ceil(12 * service.resources.displayMetrics.density).toInt()
        return Rect(
            maxOf(margin, (DISPLAY_WIDTH * .04).roundToInt()),
            maxOf(margin, (DISPLAY_HEIGHT * .10).roundToInt()),
            DISPLAY_WIDTH - maxOf(margin, (DISPLAY_WIDTH * .04).roundToInt()),
            DISPLAY_HEIGHT - maxOf(margin, (DISPLAY_HEIGHT * .10).roundToInt()),
        )
    }

    @Test
    fun `legacy fence is refused for any screen that is not a plain app window`() {
        install(appWindow(), ownOverlay())
        val capture = PhoneCapture(service, reader)
        val bounds = Rect(0, 0, DISPLAY_WIDTH, 200)
        assertNull(capture.legacyFence(target().copy(surface = "own"), bounds))
        assertNull(capture.legacyFence(target().copy(blocked = true), bounds))
        assertNull(capture.legacyFence(target().copy(sensitive = true), bounds))
        assertNull(capture.legacyFence(target().copy(truncated = true), bounds))
    }

    @Test
    fun `legacy fence crops a full screen app under our overlay`() {
        val size = realSize()
        assertEquals(DISPLAY_WIDTH, size.x)
        assertEquals(DISPLAY_HEIGHT, size.y)
        install(appWindow(), ownOverlay())

        val fence = fence()
        assertNotNull(fence)
        assertEquals(DISPLAY_WIDTH, fence!!.width)
        assertEquals(DISPLAY_HEIGHT, fence.height)
        assertEquals(1, fence.windowId)
        assertEquals(safeRect(), fence.crop)
        // The mask is the union of the overlay and the control strip, grown by the margin.
        assertTrue(fence.mask.contains(Rect(0, 0, DISPLAY_WIDTH, 200)))
    }

    @Test
    fun `legacy fence trims a system bar edge`() {
        val barHeight = (DISPLAY_HEIGHT * .10).toInt()
        val bar = newWindow(40, AccessibilityWindowInfo.TYPE_SYSTEM, 5, Rect(0, 0, DISPLAY_WIDTH, barHeight))
        install(appWindow(), ownOverlay(), bar)

        val fence = fence()
        assertNotNull(fence)
        val margin = ceil(12 * service.resources.displayMetrics.density).toInt()
        assertEquals(barHeight + margin, fence!!.crop.top)
    }

    @Test
    fun `legacy fence refuses a foreign window above the app`() {
        val ime = newWindow(41, AccessibilityWindowInfo.TYPE_INPUT_METHOD, 5, Rect(0, 0, DISPLAY_WIDTH, 400))
        install(appWindow(), ownOverlay(), ime)
        assertNull(fence())

        val foreign = newWindow(42, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, 6, Rect(0, 0, DISPLAY_WIDTH, 200))
        attachRoot(foreign, "com.other.app")
        install(appWindow(), ownOverlay(), foreign)
        assertNull(fence())
    }

    @Test
    fun `legacy fence needs our overlay`() {
        install(appWindow())
        assertNull(fence())
    }

    @Test
    fun `legacy fence refuses a small or mismatched app window`() {
        install(appWindow(id = 1, rect = Rect(0, 0, 400, 400)), ownOverlay())
        assertNull(fence())
        // target() binds the window id, so a different id is refused even at the full size.
        install(appWindow(id = 2), ownOverlay())
        assertNull(PhoneCapture(service, reader).legacyFence(target(), Rect(0, 0, DISPLAY_WIDTH, 200)))
    }

    @Test
    fun `legacy fence trims every display edge and refuses an interior system window`() {
        val margin = ceil(12 * service.resources.displayMetrics.density).toInt()

        val bottom = newWindow(43, AccessibilityWindowInfo.TYPE_SYSTEM, 5, Rect(0, DISPLAY_HEIGHT - 200, DISPLAY_WIDTH, DISPLAY_HEIGHT))
        install(appWindow(), ownOverlay(), bottom)
        assertEquals(DISPLAY_HEIGHT - 200 - margin, fence()!!.crop.bottom)

        val left = newWindow(44, AccessibilityWindowInfo.TYPE_SYSTEM, 5, Rect(0, 0, 100, DISPLAY_HEIGHT))
        install(appWindow(), ownOverlay(), left)
        assertEquals(100 + margin, fence()!!.crop.left)

        val right = newWindow(45, AccessibilityWindowInfo.TYPE_SYSTEM, 5, Rect(DISPLAY_WIDTH - 100, 0, DISPLAY_WIDTH, DISPLAY_HEIGHT))
        install(appWindow(), ownOverlay(), right)
        assertEquals(DISPLAY_WIDTH - 100 - margin, fence()!!.crop.right)

        // A system window that is not flush with a display edge is not a bar: fail closed.
        val interior = newWindow(46, AccessibilityWindowInfo.TYPE_SYSTEM, 5, Rect(300, 300, 700, 900))
        install(appWindow(), ownOverlay(), interior)
        assertNull(fence())
    }

    private companion object {
        const val DISPLAY_WIDTH = 1000
        const val DISPLAY_HEIGHT = 2000
    }
}
