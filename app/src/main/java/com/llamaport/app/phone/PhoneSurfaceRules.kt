package com.llamaport.app.phone

import java.security.MessageDigest
import java.util.Locale

/** Additional conservative boundaries; apps can omit or mislabel accessibility metadata. */
internal object PhoneSurfaceRules {
    private val protectedPackageParts = Regex("(?:^|[._])(?:permissioncontroller|packageinstaller|credentialmanager|credentialprovider|keychain|keystore|authenticator|passwordmanager|wallet|banking|bank|payments?)(?:$|[._])")
    private val sensitiveMarkers = Regex(
        "password|passcode|lock.?screen|keyguard|biometric|security.?key|one[ _-]?time[ _-]?(?:code|password)|\\botp\\b|verification[ _-]?code|two[ _-]?factor|confirm[ _-]?pin|enter[ _-]?pin|credit[ _-]?card|card[ _-]?number|card[ _-]?security|\\bcvv\\b|\\bcvc\\b|billing[ _-]?details|confirm[ _-]?payment|approve[ _-]?payment|payment[ _-]?method|парол|биометри|одноразов|код подтверждения|код из (?:смс|sms)|пин.?код|номер карты|оплатить|подтвердить (?:плат[её]ж|перевод)|данные карты",
        RegexOption.IGNORE_CASE,
    )
    private val securityActions = Regex(
        "grant[ _-]?permission|allow[ _-]?(?:access|permission)|while using the app|only this time|allow all the time|accessibility[ _-]?(?:service|shortcut)|restricted[ _-]?settings|install[ _-]?unknown|device[ _-]?admin|usb[ _-]?debug|developer[ _-]?options|factory[ _-]?reset|screen[ _-]?(?:sharing|capture)|start recording|clear all data|разрешить|предоставить доступ|спец(?:иальные|\\.)? возможности|неизвестн.{0,12}приложен|настройки разработчика|для разработчиков|отладк.{0,8}usb|администратор устройства|сброс.{0,15}настроек|запись экрана|трансляция экрана",
        RegexOption.IGNORE_CASE,
    )
    private val systemSensitive = Regex("notification[._-]?otp|permission[._-]?(?:dialog|allow|grant)|media.?projection|credential|biometric|keyguard|confirm.?device.?credential|accessibility.?service.?warning|allow.?restricted.?settings|usb.?debugging", RegexOption.IGNORE_CASE)

    fun protectedPackage(pkg: String): Boolean = protectedPackageParts.containsMatchIn(pkg.lowercase(Locale.ROOT)) ||
        pkg == "com.google.android.apps.walletnfcrel" || pkg == "com.google.android.apps.authenticator2"

    private val transferOrSecret = Regex("(?:\\b(?:passkey|checkout|purchase|cvv2)\\b|pay now|buy now|confirm transfer|private key|seed phrase|recovery phrase|billing address|введите пин|плат[её]жны[еехм]|оплата картой|оплата заказа|подтвердить покупку|фраза восстановления|закрытый ключ)", RegexOption.IGNORE_CASE)
    fun sensitiveMarker(value: String) = sensitiveMarkers.containsMatchIn(value) || transferOrSecret.containsMatchIn(value)
    fun systemGate(value: String) = systemSensitive.containsMatchIn(value)
    fun forbiddenControl(value: String) = securityActions.containsMatchIn(value) || sensitiveMarker(value) || systemGate(value)

    /** A chat-specific peer/title resource, not any text that happens to contain a person's name. */
    fun recipientRole(id: String, className: String, hasActions: Boolean): String? {
        if (hasActions || className !in setOf("TextView", "View")) return null
        return when (id.substringAfterLast('/').lowercase(Locale.ROOT)) {
            "conversation_title", "conversation_name", "chat_title", "thread_title" -> "ConversationTitle"
            "recipient_name", "recipient_address", "chat_peer_name" -> "Recipient"
            else -> null
        }
    }

    // Only structural hints, never a model's supplied role, caption or app-package allowlist.
    fun navContext(clazz: String, id: String, collection: Boolean, old: String): String {
        val resource = id.substringAfterLast('/').lowercase(Locale.ROOT)
        return when {
            clazz.endsWith("TabWidget") || clazz.endsWith("TabLayout") || resource in setOf("tab_layout", "tabs", "tab_strip") -> "tabs"
            clazz.endsWith("BottomNavigationView") || clazz.endsWith("NavigationRailView") || resource in setOf("bottom_navigation", "bottom_nav", "navigation_rail", "bottom_navigation_view") -> "destinations"
            resource in setOf("apps_list_view", "all_apps", "apps_view", "all_apps_container") -> "drawer"
            collection && old !in setOf("tabs", "destinations", "drawer") -> "collection"
            else -> old
        }
    }

