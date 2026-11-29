package com.llamaport.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigDecimal
import java.math.MathContext
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// ---------------------------------------------------------------- tool model

data class ToolCall(val name: String, val arguments: String)

sealed class ParsedToolCall {
    data class Success(val call: ToolCall) : ParsedToolCall()
    data class Failure(val message: String) : ParsedToolCall()
    object None : ParsedToolCall()
}

data class ToolExecution(val text: String, val isError: Boolean = false)

data class ToolRunContext(
    val settings: Settings,
    val registry: ToolRegistry,
    val sandbox: FileSandbox,
    val sessionId: String? = null,
)

interface Tool {
    val name: String
    val summary: String

    /** JSON-Schema of the arguments, sent to APIs that support native tool calling. */
    val parameters: JSONObject
        get() = schema()

    suspend fun execute(args: JSONObject, context: ToolRunContext): String
}

/** Builds a JSON-Schema object for a tool's arguments. */
internal fun schema(
    vararg properties: Pair<String, String>,
    required: List<String> = emptyList(),
    types: Map<String, String> = emptyMap(),
): JSONObject {
    val props = JSONObject()
    for ((key, description) in properties) {
        props.put(
            key,
            JSONObject().apply {
                put("type", types[key] ?: "string")
                put("description", description)
            },
        )
    }
    return JSONObject().apply {
        put("type", "object")
        put("properties", props)
        if (required.isNotEmpty()) put("required", JSONArray(required))
        put("additionalProperties", false)
    }
}

object ToolCallParser {

    /** One parsed call together with the character range it occupied in the reply. */
    data class CallSpan(val call: ToolCall, val start: Int, val end: Int)

    private val IC = RegexOption.IGNORE_CASE

    private val INVOKE_OPEN = Regex("""<(?!\s*/)\s*[^<>]*?\binvoke\b([^<>]*)>""", setOf(IC))
    private val INVOKE_CLOSE = Regex("""<\s*/\s*[^<>]*?\binvoke\b[^<>]*>""", setOf(IC))
    private val FUNCTION_TAG = Regex(
        """<\s*function\s*(?:name\s*=\s*|=\s*)["']?([A-Za-z0-9_.-]+)["']?\s*>(.*?)</\s*function\s*>""",
        setOf(RegexOption.DOT_MATCHES_ALL, IC),
    )
    private val PARAM_BLOCK = Regex(
        """<\s*[^<>]*?\bparameter\b([^<>]*)>(.*?)<\s*/\s*[^<>]*?\bparameter\b[^<>]*>""",
        setOf(RegexOption.DOT_MATCHES_ALL, IC),
    )
    private val NAME_ATTR = Regex("""\bname\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>/]+))""", setOf(IC))
    private val STRING_ATTR = Regex("""\bstring\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>/]+))""", setOf(IC))

    /** OpenAI/Harmony style `to=functions.name` recipient. */
    private val RECIPIENT = Regex("""to\s*=\s*functions\.([A-Za-z0-9_.-]+)""", setOf(IC))

    /** DeepSeek V2/R1 legacy `<|tool▁sep|>` framing. */
    private val SEP_CALL = Regex(
        """<\|[^<>|\n]*[ _]sep[^<>|\n]*\|>\s*(?:functions?\s*[./])?\s*([A-Za-z0-9_.-]+)\s*<\|[^<>|\n]*[ _]sep[^<>|\n]*\|>""",
        setOf(IC),
    )

    private val PLAUSIBLE_NAME = Regex("""^[A-Za-z0-9_:-]{1,64}$""")

    private val WRAPPER_OPEN = Regex(
        """(?:<\s*\|?\s*(?:tool[_ ]?calls?|toolcall)\s*\|?\s*>|<\s*TOOLCALL\s*>|<\s*function_calls\s*>|<\s*minimax:tool_call\s*>|<\s*\|?\s*DSML\s*\|?\s*calls?\s*>)""",
        setOf(IC),
    )
    private val WRAPPER_CLOSE = Regex(
        """(?:<\s*/\s*\|?\s*(?:tool[_ ]?calls?|toolcall)\s*\|?\s*>|<\s*/\s*TOOLCALL\s*>|<\s*/\s*function_calls\s*>|<\s*/\s*minimax:tool_call\s*>|<\s*/\s*\|?\s*DSML\s*\|?\s*calls?\s*>)""",
        setOf(IC),
    )

    private val PREFIX_MARKERS = Regex(
        """(?:<\s*\|?\s*(?:tool[_ ]?calls?|toolcall)\s*\|?\s*>|\[TOOL_CALLS\]|<\s*TOOLCALL\s*>|<\|python_tag\|>|```[a-zA-Z]*)""",
        setOf(IC),
    )

    private val LEFTOVER_TOKENS = listOf(
        Regex("""<\s*/\s*\|[^<>|\n]{0,40}\|[^<>\n]{0,80}>"""),
        Regex("""<\s*\|[^<>|\n]{0,40}\|[^<>\n]{0,80}>"""),
        Regex("""<\s*(?:/\s*)?(?:tool_call|tool_calls|toolcall|function_calls|TOOLCALL|antml:[a-z_]+|minimax:tool_call)\s*>""", setOf(IC)),
        Regex("""\[TOOL_CALLS\]""", setOf(IC)),
        Regex("""to\s*=\s*functions\.[A-Za-z0-9_.-]+""", setOf(IC)),
        Regex("""<\s*\|?\s*(?:channel|constrain|message|call)\s*\|?\s*>""", setOf(IC)),
        Regex("""```[a-zA-Z]*\s*```"""),
    )

    /** Names the built-in registry understands; bare JSON is only a call for these. */
    private val KNOWN_TOOL_NAMES = setOf(
        "run_python", "python", "py",
        "list_dir", "ls",
        "read_file", "read",
        "write_file", "write",
        "edit_file", "edit",
        "search_files", "grep", "find_files",
        "delete_file", "rm",
        "move_file", "mv", "rename_file",
        "get_time",
        "http_get",
        "calculator",
        "notes",
    )

    /**
     * Normalises characters models use inside special tokens. Both substitutions
     * keep the string length, so offsets found on the normalised text stay valid
     * for the original one.
     */
    private fun normalize(text: String): String =
        text.replace('\uFF5C', '|').replace('\u2581', '_')

    /** True when the reply contains any known tool-call markup. */
    fun looksLikeToolMarkup(text: String): Boolean {
        if (text.isEmpty()) return false
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("<tool_call") ||
            lower.contains("<|tool_call") ||
            lower.contains("<toolcall>") ||
            lower.contains("dsml") ||
            lower.contains("<invoke") ||
            lower.contains("antml:invoke") ||
            lower.contains("function_calls") ||
            lower.contains("minimax:tool_call") ||
            lower.contains("[tool_calls]") ||
            lower.contains("<|python_tag|>") ||
            lower.contains("<function=") ||
            lower.contains("tool_sep") ||
            lower.contains("tool\u2581sep") ||
            lower.contains("to=functions.")
    }

    fun parse(text: String): ParsedToolCall {
        val spans = findAll(text)
        if (spans.isNotEmpty()) return ParsedToolCall.Success(spans.first().call)
        return if (looksLikeToolMarkup(text)) {
            ParsedToolCall.Failure(
                "Не удалось разобрать вызов инструмента. Поддерживаются JSON в <tool_call>…</tool_call> " +
                    "(Hermes, Qwen, GLM, Phi), DSML-вызовы DeepSeek, <invoke name=\"tool\">" +
                    "<parameter name=\"x\">…</parameter></invoke>, <function=tool>, [TOOL_CALLS] и обычный JSON " +
                    "{\"name\":\"run_python\",\"arguments\":{…}}. Вызовите инструмент ещё раз в одном из этих форматов.",
            )
        } else {
            ParsedToolCall.None
        }
    }

