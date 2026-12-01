package com.llamaport.app.phone

internal sealed interface PhoneReply {
    data class Answer(val text: String) : PhoneReply
    data class Call(val action: PhoneAction, val marked: String) : PhoneReply
    data object Invalid : PhoneReply
}

internal sealed interface PhoneRule {
    data object Allow : PhoneRule
    data class Confirm(val prompt: String) : PhoneRule
    data class Manual(val reason: String) : PhoneRule
}

/** Unlike the sandbox parser, the phone protocol has no recovery, coercion or batch mode. */
internal object PhonePolicy {
    private const val OPEN = "<tool_call>"
    private const val CLOSE = "</tool_call>"
    private const val APP_PACKAGE = "com.llamaport.app"
    private val thought = Regex("""<(\|?)(/?)(think(?:ing)?)(\|?)>""", RegexOption.IGNORE_CASE)
    private val marker = Regex("""<\s*/?\s*\|?\s*(?:tool[ _]?calls?|function[ _=]|invoke|think)|\[tool_calls\]|to=functions\.|[|｜]DSML[|｜]""", RegexOption.IGNORE_CASE)
    private val global = setOf("back", "home", "recents", "notifications", "quick_settings")
    private val scroll = setOf("scroll_forward", "scroll_backward")
    private val operations = scroll + setOf("click", "long_click", "expand", "collapse", "dismiss", "set_text", "set_progress")
    private val secret = Regex("""password|passcode|one[ -]time (?:code|password)|security code|verification code|authenticator|recovery phrase|seed phrase|private key|парол|пин[ -]?код|одноразов\p{L}* код|код (?:подтверждения|безопасности|из смс)|секретн\p{L}* ключ|\b(?:pin|otp|cvv|cvc)\b""", RegexOption.IGNORE_CASE)
    private fun sensitive(value: String) = secret.containsMatchIn(value) || PhoneSurfaceRules.sensitiveMarker(value)
    // Labels can only *tighten* a gate. They never grant navigation authority.
    private val sendControl = Regex("""(?:^|[·,:]\s*)\s*(?:send|reply|forward|отправить|ответить|переслать|envoyer|répondre|enviar|responder|invia|rispondi|senden|antworten|отослать|发送|發送|送信|返信)(?![\p{L}\p{N}_])""", RegexOption.IGNORE_CASE)
    private val recipientLabel = Regex("""^(?:to|(?:local\s+)?recipient|conversation|chat|кому|получатель|адресат|собеседник|чат|destinataire|para|destinatario|宛先|收件人)\s*[:：]\s*[^\s·:：].*""", RegexOption.IGNORE_CASE)

    fun parse(raw: String): PhoneReply {
        if (raw.length > 64_000) return PhoneReply.Invalid
        var visible = raw.trim()
        // Templates may emit an initial implicit <think> and just its closing tag.
        // Everything before that close is private, not a candidate for parsing.
        var hiddenBlocks = 0
        while (true) {
            val first = thought.find(visible) ?: break
            if (++hiddenBlocks > 4 || first.groupValues[1] != first.groupValues[4]) return PhoneReply.Invalid
            if (first.groupValues[2] == "/") {
                visible = visible.substring(first.range.last + 1).trim()
            } else {
                if (first.range.first != 0) return PhoneReply.Invalid
                val end = thought.find(visible, first.range.last + 1) ?: return PhoneReply.Invalid
                if (end.groupValues[2] != "/" || !end.groupValues[3].equals(first.groupValues[3], true) ||
                    end.groupValues[1] != first.groupValues[1] || end.groupValues[4] != first.groupValues[4]) return PhoneReply.Invalid
                visible = visible.substring(end.range.last + 1).trim()
            }
        }
        if (visible.isEmpty()) return PhoneReply.Invalid
        if (!visible.startsWith(OPEN)) return if (marker.containsMatchIn(visible)) PhoneReply.Invalid else PhoneReply.Answer(visible)
        if (!visible.endsWith(CLOSE) || visible.length > 12_000) return PhoneReply.Invalid
        val body = visible.substring(OPEN.length, visible.length - CLOSE.length)
        if (marker.containsMatchIn(body)) return PhoneReply.Invalid
        return try {
            val (name, args) = CallJson(body).parse()
            fun str(key: String) = args[key] as? String ?: throw IllegalArgumentException()
            fun keys(vararg names: String) = require(args.keys == names.toSet())
            val action = when (name) {
                "read_screen", "take_screenshot" -> { keys(); PhoneAction(name) }
                "open_app" -> {
                    keys("target"); val target = str("target")
                    require(target.isNotBlank() && target.length <= 180 && target.none(Char::isISOControl))
                    PhoneAction(name, target = target)
                }
                "global_action" -> {
                    keys("operation"); val op = str("operation"); require(op in global)
                    PhoneAction(name, operation = op)
                }
                "node_action" -> {
                    val op = str("operation"); require(op in operations)
                    val value = if (op == "set_text" || op == "set_progress") {
                        keys("stamp", "node", "operation", "text"); str("text").also { require(it.length <= 2000) }
                    } else { keys("stamp", "node", "operation"); "" }
                    val stamp = str("stamp"); require(stamp.isNotBlank() && stamp.length <= 256)
                    val id = args["node"] as? Int ?: throw IllegalArgumentException()
                    if (op == "set_progress") require(value.toFloatOrNull()?.isFinite() == true)
                    PhoneAction(name, node = id, operation = op, text = value, stamp = stamp)
                }
                else -> return PhoneReply.Invalid
            }
            PhoneReply.Call(action, visible)
        } catch (_: IllegalArgumentException) { PhoneReply.Invalid }
    }