    fun navRole(surface: String, clazz: String, id: String, roleHint: String, parent: String, item: Boolean,
                actions: Set<String>, editable: Boolean, checkable: Boolean): String? {
        if (editable || checkable) return null
        val cls = clazz.substringAfterLast('.')
        val resource = id.substringAfterLast('/').lowercase(Locale.ROOT)
        if ("click" in actions) {
            if (navigation(id, cls, true, false, false)) return "NavigationUp"
            if (surface == "system" && (cls == "ExpandableNotificationRow" || resource in setOf("expandablenotificationrow", "notification_row", "expandable_notification_row"))) return "NotificationEntry"
            if (roleHint.lowercase(Locale.ROOT) in setOf("tab", "вкладка") || cls.endsWith("TabLayout\$TabView") ||
                parent == "tabs" && item && cls in setOf("View", "TextView", "LinearLayout", "FrameLayout")) return "NavigationTab"
            if (parent == "destinations" && (cls in setOf("BottomNavigationItemView", "NavigationRailItemView", "NavigationBarItemView") ||
                    item && cls in setOf("View", "FrameLayout", "LinearLayout"))) return "NavigationDestination"
            if (surface == "launcher" && parent == "drawer" && (cls == "BubbleTextView" || item && resource in setOf("app_icon", "icon"))) return "LauncherEntry"
            if (parent == "collection" && item && resource in setOf("conversation_item", "conversation_row", "conversation_list_item", "chat_item", "chat_list_item", "dialog_row", "thread_item")) return "ConversationEntry"
            if (parent == "collection" && item && resource in setOf("folder_item", "section_item", "navigation_item", "directory_row", "destination_row")) return "NavigationDestination"
        }
        // No implicit click authority on nodes that merely support expand/collapse.
        if ("expand" in actions || "collapse" in actions) return "Disclosure"
        return null
    }

    // Never infer navigation from arbitrary clickable/selected/editable text, a url, or an app-supplied label.
    fun navigation(resourceId: String, role: String, enabled: Boolean, editable: Boolean, checkable: Boolean): Boolean =
        enabled && !editable && !checkable && resourceId == "android:id/home" &&
            role in setOf("ImageButton", "ImageView", "Button")
}

// The bounded reader emits zero nodes for a partial traversal; display-only label clipping
// is different: all nodes were checked, but the shortened labels aren't fit for a write approval.
internal fun PhoneScreen.completeForCapture(): Boolean = !truncated || nodes.isNotEmpty()

internal fun isExternalCover(id: Int, layer: Int, targetId: Int, targetLayer: Int, ownControlsId: Int): Boolean =
    id != targetId && id != ownControlsId && layer >= targetLayer

internal enum class PhoneBarEdge { TOP, BOTTOM, LEFT, RIGHT }
internal fun systemBarEdge(w: Int, h: Int, left: Int, top: Int, right: Int, bottom: Int): PhoneBarEdge? {
    val width = right - left; val height = bottom - top
    if (width <= 0 || height <= 0 || left < 0 || top < 0 || right > w || bottom > h) return null
    return when {
        top == 0 && height <= h * .15 && width >= w * .8 -> PhoneBarEdge.TOP
        bottom == h && height <= h * .15 && width >= w * .8 -> PhoneBarEdge.BOTTOM
        left == 0 && width <= w * .12 && height >= h * .8 -> PhoneBarEdge.LEFT
        right == w && width <= w * .12 && height >= h * .8 -> PhoneBarEdge.RIGHT
        else -> null
    }
}

/** Length-prefix every field: recipient/draft/structure changes must invalidate confirmations even when display labels are clipped. */
internal class PhoneStamp(seed: ByteArray) {
    private val md = MessageDigest.getInstance("SHA-256").apply { update(seed) }
    fun add(vararg fields: Any?) {
        for (field in fields) {
            val bytes = field?.toString()?.toByteArray(Charsets.UTF_8)
            val length = bytes?.size ?: -1
            md.update((length ushr 24).toByte()); md.update((length ushr 16).toByte()); md.update((length ushr 8).toByte()); md.update(length.toByte())
            if (bytes != null) md.update(bytes)
        }
    }
    fun finish(): String = md.digest().take(16).joinToString("") { "%02x".format(Locale.ROOT, it) }
}