    /** Every call found in a reply, in the order the model wrote them. */
    fun parseAll(text: String): List<ToolCall> = findAll(text).map { it.call }

    fun findAll(text: String): List<CallSpan> {
        if (text.isEmpty()) return emptyList()
        val norm = normalize(text)
        val spans = ArrayList<CallSpan>()

        // 1. XML/DSML/Anthropic style invoke blocks with parameter children.
        var cursor = 0
        while (cursor < norm.length) {
            val open = INVOKE_OPEN.find(norm, cursor) ?: break
            val name = attribute(NAME_ATTR, open.groupValues[1]).orEmpty()
            val close = INVOKE_CLOSE.find(norm, open.range.last + 1)
            val blockEnd = close?.range?.last ?: (norm.length - 1)
            val bodyEnd = close?.range?.first ?: norm.length
            if (name.isNotBlank() && PLAUSIBLE_NAME.matches(name)) {
                val body = norm.substring(open.range.last + 1, bodyEnd)
                val args = if (body.trim().startsWith("{")) {
                    runCatching { JSONObject(body.trim()) }.getOrNull()?.toString() ?: body.trim()
                } else {
                    parametersToJson(body).toString()
                }
                spans += CallSpan(ToolCall(name, args), open.range.first, blockEnd)
            }
            cursor = blockEnd + 1
        }

        // 2. <function=name>…</function> templates.
        for (match in FUNCTION_TAG.findAll(norm)) {
            if (insideSpan(spans, match.range.first)) continue
            val name = match.groupValues[1]
            val body = match.groupValues[2]
            if (!PLAUSIBLE_NAME.matches(name)) continue
            val args = if (body.trim().startsWith("{")) {
                runCatching { JSONObject(body.trim()) }.getOrNull()?.toString() ?: body.trim()
            } else {
                parametersToJson(body).toString()
            }
            spans += CallSpan(ToolCall(name, args), match.range.first, match.range.last)
        }

        // 3. Any balanced JSON object/array that decodes to a call.
        for (range in jsonSpans(norm)) {
            if (insideSpan(spans, range.first)) continue
            val snippet = norm.substring(range.first, range.last + 1)
            val call = decodeJsonCall(snippet) ?: continue
            val marked = insideWrapper(norm, range.first) || hasPrefixMarker(norm, range.first)
            if (!marked && call.name !in KNOWN_TOOL_NAMES) continue
            spans += CallSpan(call, range.first, range.last)
        }

        // 4. Harmony / GPT-OSS recipients: `to=functions.name` then a JSON body.
        for (match in RECIPIENT.findAll(norm)) {
            if (insideSpan(spans, match.range.first)) continue
            val name = match.groupValues[1]
            if (!PLAUSIBLE_NAME.matches(name)) continue
            val jsonRange = firstJsonSpanAfter(norm, match.range.last + 1) ?: continue
            val args = argumentsFromJson(norm.substring(jsonRange.first, jsonRange.last + 1))
            spans += CallSpan(ToolCall(name, args), match.range.first, jsonRange.last)
        }

        // 5. DeepSeek legacy separator framing.
        for (match in SEP_CALL.findAll(norm)) {
            if (insideSpan(spans, match.range.first)) continue
            val name = match.groupValues[1]
            if (!PLAUSIBLE_NAME.matches(name)) continue
            val jsonRange = firstJsonSpanAfter(norm, match.range.last + 1) ?: continue
            val args = argumentsFromJson(norm.substring(jsonRange.first, jsonRange.last + 1))
            spans += CallSpan(ToolCall(name, args), match.range.first, jsonRange.last)
        }

        return spans.sortedBy { it.start }
    }

    /**
     * Removes every tool-call construct (and its leftover special tokens) from
     * the text shown to the user.
     */
    fun strip(text: String): String {
        if (text.isEmpty()) return text
        if (!looksLikeToolMarkup(text) && "```" !in text) return text
        val norm = normalize(text)
        val spans = findAll(norm)
        var out = norm
        for (span in spans.sortedByDescending { it.start }) {
            if (span.start < 0 || span.end >= out.length || span.end < span.start) continue
            out = out.removeRange(span.start, span.end + 1)
        }
        for (token in LEFTOVER_TOKENS) {
            out = token.replace(out, "")
        }
        return out.replace(Regex("""[ \t]+\n"""), "\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    // ------------------------------------------------------------- internals

    private fun insideSpan(spans: List<CallSpan>, index: Int): Boolean =
        spans.any { index in it.start..it.end }

    private fun attribute(regex: Regex, attributes: String): String? {
        val match = regex.find(attributes) ?: return null
        return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
    }

    private fun parametersToJson(body: String): JSONObject {
        val args = JSONObject()
        for (match in PARAM_BLOCK.findAll(body)) {
            val name = attribute(NAME_ATTR, match.groupValues[1]) ?: continue
            val raw = match.groupValues[2].trim()
            val isString = !attribute(STRING_ATTR, match.groupValues[1])
                .equals("false", ignoreCase = true)
            args.put(name, coerce(raw, isString))
        }
        return args
    }

    private fun coerce(raw: String, forceString: Boolean): Any {
        if (forceString) return raw
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("{")) {
            runCatching { JSONObject(trimmed) }.getOrNull()?.let { return it }
        }
        if (trimmed.startsWith("[")) {
            runCatching { JSONArray(trimmed) }.getOrNull()?.let { return it }
        }
        if (trimmed.equals("true", ignoreCase = true)) return true
        if (trimmed.equals("false", ignoreCase = true)) return false
        if (trimmed.equals("null", ignoreCase = true)) return JSONObject.NULL
        trimmed.toLongOrNull()?.let { return it }
        trimmed.toDoubleOrNull()?.let { return it }
        return raw
    }

    /** A recipient-style call carries bare arguments, not a `name` object. */
    private fun argumentsFromJson(snippet: String): String {
        val trimmed = snippet.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return "{}"
        val value = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: runCatching { JSONArray(trimmed) }.getOrNull()
            ?: return "{}"
        return value.toString()
    }

    private fun decodeJsonCall(snippet: String): ToolCall? {
        val trimmed = snippet.trim()
        val value: Any = when {
            trimmed.startsWith("{") -> runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
            trimmed.startsWith("[") -> runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
            else -> return null
        }
        return callFromValue(value)
    }

    private fun callFromValue(value: Any?): ToolCall? = when (value) {
        is JSONArray -> (0 until value.length()).firstNotNullOfOrNull { callFromValue(value.opt(it)) }
        is JSONObject -> callFromObject(value)
        else -> null
    }

    private fun callFromObject(obj: JSONObject): ToolCall? {
        val fn = obj.optJSONObject("function")
        val rawName = sequenceOf("name", "tool", "tool_name", "toolName", "recipient")
            .map { obj.optString(it) }
            .firstOrNull { it.isNotBlank() }
            ?: fn?.optString("name")?.takeIf { it.isNotBlank() }
            ?: return null
        val name = rawName.substringAfterLast('.').substringAfterLast('/').trim()
        if (!PLAUSIBLE_NAME.matches(name)) return null
        val rawArgs = firstArguments(obj) ?: fn?.let { firstArguments(it) }
        return ToolCall(name, normalizeArguments(rawArgs))
    }

    private fun firstArguments(obj: JSONObject): Any? =
        sequenceOf("arguments", "parameters", "args", "input", "parameter", "argument")
            .mapNotNull { key ->
                if (!obj.has(key)) null else obj.opt(key)?.takeUnless { it == JSONObject.NULL }
            }
            .firstOrNull()

    private fun normalizeArguments(raw: Any?): String = when (raw) {
        null -> "{}"
        is JSONObject -> raw.toString()
        is JSONArray -> raw.toString()
        is String -> raw.trim().ifBlank { "{}" }
        else -> raw.toString()
    }

    private fun insideWrapper(norm: String, index: Int): Boolean {
        val window = norm.substring(maxOf(0, index - 240), index)
        val open = WRAPPER_OPEN.findAll(window).lastOrNull() ?: return false
        val close = WRAPPER_CLOSE.findAll(window).lastOrNull()
        return close == null || open.range.first > close.range.first
    }

    private fun hasPrefixMarker(norm: String, index: Int): Boolean {
        val window = norm.substring(maxOf(0, index - 80), index)
        return PREFIX_MARKERS.containsMatchIn(window)
    }

    private fun jsonSpans(text: String): List<IntRange> {
        val spans = ArrayList<IntRange>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '{' || c == '[') {
                val end = scanBalanced(text, i)
                if (end > i) {
                    spans += i..end
                    i = end + 1
                    continue
                }
            }
            i++
        }
        return spans
    }

    private fun firstJsonSpanAfter(text: String, from: Int): IntRange? {
        var i = from
        while (i < text.length) {
            val c = text[i]
            if (c == '{' || c == '[') {
                val end = scanBalanced(text, i)
                if (end > i) return i..end
            }
            i++
        }
        return null
    }

    private fun scanBalanced(text: String, start: Int): Int {
        val open = text[start]
        val close = if (open == '{') '}' else ']'
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }
}