    fun safe(screen: PhoneScreen): Boolean {
        if (screen.blocked || screen.windowId < 0 || screen.stamp.isBlank() || screen.packageName.isBlank()) return false
        if (screen.surface == "own" || screen.packageName == APP_PACKAGE) return ownWindow(screen)
        // Labels of individual nodes are not a screen-level verdict: the reader already censors a
        // node whose own text names a secret, and evaluate() re-checks the target before acting.
        return !screen.sensitive && screen.surface in setOf("app", "system", "launcher") &&
            !PhoneSurfaceRules.protectedPackage(screen.packageName)
    }

    private fun ownWindow(screen: PhoneScreen): Boolean =
        screen.surface == "own" && screen.packageName == APP_PACKAGE && screen.nodes.isEmpty()

    /** Whether the run may use this observation at all. Autonomous mode still refuses a window
     * the reader could not describe, or one holding secrets that are never sent to a provider.
     * It only drops the surface and package-name restrictions; the own LlamaPort window stays
     * readable, because a task normally starts inside it and the reader marks it sensitive
     * merely for having no content. */
    fun usable(screen: PhoneScreen, trust: PhoneTrust): Boolean {
        if (screen.blocked || screen.windowId < 0 || screen.stamp.isBlank() || screen.packageName.isBlank()) return false
        if (screen.surface == "own" || screen.packageName == APP_PACKAGE) return ownWindow(screen)
        if (trust != PhoneTrust.AUTONOMOUS) return safe(screen)
        return !screen.sensitive
    }

    fun evaluate(config: PhoneConfig, action: PhoneAction, screen: PhoneScreen): PhoneRule {
        if (config.trust == PhoneTrust.AUTONOMOUS) {
            // Autonomous mode: no confirmation, no read-only limit, no app-level restriction. The
            // bridge still validates the exact target before touching Android, so a stale or
            // unavailable node is rejected there rather than here.
            return if (usable(screen, PhoneTrust.AUTONOMOUS)) PhoneRule.Allow
            else PhoneRule.Manual("Экран недоступен для чтения или содержит секреты. Продолжите вручную.")
        }
        if (!safe(screen)) return PhoneRule.Manual("Защищённый или недоступный экран. Продолжите вручную.")
        when (action.name) {
            "open_app" -> return if (PhoneSurfaceRules.protectedPackage(action.target) || sensitive(action.target)) {
                PhoneRule.Manual("Откройте защищённое приложение вручную.")
            } else PhoneRule.Allow
            "global_action" -> return if (action.operation in global) PhoneRule.Allow else PhoneRule.Manual("Неизвестное системное действие.")
        }
        if (screen.surface == "own") return PhoneRule.Manual("Экран LlamaPort закрыт для чтения и ввода.")
        when (action.name) {
            "read_screen" -> return PhoneRule.Allow
            "take_screenshot" -> return if (config.images) PhoneRule.Allow else PhoneRule.Manual("Передача изображений не разрешена.")
            "node_action" -> Unit
            else -> return PhoneRule.Manual("Неизвестный инструмент.")
        }
        val node = screen.nodes.singleOrNull { it.id == action.node }
        val op = action.operation
        if (action.stamp != screen.stamp || node == null || op !in operations || op !in node.actions) {
            return PhoneRule.Manual("Цель устарела или действие недоступно. Проверьте экран.")
        }
        if (PhoneSurfaceRules.forbiddenControl(node.label) || sensitive(action.text)) {
            return PhoneRule.Manual("Защищённое действие. Выполните его вручную.")
        }
        if (op in scroll) return PhoneRule.Allow
        val sending = (op == "click" || op == "long_click") && sendControl.containsMatchIn(node.label)
        if (sending) {
            val field = screen.nodes.singleOrNull { it.editable && it.id != node.id }
            val hasRecipient = screen.nodes.any { peer ->
                peer.id != node.id && !peer.editable && peer.actions.isEmpty() && peer.label.isNotBlank() &&
                    (peer.role in setOf("Recipient", "RecipientContext", "ConversationTitle", "ChatTitle") ||
                        recipientLabel.matches(peer.label.trim()))
            }
            if (field?.inputValue.isNullOrBlank() || !hasRecipient) {
                return PhoneRule.Manual("Не видны однозначные получатель и текст сообщения. Отправьте его вручную.")
            }
        }
        val navigation = !sending && node.navigation && !node.editable && node.checked == null
        val readReceipt = navigation && op == "click" && node.role in setOf("NotificationEntry", "ConversationEntry")
        if (navigation && op in setOf("expand", "collapse")) return PhoneRule.Allow
        if (navigation && op == "click" && !readReceipt && node.role != "Disclosure") return PhoneRule.Allow
        if (!readReceipt && config.trust != PhoneTrust.FULL_INPUT) return PhoneRule.Manual("Режим чтения: выполните это действие вручную.")
        if ((!readReceipt && node.label.isBlank()) || screen.truncated || (op == "set_text" && !node.editable)) {
            return PhoneRule.Manual("Нельзя надёжно показать цель и весь контекст. Выполните действие вручную.")
        }
        if (readReceipt) return PhoneRule.Confirm("Открыть ${quoted(node.label.ifBlank { node.role })} в ${quoted(screen.packageName)}?\nЭто может отметить сообщение прочитанным и уведомить отправителя. Разрешение только для этого шага.")
        // Never infer a recipient from the model's prose, tool arguments or a prior
        // screen. Show all current labels and editable values; if this would require
        // silently eliding the target, draft or recipient, decline the operation.
        val context = screen.nodes.filter { it.id != node.id && !it.editable && it.label.isNotBlank() }
            .map { quoted(it.label) }.distinct()
        val drafts = screen.nodes.filter { it.editable }.mapNotNull { it.inputValue?.let(::quoted) }
        val verb = when (op) {
            "click" -> "Нажать"; "long_click" -> "Удерживать"; "expand" -> "Развернуть"; "collapse" -> "Свернуть"
            "dismiss" -> "Закрыть"; "set_text" -> "Заменить текст"; "set_progress" -> "Изменить значение"
            else -> return PhoneRule.Manual("Неизвестная операция.")
        }
        val prompt = buildString {
            if (sending) append("Подтвердите отправку сообщения.\n")
            append("$verb: ${quoted(node.label)}\nПриложение: ${quoted(screen.packageName)}")
            if (context.isNotEmpty()) append("\nКонтекст на экране: ${context.joinToString(" · ")}")
            if (drafts.isNotEmpty()) append("\nТекст полей / черновик: ${drafts.joinToString(" · ")}")
            if (op == "set_text" || op == "set_progress") append("\nНовое значение: ${quoted(action.text)}")
            append("\nПроверьте цель, получателя и содержимое перед разрешением.")
        }
        return if (prompt.length <= 2500) PhoneRule.Confirm(prompt) else PhoneRule.Manual("Контекст слишком велик для проверки. Выполните действие вручную.")
    }

