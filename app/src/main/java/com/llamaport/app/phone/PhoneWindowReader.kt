@file:Suppress("DEPRECATION")

package com.llamaport.app.phone

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.security.SecureRandom

internal typealias ANode = AccessibilityNodeInfo
internal typealias AWindow = AccessibilityWindowInfo

internal val phoneNodeActions = mapOf(
    "click" to ANode.ACTION_CLICK, "long_click" to ANode.ACTION_LONG_CLICK,
    "scroll_forward" to ANode.ACTION_SCROLL_FORWARD, "scroll_backward" to ANode.ACTION_SCROLL_BACKWARD,
    "expand" to ANode.ACTION_EXPAND, "collapse" to ANode.ACTION_COLLAPSE,
    "dismiss" to ANode.ACTION_DISMISS, "set_text" to ANode.ACTION_SET_TEXT,
    "set_progress" to AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
)

/** Obtains node handles for one synchronous snapshot/dispatch only. No event payload is retained.
 * [trustOf] lets autonomous runs enter an app that a name-based rule would otherwise refuse; screens
 * actually holding secrets stay unreadable in every mode. */
internal class PhoneWindowReader(
    private val service: AccessibilityService,
    private val trustOf: () -> PhoneTrust = { PhoneTrust.READ_ONLY },
) {
    private val seed = ByteArray(16).also { SecureRandom().nextBytes(it) }
    private val launcherPackage = runCatching {
        service.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()

    fun unavailable() = PhoneScreen("", -1, "", "unavailable", emptyList(), blocked = true, sensitive = true)

    /** Same geometry as the trusted overlay. Do not inspect any text from other overlay/IME windows. */
    private fun ownOverlay(w: AWindow, bounds: Rect): Boolean {
        if (w.type != AWindow.TYPE_ACCESSIBILITY_OVERLAY || !Rect.intersects(w.rect(), bounds)) return false
        val root = w.root ?: return false
        return try { root.packageName?.toString() == service.packageName } finally { root.recycle() }
    }

    internal fun <T> windows(block: (List<AWindow>) -> T): T {
        val all = service.windows.orEmpty()
        return try { block(all) } finally { all.forEach { it.recycle() } }
    }

    fun controlsExposed(bounds: Rect): Boolean = windows { all ->
        val overlay = all.singleOrNull { ownOverlay(it, bounds) } ?: return@windows false
        all.none { it.id != overlay.id && it.layer >= overlay.layer && Rect.intersects(bounds, it.rect()) }
    }

    private fun isChrome(rect: Rect, frame: Rect): Boolean {
        if (rect.isEmpty || frame.isEmpty) return false
        val metrics = service.resources.displayMetrics
        val width = maxOf(frame.width(), metrics.widthPixels); val height = maxOf(frame.height(), metrics.heightPixels)
        return (rect.width() >= width * .75 && rect.height() <= height * .12 && (rect.top <= frame.top || rect.bottom >= frame.bottom)) ||
            (rect.height() >= height * .75 && rect.width() <= width * .12 && (rect.left <= frame.left || rect.right >= frame.right))
    }
    // Android vendors may supply their own panel package. A package name or a claim in a node
    // is not sufficient to grant system-surface privileges to a third-party overlay.
    private val platformOwners = mutableSetOf("android", "com.android.systemui")
    fun platformWindowOwner(pkg: String): Boolean {
        if (pkg in platformOwners) return true
        if (pkg.isBlank()) return false
        val pm = service.packageManager
        val verified = runCatching {
            pm.checkSignatures("android", pkg) == android.content.pm.PackageManager.SIGNATURE_MATCH &&
                pm.getApplicationInfo(pkg, 0).flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
        }.getOrDefault(false)
        if (verified) platformOwners += pkg
        return verified
    }

    private fun systemUi(w: AWindow): Boolean {
        val r = w.root ?: return false
        return try { platformWindowOwner(r.packageName?.toString().orEmpty()) } finally { r.recycle() }
    }
    private fun target(all: List<AWindow>, ours: AWindow): AWindow? {
        val base = all.singleOrNull { it.isActive && it.id != ours.id } ?: all.singleOrNull { it.isFocused && it.id != ours.id } ?: return null
        if (base.type !in setOf(AWindow.TYPE_APPLICATION, AWindow.TYPE_SYSTEM) || base.isInPictureInPictureMode) return null
        val frame = base.rect()
        for (cover in all.sortedByDescending { it.layer }) {
            if (cover.id == ours.id || cover.id == base.id || cover.layer <= base.layer || !Rect.intersects(cover.rect(), frame)) continue
            if (cover.type == AWindow.TYPE_INPUT_METHOD) continue // clip covered app material, never inspect keyboard text
            // System bars, gesture strips and cutout insets are TYPE_SYSTEM windows that do not
            // belong to systemui and carry no app content. Their pixels stay censored below, but
            // refusing to read at all would make the agent useless on gesture navigation devices.
            if (isChrome(cover.rect(), frame)) continue
            if (cover.type == AWindow.TYPE_SYSTEM && systemUi(cover)) {
                // Expanded shade can be topmost while Android's active bit still points through it.
                val metadata = cover.title?.toString().orEmpty().lowercase()
                if (listOf("notificationshade", "notification shade", "quicksettings", "quick settings", "statusbar", "панель уведомлений").any { it in metadata }) return cover
            }
            return null // unknown app, charm, modal or foreign overlay: don't read through it
        }
        return base
    }

    fun captureTargetExposed(id: Int, bounds: Rect): Boolean = windows { all ->
        val ours = all.singleOrNull { ownOverlay(it, bounds) } ?: return@windows false
        val w = target(all, ours) ?: return@windows false
        if (w.id != id) return@windows false
        all.none { top ->
            top.id != w.id && top.id != ours.id && top.layer >= w.layer && Rect.intersects(top.rect(), w.rect()) &&
                top.type != AWindow.TYPE_INPUT_METHOD && !isChrome(top.rect(), w.rect())
        }
    }

    fun <T> snapshot(overlay: Rect, wantedId: Int = -1, block: (PhoneScreen, ANode?) -> T): T = windows { all ->
        val ours = all.singleOrNull { ownOverlay(it, overlay) }
        if (ours == null || all.any { it.id != ours.id && it.layer >= ours.layer && Rect.intersects(overlay, it.rect()) }) {
            return@windows block(unavailable(), null)
        }
        val w = target(all, ours) ?: return@windows block(unavailable(), null)
        val root = w.root ?: return@windows block(unavailable(), null)
        var candidate: ANode? = null
        try {
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg.isBlank() || root.windowId != w.id) return@windows block(unavailable(), null)
            val digest = PhoneStamp(seed)
            digest.add(w.id, w.type, pkg, w.rect())
            fun protected() = PhoneScreen(digest.finish(), w.id, pkg, "protected", emptyList(), blocked = true, sensitive = true)
            if (pkg == service.packageName) return@windows block(PhoneScreen(digest.finish(), w.id, pkg, "own", emptyList(), sensitive = true), null)
            val title = w.title?.toString().orEmpty()
            digest.add(title)
            val autonomous = trustOf() == PhoneTrust.AUTONOMOUS
            // A package *name* like "bank" or "wallet" no longer closes a whole app for an
            // autonomous run; a window whose title or content names a secret still does.
            if ((w.type == AWindow.TYPE_SYSTEM && !platformWindowOwner(pkg)) ||
                (!autonomous && PhoneSurfaceRules.protectedPackage(pkg)) ||
                PhoneSurfaceRules.systemGate(title) || PhoneSurfaceRules.sensitiveMarker(title)) {
                return@windows block(protected(), null)
            }
            val isSystem = pkg == "android" || pkg == "com.android.settings" || pkg == "com.android.systemui" || w.type == AWindow.TYPE_SYSTEM
            val surface = when { pkg == launcherPackage -> "launcher"; isSystem -> "system"; else -> "app" }
            val nodes = ArrayList<PhoneNode>()
            var count = 0
            var sensitive = false
            var truncated = false
            var clippedLabel = false
            var guardedLeaves = 0
            var checkables = 0 // a switch inside a row turns it into a value change, not navigation
            val maxRowHeight = (128 * service.resources.displayMetrics.density).toInt()
            val started = SystemClock.uptimeMillis()
            // Our trusted controls are a *different* window. Preview/consent expansion cannot
            // renumber, censor or invalidate nodes in the selected target window. Dispatch uses a
            // verified target-window node, never a coordinate that could hit the Stop button.
            val external = all.filter { isExternalCover(it.id, it.layer, w.id, w.layer, ours.id) }
            val externalCovers = external.map { it.rect() }
            // Transparent system chrome (status bar, gesture strips, cutout insets) sits above the
            // app but hides almost nothing. Treating it as an obscurer blanked labels near the edges
            // and made the screen identity flicker between reads, so only a node *fully* under a
            // cover is skipped; partial overlaps are censored by real foreign windows alone.
            val obscurers = external.filterNot { isChrome(it.rect(), w.rect()) }.map { it.rect() }
            // Window-type, geometry and topmost ownership belong to the observation as well.
            digest.add(externalCovers)
            fun visit(n: ANode, depth: Int, index: Int, protectedAncestor: Boolean, parent: String) {
                if (truncated || sensitive) return
                if (++count > 240 || depth > 32 || SystemClock.uptimeMillis() - started > 360) { truncated = true; return }
                if (!n.isVisibleToUser) { digest.add(depth, index, "hidden"); return }
                if (n.windowId != w.id || n.packageName?.toString()?.let { it != pkg && it != "android" } == true) { sensitive = true; return }
                val box = Rect().also(n::getBoundsInScreen)
                if (!box.isEmpty && externalCovers.any { it.contains(box) }) { digest.add(depth, index, "covered"); return }
                val overlap = !box.isEmpty && obscurers.any { Rect.intersects(it, box) }
                val subtreeStart = nodes.size
                val beforeGuarded = guardedLeaves
                val clazz = n.className?.toString().orEmpty()
                val role = clazz.substringAfterLast('.').take(64)
                val viewId = n.viewIdResourceName.orEmpty()
                if (n.isCheckable) checkables++
                val input = n.inputType
                val variation = input and InputType.TYPE_MASK_VARIATION
                val passwordInput = when (input and InputType.TYPE_MASK_CLASS) {
                    InputType.TYPE_CLASS_TEXT -> variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                    InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                    else -> false
                }
                if (n.isPassword || passwordInput || (Build.VERSION.SDK_INT >= 34 && n.isAccessibilityDataSensitive) ||
                    PhoneSurfaceRules.systemGate(clazz) || PhoneSurfaceRules.systemGate(viewId)) { sensitive = true; return }
                fun field(value: CharSequence?): String {
                    if (value == null) return ""
                    if (value.length > 8192) truncated = true
                    return value.subSequence(0, minOf(8192, value.length)).toString()
                }
                val text = field(n.text); val description = field(n.contentDescription); val hint = field(n.hintText)
                val state = if (Build.VERSION.SDK_INT >= 30) field(n.stateDescription) else ""
                val allText = listOf(viewId.substringAfterLast('/'), hint, description, text, state).joinToString(" ")
                // A secret keyword inside an ordinary label ("Biometrics and passwords" on the
                // Settings home) censors that node only. Blocking the whole window there made every
                // ordinary settings page unreadable, while the real gate is a password field or a
                // structural identifier — both already handled above and below.
                val secretLabel = PhoneSurfaceRules.sensitiveMarker(
                    listOf(hint, description, text, state).joinToString(" "),
                )
                val forbidden = protectedAncestor || secretLabel || PhoneSurfaceRules.forbiddenControl(allText)
                if (forbidden) {
                    guardedLeaves++
                    val pageTitle = n.viewIdResourceName?.substringAfterLast('/') in setOf("action_bar_title", "toolbar_title", "collapsing_toolbar_title") || (Build.VERSION.SDK_INT >= 28 && n.isHeading)
                    if (isSystem && pageTitle) { sensitive = true; return }
                }
                val names = if (n.isEnabled && !forbidden) n.actionList.mapNotNullTo(linkedSetOf()) { a ->
                    phoneNodeActions.entries.firstOrNull { it.value == a.id }?.key?.takeIf {
                        (it != "set_text" || n.isEditable) && (it != "set_progress" || n.rangeInfo != null)
                    }
                } else emptySet()
                val range = n.rangeInfo
                val hintRole = n.extras.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString().orEmpty()
                val semanticSurface = if (surface == "system" && w.type != AWindow.TYPE_SYSTEM && pkg != "com.android.systemui") "settings" else surface
                val semantic = PhoneSurfaceRules.navRole(semanticSurface, clazz, viewId, hintRole, parent, n.collectionItemInfo != null,
                    names, n.isEditable, n.isCheckable)
                // The stamp identifies the screen for actions, so it must not be invalidated by live
                // text: clocks, timers and counters tick between two reads. Digits of everything that
                // is not an editor are dropped, while an editor keeps its exact draft (the one value
                // a write approval is bound to). Geometry is rounded to absorb animation jitter.
                fun stable(value: String) = if (n.isEditable) value else value.filterNot(Char::isDigit)
                val stableBox = Rect(box.left and -8, box.top and -8, (box.right + 7) and -8, (box.bottom + 7) and -8)
                digest.add(depth, index, n.childCount, clazz, viewId, if (Build.VERSION.SDK_INT >= 33) n.uniqueId else "", stableBox,
                    stable(text), stable(description), stable(hint), stable(state),
                    n.isEnabled, n.isEditable, n.isCheckable, n.isChecked, n.isSelected, n.isFocused, range?.min, range?.max, range?.current, semantic, names.sorted())
                // If a label is even partially covered do not publish it. A large, partially overlapping
                // scroll container may safely expose its scroll operation, but never a covered click.
                val material = if (secretLabel) "" else sequenceOf(text, description, hint, state).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                if (material.length > 320 || (overlap && material.isNotBlank())) clippedLabel = true
                val label = if (overlap) "" else material.take(320)
                val shown = if (overlap) names.filterTo(linkedSetOf()) { it.startsWith("scroll_") && obscurers.none { area -> area.contains(box) } } else names
                if (shown.isNotEmpty() || label.isNotBlank()) {
                    val id = nodes.size
                    val displayRole = semantic ?: PhoneSurfaceRules.recipientRole(viewId, role, names.isNotEmpty() || n.isEditable) ?: role
                    nodes += PhoneNode(id, displayRole, label, shown, editable = n.isEditable, checked = if (n.isCheckable) n.isChecked else null,
                        selected = n.isSelected, navigation = !overlap && semantic != null,
                        inputValue = text.takeIf { n.isEditable && !n.isShowingHintText && !overlap && it.length <= 2000 })
                    if (id == wantedId && !forbidden && !box.isEmpty && shown.isNotEmpty()) candidate = ANode.obtain(n)
                }
                val checkablesBefore = checkables
                val nextParent = PhoneSurfaceRules.navContext(clazz, viewId, n.collectionInfo != null, parent)
                for (i in 0 until n.childCount) {
                    if (sensitive || truncated) break
                    val child = n.getChild(i)
                    if (child == null) { truncated = true; break }
                    try { visit(child, depth + 1, i, forbidden, nextParent) } finally { child.recycle() }
                }
                // Notification and conversation rows often delegate the actual click to their parent,
                // while issuer/recipient and preview live in child TextViews. Never borrow a reply button's label.
                if (shown.isNotEmpty() && !overlap && label.isBlank() && nodes.size > subtreeStart + 1) {
                    // A clickable container (a settings row, a chat row) often has no text of its
                    // own: the visible title lives in its children. Borrow only static text — never
                    // an editor or another control — so the row reaches the model with a real label.
                    val local = nodes.subList(subtreeStart + 1, nodes.size).asSequence()
                        .filter { !it.editable && it.actions.isEmpty() && it.label.isNotBlank() }
                        .map { it.label }.distinct().joinToString(" · ")
                    if (local.length > 320) clippedLabel = true
                    if (local.isNotBlank()) nodes[subtreeStart] = nodes[subtreeStart].copy(label = local.take(320))
                }
                // A clickable list row whose subtree carries a chevron opens another screen: that is
                // navigation, not a value change, and the read-only level may follow it. A row with a
                // switch or an editor never qualifies, so read-only still cannot change anything.
                if (!forbidden && !overlap && "click" in shown && !n.isEditable && !n.isCheckable &&
                    checkables == checkablesBefore && (parent == "collection" || n.collectionItemInfo != null) &&
                    nodes.size > subtreeStart && nodes[subtreeStart].label.isNotBlank()) {
                    // A plain list row opens something. A row holding a switch or an editor changes a
                    // value instead, so it never becomes navigation and read-only cannot flip it.
                    nodes[subtreeStart] = nodes[subtreeStart].copy(role = "ListEntry", navigation = true)
                }
                // A sensitive link's clickable parent or adjacent switch is not a back door to the same action.
                if (guardedLeaves > beforeGuarded && !box.isEmpty && box.height() <= maxRowHeight) {
                    for (i in subtreeStart until nodes.size) nodes[i] = nodes[i].copy(actions = emptySet(), navigation = false)
                }
            }
            visit(root, 0, 0, false, "")
            digest.add(truncated, clippedLabel)
            // Bind the published ids/actions as well: moving a control can hide a row and renumber its siblings.
            if (!sensitive && !truncated) for (node in nodes) {
                val binds = if (node.editable) node.label else node.label.filterNot(Char::isDigit)
                digest.add(node.id, binds, node.role, node.actions.sorted(), node.navigation, node.editable)
            }
            if (sensitive) block(protected(), null) else if (truncated) {
                // No observed text, photo or node dispatch from a tree that could contain an unseen secret.
                block(PhoneScreen(digest.finish(), w.id, pkg, surface, emptyList(), truncated = true), null)
            } else block(PhoneScreen(digest.finish(), w.id, pkg, surface, nodes, truncated = clippedLabel), candidate)
        } finally { candidate?.recycle(); root.recycle() }
    }
}

internal fun AWindow.rect(): Rect = Rect().also(::getBoundsInScreen)