// -------------------------------------------------------------- file sandbox

private const val MAX_FILE_BYTES = 256 * 1024
private const val MAX_DOWNLOAD_FILE_BYTES = 1024 * 1024

data class SandboxSummary(
    val fileCount: Int = 0,
    val totalBytes: Long = 0L,
    val revision: Int = 0,
)

data class SandboxEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val updatedAt: Long,
    val childCount: Int = 0,
)

/**
 * Isolated filesystem workspace for a single chat session. Every path is
 * canonicalized and verified to stay within [rootCanonical].
 */
class FileSandbox(rootDir: File) {
    // The directory is created lazily: computing summaries for every chat on
    // startup must not leave a sandbox folder behind for chats that never used one.
    val root: File = rootDir
    val rootCanonical: File = root.canonicalFile

    fun ensureRoot(): File = root.apply { mkdirs() }

    fun resolve(relative: String, allowRoot: Boolean = false): File {
        val cleaned = relative.trim().removePrefix("/").ifEmpty {
            if (allowRoot) "." else ""
        }
        require(cleaned.isNotEmpty()) { "Пустой путь." }
        val candidate = File(root, cleaned).canonicalFile
        val inside = candidate == rootCanonical ||
            candidate.path.startsWith(rootCanonical.path + File.separator)
        require(inside) { "Путь вне песочницы чата: $relative" }
        require(allowRoot || candidate != rootCanonical) { "Укажите путь к файлу, а не корень песочницы." }
        return candidate
    }

    fun resolveForWrite(relative: String): File {
        val cleaned = relative.trim().removePrefix("/")
        require(cleaned.isNotEmpty() && cleaned != ".") { "Укажите имя файла." }
        var file = resolve(cleaned, allowRoot = false)
        require(!file.isDirectory) { "Путь указывает на папку: $relative" }
        file.parentFile?.let { parent ->
            parent.mkdirs()
            val canonicalParent = parent.canonicalFile
            require(
                canonicalParent == rootCanonical ||
                    canonicalParent.path.startsWith(rootCanonical.path + File.separator),
            ) { "Путь вне песочницы чата: $relative" }
        }
        file = resolve(cleaned, allowRoot = false)
        return file
    }

    fun relative(file: File): String =
        runCatching {
            file.canonicalFile.relativeTo(rootCanonical).path.replace('\\', '/')
        }.getOrDefault(file.name).ifEmpty { "." }

    fun listEntries(relativeDir: String = "."): List<SandboxEntry> {
        val dir = resolve(relativeDir.ifBlank { "." }, allowRoot = true)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val children = dir.listFiles().orEmpty()
        return children.sortedWith(
            compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) },
        ).map { child ->
            val rel = relative(child)
            val count = if (child.isDirectory) child.listFiles()?.size ?: 0 else 0
            SandboxEntry(
                name = child.name,
                relativePath = rel,
                isDirectory = child.isDirectory,
                sizeBytes = if (child.isFile) child.length() else 0L,
                updatedAt = child.lastModified(),
                childCount = count,
            )
        }
    }

    fun computeSummary(revision: Int = 0): SandboxSummary {
        if (!root.exists()) return SandboxSummary(0, 0L, revision)
        var files = 0
        var bytes = 0L
        root.walkTopDown().maxDepth(12).forEach { f ->
            if (f.isFile) {
                files++
                bytes += f.length()
            }
        }
        return SandboxSummary(fileCount = files, totalBytes = bytes, revision = revision)
    }

    companion object {
        fun isLikelyText(file: File): Boolean {
            if (!file.isFile) return false
            val len = min(file.length(), 4096L).toInt()
            if (len == 0) return true
            val sample = ByteArray(len)
            val read = file.inputStream().use { it.read(sample) }
            for (i in 0 until read) {
                if (sample[i].toInt() == 0) return false
            }
            return true
        }
    }
}

/**
 * Manages per-chat sandboxes under `files/sandboxes/<sessionId>/`.
 */
class SandboxManager(private val filesDir: File) {
    val sandboxesRoot: File = File(filesDir, "sandboxes").apply { mkdirs() }

    fun sanitizeSessionId(sessionId: String?): String {
        val raw = sessionId?.trim().orEmpty()
        val safe = raw.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        return if (safe.isBlank() || safe == "." || safe == "..") "default" else safe
    }

    fun forSession(sessionId: String?): FileSandbox {
        val dir = File(sandboxesRoot, sanitizeSessionId(sessionId))
        return FileSandbox(dir)
    }

    fun migrateLegacyIfNeeded(targetSessionId: String?) {
        val legacy = File(filesDir, "sandbox")
        if (!legacy.exists() || !legacy.isDirectory) return
        val children = legacy.listFiles().orEmpty()
        if (children.isNotEmpty()) {
            val target = forSession(targetSessionId).ensureRoot()
            for (child in children) {
                val dest = File(target, child.name)
                if (!dest.exists()) {
                    runCatching { child.copyRecursively(dest, overwrite = false) }
                }
            }
        }
        runCatching { legacy.deleteRecursively() }
    }

    fun deleteSessionSandbox(sessionId: String?) {
        if (sessionId.isNullOrBlank()) return
        val dir = File(sandboxesRoot, sanitizeSessionId(sessionId))
        if (dir.exists()) {
            runCatching { dir.deleteRecursively() }
        }
    }

    fun cleanupOrphans(keepSessionIds: Set<String>) {
        val allowed = keepSessionIds.map(::sanitizeSessionId).toSet()
        for (dir in sandboxesRoot.listFiles().orEmpty()) {
            if (dir.name !in allowed) {
                runCatching { dir.deleteRecursively() }
            }
        }
    }
}

// ------------------------------------------------------------------ registry

