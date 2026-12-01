package com.llamaport.app

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.net.MalformedURLException
import java.nio.file.Files

/**
 * Branch-focused coverage for the sandbox/file tool layer in Tools.kt.
 *
 * Complements SandboxToolsTest (which covers the end-to-end happy paths) by
 * exercising the boundaries: path resolution, per-session isolation, every
 * argument alias, every error return and the calculator grammar.
 *
 * Robolectric is only needed to obtain a real Android [android.content.Context]
 * for RunPythonTool's argument validation; no native CPython call is expected to
 * succeed (and the tests assert the failure path instead).
 */
@RunWith(RobolectricTestRunner::class)
class SandboxCoverageTest {

    private lateinit var tempDir: File
    private lateinit var manager: SandboxManager

    private val allToolsSettings = Settings(
        toolsEnabled = true,
        enabledTools = ToolRegistry.DEFAULT_ENABLED_TOOLS + "http_get",
        httpToolEnabled = true,
    )

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("llamaport-sandbox-coverage").toFile()
        manager = SandboxManager(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // ------------------------------------------------------------- test helpers

    private fun sessionSandbox(session: String = "s1"): FileSandbox = manager.forSession(session)

    private fun context(
        sandbox: FileSandbox = sessionSandbox(),
        settings: Settings = allToolsSettings,
    ): ToolRunContext = ToolRunContext(settings, ToolRegistry(null, manager), sandbox, "s1")

    /** Runs [block] and returns the throwable it is expected to raise. */
    private fun errorOf(block: suspend () -> Any?): Throwable =
        assertThrows(Throwable::class.java) { runBlocking { block() } }

    // --------------------------------------------------------------- schema helper

    @Test
    fun `schema builds typed properties and the optional required list`() {
        val s = schema(
            "a" to "Alpha",
            "b" to "Beta",
            required = listOf("a"),
            types = mapOf("b" to "integer"),
        )
        assertEquals("object", s.getString("type"))
        assertFalse(s.getBoolean("additionalProperties"))
        val props = s.getJSONObject("properties")
        assertEquals("string", props.getJSONObject("a").getString("type"))
        assertEquals("Alpha", props.getJSONObject("a").getString("description"))
        assertEquals("integer", props.getJSONObject("b").getString("type"))
        assertEquals("a", s.getJSONArray("required").getString(0))

        val empty = schema()
        assertFalse(empty.has("required"))
        assertEquals(0, empty.getJSONObject("properties").length())
    }

    // ------------------------------------------------------------------ FileSandbox

    @Test
    fun `resolve normalizes paths and rejects empty root and traversal`() {
        val sb = sessionSandbox("resolve")
        sb.ensureRoot()

        assertEquals(File(sb.rootCanonical, "sub/f.txt"), sb.resolve("/sub/f.txt"))
        assertEquals(sb.rootCanonical, sb.resolve(".", allowRoot = true))
        assertEquals(sb.rootCanonical, sb.resolve("", allowRoot = true))
        assertEquals(sb.rootCanonical, sb.resolve("  ", allowRoot = true))

        assertEquals("Пустой путь.", errorOf { sb.resolve("") }.message)
        assertEquals("Пустой путь.", errorOf { sb.resolve("   ") }.message)
        assertEquals("Пустой путь.", errorOf { sb.resolve("/") }.message)
        assertTrue(errorOf { sb.resolve(".") }.message!!.contains("Укажите путь к файлу"))
        assertTrue(errorOf { sb.resolve("../outside.txt") }.message!!.contains("вне песочницы"))
        assertTrue(errorOf { sb.resolve("sub/../../outside.txt") }.message!!.contains("вне песочницы"))
    }

    @Test
    fun `resolve rejects symlinked escapes out of the sandbox root`() {
        val sb = sessionSandbox("symlink")
        sb.ensureRoot()
        val outside = Files.createTempDirectory("llamaport-sandbox-outside").toFile()
        try {
            val link = File(sb.rootCanonical, "link")
            assumeTrue(
                "symlinks unsupported on this filesystem",
                runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.isSuccess,
            )
            assertTrue(errorOf { sb.resolve("link/secret.txt") }.message!!.contains("вне песочницы"))
        } finally {
            outside.deleteRecursively()
        }
    }

    @Test
    fun `resolveForWrite creates parent folders and rejects folders and empty names`() {
        val sb = sessionSandbox("write-resolve")
        val file = sb.resolveForWrite("a/b/c.txt")
        assertEquals(File(sb.rootCanonical, "a/b/c.txt"), file)
        assertTrue(file.parentFile!!.isDirectory)

        assertEquals("Укажите имя файла.", errorOf { sb.resolveForWrite("") }.message)
        assertEquals("Укажите имя файла.", errorOf { sb.resolveForWrite(".") }.message)
        assertTrue(errorOf { sb.resolveForWrite("a") }.message!!.contains("Путь указывает на папку"))
        assertTrue(errorOf { sb.resolveForWrite("../escape.txt") }.message!!.contains("вне песочницы"))
    }

    @Test
    fun `relative falls back to the file name outside the sandbox`() {
        val sb = sessionSandbox("relative")
        sb.ensureRoot()
        assertEquals("sub/x.txt", sb.relative(File(sb.rootCanonical, "sub/x.txt")))
        assertEquals(".", sb.relative(sb.rootCanonical))
        // A file outside the root still shares the filesystem root, so Path.relativeTo
        // answers with `../..` instead of throwing; the `getOrDefault(file.name)`
        // branch in relative() only triggers for a different filesystem provider.
        assertEquals("../../outside.txt", sb.relative(File(tempDir, "outside.txt")))
    }

    @Test
    fun `listEntries sorts folders first and reports sizes and child counts`() {
        val sb = sessionSandbox("list-entries")
        sb.resolveForWrite("b.txt").writeText("12345")
        sb.resolveForWrite("A.txt").writeText("x")
        sb.resolveForWrite("dir/inner/deep.py").writeText("print(1)\n")

        val root = sb.listEntries()
        assertEquals(listOf("dir", "A.txt", "b.txt"), root.map { it.name })
        val dir = root.first()
        assertTrue(dir.isDirectory)
        assertEquals("dir", dir.relativePath)
        assertEquals(0L, dir.sizeBytes)
        assertEquals(1, dir.childCount)
        val b = root.first { it.name == "b.txt" }
        assertFalse(b.isDirectory)
        assertEquals(5L, b.sizeBytes)
        assertEquals(0, b.childCount)
        assertTrue(b.updatedAt > 0L)

        val inner = sb.listEntries("dir/inner")
        assertEquals(listOf("deep.py"), inner.map { it.name })
        assertEquals("dir/inner/deep.py", inner.first().relativePath)
    }

    @Test
    fun `listEntries returns nothing for missing folders and plain files`() {
        val sb = sessionSandbox("list-missing")
        assertEquals(emptyList<SandboxEntry>(), sb.listEntries("nope"))
        sb.resolveForWrite("one.txt").writeText("x")
        assertEquals(emptyList<SandboxEntry>(), sb.listEntries("one.txt"))
    }

    @Test
    fun `computeSummary walks nested files and passes the revision through`() {
        val sb = sessionSandbox("summary")
        assertEquals(SandboxSummary(0, 0L, 7), sb.computeSummary(7))

        sb.resolveForWrite("a.txt").writeText("12345")
        sb.resolveForWrite("nested/b.txt").writeText("123")
        val summary = sb.computeSummary(3)
        assertEquals(2, summary.fileCount)
        assertEquals(8L, summary.totalBytes)
        assertEquals(3, summary.revision)
    }

    @Test
    fun `isLikelyText rejects directories and binary samples`() {
        val sb = sessionSandbox("binary")
        sb.resolveForWrite("text.txt").writeText("hello")
        sb.resolveForWrite("empty.bin").writeBytes(ByteArray(0))
        sb.resolveForWrite("binary.bin").writeBytes(byteArrayOf(1, 2, 0, 3))
        // A NUL past the 4 KiB sample window must not be seen.
        val lateNul = ByteArray(5000) { 'a'.code.toByte() }
        lateNul[4999] = 0
        sb.resolveForWrite("late-nul.bin").writeBytes(lateNul)

        assertTrue(FileSandbox.isLikelyText(File(sb.root, "text.txt")))
        assertTrue(FileSandbox.isLikelyText(File(sb.root, "empty.bin")))
        assertFalse(FileSandbox.isLikelyText(File(sb.root, "binary.bin")))
        assertFalse(FileSandbox.isLikelyText(sb.root))
        assertTrue(FileSandbox.isLikelyText(File(sb.root, "late-nul.bin")))
    }

    // --------------------------------------------------------------- SandboxManager

    @Test
    fun `sanitizeSessionId maps unsafe ids to default`() {
        assertEquals("default", manager.sanitizeSessionId(null))
        assertEquals("default", manager.sanitizeSessionId("   "))
        assertEquals("default", manager.sanitizeSessionId("."))
        assertEquals("default", manager.sanitizeSessionId(".."))
        assertEquals("session-1", manager.sanitizeSessionId("session-1"))
        assertEquals("a_b", manager.sanitizeSessionId("a/b"))
        assertEquals("a_b", manager.sanitizeSessionId("a b"))
        assertEquals("chat.1_2-3", manager.sanitizeSessionId("chat.1/2-3"))
        assertEquals("id", manager.sanitizeSessionId("  id  "))
    }

    @Test
    fun `per-session sandboxes are isolated and sanitized ids share a root`() {
        val one = manager.forSession("one")
        val two = manager.forSession("two")
        one.resolveForWrite("f.txt").writeText("one")

        assertTrue(one.rootCanonical != two.rootCanonical)
        assertFalse(File(two.root, "f.txt").exists())
        assertEquals(File(manager.sandboxesRoot, "one").canonicalFile, one.rootCanonical)
        assertEquals(one.rootCanonical, manager.forSession("one").rootCanonical)
    }

    @Test
    fun `deleteSessionSandbox ignores blank ids and removes existing folders`() {
        manager.deleteSessionSandbox(null)
        manager.deleteSessionSandbox("   ")
        manager.deleteSessionSandbox("never-existed")

        val sb = manager.forSession("doomed")
        sb.resolveForWrite("f.txt").writeText("x")
        assertTrue(sb.root.exists())
        manager.deleteSessionSandbox("doomed")
        assertFalse(sb.root.exists())
    }

    @Test
    fun `migrateLegacyIfNeeded copies legacy files and removes the legacy folder`() {
        // Missing legacy folder: nothing happens, no target sandbox is created.
        manager.migrateLegacyIfNeeded("first")
        assertFalse(manager.forSession("first").root.exists())

        // A regular file named `sandbox` is not a legacy folder.
        val legacyFile = File(tempDir, "sandbox").apply { writeText("not a folder") }
        manager.migrateLegacyIfNeeded("second")
        assertTrue(legacyFile.isFile)
        assertFalse(manager.forSession("second").root.exists())
        legacyFile.delete()

        // Empty legacy folder is removed without creating the target.
        val emptyLegacy = File(tempDir, "sandbox").apply { mkdirs() }
        manager.migrateLegacyIfNeeded("third")
        assertFalse(emptyLegacy.exists())
        assertFalse(manager.forSession("third").root.exists())

        // Populated legacy folder migrates; existing destination files win.
        val legacy = File(tempDir, "sandbox").apply { mkdirs() }
        File(legacy, "keep.txt").writeText("new")
        File(legacy, "nested").mkdirs()
        File(legacy, "nested/deep.txt").writeText("deep")
        val target = manager.forSession("fourth").ensureRoot()
        File(target, "keep.txt").writeText("existing")
        manager.migrateLegacyIfNeeded("fourth")
        assertFalse(legacy.exists())
        assertEquals("existing", File(target, "keep.txt").readText())
        assertEquals("deep", File(target, "nested/deep.txt").readText())
    }

    @Test
    fun `cleanupOrphans keeps sanitized session folders`() {
        val kept = manager.forSession("a b")
        kept.resolveForWrite("f.txt").writeText("x")
        val orphan = manager.forSession("orphan")
        orphan.resolveForWrite("f.txt").writeText("x")

        manager.cleanupOrphans(setOf("a b"))
        assertTrue(kept.root.exists())
        assertFalse(orphan.root.exists())
    }

    // ----------------------------------------------------------------- ToolRegistry

    @Test
    fun `every enabled tool exposes an object parameter schema`() {
        val registry = ToolRegistry(null, manager)
        val tools = registry.enabledTools(allToolsSettings)
        assertEquals(
            listOf(
                "run_python", "list_dir", "read_file", "write_file", "edit_file",
                "search_files", "delete_file", "move_file", "get_time", "http_get",
            ),
            tools.map { it.name },
        )
        assertEquals(tools.map { it.name }, registry.allToolNames())
        for (tool in tools) {
            val params = tool.parameters
            assertEquals("object", params.getString("type"))
            assertFalse(params.getBoolean("additionalProperties"))
            assertTrue(params.has("properties"))
            assertTrue(tool.summary.isNotBlank())
        }
    }

    @Test
    fun `enabledTools honours the master content and http toggles`() {
        val registry = ToolRegistry(null, manager)
        assertTrue(registry.enabledTools(Settings()).isEmpty())
        assertTrue(
            registry.enabledTools(Settings(toolsEnabled = true, enabledTools = emptySet())).isEmpty(),
        )
        assertEquals(
            listOf("list_dir"),
            registry.enabledTools(Settings(toolsEnabled = true, enabledTools = setOf("list_dir")))
                .map { it.name },
        )
        assertTrue(
            registry.enabledTools(Settings(toolsEnabled = true, enabledTools = setOf("http_get")))
                .isEmpty(),
        )
        assertEquals(
            listOf("http_get"),
            registry.enabledTools(
                Settings(toolsEnabled = true, enabledTools = setOf("http_get"), httpToolEnabled = true),
            ).map { it.name },
        )
        // Legacy calculator/notes are never advertised through the schema path.
        assertTrue(
            registry.enabledTools(
                Settings(toolsEnabled = true, enabledTools = setOf("calculator", "notes")),
            ).isEmpty(),
        )
    }

    @Test
    fun `prompt and toolsSchema mirror the enabled set`() {
        val registry = ToolRegistry(null, manager)
        assertEquals("", registry.prompt(Settings()))
        assertEquals(0, registry.toolsSchema(Settings()).length())

        val settings = Settings(toolsEnabled = true, enabledTools = setOf("list_dir", "read_file"))
        val prompt = registry.prompt(settings)
        assertTrue(prompt.contains("Available tools:"))
        assertTrue(prompt.contains("- list_dir:"))
        assertTrue(prompt.contains("- read_file:"))
        assertFalse(prompt.contains("- write_file:"))

        val schema = registry.toolsSchema(settings)
        assertEquals(2, schema.length())
        assertEquals("function", schema.getJSONObject(0).getString("type"))
        val names = (0 until schema.length()).map {
            schema.getJSONObject(it).getJSONObject("function").getString("name")
        }
        assertEquals(listOf("list_dir", "read_file"), names)
        assertEquals(
            "object",
            schema.getJSONObject(0).getJSONObject("function").getJSONObject("parameters").getString("type"),
        )
    }

    @Test
    fun `execute rejects disabled tools unknown names and bad arguments`() = runBlocking {
        val registry = ToolRegistry(null, manager)

        val off = registry.execute(ToolCall("list_dir", "{}"), Settings())
        assertTrue(off.isError)
        assertTrue(off.text.contains("Инструменты отключены"))

        val disabled = registry.execute(
            ToolCall("read_file", "{}"),
            Settings(toolsEnabled = true, enabledTools = setOf("list_dir")),
        )
        assertTrue(disabled.isError)
        assertTrue(disabled.text.contains("отключён"))

        // A name that passes the settings check but has no implementation.
        val unknown = registry.execute(
            ToolCall("bogus", "{}"),
            Settings(toolsEnabled = true, enabledTools = setOf("bogus")),
        )
        assertTrue(unknown.isError)
        assertTrue(unknown.text.contains("Неизвестный инструмент"))

        val badArgs = registry.execute(ToolCall("list_dir", "not json"), allToolsSettings, sessionId = "s1")
        assertTrue(badArgs.isError)
        assertTrue(badArgs.text.contains("JSON-объектом"))

        val emptyArgs = registry.execute(ToolCall("list_dir", ""), allToolsSettings, sessionId = "s1")
        assertFalse(emptyArgs.isError)
        assertEquals("(песочница пуста)", emptyArgs.text)

        val httpOff = registry.execute(
            ToolCall("http_get", """{"url":"https://example.com"}"""),
            Settings(toolsEnabled = true, enabledTools = setOf("http_get")),
        )
        assertTrue(httpOff.isError)
        assertTrue(httpOff.text.contains("http_get выключен"))
    }

    @Test
    fun `execute maps aliases and blocks recursive run_python`() = runBlocking {
        val registry = ToolRegistry(null, manager)
        val sb = manager.forSession("alias").ensureRoot()
        File(sb, "a.py").writeText("hello\n")

        for (alias in listOf("python", "py")) {
            val res = registry.execute(
                ToolCall(alias, """{"code":"print(1)"}"""),
                allToolsSettings,
                sessionId = "alias",
                allowRunPython = false,
            )
            assertTrue(res.isError)
            assertTrue(res.text.contains("рекурсивно"))
        }

        val ls = registry.execute(ToolCall("ls", "{}"), allToolsSettings, sessionId = "alias")
        assertFalse(ls.isError)
        assertTrue(ls.text.contains("a.py"))

        val grep = registry.execute(
            ToolCall("grep", """{"query":"hello"}"""),
            allToolsSettings,
            sessionId = "alias",
        )
        assertFalse(grep.isError)
        assertTrue(grep.text.contains("a.py:1: hello"))

        val findFiles = registry.execute(
            ToolCall("find_files", """{"query":"hello"}"""),
            allToolsSettings,
            sessionId = "alias",
        )
        assertTrue(findFiles.text.contains("a.py:1: hello"))

        val mv = registry.execute(
            ToolCall("mv", """{"from":"a.py","to":"b.py"}"""),
            allToolsSettings,
            sessionId = "alias",
        )
        assertFalse(mv.isError)
        val rename = registry.execute(
            ToolCall("rename_file", """{"from":"b.py","to":"c.py"}"""),
            allToolsSettings,
            sessionId = "alias",
        )
        assertFalse(rename.isError)
        assertTrue(File(sb, "c.py").exists())

        val rm = registry.execute(
            ToolCall("rm", """{"path":"c.py"}"""),
            allToolsSettings,
            sessionId = "alias",
        )
        assertFalse(rm.isError)
        assertFalse(File(sb, "c.py").exists())
    }

    @Test
    fun `execute runs legacy calculator and notes without registration`() = runBlocking {
        val registry = ToolRegistry(null, manager)
        val legacyOnly = Settings(toolsEnabled = true, enabledTools = emptySet())

        val calculator = registry.execute(
            ToolCall("calculator", """{"expression":"2+2"}"""),
            legacyOnly,
        )
        assertFalse(calculator.isError)
        assertEquals("2+2 = 4", calculator.text)

        val notes = registry.execute(ToolCall("notes", """{"action":"list"}"""), legacyOnly, sessionId = "legacy")
        assertFalse(notes.isError)
        assertEquals("(заметок нет)", notes.text)
    }

    @Test
    fun `execute prefers the sandbox override over the session sandbox`() = runBlocking {
        val registry = ToolRegistry(null, manager)
        val override = manager.forSession("override")
        override.resolveForWrite("only.txt").writeText("x")

        val res = registry.execute(
            ToolCall("list_dir", "{}"),
            Settings(toolsEnabled = true, enabledTools = setOf("list_dir")),
            sessionId = "ignored",
            sandboxOverride = override,
        )
        assertFalse(res.isError)
        assertTrue(res.text.contains("only.txt"))
    }

    // ----------------------------------------------------------------- ListDirTool

    @Test
    fun `list_dir reports empty roots missing folders and rejects files`() = runBlocking {
        val sb = sessionSandbox("list-dir")
        val tool = ListDirTool()

        assertEquals("(песочница пуста)", tool.execute(JSONObject(), context(sb)))
        sb.ensureRoot()
        assertEquals("(песочница пуста)", tool.execute(JSONObject().put("path", "   "), context(sb)))
        assertEquals("(папка не существует: nope)", tool.execute(JSONObject().put("path", "nope"), context(sb)))

        sb.resolveForWrite("file.txt").writeText("x")
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "file.txt"), context(sb)) }
                .message!!.contains("Это не папка: file.txt"),
        )
    }

    @Test
    fun `list_dir renders recursive and flat listings`() = runBlocking {
        val sb = sessionSandbox("list-dir-2")
        val tool = ListDirTool()
        sb.resolveForWrite("b.txt").writeText("one\ntwo\nthree")
        sb.resolveForWrite("a/inner.py").writeText("print(1)\n")
        sb.resolveForWrite("a/binary.bin").writeBytes(byteArrayOf(0, 1, 2))
        sb.resolveForWrite("a/big.txt").writeBytes(ByteArray(256 * 1024 + 1) { 'x'.code.toByte() })

        val recursive = tool.execute(JSONObject(), context(sb))
        assertEquals(
            listOf(
                "[dir]  a/",
                "[file] a/big.txt (262145 байт)",
                "[file] a/binary.bin (3 байт)",
                "[file] a/inner.py (9 байт, 1 стр.)",
                "[file] b.txt (13 байт, 3 стр.)",
            ).joinToString("\n"),
            recursive,
        )

        val flat = tool.execute(JSONObject().put("path", ".").put("recursive", false), context(sb))
        assertEquals(
            "[dir]  a/\n[file] b.txt (13 байт, 3 стр.)",
            flat,
        )
        val flatSub = tool.execute(JSONObject().put("path", "a").put("recursive", false), context(sb))
        assertEquals(
            "[file] a/big.txt (262145 байт)\n" +
                "[file] a/binary.bin (3 байт)\n" +
                "[file] a/inner.py (9 байт, 1 стр.)",
            flatSub,
        )
    }

    @Test
    fun `list_dir caps recursive listings at 200 entries`() = runBlocking {
        val sb = sessionSandbox("list-dir-cap")
        for (i in 0 until 205) {
            sb.resolveForWrite("f" + i.toString().padStart(3, '0') + ".txt").writeText("x")
        }
        val text = ListDirTool().execute(JSONObject(), context(sb))
        assertEquals(200, text.lines().size)
    }

    // ---------------------------------------------------------------- ReadFileTool

    @Test
    fun `read_file numbers ranges and returns the whole file by default`() = runBlocking {
        val sb = sessionSandbox("read-file")
        val tool = ReadFileTool()
        val body = (1..5).joinToString("\n") { "line-$it" }
        sb.resolveForWrite("a.txt").writeText(body)

        assertEquals(body, tool.execute(JSONObject().put("path", "a.txt"), context(sb)))
        assertEquals(body, tool.execute(JSONObject().put("file", "a.txt"), context(sb)))

        val offsetOnly = tool.execute(JSONObject().put("path", "a.txt").put("offset", 2), context(sb))
        assertTrue(offsetOnly.startsWith("[a.txt · строки 2..5 из 5]"))
        assertTrue(offsetOnly.contains("2: line-2"))

        val limitOnly = tool.execute(JSONObject().put("path", "a.txt").put("limit", 2), context(sb))
        assertTrue(limitOnly.startsWith("[a.txt · строки 1..2 из 5]"))

        val numbered = tool.execute(JSONObject().put("path", "a.txt").put("numbered", true), context(sb))
        assertTrue(numbered.startsWith("[a.txt · строки 1..5 из 5]"))
    }

    @Test
    fun `read_file clamps ranges and reports offsets past the end`() = runBlocking {
        val sb = sessionSandbox("read-file-range")
        val tool = ReadFileTool()
        sb.resolveForWrite("a.txt").writeText((1..5).joinToString("\n") { "line-$it" })

        val clamped = tool.execute(
            JSONObject().put("path", "a.txt").put("offset", -3).put("limit", 0),
            context(sb),
        )
        assertTrue(clamped.startsWith("[a.txt · строки 1..1 из 5]"))

        val hugeLimit = tool.execute(JSONObject().put("path", "a.txt").put("limit", 99999), context(sb))
        assertTrue(hugeLimit.startsWith("[a.txt · строки 1..5 из 5]"))

        val beyond = tool.execute(JSONObject().put("path", "a.txt").put("offset", 99), context(sb))
        assertEquals("(offset 99 за пределами файла: всего 5 строк)", beyond)
    }

    @Test
    fun `read_file rejects missing folders binary and oversized files`() {
        val sb = sessionSandbox("read-file-errors")
        val tool = ReadFileTool()
        sb.ensureRoot()

        assertTrue(errorOf { tool.execute(JSONObject(), context(sb)) }.message!!.contains("Пустой путь"))
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "nope.txt"), context(sb)) }
                .message!!.contains("Файл не найден"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "."), context(sb)) }
                .message!!.contains("Укажите путь к файлу"),
        )

        File(sb.root, "dir").mkdirs()
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "dir"), context(sb)) }
                .message!!.contains("Это папка, а не файл"),
        )

        sb.resolveForWrite("binary.bin").writeBytes(byteArrayOf(0, 1, 2))
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "binary.bin"), context(sb)) }
                .message!!.contains("Бинарный файл"),
        )

        sb.resolveForWrite("big.txt").writeBytes(ByteArray(256 * 1024 + 1) { 'x'.code.toByte() })
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "big.txt"), context(sb)) }
                .message!!.contains("больше 256 КБ"),
        )
    }

    // --------------------------------------------------------------- WriteFileTool

    @Test
    fun `write_file writes appends and creates nested folders`() = runBlocking {
        val sb = sessionSandbox("write-file")
        val tool = WriteFileTool()

        val first = tool.execute(JSONObject().put("path", "src/a.py").put("content", "print(1)"), context(sb))
        assertEquals("Записано 8 байт (1 стр.) в src/a.py", first)
        assertEquals("print(1)", sb.resolve("src/a.py").readText())

        val appended = tool.execute(
            JSONObject().put("path", "src/a.py").put("content", "\nprint(2)").put("append", true),
            context(sb),
        )
        assertTrue(appended.startsWith("Дополнено "))
        assertEquals("print(1)\nprint(2)", sb.resolve("src/a.py").readText())

        // Appending to a missing file starts from empty content and honours the `file` alias.
        val newAppend = tool.execute(
            JSONObject().put("file", "b.txt").put("content", "x").put("append", true),
            context(sb),
        )
        assertEquals("Дополнено 1 байт (1 стр.) в b.txt", newAppend)
        assertEquals("x", sb.resolve("b.txt").readText())

        assertEquals(
            "Записано 0 байт (0 стр.) в empty.txt",
            tool.execute(JSONObject().put("path", "empty.txt").put("content", ""), context(sb)),
        )
    }

    @Test
    fun `write_file rejects empty names folders escapes and oversized content`() {
        val sb = sessionSandbox("write-file-errors")
        val tool = WriteFileTool()

        assertTrue(
            errorOf { tool.execute(JSONObject().put("content", "x"), context(sb)) }
                .message!!.contains("Укажите имя файла"),
        )
        File(sb.root, "d").mkdirs()
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "d").put("content", "x"), context(sb)) }
                .message!!.contains("Путь указывает на папку"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "../escape.txt").put("content", "x"), context(sb)) }
                .message!!.contains("вне песочницы"),
        )
        val big = "x".repeat(256 * 1024 + 1)
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "big.txt").put("content", big), context(sb)) }
                .message!!.contains("превышает 256 КБ"),
        )
    }

    // ---------------------------------------------------------------- EditFileTool

    @Test
    fun `edit_file replaces single occurrences and accepts key aliases`() = runBlocking {
        val sb = sessionSandbox("edit-file")
        val tool = EditFileTool()
        sb.resolveForWrite("a.txt").writeText("alpha beta gamma")

        assertEquals(
            "Обновлён a.txt (замен: 1, размер: 16 байт)",
            tool.execute(JSONObject().put("path", "a.txt").put("old_text", "beta").put("new_text", "BETA"), context(sb)),
        )
        assertEquals("alpha BETA gamma", sb.resolve("a.txt").readText())

        tool.execute(
            JSONObject().put("path", "a.txt").put("old_string", "BETA").put("new_string", "delta"),
            context(sb),
        )
        assertEquals("alpha delta gamma", sb.resolve("a.txt").readText())

        tool.execute(
            JSONObject().put("path", "a.txt").put("search", "delta").put("replace", "epsilon"),
            context(sb),
        )
        assertEquals("alpha epsilon gamma", sb.resolve("a.txt").readText())

        // Omitting new_text deletes the fragment.
        tool.execute(JSONObject().put("path", "a.txt").put("old_text", " epsilon"), context(sb))
        assertEquals("alpha gamma", sb.resolve("a.txt").readText())
    }

    @Test
    fun `edit_file supports replace_all and reports replacement counts`() = runBlocking {
        val sb = sessionSandbox("edit-all")
        val tool = EditFileTool()
        sb.resolveForWrite("a.txt").writeText("x=1\ny=2\nx=1\n")

        val all = tool.execute(
            JSONObject().put("path", "a.txt").put("old_text", "x=").put("new_text", "y=").put("replace_all", true),
            context(sb),
        )
        assertTrue(all.contains("замен: 2"))
        assertEquals("y=1\ny=2\ny=1\n", sb.resolve("a.txt").readText())

        // Three matching lines without replace_all is ambiguous.
        assertTrue(
            errorOf {
                tool.execute(
                    JSONObject().put("path", "a.txt").put("old_text", "y=").put("new_text", "z="),
                    context(sb),
                )
            }.message!!.contains("replace_all"),
        )
    }

    @Test
    fun `edit_file rejects missing files blank patterns and oversized results`() {
        val sb = sessionSandbox("edit-errors")
        val tool = EditFileTool()
        sb.ensureRoot()

        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "a.txt").put("new_text", "x"), context(sb)) }
                .message!!.contains("непустой old_text"),
        )
        assertTrue(
            errorOf {
                tool.execute(JSONObject().put("path", "nope.txt").put("old_text", "a").put("new_text", "b"), context(sb))
            }.message!!.contains("Файл не найден"),
        )

        sb.resolveForWrite("plain.txt").writeText("hello")
        assertTrue(
            errorOf {
                tool.execute(JSONObject().put("path", "plain.txt").put("old_text", "zzz").put("new_text", "b"), context(sb))
            }.message!!.contains("не найден в"),
        )

        sb.resolveForWrite("big.txt").writeBytes(ByteArray(256 * 1024 + 1) { 'x'.code.toByte() })
        assertTrue(
            errorOf {
                tool.execute(JSONObject().put("path", "big.txt").put("old_text", "x").put("new_text", "y"), context(sb))
            }.message!!.contains("превышает 256 КБ"),
        )

        sb.resolveForWrite("grow.txt").writeText("A" + "x".repeat(200_000))
        assertTrue(
            errorOf {
                tool.execute(
                    JSONObject().put("path", "grow.txt").put("old_text", "A").put("new_text", "y".repeat(100_000)),
                    context(sb),
                )
            }.message!!.contains("Результирующий файл превышает"),
        )
    }

    // -------------------------------------------------------------- SearchFilesTool

    @Test
    fun `search_files finds content names and honours globs and paths`() = runBlocking {
        val sb = sessionSandbox("search")
        val tool = SearchFilesTool()
        sb.resolveForWrite("a.py").writeText("def compute_magic():\n    return 123\n")
        sb.resolveForWrite("notes.txt").writeText("nothing here\n")
        sb.resolveForWrite("pkg/b.py").writeText("compute_magic()\n")

        val all = tool.execute(JSONObject().put("query", "compute_magic"), context(sb))
        assertTrue(all.contains("a.py:1: def compute_magic():"))
        assertTrue(all.contains("pkg/b.py:1: compute_magic()"))

        val globbed = tool.execute(
            JSONObject().put("query", "compute_magic").put("glob", "*.py"),
            context(sb),
        )
        assertTrue(globbed.contains("a.py:1:"))
        assertFalse(globbed.contains("notes.txt"))

        val byName = tool.execute(JSONObject().put("query", "b.py"), context(sb))
        assertTrue(byName.contains("[имя файла] pkg/b.py"))

        val inSubdir = tool.execute(
            JSONObject().put("query", "compute_magic").put("path", "pkg"),
            context(sb),
        )
        assertTrue(inSubdir.contains("pkg/b.py:1:"))
        assertFalse(inSubdir.contains("a.py:"))

        // `path` may point straight at a file.
        val single = tool.execute(JSONObject().put("query", "return").put("path", "a.py"), context(sb))
        assertEquals("a.py:2: return 123", single)
    }

    @Test
    fun `search_files handles invalid regex aliases and misses`() = runBlocking {
        val sb = sessionSandbox("search-2")
        val tool = SearchFilesTool()
        sb.resolveForWrite("a.txt").writeText("value (x)\nplain\n")
        sb.resolveForWrite("a+b.txt").writeText("plus\n")
        sb.resolveForWrite("aab.txt").writeText("plus\n")

        // An invalid regex falls back to a plain substring search.
        val invalidRegex = tool.execute(JSONObject().put("query", "("), context(sb))
        assertTrue(invalidRegex.contains("a.txt:1: value (x)"))

        assertTrue(tool.execute(JSONObject().put("pattern", "plain"), context(sb)).contains("a.txt:2: plain"))
        assertTrue(tool.execute(JSONObject().put("text", "plain"), context(sb)).contains("a.txt:2: plain"))

        assertEquals(
            "Совпадений для «zzz» не найдено.",
            tool.execute(JSONObject().put("query", "zzz"), context(sb)),
        )
        assertEquals("(путь не найден: nope)", tool.execute(JSONObject().put("query", "x").put("path", "nope"), context(sb)))

        assertTrue(errorOf { tool.execute(JSONObject(), context(sb)) }.message!!.contains("Укажите query"))
        assertTrue(errorOf { tool.execute(JSONObject().put("query", "  "), context(sb)) }.message!!.contains("Укажите query"))

        // Glob metacharacters are escaped; `?` matches exactly one character.
        val escaped = tool.execute(JSONObject().put("query", "plus").put("glob", "a+b.txt"), context(sb))
        assertTrue(escaped.contains("a+b.txt:1: plus"))
        assertFalse(escaped.contains("aab.txt"))
        val singleChar = tool.execute(JSONObject().put("query", "value").put("glob", "?.txt"), context(sb))
        assertTrue(singleChar.contains("a.txt:1: value (x)"))
    }

    @Test
    fun `search_files skips binary and large files and caps results`() = runBlocking {
        val sb = sessionSandbox("search-3")
        val tool = SearchFilesTool()
        sb.resolveForWrite("binary.bin").writeBytes(byteArrayOf(0, 1, 't'.code.toByte()))
        sb.resolveForWrite("big.txt").writeBytes(ByteArray(256 * 1024 + 1) { 't'.code.toByte() })
        sb.resolveForWrite("many.txt").writeText((1..150).joinToString("\n") { "needle $it" })

        assertEquals(
            "Совпадений для «t» не найдено.",
            tool.execute(JSONObject().put("query", "t").put("glob", "binary.bin"), context(sb)),
        )
        assertEquals(
            "Совпадений для «ttt» не найдено.",
            tool.execute(JSONObject().put("query", "ttt").put("glob", "big.txt"), context(sb)),
        )
        val capped = tool.execute(JSONObject().put("query", "needle").put("glob", "many.txt"), context(sb))
        assertEquals(100, capped.lines().size)
    }

    // -------------------------------------------------------------- DeleteFileTool

    @Test
    fun `delete_file removes files and folders and reports misses`() = runBlocking {
        val sb = sessionSandbox("delete")
        val tool = DeleteFileTool()
        sb.resolveForWrite("a.txt").writeText("x")
        sb.resolveForWrite("dir/inner.txt").writeText("x")

        assertEquals("Удалён файл a.txt", tool.execute(JSONObject().put("path", "a.txt"), context(sb)))
        assertEquals("Удалена папка dir/", tool.execute(JSONObject().put("file", "dir"), context(sb)))
        assertFalse(sb.resolve("dir").exists())

        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "gone.txt"), context(sb)) }
                .message!!.contains("Не найдено"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("path", "."), context(sb)) }
                .message!!.contains("Укажите путь к файлу"),
        )
        assertTrue(errorOf { tool.execute(JSONObject(), context(sb)) }.message!!.contains("Пустой путь"))
    }

    // ---------------------------------------------------------------- MoveFileTool

    @Test
    fun `move_file moves files and folders and creates parents`() = runBlocking {
        val sb = sessionSandbox("move")
        val tool = MoveFileTool()
        sb.resolveForWrite("a.txt").writeText("A")
        sb.resolveForWrite("dir/inner.txt").writeText("B")

        assertEquals(
            "Перемещено: a.txt → pkg/b.txt",
            tool.execute(JSONObject().put("from", "a.txt").put("to", "pkg/b.txt"), context(sb)),
        )
        assertFalse(File(sb.root, "a.txt").exists())
        assertEquals("A", sb.resolve("pkg/b.txt").readText())

        assertTrue(
            tool.execute(JSONObject().put("source", "pkg/b.txt").put("destination", "c.txt"), context(sb))
                .contains("Перемещено"),
        )
        assertTrue(File(sb.root, "c.txt").exists())
        assertTrue(
            tool.execute(JSONObject().put("path", "c.txt").put("new_path", "d.txt"), context(sb))
                .contains("Перемещено"),
        )

        val dirMove = tool.execute(JSONObject().put("from", "dir").put("to", "moved/inner"), context(sb))
        assertTrue(dirMove.contains("dir → moved/inner"))
        assertEquals("B", File(sb.root, "moved/inner/inner.txt").readText())
    }

    @Test
    fun `move_file rejects bad targets and overwrites files`() = runBlocking {
        val sb = sessionSandbox("move-2")
        val tool = MoveFileTool()
        sb.resolveForWrite("a.txt").writeText("A")
        sb.resolveForWrite("b.txt").writeText("B")
        sb.resolveForWrite("dir/x.txt").writeText("X")

        assertTrue(errorOf { tool.execute(JSONObject().put("from", "a.txt"), context(sb)) }.message!!.contains("Укажите поля"))
        assertTrue(
            errorOf { tool.execute(JSONObject().put("from", "a.txt").put("to", "   "), context(sb)) }
                .message!!.contains("Укажите поля"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("from", "nope.txt").put("to", "x.txt"), context(sb)) }
                .message!!.contains("Исходный путь не найден"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("from", "a.txt").put("to", "a.txt"), context(sb)) }
                .message!!.contains("совпадают"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("from", "a.txt").put("to", "dir"), context(sb)) }
                .message!!.contains("является папкой"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("from", "a.txt").put("to", "../escape.txt"), context(sb)) }
                .message!!.contains("вне песочницы"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("from", "a.txt").put("to", "."), context(sb)) }
                .message!!.contains("Укажите путь к файлу"),
        )

        assertTrue(tool.execute(JSONObject().put("from", "a.txt").put("to", "b.txt"), context(sb)).contains("Перемещено"))
        assertEquals("A", sb.resolve("b.txt").readText())
        assertFalse(File(sb.root, "a.txt").exists())
    }

    // ------------------------------------------------------------------- Calculator

    @Test
    fun `calculator evaluates precedence unary operators and parentheses`() {
        assertEquals(8.0, Calculator.evaluate("2+2*3"), 1e-9)
        assertEquals(3.0, Calculator.evaluate("10-4-3"), 1e-9)
        assertEquals(512.0, Calculator.evaluate("2^3^2"), 1e-9)
        assertEquals(20.0, Calculator.evaluate("(2+3)*4"), 1e-9)
        assertEquals(1.0, Calculator.evaluate("10%3"), 1e-9)
        assertEquals(-2.0, Calculator.evaluate("-5+3"), 1e-9)
        assertEquals(5.0, Calculator.evaluate("--5"), 1e-9)
        assertEquals(4.0, Calculator.evaluate("+4"), 1e-9)
        assertEquals(3.0, Calculator.evaluate(" 1 + 2 "), 1e-9)
        assertEquals(1000.0, Calculator.evaluate("1e3"), 1e-9)
        assertEquals(1000.0, Calculator.evaluate("1E+3"), 1e-9)
        assertEquals(0.001, Calculator.evaluate("1e-3"), 1e-9)
        assertEquals(0.5, Calculator.evaluate(".5"), 1e-9)
        assertEquals(Math.PI, Calculator.evaluate("pi"), 1e-9)
        assertEquals(Math.E, Calculator.evaluate("e"), 1e-9)
    }

    @Test
    fun `calculator applies every supported function`() {
        assertEquals(3.0, Calculator.evaluate("sqrt(9)"), 1e-9)
        assertEquals(2.0, Calculator.evaluate("abs(-2)"), 1e-9)
        assertEquals(0.0, Calculator.evaluate("sin(0)"), 1e-9)
        assertEquals(1.0, Calculator.evaluate("cos(0)"), 1e-9)
        assertEquals(0.0, Calculator.evaluate("tan(0)"), 1e-9)
        assertEquals(1.0, Calculator.evaluate("ln(e)"), 1e-9)
        assertEquals(2.0, Calculator.evaluate("log(100)"), 1e-9)
        assertEquals(1.0, Calculator.evaluate("exp(0)"), 1e-9)
        assertEquals(1.0, Calculator.evaluate("floor(1.7)"), 1e-9)
        assertEquals(2.0, Calculator.evaluate("ceil(1.2)"), 1e-9)
        assertEquals(2.0, Calculator.evaluate("round(1.5)"), 1e-9)
        assertEquals(1024.0, Calculator.evaluate("pow(2, 10)"), 1e-9)
        assertEquals(3.0, Calculator.evaluate("min(3, 4)"), 1e-9)
        assertEquals(4.0, Calculator.evaluate("max(3, 4)"), 1e-9)
        assertEquals(6.0, Calculator.evaluate("SQRT(36)"), 1e-9)
    }

    @Test
    fun `calculator rejects malformed expressions`() {
        val cases = mapOf(
            "1/0" to "Деление на ноль.",
            "1%0" to "Деление на ноль.",
            "unknown(1)" to "Неизвестная функция",
            "nope" to "Неизвестная константа",
            "2+" to "Ожидалось число или функция",
            "2^" to "Ожидалось число или функция",
            "1.2.3" to "Неожиданный символ",
            "(1+2" to "Ожидалась ')'",
            "pow(1 2)" to "Ожидалась ',' или ')'",
            "sqrt()" to "ожидает один аргумент",
            "sqrt(1,2)" to "ожидает один аргумент",
            "min(1)" to "ожидает два аргумента",
            "1e" to "Некорректное число.",
            "1e400" to "конечным числом",
            "" to "Ожидалось число или функция",
            "@" to "Ожидалось число или функция",
        )
        for ((expression, fragment) in cases) {
            val t = assertThrows(Throwable::class.java) { Calculator.evaluate(expression) }
            assertTrue("'$expression' -> ${t.message}", t.message!!.contains(fragment))
        }
        val deep = "(".repeat(70) + "1" + ")".repeat(70)
        assertTrue(
            assertThrows(Throwable::class.java) { Calculator.evaluate(deep) }
                .message!!.contains("Слишком глубокая вложенность"),
        )
    }

    @Test
    fun `calculator tool formats results and validates input`() = runBlocking {
        val sb = sessionSandbox("calculator")
        val tool = CalculatorTool()

        assertEquals("2+2*3 = 8", tool.execute(JSONObject().put("expression", "2+2*3"), context(sb)))
        assertEquals("0.1+0.2 = 0.3", tool.execute(JSONObject().put("expr", "0.1+0.2"), context(sb)))
        assertEquals("4/2 = 2", tool.execute(JSONObject().put("query", "4/2"), context(sb)))
        assertEquals("2^10 = 1024", tool.execute(JSONObject().put("expression", "2^10"), context(sb)))

        assertTrue(errorOf { tool.execute(JSONObject(), context(sb)) }.message!!.contains("Укажите expression"))
        assertTrue(
            errorOf { tool.execute(JSONObject().put("expression", "   "), context(sb)) }
                .message!!.contains("Укажите expression"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("expression", "1".repeat(501)), context(sb)) }
                .message!!.contains("Слишком длинное выражение"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("expression", "1e400"), context(sb)) }
                .message!!.contains("конечным числом"),
        )
    }

    // --------------------------------------------------------------------- NotesTool

    @Test
    fun `notes tool adds lists and clears notes`() = runBlocking {
        val sb = sessionSandbox("notes")
        val tool = NotesTool()

        assertEquals("(заметок нет)", tool.execute(JSONObject().put("action", "list"), context(sb)))

        assertEquals(
            "Добавлено в notes.md",
            tool.execute(JSONObject().put("action", "add").put("text", "first"), context(sb)),
        )
        val afterFirst = sb.resolve("notes.md").readText()
        assertTrue(afterFirst.startsWith("- ["))
        assertTrue(afterFirst.endsWith("] first\n"))

        assertEquals(afterFirst, tool.execute(JSONObject().put("action", "read"), context(sb)))

        tool.execute(JSONObject().put("action", "append").put("text", "second"), context(sb))
        val afterSecond = sb.resolve("notes.md").readText()
        assertTrue(afterSecond.contains("] first\n- ["))
        assertTrue(afterSecond.endsWith("] second\n"))

        // The action defaults to add when omitted.
        tool.execute(JSONObject().put("text", "third"), context(sb))
        assertTrue(sb.resolve("notes.md").readText().endsWith("] third\n"))

        assertEquals("Заметки очищены", tool.execute(JSONObject().put("action", "clear"), context(sb)))
        assertEquals("", sb.resolve("notes.md").readText())
        assertEquals("", tool.execute(JSONObject().put("action", "list"), context(sb)))

        assertEquals("Неизвестное действие: drop", tool.execute(JSONObject().put("action", "DROP"), context(sb)))
    }

    @Test
    fun `notes tool validates text and size`() {
        val sb = sessionSandbox("notes-errors")
        val tool = NotesTool()

        assertTrue(
            errorOf { tool.execute(JSONObject().put("action", "add"), context(sb)) }
                .message!!.contains("Укажите text"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("action", "add").put("text", "   "), context(sb)) }
                .message!!.contains("Укажите text"),
        )
        assertTrue(
            errorOf {
                tool.execute(JSONObject().put("action", "add").put("text", "x".repeat(256 * 1024)), context(sb))
            }.message!!.contains("256 КБ"),
        )
    }

    // ---------------------------------------------------------------------- TimeTool

    @Test
    fun `time tool returns a formatted local timestamp`() = runBlocking {
        val sb = sessionSandbox("time")
        val text = TimeTool().execute(JSONObject(), context(sb))
        assertTrue(
            Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2} \S+ \(epoch \d+\)$""").matches(text),
        )
        assertEquals(0, TimeTool().parameters.getJSONObject("properties").length())

        val viaRegistry = ToolRegistry(null, manager).execute(
            ToolCall("get_time", "{}"),
            Settings(toolsEnabled = true, enabledTools = setOf("get_time")),
            sessionId = "time",
        )
        assertFalse(viaRegistry.isError)
        assertTrue(
            Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2} \S+ \(epoch \d+\)$""").matches(viaRegistry.text),
        )
    }

    // ------------------------------------------------------------------ HttpGetTool

    @Test
    fun `http_get validates the url before connecting`() {
        val sb = sessionSandbox("http")
        val tool = HttpGetTool()

        assertTrue(errorOf { tool.execute(JSONObject(), context(sb)) }.message!!.contains("Укажите url"))
        assertTrue(errorOf { tool.execute(JSONObject().put("url", "   "), context(sb)) }.message!!.contains("Укажите url"))
        assertTrue(
            errorOf { tool.execute(JSONObject().put("url", "ftp://example.com/x"), context(sb)) }
                .message!!.contains("только http и https"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("url", "file:///etc/passwd"), context(sb)) }
                .message!!.contains("только http и https"),
        )

        val malformed = errorOf { tool.execute(JSONObject().put("url", "notaurl"), context(sb)) }
        assertTrue("expected MalformedURLException, got $malformed", malformed is MalformedURLException)

        assertTrue(
            errorOf { tool.execute(JSONObject().put("url", "http://"), context(sb)) }
                .message!!.contains("Некорректный URL"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("url", "http:///path"), context(sb)) }
                .message!!.contains("Некорректный URL"),
        )
    }

    @Test
    fun `http_get blocks private loopback and link-local addresses`() {
        val sb = sessionSandbox("http-private")
        val tool = HttpGetTool()
        val blocked = listOf(
            "http://127.0.0.1/",
            "http://10.0.0.1/",
            "http://172.16.5.5/",
            "http://192.168.1.1/",
            "http://169.254.1.1/",
            "http://0.0.0.0/",
            // 100.64.0.0/10 is not covered by InetAddress#isSiteLocalAddress.
            "http://100.64.0.1/",
            "http://[::1]/",
            // fc00::/7 is not covered by InetAddress#isSiteLocalAddress either.
            "http://[fc00::1]/",
            "http://[fd12:3456::1]/",
        )
        for (url in blocked) {
            val t = errorOf { tool.execute(JSONObject().put("url", url), context(sb)) }
            assertTrue("$url -> ${t.message}", t.message!!.contains("запрещены"))
        }

        // save_to must not bypass the address check.
        val saveTo = errorOf {
            tool.execute(JSONObject().put("url", "http://127.0.0.1/x").put("save_to", "saved.txt"), context(sb))
        }
        assertTrue(saveTo.message!!.contains("запрещены"))
        assertFalse(File(sb.root, "saved.txt").exists())
    }

    // ----------------------------------------------------------------- RunPythonTool

    @Test
    fun `run_python refuses to run without an android context`() {
        val t = assertThrows(Throwable::class.java) {
            runBlocking { RunPythonTool(null).execute(JSONObject().put("code", "print(1)"), context()) }
        }
        assertTrue(t is IllegalStateException)
        assertTrue(t.message!!.contains("Context"))
    }

    @Test
    fun `run_python validates arguments with a real context`() {
        val tool = RunPythonTool(RuntimeEnvironment.getApplication())
        val sb = sessionSandbox("python-args")

        assertTrue(errorOf { tool.execute(JSONObject(), context(sb)) }.message!!.contains("Укажите поле"))
        assertTrue(
            errorOf { tool.execute(JSONObject().put("code", "   "), context(sb)) }
                .message!!.contains("Укажите поле"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("code", "x".repeat(128 * 1024 + 1)), context(sb)) }
                .message!!.contains("Код превышает 128 КБ"),
        )
        assertTrue(
            errorOf { tool.execute(JSONObject().put("file", "missing.py"), context(sb)) }
                .message!!.contains("Файл не найден в песочнице"),
        )
    }

    @Test
    fun `run_python turns a native runtime failure into a tool error`() {
        val tool = RunPythonTool(RuntimeEnvironment.getApplication())
        val sb = sessionSandbox("python-native")
        sb.resolveForWrite("main.py").writeText("print(1)\n")

        // The host JVM has no CPython JNI libraries, so the runtime reports a
        // failure and the tool converts it into an IllegalStateException.
        val t = errorOf {
            tool.execute(
                JSONObject().put("file", "main.py").put("args", JSONArray().put("a").put("b")),
                context(sb),
            )
        }
        assertTrue("unexpected ${t::class.java.name}: ${t.message}", t is IllegalStateException)
        assertTrue(t.message!!.contains("Ошибка Python"))

        // `code` only: the file argument is empty and the first argv entry is "".
        val fromCode = errorOf { tool.execute(JSONObject().put("code", "print(1)"), context(sb)) }
        assertTrue(fromCode is IllegalStateException)

        // A plain string in `args` is appended to sys.argv as a single value.
        val fromStringArgs = errorOf {
            tool.execute(JSONObject().put("file", "main.py").put("args", "--flag"), context(sb))
        }
        assertTrue(fromStringArgs is IllegalStateException)
    }

    @Test
    fun `python host bridge refuses recursion and forwards tool results`() {
        val sb = sessionSandbox("python-host")
        val registry = ToolRegistry(null, manager)
        val host = PythonHost(ToolRunContext(allToolsSettings, registry, sb, "python-host"))

        val recursive = JSONObject(host.callTool("run_python", "{}"))
        assertFalse(recursive.getBoolean("ok"))
        assertTrue(recursive.getString("error").contains("рекурсивно"))
        assertFalse(JSONObject(host.callTool("python", "{}")).getBoolean("ok"))

        val ok = JSONObject(host.callTool("calculator", """{"expression":"2+2"}"""))
        assertTrue(ok.getBoolean("ok"))
        assertEquals("2+2 = 4", ok.getString("result"))

        val failure = JSONObject(host.callTool("read_file", """{"path":"nope.txt"}"""))
        assertFalse(failure.getBoolean("ok"))
        assertTrue(failure.getString("error").contains("Файл не найден"))
    }
}