    private fun quoted(value: String): String = buildString {
        append('«')
        for (c in value) {
            when {
                c.isISOControl() || Character.getType(c) == Character.FORMAT.toInt() || c in "«»\u2028\u2029" -> append("\\u%04x".format(c.code))
                else -> append(c)
            }
        }
        append('»')
    }
}

/** Strict subset of JSON: one call object with scalar string / nonnegative integer arguments.
 * Android's JSONObject accepts duplicate keys, comments, unquoted keys and trailing input. */
private class CallJson(private val source: String) {
    private var at = 0
    private fun peek(): Char? { while (source.getOrNull(at) in listOf(' ', '\t', '\r', '\n')) at++; return source.getOrNull(at) }
    private fun eat(c: Char) = (peek() == c).also { if (it) at++ }
    private fun string(): String = buildString {
        require(eat('"'))
        while (at < source.length) {
            val c = source[at++]
            if (c == '"') return@buildString
            require(c >= ' ')
            if (c != '\\') { append(c); continue }
            when (val esc = source.getOrNull(at++)) {
                '"', '/', '\\' -> append(esc)
                'b' -> append('\b'); 'f' -> append('\u000c'); 'n' -> append('\n'); 'r' -> append('\r'); 't' -> append('\t')
                'u' -> {
                    require(at + 4 <= source.length)
                    val hex = source.substring(at, at + 4); require(hex.all { it in "0123456789abcdefABCDEF" })
                    append(hex.toInt(16).toChar()); at += 4
                }
                else -> throw IllegalArgumentException()
            }
        }
        throw IllegalArgumentException()
    }

    private fun fields(field: (String) -> Unit) {
        require(eat('{')); if (eat('}')) return
        val seen = mutableSetOf<String>()
        do {
            val key = string(); require(seen.add(key) && seen.size <= 5 && eat(':')); field(key)
        } while (eat(','))
        require(eat('}'))
    }

    fun parse(): Pair<String, Map<String, Any>> {
        var name: String? = null
        var arguments: Map<String, Any>? = null
        fields { key -> when (key) {
            "name" -> name = string()
            "arguments" -> arguments = buildMap { fields { arg ->
                if (peek() == '"') put(arg, string()) else {
                    val start = at
                    while (source.getOrNull(at)?.let { it in '0'..'9' } == true) at++
                    val number = source.substring(start, at)
                    require(number.isNotEmpty() && (number.length == 1 || number.first() != '0'))
                    put(arg, number.toInt())
                }
            } }
            else -> throw IllegalArgumentException()
        } }
        require(peek() == null)
        return requireNotNull(name) to requireNotNull(arguments)
    }
}