class ToolRegistry(
    private val context: Context? = null,
    val sandboxManager: SandboxManager = SandboxManager(
        context?.filesDir ?: File(System.getProperty("java.io.tmpdir"), "llamaport-test"),
    ),
) {
    companion object {
        val DEFAULT_ENABLED_TOOLS: Set<String> = linkedSetOf(
            RunPythonTool.NAME,
            "list_dir",
            "read_file",
            "write_file",
            "edit_file",
            "search_files",
            "delete_file",
            "move_file",
            "get_time",
        )
    }

    private val primaryTools: List<Tool> by lazy {
        listOf(
            RunPythonTool(context),
            ListDirTool(),
            ReadFileTool(),
            WriteFileTool(),
            EditFileTool(),
            SearchFilesTool(),
            DeleteFileTool(),
            MoveFileTool(),
            TimeTool(),
            HttpGetTool(),
        )
    }

    private val all: Map<String, Tool> by lazy {
        val legacy = listOf(
            CalculatorTool(),
            NotesTool(),
        )
        (primaryTools + legacy).associateBy { it.name }
    }

    fun enabledTools(settings: Settings): List<Tool> {
        if (!settings.toolsEnabled) return emptyList()
        return primaryTools.filter { tool ->
            tool.name in settings.enabledTools &&
                (tool.name != "http_get" || settings.httpToolEnabled)
        }
    }

    fun allToolNames(): List<String> = primaryTools.map { it.name }

    fun prompt(settings: Settings): String {
        val tools = enabledTools(settings)
        if (tools.isEmpty()) return ""
        return buildString {
            appendLine("You have an isolated agent workspace (file sandbox + Python 3.12) for this chat.")
            appendLine("All file tools and run_python share the same chat sandbox directory.")
            appendLine("To call a tool, output exactly one block:")
            appendLine("<tool_call>{\"name\":\"tool_name\",\"arguments\":{...}}</tool_call>")
            appendLine("Example: <tool_call>{\"name\":\"run_python\",\"arguments\":{\"code\":\"import math\\nprint(math.factorial(10))\"}}\u003c/tool_call>")
            appendLine("Use at most one tool per reply. After receiving the tool result, you may call another tool or write the final answer. Never invent tool output.")
            appendLine("Available tools:")
            for (tool in tools) {
                appendLine("- ${tool.name}: ${tool.summary}")
            }
        }
    }

    /**
     * OpenAI-style `tools` array for APIs with native function calling. Built
     * from the same enabled set as the text protocol, so both paths stay in sync.
     */
    fun toolsSchema(settings: Settings): JSONArray {
        val array = JSONArray()
        for (tool in enabledTools(settings)) {
            array.put(
                JSONObject().apply {
                    put("type", "function")
                    put(
                        "function",
                        JSONObject().apply {
                            put("name", tool.name)
                            put("description", tool.summary)
                            put("parameters", tool.parameters)
                        },
                    )
                },
            )
        }
        return array
    }

    suspend fun execute(
        call: ToolCall,
        settings: Settings,
        sessionId: String? = null,
        sandboxOverride: FileSandbox? = null,
        allowRunPython: Boolean = true,
    ): ToolExecution {
        if (!settings.toolsEnabled) {
            return ToolExecution("Инструменты отключены в настройках.", isError = true)
        }
        val effectiveName = when (call.name) {
            "python", "py" -> RunPythonTool.NAME
            "ls" -> "list_dir"
            "grep", "find_files" -> "search_files"
            "rm" -> "delete_file"
            "mv", "rename_file" -> "move_file"
            else -> call.name
        }
        val isLegacyFallback = effectiveName == "calculator" || effectiveName == "notes"
        if (!isLegacyFallback && effectiveName !in settings.enabledTools) {
            return ToolExecution("Инструмент «$effectiveName» отключён в настройках.", isError = true)
        }
        if (!allowRunPython && effectiveName == RunPythonTool.NAME) {
            return ToolExecution("run_python нельзя рекурсивно вызывать из run_python.", isError = true)
        }
        if (effectiveName == "http_get" && !settings.httpToolEnabled) {
            return ToolExecution("http_get выключен в настройках.", isError = true)
        }
        val tool = all[effectiveName]
            ?: return ToolExecution("Неизвестный инструмент «${call.name}».", isError = true)
        val args = try {
            JSONObject(call.arguments.ifBlank { "{}" })
        } catch (t: Throwable) {
            return ToolExecution("Аргументы инструмента должны быть JSON-объектом: ${t.message}", isError = true)
        }
        val sandbox = sandboxOverride ?: sandboxManager.forSession(sessionId)
        val timeoutMs = if (effectiveName == RunPythonTool.NAME) 15_000L else 12_000L
        return try {
            val result = withTimeout(timeoutMs) {
                tool.execute(args, ToolRunContext(settings, this@ToolRegistry, sandbox, sessionId))
            }
            ToolExecution(result)
        } catch (t: Throwable) {
            runCatching { Log.w("ToolRegistry", "tool $effectiveName failed", t) }
            ToolExecution(t.message ?: t.toString(), isError = true)
        }
    }
}

// --------------------------------------------------------------------- tools

class TimeTool : Tool {
    override val parameters: JSONObject = schema()

    override val name = "get_time"
    override val summary = "{} — текущие дата, время и часовой пояс устройства."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val now = Date()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.getDefault())
        return "${fmt.format(now)} (epoch ${now.time / 1000})"
    }
}

class ListDirTool : Tool {
    override val parameters: JSONObject = schema(
        "path" to "Путь к папке внутри песочницы чата; \".\" — корень.",
        "recursive" to "Показывать вложенные файлы и папки (по умолчанию true).",
        types = mapOf("recursive" to "boolean"),
    )

    override val name = "list_dir"
    override val summary = "{\"path\":\".\",\"recursive\":true} — список файлов и папок в песочнице чата."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val sandbox = context.sandbox
        val relPath = args.optString("path").ifBlank { "." }
        val recursive = args.optBoolean("recursive", true)
        val dir = sandbox.resolve(relPath, allowRoot = true)
        if (!dir.exists()) {
            return if (dir == sandbox.rootCanonical) {
                "(песочница пуста)"
            } else {
                "(папка не существует: $relPath)"
            }
        }
        require(dir.isDirectory) { "Это не папка: ${sandbox.relative(dir)}" }

        val entries = ArrayList<File>()
        if (recursive) {
            dir.walkTopDown()
                .maxDepth(8)
                .filter { it != dir }
                .sortedWith(compareBy { sandbox.relative(it).lowercase(Locale.ROOT) })
                .take(200)
                .forEach { entries += it }
        } else {
            dir.listFiles()?.sortedWith(
                compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) },
            )?.take(200)?.forEach { entries += it }
        }

        if (entries.isEmpty()) return "(песочница пуста)"
        return buildString {
            for (entry in entries) {
                val rel = sandbox.relative(entry)
                if (entry.isDirectory) {
                    append("[dir]  ").append(rel).append('/')
                } else {
                    append("[file] ").append(rel).append(" (").append(entry.length()).append(" байт")
                    if (entry.length() <= MAX_FILE_BYTES && FileSandbox.isLikelyText(entry)) {
                        val lines = runCatching { entry.readLines(Charsets.UTF_8).size }.getOrNull()
                        if (lines != null) append(", ").append(lines).append(" стр.")
                    }
                    append(')')
                }
                append('\n')
            }
        }.trimEnd()
    }
}

class ReadFileTool : Tool {
    override val parameters: JSONObject = schema(
        "path" to "Путь к файлу внутри песочницы чата.",
        "offset" to "Первая строка диапазона (с 1). Без него файл читается целиком.",
        "limit" to "Сколько строк вернуть (по умолчанию 200, максимум 2000).",
        types = mapOf("offset" to "integer", "limit" to "integer"),
        required = listOf("path"),
    )

