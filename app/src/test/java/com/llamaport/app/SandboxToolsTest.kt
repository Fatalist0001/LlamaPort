package com.llamaport.app

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SandboxToolsTest {

    private lateinit var tempDir: File
    private lateinit var manager: SandboxManager
    private lateinit var registry: ToolRegistry
    private val enabledSettings = Settings(
        toolsEnabled = true,
        enabledTools = ToolRegistry.DEFAULT_ENABLED_TOOLS,
    )

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("llamaport-sandbox-test").toFile()
        manager = SandboxManager(tempDir)
        registry = ToolRegistry(context = null, sandboxManager = manager)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `per-chat sandboxes are isolated and block path traversal`() = runBlocking {
        val writeA = registry.execute(
            call = ToolCall(
                name = "write_file",
                arguments = JSONObject()
                    .put("path", "src/hello.py")
                    .put("content", "print('from chat A')\n")
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-a",
        )
        assertFalse(writeA.isError)

        // Chat B should have an empty sandbox.
        val listB = registry.execute(
            call = ToolCall("list_dir", "{}"),
            settings = enabledSettings,
            sessionId = "chat-b",
        )
        assertFalse(listB.isError)
        assertEquals("(песочница пуста)", listB.text)

        // Chat B cannot traverse into Chat A via ../
        val escapeAttempt = registry.execute(
            call = ToolCall(
                name = "read_file",
                arguments = JSONObject().put("path", "../chat-a/src/hello.py").toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-b",
        )
        assertTrue(escapeAttempt.isError)
        assertTrue(escapeAttempt.text.contains("вне песочницы"))
    }

    @Test
    fun `write_file append and read_file line range work as expected`() = runBlocking {
        val content = (1..10).joinToString("\n") { "line-$it" }
        val write = registry.execute(
            call = ToolCall(
                name = "write_file",
                arguments = JSONObject()
                    .put("path", "notes/log.txt")
                    .put("content", content)
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-1",
        )
        assertFalse(write.isError)

        val append = registry.execute(
            call = ToolCall(
                name = "write_file",
                arguments = JSONObject()
                    .put("path", "notes/log.txt")
                    .put("content", "\nline-11")
                    .put("append", true)
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-1",
        )
        assertFalse(append.isError)

        val ranged = registry.execute(
            call = ToolCall(
                name = "read_file",
                arguments = JSONObject()
                    .put("path", "notes/log.txt")
                    .put("offset", 9)
                    .put("limit", 3)
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-1",
        )
        assertFalse(ranged.isError)
        assertTrue(ranged.text.contains("строки 9..11 из 11"))
        assertTrue(ranged.text.contains("9: line-9"))
        assertTrue(ranged.text.contains("11: line-11"))
        assertFalse(ranged.text.contains("8: line-8"))
    }

    @Test
    fun `edit_file enforces unique match unless replace_all is true`() = runBlocking {
        registry.execute(
            call = ToolCall(
                name = "write_file",
                arguments = JSONObject()
                    .put("path", "app.py")
                    .put("content", "x = 1\ny = 1\nx = 1\n")
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-edit",
        )

        // Ambiguous without replace_all -> error
        val ambiguous = registry.execute(
            call = ToolCall(
                name = "edit_file",
                arguments = JSONObject()
                    .put("path", "app.py")
                    .put("old_text", "x = 1")
                    .put("new_text", "x = 2")
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-edit",
        )
        assertTrue(ambiguous.isError)
        assertTrue(ambiguous.text.contains("replace_all"))

        // With replace_all = true -> replaces both
        val replaceAll = registry.execute(
            call = ToolCall(
                name = "edit_file",
                arguments = JSONObject()
                    .put("path", "app.py")
                    .put("old_text", "x = 1")
                    .put("new_text", "x = 42")
                    .put("replace_all", true)
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-edit",
        )
        assertFalse(replaceAll.isError)

        val readBack = registry.execute(
            call = ToolCall(
                name = "read_file",
                arguments = JSONObject().put("path", "app.py").toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-edit",
        )
        assertEquals("x = 42\ny = 1\nx = 42\n", readBack.text)
    }

    @Test
    fun `search_files move_file and delete_file manage workspace`() = runBlocking {
        registry.execute(
            call = ToolCall(
                name = "write_file",
                arguments = JSONObject()
                    .put("path", "a.py")
                    .put("content", "def compute_magic():\n    return 123\n")
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-ops",
        )

        val search = registry.execute(
            call = ToolCall(
                name = "search_files",
                arguments = JSONObject()
                    .put("query", "compute_magic")
                    .put("glob", "*.py")
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-ops",
        )
        assertFalse(search.isError)
        assertTrue(search.text.contains("a.py:1: def compute_magic():"))

        val moved = registry.execute(
            call = ToolCall(
                name = "move_file",
                arguments = JSONObject()
                    .put("from", "a.py")
                    .put("to", "pkg/b.py")
                    .toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-ops",
        )
        assertFalse(moved.isError)
        assertTrue(manager.forSession("chat-ops").resolve("pkg/b.py").exists())
        assertFalse(File(manager.forSession("chat-ops").root, "a.py").exists())

        val deleted = registry.execute(
            call = ToolCall(
                name = "delete_file",
                arguments = JSONObject().put("path", "pkg").toString(),
            ),
            settings = enabledSettings,
            sessionId = "chat-ops",
        )
        assertFalse(deleted.isError)
        assertEquals(0, manager.forSession("chat-ops").computeSummary().fileCount)
    }

    @Test
    fun `legacy sandbox migrates into active session and orphans are cleaned up`() {
        val legacyDir = File(tempDir, "sandbox").apply { mkdirs() }
        File(legacyDir, "legacy.txt").writeText("preserved", Charsets.UTF_8)

        manager.migrateLegacyIfNeeded("active-chat")
        assertFalse(legacyDir.exists())
        assertEquals(
            "preserved",
            File(manager.forSession("active-chat").root, "legacy.txt").readText(Charsets.UTF_8),
        )

        manager.forSession("orphan-chat").resolveForWrite("temp.txt").writeText("x")
        manager.cleanupOrphans(setOf("active-chat"))
        assertTrue(File(manager.sandboxesRoot, "active-chat").exists())
        assertFalse(File(manager.sandboxesRoot, "orphan-chat").exists())
    }
}