    override val name = "read_file"
    override val summary = "{\"path\":\"main.py\",\"offset\":1,\"limit\":200} — прочитать файл из песочницы (до 256 КБ; offset и limit — строки с 1)."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val sandbox = context.sandbox
        val path = args.optString("path").ifBlank { args.optString("file") }
        val file = sandbox.resolve(path)
        require(file.exists()) { "Файл не найден: ${sandbox.relative(file)}" }
        require(file.isFile) { "Это папка, а не файл: ${sandbox.relative(file)}" }
        require(file.length() <= MAX_FILE_BYTES) {
            "Файл больше 256 КБ (${file.length()} байт). Обработайте его через run_python."
        }
        require(FileSandbox.isLikelyText(file)) {
            "Бинарный файл (${file.length()} байт): ${sandbox.relative(file)}. Используйте run_python для чтения бинарных данных или SQLite."
        }
        val text = file.readText(Charsets.UTF_8)
        val hasRange = args.has("offset") || args.has("limit") || args.optBoolean("numbered", false)
        if (!hasRange) return text

        val lines = text.lines()
        if (lines.isEmpty()) return "(пустой файл)"
        val offset = args.optInt("offset", 1).coerceAtLeast(1)
        val limit = args.optInt("limit", 200).coerceIn(1, 2000)
        val startIdx = (offset - 1).coerceAtMost(lines.size)
        val endIdx = (startIdx + limit).coerceAtMost(lines.size)
        if (startIdx >= lines.size) {
            return "(offset $offset за пределами файла: всего ${lines.size} строк)"
        }
        return buildString {
            appendLine("[${sandbox.relative(file)} · строки ${startIdx + 1}..$endIdx из ${lines.size}]")
            for (i in startIdx until endIdx) {
                append(i + 1).append(": ").appendLine(lines[i])
            }
        }.trimEnd()
    }
}

class WriteFileTool : Tool {
    override val parameters: JSONObject = schema(
        "path" to "Путь к файлу внутри песочницы чата; вложенные папки создаются автоматически.",
        "content" to "Новое содержимое файла.",
        "append" to "Дописать в конец вместо перезаписи (по умолчанию false).",
        types = mapOf("append" to "boolean"),
        required = listOf("path", "content"),
    )

    override val name = "write_file"
    override val summary = "{\"path\":\"main.py\",\"content\":\"...\",\"append\":false} — записать или дополнить файл в песочнице (до 256 КБ)."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val sandbox = context.sandbox
        val path = args.optString("path").ifBlank { args.optString("file") }
        val content = args.optString("content")
        val append = args.optBoolean("append", false)
        val file = sandbox.resolveForWrite(path)
        val updated = if (append && file.exists()) {
            file.readText(Charsets.UTF_8) + content
        } else {
            content
        }
        val bytes = updated.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_FILE_BYTES) { "Содержимое превышает 256 КБ." }
        file.writeBytes(bytes)
        val lineCount = if (updated.isEmpty()) 0 else updated.lines().size
        val verb = if (append) "Дополнено" else "Записано"
        return "$verb ${bytes.size} байт ($lineCount стр.) в ${sandbox.relative(file)}"
    }
}

class EditFileTool : Tool {
    override val parameters: JSONObject = schema(
        "path" to "Путь к файлу внутри песочницы чата.",
        "old_text" to "Точный фрагмент, который нужно заменить (уникальный, если replace_all=false).",
        "new_text" to "Текст замены; пустая строка удаляет фрагмент.",
        "replace_all" to "Заменить все вхождения (по умолчанию false).",
        types = mapOf("replace_all" to "boolean"),
        required = listOf("path", "old_text", "new_text"),
    )

    override val name = "edit_file"
    override val summary = "{\"path\":\"main.py\",\"old_text\":\"...\",\"new_text\":\"...\",\"replace_all\":false} — точечно заменить фрагмент текста в файле песочницы."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val sandbox = context.sandbox
        val path = args.optString("path").ifBlank { args.optString("file") }
        val oldText = args.optString("old_text").ifEmpty {
            args.optString("old_string").ifEmpty { args.optString("search") }
        }
        val newText = when {
            args.has("new_text") -> args.optString("new_text")
            args.has("new_string") -> args.optString("new_string")
            args.has("replace") -> args.optString("replace")
            else -> ""
        }
        val replaceAll = args.optBoolean("replace_all", false)

        require(oldText.isNotEmpty()) { "Укажите непустой old_text для замены." }
        val file = sandbox.resolve(path)
        require(file.exists() && file.isFile) { "Файл не найден: ${sandbox.relative(file)}" }
        require(file.length() <= MAX_FILE_BYTES) { "Файл превышает 256 КБ." }

        val content = file.readText(Charsets.UTF_8)
        val occurrences = countOccurrences(content, oldText)
        require(occurrences > 0) {
            "Фрагмент old_text не найден в ${sandbox.relative(file)}. Проверьте точное содержимое через read_file."
        }
        if (!replaceAll && occurrences > 1) {
            throw IllegalArgumentException(
                "Фрагмент old_text встречается $occurrences раз(а) в ${sandbox.relative(file)}. " +
                    "Добавьте соседние строки для однозначности или укажите \"replace_all\":true.",
            )
        }
        val updated = if (replaceAll) {
            content.replace(oldText, newText)
        } else {
            content.replaceFirst(oldText, newText)
        }
        val bytes = updated.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_FILE_BYTES) { "Результирующий файл превышает 256 КБ." }
        file.writeBytes(bytes)
        val replacedCount = if (replaceAll) occurrences else 1
        return "Обновлён ${sandbox.relative(file)} (замен: $replacedCount, размер: ${bytes.size} байт)"
    }

    private fun countOccurrences(text: String, needle: String): Int {
        var count = 0
        var idx = 0
        while (true) {
            val found = text.indexOf(needle, idx)
            if (found < 0) break
            count++
            idx = found + needle.length.coerceAtLeast(1)
        }
        return count
    }
}

class SearchFilesTool : Tool {
    override val parameters: JSONObject = schema(
        "query" to "Строка или регулярное выражение для поиска по содержимому и именам файлов.",
        "path" to "Где искать: папка внутри песочницы (по умолчанию \".\").",
        "glob" to "Фильтр по имени файла, например \"*.py\".",
        required = listOf("query"),
    )

    override val name = "search_files"
    override val summary = "{\"query\":\"def \",\"path\":\".\",\"glob\":\"*.py\"} — поиск по именам и содержимому файлов в песочнице."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val sandbox = context.sandbox
        val query = args.optString("query").ifBlank {
            args.optString("pattern").ifBlank { args.optString("text") }
        }
        require(query.isNotBlank()) { "Укажите query для поиска." }
        val relPath = args.optString("path").ifBlank { "." }
        val glob = args.optString("glob").trim()
        val rootDir = sandbox.resolve(relPath, allowRoot = true)
        if (!rootDir.exists()) return "(путь не найден: $relPath)"

        val globRegex = if (glob.isNotEmpty()) globToRegex(glob) else null
        val contentRegex = runCatching { Regex(query, RegexOption.IGNORE_CASE) }.getOrNull()

        val matches = ArrayList<String>()
        val files = if (rootDir.isFile) {
            sequenceOf(rootDir)
        } else {
            rootDir.walkTopDown().maxDepth(10).filter { it.isFile }
        }

        for (file in files) {
            if (matches.size >= 100) break
            val rel = sandbox.relative(file)
            if (globRegex != null && !globRegex.matches(file.name) && !globRegex.matches(rel)) {
                continue
            }
            if (rel.contains(query, ignoreCase = true)) {
                matches += "[имя файла] $rel"
            }
            if (file.length() <= MAX_FILE_BYTES && FileSandbox.isLikelyText(file)) {
                val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull().orEmpty()
                for ((idx, line) in lines.withIndex()) {
                    if (matches.size >= 100) break
                    val hit = contentRegex?.containsMatchIn(line)
                        ?: line.contains(query, ignoreCase = true)
                    if (hit) {
                        matches += "$rel:${idx + 1}: ${line.trim().take(200)}"
                    }
                }
            }
        }
        return if (matches.isEmpty()) {
            "Совпадений для «$query» не найдено."
        } else {
            matches.joinToString("\n")
        }
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        for (ch in glob) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.', '(', ')', '+', '|', '^', '$', '@', '%', '[', ']', '{', '}', '\\' ->
                    sb.append('\\').append(ch)
                else -> sb.append(ch)
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }
}

class DeleteFileTool : Tool {
    override val parameters: JSONObject = schema(
        "path" to "Путь к файлу или папке внутри песочницы чата.",
        required = listOf("path"),
    )

    override val name = "delete_file"
    override val summary = "{\"path\":\"temp.txt\"} — удалить файл или папку из песочницы чата."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val sandbox = context.sandbox
        val path = args.optString("path").ifBlank { args.optString("file") }
        val target = sandbox.resolve(path, allowRoot = false)
        require(target.exists()) { "Не найдено: ${sandbox.relative(target)}" }
        val rel = sandbox.relative(target)
        val isDir = target.isDirectory
        val ok = target.deleteRecursively()
        require(ok) { "Не удалось удалить $rel" }
        return if (isDir) "Удалена папка $rel/" else "Удалён файл $rel"
    }
}

class MoveFileTool : Tool {
    override val parameters: JSONObject = schema(
        "from" to "Текущий путь файла или папки.",
        "to" to "Новый путь внутри песочницы чата.",
        required = listOf("from", "to"),
    )

    override val name = "move_file"
    override val summary = "{\"from\":\"a.py\",\"to\":\"src/b.py\"} — переименовать или переместить файл/папку в песочнице."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val sandbox = context.sandbox
        val fromPath = args.optString("from").ifBlank {
            args.optString("source").ifBlank { args.optString("path") }
        }
        val toPath = args.optString("to").ifBlank {
            args.optString("destination").ifBlank { args.optString("new_path") }
        }
        require(fromPath.isNotBlank() && toPath.isNotBlank()) { "Укажите поля from и to." }
        val src = sandbox.resolve(fromPath, allowRoot = false)
        require(src.exists()) { "Исходный путь не найден: ${sandbox.relative(src)}" }
        var dst = sandbox.resolve(toPath, allowRoot = false)
        dst.parentFile?.let { parent ->
            parent.mkdirs()
            val canonicalParent = parent.canonicalFile
            require(
                canonicalParent == sandbox.rootCanonical ||
                    canonicalParent.path.startsWith(sandbox.rootCanonical.path + File.separator),
            ) { "Целевой путь вне песочницы." }
        }
        dst = sandbox.resolve(toPath, allowRoot = false)
        require(src.canonicalPath != dst.canonicalPath) { "Исходный и целевой пути совпадают." }
        if (dst.exists()) {
            require(!dst.isDirectory) { "Целевой путь уже существует и является папкой: ${sandbox.relative(dst)}" }
            dst.delete()
        }
        val moved = src.renameTo(dst) || runCatching {
            src.copyRecursively(dst, overwrite = true) && src.deleteRecursively()
        }.getOrDefault(false)
        require(moved) { "Не удалось переместить ${sandbox.relative(src)} в ${sandbox.relative(dst)}" }
        return "Перемещено: ${sandbox.relative(src)} → ${sandbox.relative(dst)}"
    }
}

class CalculatorTool : Tool {
    override val parameters: JSONObject = schema(
        "expression" to "Арифметическое выражение, например \"2+2*3\".",
        required = listOf("expression"),
    )

    override val name = "calculator"
    override val summary = "{\"expression\":\"2+2*3\"} — арифметика."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val expression = args.optString("expression").ifBlank {
            args.optString("expr").ifBlank { args.optString("query") }
        }
        require(expression.isNotBlank()) { "Укажите expression." }
        require(expression.length <= 500) { "Слишком длинное выражение." }
        val value = Calculator.evaluate(expression)
        require(value.isFinite()) { "Результат не является конечным числом." }
        val pretty = BigDecimal(value).round(MathContext(12)).stripTrailingZeros().toPlainString()
        return "$expression = $pretty"
    }
}

class NotesTool : Tool {
    override val parameters: JSONObject = schema(
        "action" to "add, list или clear.",
        "text" to "Текст заметки для action=add.",
        required = listOf("action"),
    )

    override val name = "notes"
    override val summary = "{\"action\":\"add|list|clear\",\"text\":\"...\"} — заметки в notes.md."
    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val file = context.sandbox.resolveForWrite("notes.md")
        val action = args.optString("action", "add").lowercase(Locale.ROOT)
        return when (action) {
            "add", "append" -> {
                val text = args.optString("text")
                require(text.isNotBlank()) { "Укажите text." }
                val current = if (file.exists()) file.readText(Charsets.UTF_8) else ""
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
                val updated = current + "- [$stamp] $text\n"
                val bytes = updated.toByteArray(Charsets.UTF_8)
                require(bytes.size <= MAX_FILE_BYTES) { "Заметки превысили 256 КБ." }
                file.writeBytes(bytes)
                "Добавлено в notes.md"
            }
            "list", "read" -> if (file.exists()) file.readText(Charsets.UTF_8) else "(заметок нет)"
            "clear" -> {
                file.writeText("")
                "Заметки очищены"
            }
            else -> "Неизвестное действие: $action"
        }
    }
}

class HttpGetTool : Tool {
    override val parameters: JSONObject = schema(
        "url" to "Публичный http(s)-адрес.",
        "save_to" to "Необязательный путь в песочнице; тело ответа сохранится в файл (до 1 МБ).",
        required = listOf("url"),
    )

    override val name = "http_get"
    override val summary = "{\"url\":\"https://example.com\",\"save_to\":\"data.json\"} — HTTP(S) GET-запрос (ответ до 64 КБ в чат или сохранение в save_to в песочнице до 1 МБ)."

    override suspend fun execute(args: JSONObject, context: ToolRunContext): String = withContext(Dispatchers.IO) {
        val raw = args.optString("url")
        val saveTo = args.optString("save_to").trim()
        require(raw.isNotBlank()) { "Укажите url." }
        var url = validatePublicUrl(raw)
        var redirects = 0
        val maxBytes = if (saveTo.isNotEmpty()) MAX_DOWNLOAD_FILE_BYTES else 64 * 1024
        while (true) {
            val connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                instanceFollowRedirects = false
                useCaches = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", "LlamaPort/1.0 (Android)")
                setRequestProperty("Accept", "text/*,application/json;q=0.9,*/*;q=0.8")
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if (location != null && redirects < 3) {
                        redirects++
                        url = validatePublicUrl(URL(url, location).toString())
                        continue
                    }
                }
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                var truncated = false
                val rawBytes = stream?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (total + n > maxBytes) {
                            out.write(buffer, 0, maxBytes - total)
                            total = maxBytes
                            truncated = true
                            break
                        }
                        out.write(buffer, 0, n)
                        total += n
                    }
                    out.toByteArray()
                } ?: ByteArray(0)

                if (saveTo.isNotEmpty() && code in 200..299) {
                    val file = context.sandbox.resolveForWrite(saveTo)
                    file.writeBytes(rawBytes)
                    val preview = rawBytes.take(1024).toByteArray().toString(Charsets.UTF_8)
                    val truncNote = if (truncated) " (обрезано до 1 МБ)" else ""
                    return@withContext "HTTP $code · сохранено ${rawBytes.size} байт в ${context.sandbox.relative(file)}$truncNote\nПревью:\n$preview"
                }

                val body = rawBytes.toString(Charsets.UTF_8) + if (truncated) "\n[truncated]" else ""
                return@withContext "HTTP $code\n$body"
            } finally {
                connection.disconnect()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        ""
    }

    private fun validatePublicUrl(raw: String): URL {
        val url = URL(raw)
        val scheme = url.protocol.lowercase(Locale.ROOT)
        require(scheme == "http" || scheme == "https") { "Разрешены только http и https." }
        val host = url.host
        require(host.isNotBlank()) { "Некорректный URL." }
        val addresses = InetAddress.getAllByName(host)
        require(addresses.isNotEmpty() && addresses.none { isPrivateAddress(it) }) {
            "Запросы к локальным и приватным адресам запрещены."
        }
        return url
    }

    private fun isPrivateAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        if (bytes.size == 4) {
            val first = bytes[0].toInt() and 0xff
            val second = bytes[1].toInt() and 0xff
            if (first == 10) return true
            if (first == 172 && second in 16..31) return true
            if (first == 192 && second == 168) return true
            if (first == 100 && second in 64..127) return true
            if (first == 169 && second == 254) return true
            if (first == 127) return true
            if (first == 0) return true
        } else if (bytes.size == 16) {
            val first = bytes[0].toInt() and 0xff
            if (first and 0xfe == 0xfc) return true
        }
        return false
    }
}

// ------------------------------------------------------------ Python 3.12 runtime

class RunPythonTool(private val appContext: Context?) : Tool {
    override val parameters: JSONObject = schema(
        "code" to "Код Python 3.12 для выполнения в папке песочницы чата.",
        "file" to "Путь к существующему .py-файлу в песочнице (альтернатива code).",
        "args" to "Аргументы командной строки для sys.argv.",
        types = mapOf("args" to "array"),
    )

    companion object {
        const val NAME = "run_python"
        private const val MAX_RESULT_BYTES = 16 * 1024
        private const val TIMEOUT_SECONDS = 12L
    }

    override val name = NAME
    override val summary =
        "{\"code\":\"print(2+2)\"} или {\"file\":\"main.py\",\"args\":[]} — выполнить Python 3.12 в рабочей папке этого чата (stdlib, math, statistics, json, csv, sqlite3, re, datetime, pathlib, файлы песочницы, tool(name, args))."

    override suspend fun execute(args: JSONObject, context: ToolRunContext): String {
        val ctx = appContext
            ?: throw IllegalStateException("Python runtime требует Android Context.")
        val code = args.optString("code").ifBlank { args.optString("script") }
        val file = args.optString("file").ifBlank { args.optString("path") }.trim()
        require(code.isNotBlank() || file.isNotBlank()) {
            "Укажите поле \"code\" (код на Python) или \"file\" (путь к .py файлу в песочнице)."
        }
        require(code.length <= 128 * 1024) { "Код превышает 128 КБ." }

        val resolvedRel = if (file.isNotEmpty()) {
            val target = context.sandbox.resolve(file)
            require(target.exists() && target.isFile) {
                "Файл не найден в песочнице: ${context.sandbox.relative(target)}"
            }
            context.sandbox.relative(target)
        } else {
            ""
        }

        val argvArray = JSONArray()
        argvArray.put(resolvedRel)
        val rawArgs = args.opt("args")
        when (rawArgs) {
            is JSONArray -> {
                for (i in 0 until rawArgs.length()) {
                    argvArray.put(rawArgs.optString(i))
                }
            }
            is String -> if (rawArgs.isNotBlank()) argvArray.put(rawArgs)
        }

        val outcome = PythonRuntime.run(
            appContext = ctx,
            sandbox = context.sandbox,
            code = code,
            fileRel = resolvedRel,
            argvJson = argvArray.toString(),
            toolContext = context,
            timeoutSeconds = TIMEOUT_SECONDS,
        )
        val body = outcome.output.ifBlank { if (outcome.ok) "(нет вывода)" else "Ошибка Python" }
        return if (outcome.ok) {
            truncateUtf8(body, MAX_RESULT_BYTES)
        } else {
            throw IllegalStateException("Ошибка Python:\n${truncateUtf8(body, MAX_RESULT_BYTES)}")
        }
    }
}

data class PythonOutcome(
    val ok: Boolean,
    val output: String,
    val durationMs: Long,
)

object PythonRuntime {
    private const val RUNTIME_VERSION = "3.12.12-0"
    private val initLock = Any()
    @Volatile
    private var initialized = false

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cpython-312").apply { isDaemon = true }
    }

    private fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(initLock) {
            if (initialized) return
            val runtimeDir = File(context.filesDir, "python-runtime/$RUNTIME_VERSION")
            val stdlibZip = File(runtimeDir, "stdlib.zip")
            val dynloadDir = File(runtimeDir, "lib-dynload")
            val stampFile = File(runtimeDir, ".ready")

            if (!stampFile.exists() || !stdlibZip.exists() || !dynloadDir.exists()) {
                // Clean stale versions if any.
                File(context.filesDir, "python-runtime").listFiles()?.forEach { dir ->
                    if (dir.name != RUNTIME_VERSION) runCatching { dir.deleteRecursively() }
                }
                runtimeDir.mkdirs()
                dynloadDir.mkdirs()

                context.assets.open("python/stdlib.zip").use { input ->
                    stdlibZip.outputStream().use { output -> input.copyTo(output) }
                }
                context.assets.open("python/lib-dynload.zip").use { raw ->
                    ZipInputStream(raw).use { zis ->
                        while (true) {
                            val entry = zis.nextEntry ?: break
                            if (!entry.isDirectory) {
                                val outName = File(entry.name).name
                                val outFile = File(dynloadDir, outName)
                                outFile.outputStream().use { out -> zis.copyTo(out) }
                                outFile.setReadable(true, true)
                                outFile.setExecutable(true, true)
                            }
                            zis.closeEntry()
                        }
                    }
                }
                stampFile.writeText(RUNTIME_VERSION, Charsets.UTF_8)
            }

            val ok = PythonBridge.nativeInit(
                stdlibZip = stdlibZip.absolutePath,
                dynloadDir = dynloadDir.absolutePath,
                runtimeDir = runtimeDir.absolutePath,
            )
            check(ok) { "Не удалось инициализировать CPython 3.12." }
            initialized = true
        }
    }

    suspend fun run(
        appContext: Context,
        sandbox: FileSandbox,
        code: String,
        fileRel: String = "",
        argvJson: String = "[\"\"]",
        toolContext: ToolRunContext? = null,
        timeoutSeconds: Long = 12L,
    ): PythonOutcome = withContext(Dispatchers.IO) {
        sandbox.ensureRoot()
        val startedAt = System.currentTimeMillis()
        try {
            ensureInitialized(appContext)
            val host = toolContext?.let { PythonHost(it) }
            val timeoutMs = timeoutSeconds * 1000L
            val future = executor.submit<String> {
                PythonBridge.nativeEval(
                    host = host,
                    sandboxDir = sandbox.rootCanonical.absolutePath,
                    code = code,
                    fileRel = fileRel,
                    argvJson = argvJson,
                    timeoutMs = timeoutMs,
                )
            }
            val raw = try {
                future.get(timeoutSeconds + 2L, TimeUnit.SECONDS)
            } catch (t: TimeoutException) {
                PythonBridge.nativeCancel()
                runCatching { future.get(2L, TimeUnit.SECONDS) }.getOrElse {
                    JSONObject()
                        .put("ok", false)
                        .put("error", "Выполнение Python прервано по таймауту ($timeoutSeconds с).")
                        .toString()
                }
            }
            val obj = JSONObject(raw)
            val ok = obj.optBoolean("ok", false)
            val text = if (ok) obj.optString("output") else obj.optString("error")
            PythonOutcome(
                ok = ok,
                output = text,
                durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L),
            )
        } catch (t: Throwable) {
            Log.w("PythonRuntime", "Python run failed", t)
            PythonOutcome(
                ok = false,
                output = t.message ?: t.toString(),
                durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L),
            )
        }
    }

    fun cancelCurrent() {
        runCatching { PythonBridge.nativeCancel() }
    }
}

class PythonHost(private val context: ToolRunContext) {
    @Suppress("unused") // called from native code
    fun callTool(name: String, args: String): String {
        return try {
            if (name == RunPythonTool.NAME || name == "python") {
                JSONObject()
                    .put("ok", false)
                    .put("error", "run_python нельзя вызывать рекурсивно из Python.")
                    .toString()
            } else {
                val result = runBlocking {
                    context.registry.execute(
                        call = ToolCall(name, args),
                        settings = context.settings,
                        sessionId = context.sessionId,
                        sandboxOverride = context.sandbox,
                        allowRunPython = false,
                    )
                }
                JSONObject()
                    .put("ok", !result.isError)
                    .put(if (result.isError) "error" else "result", result.text)
                    .toString()
            }
        } catch (t: Throwable) {
            JSONObject().put("ok", false).put("error", t.message ?: t.toString()).toString()
        }
    }
}

object PythonBridge {
    init {
        System.loadLibrary("crypto_python")
        System.loadLibrary("ssl_python")
        System.loadLibrary("sqlite3_python")
        System.loadLibrary("python3.12")
        System.loadLibrary("python-jni")
    }

    @JvmStatic
    external fun nativeInit(stdlibZip: String, dynloadDir: String, runtimeDir: String): Boolean

    @JvmStatic
    external fun nativeEval(
        host: Any?,
        sandboxDir: String,
        code: String,
        fileRel: String,
        argvJson: String,
        timeoutMs: Long,
    ): String

    @JvmStatic
    external fun nativeCancel()
}

private fun truncateUtf8(text: String, maxBytes: Int): String {
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return text
    var end = maxBytes
    while (end > 0 && (bytes[end].toInt() and 0xc0) == 0x80) end--
    return String(bytes, 0, end, Charsets.UTF_8) + "\n[truncated]"
}

// ---------------------------------------------------------------- calculator

object Calculator {
    fun evaluate(expression: String): Double {
        val parser = Parser(expression)
        val value = parser.parse()
        require(value.isFinite()) { "Результат не является конечным числом." }
        return value
    }

    private class Parser(private val source: String) {
        private var pos = 0
        private var depth = 0

        fun parse(): Double {
            val value = expression()
            skipSpace()
            require(pos == source.length) { "Неожиданный символ: '${source[pos]}'" }
            return value
        }

        private fun expression(): Double {
            var value = term()
            while (true) {
                skipSpace()
                when {
                    take('+') -> value += term()
                    take('-') -> value -= term()
                    else -> return value
                }
            }
        }

        private fun term(): Double {
            var value = unary()
            while (true) {
                skipSpace()
                when {
                    take('*') -> value *= unary()
                    take('/') -> {
                        val divisor = unary()
                        require(divisor != 0.0) { "Деление на ноль." }
                        value /= divisor
                    }
                    take('%') -> {
                        val divisor = unary()
                        require(divisor != 0.0) { "Деление на ноль." }
                        value %= divisor
                    }
                    else -> return value
                }
            }
        }

        private fun unary(): Double {
            skipSpace()
            if (take('+')) return unary()
            if (take('-')) return -unary()
            return power()
        }

        private fun power(): Double {
            val base = atom()
            skipSpace()
            if (take('^')) {
                return base.pow(unary())
            }
            return base
        }

        private fun atom(): Double {
            if (++depth > 64) throw IllegalArgumentException("Слишком глубокая вложенность.")
            try {
                skipSpace()
                if (take('(')) {
                    val value = expression()
                    skipSpace()
                    require(take(')')) { "Ожидалась ')'" }
                    return value
                }
                if (pos < source.length && (source[pos].isDigit() || source[pos] == '.')) {
                    return number()
                }
                val identifier = identifier()
                if (identifier.isEmpty()) {
                    throw IllegalArgumentException("Ожидалось число или функция.")
                }
                skipSpace()
                if (take('(')) {
                    val values = ArrayList<Double>()
                    skipSpace()
                    if (!take(')')) {
                        while (true) {
                            values += expression()
                            skipSpace()
                            if (take(')')) break
                            require(take(',')) { "Ожидалась ',' или ')'" }
                        }
                    }
                    return applyFunction(identifier.lowercase(Locale.ROOT), values)
                }
                return when (identifier.lowercase(Locale.ROOT)) {
                    "pi" -> Math.PI
                    "e" -> Math.E
                    else -> throw IllegalArgumentException("Неизвестная константа: $identifier")
                }
            } finally {
                depth--
            }
        }

        private fun number(): Double {
            val start = pos
            var hasDot = false
            var hasExp = false
            while (pos < source.length) {
                val c = source[pos]
                when {
                    c.isDigit() -> pos++
                    c == '.' && !hasDot && !hasExp -> {
                        hasDot = true
                        pos++
                    }
                    (c == 'e' || c == 'E') && !hasExp -> {
                        hasExp = true
                        pos++
                        if (pos < source.length && (source[pos] == '+' || source[pos] == '-')) pos++
                    }
                    else -> break
                }
            }
            return source.substring(start, pos).toDoubleOrNull()
                ?: throw IllegalArgumentException("Некорректное число.")
        }

        private fun identifier(): String {
            val start = pos
            while (pos < source.length && (source[pos].isLetter() || source[pos] == '_')) pos++
            return source.substring(start, pos)
        }

        private fun applyFunction(name: String, args: List<Double>): Double {
            fun one() = args.singleOrNull()
                ?: throw IllegalArgumentException("$name ожидает один аргумент.")
            fun two() = if (args.size == 2) args else
                throw IllegalArgumentException("$name ожидает два аргумента.")
            return when (name) {
                "sqrt" -> sqrt(one())
                "abs" -> abs(one())
                "sin" -> sin(one())
                "cos" -> cos(one())
                "tan" -> tan(one())
                "ln" -> ln(one())
                "log" -> log10(one())
                "exp" -> exp(one())
                "floor" -> floor(one())
                "ceil" -> ceil(one())
                "round" -> round(one())
                "pow" -> two()[0].pow(two()[1])
                "min" -> min(two()[0], two()[1])
                "max" -> max(two()[0], two()[1])
                else -> throw IllegalArgumentException("Неизвестная функция: $name")
            }
        }

        private fun skipSpace() {
            while (pos < source.length && source[pos].isWhitespace()) pos++
        }

        private fun take(c: Char): Boolean {
            if (pos < source.length && source[pos] == c) {
                pos++
                return true
            }
            return false
        }
    }
}
