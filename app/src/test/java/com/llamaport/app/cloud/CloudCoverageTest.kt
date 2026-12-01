package com.llamaport.app.cloud

import com.llamaport.app.Settings
import com.llamaport.app.phone.PhoneBrainException
import com.llamaport.app.phone.PhoneCloudBrain
import com.llamaport.app.phone.PhoneConfig
import com.llamaport.app.phone.PhoneImage
import com.llamaport.app.phone.PhoneNode
import com.llamaport.app.phone.PhoneScreen
import com.llamaport.app.phone.PhoneTrust
import com.llamaport.app.phone.PhoneTurn
import com.llamaport.app.phone.PhoneWire
import com.llamaport.app.phone.phoneEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.InflaterInputStream
import kotlin.random.Random

/**
 * Extra JVM coverage for the cloud layer: the remaining [CloudClient] branches
 * (consume, retries, cancellations, native tool assembly, probe/probeVision),
 * [SseReader] frame reassembly, [CloudStore] failure paths, the pure
 * [CloudWire]/[CloudModels] helpers and the real [HttpUrlTransport] against a
 * loopback HTTP server. It also drives `PhoneCloudBrain` through a fake
 * transport.
 *
 * Only the loopback server talks over a socket, and it is bound to 127.0.0.1;
 * no provider is ever contacted.
 */
class CloudCoverageTest {

    @get:Rule
    val cloudCoverageFolder = TemporaryFolder()

    // ------------------------------------------------------------- fakes

    private class CloudCoverageTransport(
        private val onGet: (String, Map<String, String>) -> CloudHttp =
            { _, _ -> CloudHttp(500, "unscripted GET") },
        private val onPost: (String, Map<String, String>, String) -> CloudHttp =
            { _, _, _ -> CloudHttp(500, "unscripted POST") },
    ) : CloudTransport {
        val getUrls = ArrayList<String>()
        val postUrls = ArrayList<String>()
        val postBodies = ArrayList<String>()
        val postHeaders = ArrayList<Map<String, String>>()
        var abortCount = 0
            private set

        override fun get(url: String, headers: Map<String, String>, connectTimeoutMs: Int, readTimeoutMs: Int): CloudHttp {
            getUrls += url
            return onGet(url, headers)
        }

        override fun post(url: String, headers: Map<String, String>, body: String, connectTimeoutMs: Int, readTimeoutMs: Int): CloudHttp {
            postUrls += url
            postBodies += body
            postHeaders += headers
            return onPost(url, headers, body)
        }

        override fun abort() {
            abortCount++
        }
    }

    /** Hands out at most [chunk] bytes per read, so line/frame assembly is real. */
    private class CloudCoverageSlowInput(private val data: ByteArray, private val chunk: Int) : InputStream() {
        private var position = 0

        override fun read(): Int = if (position >= data.size) -1 else data[position++].toInt() and 0xff

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return -1
            val count = minOf(chunk, length, data.size - position)
            System.arraycopy(data, position, buffer, offset, count)
            position += count
            return count
        }
    }

    private class CloudCoverageFailingInput(private val message: String) : InputStream() {
        override fun read(): Int = throw IOException(message)
        override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException(message)
    }

    /** An endless body, used to prove the 1 MiB private-screen cap. */
    private class CloudCoverageUnboundedInput : InputStream() {
        override fun read(): Int = 65
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            b.fill(65.toByte(), off, off + len)
            return len
        }
    }

    private class CloudCoverageUnboundedConnection(url: URL) : HttpURLConnection(url) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = 200
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getInputStream(): InputStream = CloudCoverageUnboundedInput()
    }

    private class CloudCoverageErrorConnection(
        url: URL,
        private val code: Int,
        private val error: String,
    ) : HttpURLConnection(url) {
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = code
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getErrorStream(): InputStream = error.toByteArray(Charsets.UTF_8).inputStream()
    }

    // ------------------------------------------------------------- helpers

    private fun cloudCoverageRequest(
        baseUrl: String = "https://api.test/v1",
        apiKey: String = "sk-test",
        compat: CloudCompat = CloudCompat(),
        maxTokens: Int = 8,
        tools: JSONArray? = null,
        toolChoice: String? = null,
    ) = CloudChatRequest(
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = "test-model",
        messages = JSONArray().put(JSONObject().put("role", "user").put("content", "hi")),
        temperature = 0.5f,
        topP = 0.9f,
        topK = 32,
        maxTokens = maxTokens,
        compat = compat,
        tools = tools,
        toolChoice = toolChoice,
    )

    private fun cloudCoverageStream(text: String, chunk: Int = 3): InputStream =
        CloudCoverageSlowInput(text.toByteArray(Charsets.UTF_8), chunk)

    private fun cloudCoverageReader(text: String, chunk: Int = 1): SseReader =
        SseReader(BufferedReader(InputStreamReader(CloudCoverageSlowInput(text.toByteArray(Charsets.UTF_8), chunk), Charsets.UTF_8)))

    private fun cloudCoverageSse(vararg payloads: String): String =
        payloads.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"

    /** Written with escapes so the tags cannot be mistaken for reasoning markup. */
    private val cloudCoverageThinkOpen = "\u003cthink\u003e"
    private val cloudCoverageThinkClose = "\u003c/think\u003e"

    private fun cloudCoverageDelta(content: String? = null, reasoning: String? = null): String {
        val delta = JSONObject()
        if (content != null) delta.put("content", content)
        if (reasoning != null) delta.put("reasoning_content", reasoning)
        return JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", delta))).toString()
    }

    private fun cloudCoverageToolFrame(index: Int, id: String? = null, name: String? = null, arguments: String? = null): String {
        val function = JSONObject()
        if (name != null) function.put("name", name)
        if (arguments != null) function.put("arguments", arguments)
        val call = JSONObject().put("index", index).put("function", function)
        if (id != null) call.put("id", id)
        val delta = JSONObject().put("tool_calls", JSONArray().put(call))
        return JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", delta))).toString()
    }

    private fun cloudCoveragePlain(content: String): CloudHttp =
        CloudHttp(200, JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject().put("content", content)))).toString())

    private fun cloudCoverageError(code: Int, body: String) = CloudHttp(code, body)

    private fun cloudCoverageChat(transport: CloudTransport, request: CloudChatRequest = cloudCoverageRequest()): CloudChatResult =
        runBlocking { CloudClient(transport).chat(request) }

    // ============================================================ CloudClient

    @Test
    fun `a plain json body is decoded even with stream enabled`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(
                200,
                body = """{"choices":[{"message":{"content":"plain"}}],"usage":{"prompt_tokens":4,"completion_tokens":2}}""",
            )
        })

        val result = CloudClient(transport).chat(cloudCoverageRequest())

        assertEquals("plain", result.text)
        assertEquals(4, result.promptTokens)
        assertEquals(2, result.completionTokens)
    }

    @Test
    fun `a non-streamed profile drains the stream and parses it as json`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(200, stream = cloudCoverageStream("""{"choices":[{"message":{"content":"drained"}}]}"""))
        })

        val result = CloudClient(transport).chat(cloudCoverageRequest(compat = CloudCompat(stream = false)))

        assertEquals("drained", result.text)
    }

    @Test
    fun `an empty sse body yields an empty answer`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, stream = cloudCoverageStream("")) })

        val result = CloudClient(transport).chat(cloudCoverageRequest())

        assertEquals("", result.text)
        assertNull(result.nativeToolMarkers)
    }

    @Test
    fun `a non-sse body is still parsed as json`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, stream = cloudCoverageStream("{}")) })

        val result = CloudClient(transport).chat(cloudCoverageRequest())

        assertEquals("", result.text)
    }

    @Test
    fun `an invalid body is reported instead of silently ignored`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, stream = cloudCoverageStream("not json at all")) })

        val error = assertThrows(CloudException::class.java) { cloudCoverageChat(transport) }

        assertTrue(error.message!!.contains("Некорректный ответ"))
    }

    @Test
    fun `an sse error frame becomes a readable provider error`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(200, stream = cloudCoverageStream(cloudCoverageSse("""{"error":{"message":"boom"}}""")))
        })

        val error = assertThrows(CloudException::class.java) { cloudCoverageChat(transport) }

        assertTrue(error.message!!.contains("Провайдер вернул ошибку: boom"))
    }

    @Test
    fun `a json error object in a 200 body is surfaced`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, """{"error":{"message":"nope"}}""") })

        val error = assertThrows(CloudException::class.java) { cloudCoverageChat(transport) }

        assertTrue(error.message!!.contains("nope"))
        assertEquals(200, error.httpCode)
    }

    @Test
    fun `an io failure while posting is reported as no connection`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> throw IOException("reset by peer") })

        val error = assertThrows(CloudException::class.java) { cloudCoverageChat(transport) }

        assertTrue(error.message!!.contains("Нет связи с провайдером"))
        assertEquals(0, error.httpCode)
    }

    @Test
    fun `an io failure mid stream is reported as an interrupted connection`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(200, stream = CloudCoverageFailingInput("pipe burst"))
        })

        val error = assertThrows(CloudException::class.java) { cloudCoverageChat(transport) }

        assertTrue(error.message!!.contains("Соединение прервалось"))
        assertTrue(error.message!!.contains("pipe burst"))
    }

    @Test
    fun `non-negotiable http statuses map to readable messages`() {
        val expected = mapOf(
            401 to "Ключ не принят",
            403 to "Ключ не принят",
            404 to "base URL",
            405 to "Метод",
            408 to "вовремя",
            413 to "слишком большой",
            429 to "Слишком много",
            500 to "стороне провайдера",
            503 to "стороне провайдера",
            504 to "вовремя",
            418 to "Ошибка API",
        )
        for ((code, fragment) in expected) {
            val transport = CloudCoverageTransport(onPost = { _, _, _ ->
                cloudCoverageError(code, """{"error":{"message":"denied"}}""")
            })

            val error = assertThrows(CloudException::class.java) { cloudCoverageChat(transport) }

            assertEquals(code, error.httpCode)
            assertTrue("HTTP $code -> ${error.message}", error.message!!.contains(fragment))
            assertEquals(1, transport.postBodies.size)
        }
    }

    @Test
    fun `three rejected parameters exhaust the attempts and the last error wins`() {
        val bodies = ArrayDeque(
            listOf(
                """{"error":{"message":"Unsupported parameter: 'top_k'"}}""",
                """{"error":{"message":"Unsupported parameter: 'top_p'"}}""",
                """{"error":{"message":"Unsupported parameter: 'temperature'"}}""",
            ),
        )
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> cloudCoverageError(400, bodies.removeFirst()) })

        val error = assertThrows(CloudException::class.java) { cloudCoverageChat(transport) }

        assertEquals(3, transport.postBodies.size)
        assertEquals(400, error.httpCode)
        assertTrue(error.message!!.contains("temperature"))
    }

    @Test
    fun `a rejected parameter that is already disabled does not trigger a retry`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            cloudCoverageError(400, """{"error":{"message":"Unsupported parameter: 'top_k'"}}""")
        })

        assertThrows(CloudException::class.java) {
            cloudCoverageChat(transport, cloudCoverageRequest(compat = CloudCompat(topK = false)))
        }

        assertEquals(1, transport.postBodies.size)
    }

    @Test
    fun `cancellation right after the request closes the stream`() {
        var closed = false
        val stream = object : InputStream() {
            override fun read(): Int = -1
            override fun close() {
                closed = true
            }
        }
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, stream = stream) })
        // Call 1 is the entry check, call 2 starts the attempt, call 3 runs
        // right after post() returned, before anything is consumed.
        var calls = 0

        assertThrows(CloudCancelled::class.java) {
            runBlocking { CloudClient(transport).chat(cloudCoverageRequest(), isCancelled = { ++calls > 2 }) }
        }
        assertTrue(closed)
    }

    @Test
    fun `a stop that lands after the stream finished still cancels the answer`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(200, stream = cloudCoverageStream(cloudCoverageSse()))
        })
        // chatBlocking asks isCancelled once at entry, once per attempt, once
        // after the post, once per SSE frame and once before returning; the
        // sixth call is the final "stopped" check in chat().
        var calls = 0

        assertThrows(CloudCancelled::class.java) {
            runBlocking { CloudClient(transport).chat(cloudCoverageRequest(), isCancelled = { ++calls > 5 }) }
        }
    }

    @Test
    fun `fragmented native tool calls are joined per index into canonical markers`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(
                200,
                stream = cloudCoverageStream(
                    cloudCoverageSse(
                        cloudCoverageToolFrame(0, id = "call_1", name = "read_", arguments = """{"path":"""),
                        cloudCoverageToolFrame(0, name = "screen", arguments = "\"a.txt\"}"),
                        cloudCoverageToolFrame(1, name = "get_time"),
                    ),
                ),
            )
        })

        val result = cloudCoverageChat(transport)

        val expected = """<tool_call>{"name":"read_screen","arguments":{"path":"a.txt"}}</tool_call>""" + "\n" +
            """<tool_call>{"name":"get_time","arguments":{}}</tool_call>"""
        assertEquals(expected, result.nativeToolMarkers)
        assertEquals(expected, result.text)
        // One content delta did not exist; the two tool calls count as tokens.
        assertEquals(2, result.completionTokens)
    }

    @Test
    fun `a tool name that repeats a known prefix replaces it instead of growing`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(
                200,
                stream = cloudCoverageStream(
                    cloudCoverageSse(
                        cloudCoverageToolFrame(0, name = "read_screen_full", arguments = "{}"),
                        cloudCoverageToolFrame(0, name = "read_screen"),
                    ),
                ),
            )
        })

        val result = cloudCoverageChat(transport)

        assertEquals("""<tool_call>{"name":"read_screen","arguments":{}}</tool_call>""", result.nativeToolMarkers)
    }

    @Test
    fun `reasoning that never turns into content is closed when the stream ends`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(
                200,
                stream = cloudCoverageStream(
                    cloudCoverageSse(
                        cloudCoverageDelta(reasoning = "one "),
                        cloudCoverageDelta(reasoning = "two"),
                    ),
                ),
            )
        })

        val result = cloudCoverageChat(transport)

        assertEquals(cloudCoverageThinkOpen + "one two" + cloudCoverageThinkClose, result.text)
        assertNull(result.nativeToolMarkers)
    }

    @Test
    fun `narration before tool markers gets exactly one separating newline`() {
        for (content in listOf("narration", "narration\n")) {
            val transport = CloudCoverageTransport(onPost = { _, _, _ ->
                CloudHttp(
                    200,
                    stream = cloudCoverageStream(
                        cloudCoverageSse(
                            cloudCoverageDelta(content = content),
                            cloudCoverageToolFrame(0, name = "get_time", arguments = "{}"),
                        ),
                    ),
                )
            })

            val result = cloudCoverageChat(transport)

            // finish() adds a separator only when the narration does not already end with one.
            val separator = if (content.endsWith("\n")) "" else "\n"
            assertEquals(content + separator + """<tool_call>{"name":"get_time","arguments":{}}</tool_call>""", result.text)
        }
    }

    @Test
    fun `a plain body can carry reasoning and array-shaped content parts`() {
        val message = JSONObject()
            .put("reasoning", "because")
            .put("content", JSONArray()
                .put(JSONObject().put("type", "text").put("text", "part one "))
                .put(JSONObject().put("text", "part two")))
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(200, JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message))).toString())
        })

        val result = cloudCoverageChat(transport)

        assertEquals(
            cloudCoverageThinkOpen + "because" + cloudCoverageThinkClose + "part one part two",
            result.text,
        )
    }

    // ------------------------------------------------------------------ probe

    @Test
    fun `probe reports a model that only answers in streaming mode`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, body ->
            if (body.contains("\"stream\":true")) {
                CloudHttp(200, stream = cloudCoverageStream(cloudCoverageSse(cloudCoverageDelta(content = "ok"))))
            } else {
                cloudCoverageError(400, """{"error":{"message":"Invalid request"}}""")
            }
        })

        val result = CloudClient(transport).probe("https://api.test/v1", "sk-test", "m", CloudCompat())

        assertTrue(result.reachable)
        assertTrue(result.rows.any { it.label == "Модель и сообщения" && it.ok && it.detail.contains("только в потоковом") })
        assertTrue(result.rows.any { it.label == "Остальные параметры" && !it.ok })
    }

    @Test
    fun `probe records a provider that rejects streaming but answers without it`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, body ->
            if (body.contains("\"stream\":true")) {
                cloudCoverageError(401, """{"error":{"message":"bad key"}}""")
            } else {
                cloudCoveragePlain("ok")
            }
        })

        val result = CloudClient(transport).probe("https://api.test/v1", "sk-test", "m", CloudCompat())

        assertFalse(result.compat.stream)
        assertTrue(result.rows.any { it.label == "Потоковый ответ" && !it.ok && it.detail.contains("без потока") })
    }

    @Test
    fun `probe surfaces the message of a non-api failure`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> throw RuntimeException("boom") })

        val result = CloudClient(transport).probe("https://api.test/v1", "sk-test", "m", CloudCompat())

        assertFalse(result.reachable)
        assertTrue(result.rows.any { it.label == "Модель и сообщения" && !it.ok && it.detail == "boom" })
    }

    @Test
    fun `probe reports max_tokens downgraded to max_completion_tokens`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, body ->
            when {
                body.contains("max_completion_tokens") -> {
                    if (body.contains("\"stream\":true")) {
                        CloudHttp(200, stream = cloudCoverageStream(cloudCoverageSse(cloudCoverageDelta(content = "ok"))))
                    } else {
                        cloudCoveragePlain("ok")
                    }
                }
                body.contains("max_tokens") ->
                    cloudCoverageError(400, """{"error":{"message":"max_tokens is not supported"}}""")
                else -> cloudCoverageError(500, "unexpected")
            }
        })

        val result = CloudClient(transport).probe("https://api.test/v1", "sk-test", "m", CloudCompat())

        assertEquals(MaxTokensField.MaxCompletionTokens, result.compat.maxTokensField)
        val row = result.rows.single { it.label == "max_tokens" }
        assertTrue(row.ok)
        assertEquals("используется max_completion_tokens", row.detail)
    }

    @Test
    fun `probe reports no token limit when the api rejects both fields`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, body ->
            when {
                body.contains("max_completion_tokens") ->
                    cloudCoverageError(400, """{"error":{"message":"max_completion_tokens is not supported"}}""")
                body.contains("max_tokens") ->
                    cloudCoverageError(400, """{"error":{"message":"max_tokens is not supported"}}""")
                body.contains("\"stream\":true") ->
                    CloudHttp(200, stream = cloudCoverageStream(cloudCoverageSse(cloudCoverageDelta(content = "ok"))))
                else -> cloudCoveragePlain("ok")
            }
        })

        val result = CloudClient(transport).probe("https://api.test/v1", "sk-test", "m", CloudCompat())

        assertEquals(MaxTokensField.None, result.compat.maxTokensField)
        val row = result.rows.single { it.label == "max_tokens" }
        assertFalse(row.ok)
        assertEquals("не отправляется", row.detail)
    }

    @Test
    fun `probe keeps the native-tools preference and timestamps the check`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, body ->
            if (body.contains("\"stream\":true")) {
                CloudHttp(200, stream = cloudCoverageStream(cloudCoverageSse(cloudCoverageDelta(content = "ok"))))
            } else {
                cloudCoveragePlain("ok")
            }
        })

        val before = System.currentTimeMillis()
        val result = CloudClient(transport).probe("https://api.test/v1", "sk-test", "m", CloudCompat(nativeTools = false))

        assertFalse(result.compat.nativeTools)
        assertTrue(result.compat.checkedAt >= before)
    }

    @Test
    fun `probeVision reports an inconclusive check when the api is unreachable`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> throw IOException("offline") })

        val result = CloudClient(transport, privateScreen = true)
            .probeVision("https://api.test/v1", "", "m", CloudCompat(stream = false))

        assertEquals(VisionSupport.Unknown, result.support)
        assertTrue(result.detail.contains("не завершена"))
    }

    @Test
    fun `probeVision treats an image rejection in the body as unsupported`() = runBlocking {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            cloudCoverageError(400, """{"error":{"message":"this model does not support images"}}""")
        })

        val result = CloudClient(transport)
            .probeVision("https://api.test/v1", "", "m", CloudCompat(stream = false))

        assertEquals(VisionSupport.Unsupported, result.support)
    }

    // =============================================================== SseReader

    @Test
    fun `sse reader decodes a complete frame`() {
        val reader = cloudCoverageReader("data: " + cloudCoverageDelta(content = "hi") + "\n\n")

        val event = reader.next()!!

        assertEquals("hi", event.content)
        assertNull(reader.next())
    }

    @Test
    fun `sse reader joins a frame split over several data lines`() {
        val body = "data: {\"choices\":\n" +
            "data: [{\"delta\":{\"content\":\"ok\"}}]}\n\n"
        val reader = cloudCoverageReader(body)

        val event = reader.next()!!

        assertEquals("ok", event.content)
    }

    @Test
    fun `sse reader flushes the final frame without a trailing blank line`() {
        val body = "data: {\"choices\":\n" +
            "data: [{\"delta\":{\"content\":\"z\"}}]}"
        val reader = cloudCoverageReader(body)

        val event = reader.next()!!

        assertEquals("z", event.content)
        assertNull(reader.next())
    }

    @Test
    fun `sse reader accepts crlf separators`() {
        val reader = cloudCoverageReader("data: " + cloudCoverageDelta(content = "a") + "\r\n\r\n")

        assertEquals("a", reader.next()!!.content)
    }

    @Test
    fun `sse reader ignores comments and unrelated fields`() {
        val body = "event: message\nid: 3\nretry: 5\n: keep-alive\n" +
            "data: " + cloudCoverageDelta(content = "x") + "\n\n"
        val reader = cloudCoverageReader(body)

        assertEquals("x", reader.next()!!.content)
    }

    @Test
    fun `sse reader stops on the done sentinel`() {
        val event = cloudCoverageReader("data: [DONE]\n\n").next()!!

        assertTrue(event.done)
    }

    @Test
    fun `sse reader turns an error frame into a failure`() {
        val named = cloudCoverageReader("data: {\"error\":{\"message\":\"bad\"}}\n\n").next()!!
        assertEquals("bad", named.failure)

        val anonymous = cloudCoverageReader("data: {\"error\":{}}\n\n").next()!!
        assertNotNull(anonymous.failure)
        assertEquals("{}", anonymous.failure)
    }

    @Test
    fun `sse reader ignores a payload that is not json but keeps the raw text`() {
        val reader = cloudCoverageReader("data: not json\n\n")

        assertNull(reader.next())
        assertTrue(reader.rawText().contains("not json"))
    }

    @Test
    fun `sse reader ignores a data line with an empty payload`() {
        val reader = cloudCoverageReader("data:\n\n" + "data: " + cloudCoverageDelta(content = "after") + "\n\n")

        assertEquals("after", reader.next()!!.content)
    }

    @Test
    fun `sse reader decodes usage reasoning and tool calls`() {
        val payload = JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("delta", JSONObject()
                .put("reasoning_content", "why")
                .put("tool_calls", JSONArray().put(JSONObject()
                    .put("index", 0)
                    .put("id", "c1")
                    .put("function", JSONObject().put("name", "f").put("arguments", "{}")))))))
            .put("usage", JSONObject().put("prompt_tokens", 3).put("completion_tokens", 4))
        val event = cloudCoverageReader("data: $payload\n\n").next()!!

        assertEquals("why", event.reasoning)
        assertEquals(3, event.promptTokens)
        assertEquals(4, event.completionTokens)
        assertEquals(1, event.toolCalls.size)
        assertEquals("f", event.toolCalls[0].name)
    }

    @Test
    fun `sse reader decodes a non-streamed message choice`() {
        val payload = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject()
            .put("content", "m")
            .put("reasoning_content", "r"))))

        val event = cloudCoverageReader("data: $payload\n\n").next()!!

        assertEquals("m", event.content)
        assertEquals("r", event.reasoning)
    }

    @Test
    fun `sse reader exposes the accumulated raw text`() {
        val reader = cloudCoverageReader("data: " + cloudCoverageDelta(content = "x") + "\n\n")
        assertEquals("", reader.rawText())

        reader.next()

        assertTrue(reader.rawText().contains("data:"))
    }

    // ============================================================== CloudStore

    private fun cloudCoverageStoreFile(): java.io.File =
        java.io.File(cloudCoverageFolder.root, CloudStore.FILE_NAME)

    @Test
    fun `a newer store version is reported but still read`() {
        val errors = ArrayList<String>()
        cloudCoverageStoreFile().writeText("""{"version":2,"providers":[{"id":"p","name":"P","baseUrl":"https://x/v1"}]}""")

        val stored = CloudStore(cloudCoverageFolder.root) { message, _ -> errors += message }.load()

        assertEquals(1, stored.providers.size)
        assertEquals(1, errors.size)
        assertTrue(errors[0].contains("newer"))
    }

    @Test
    fun `a failed read is reported and the file is quarantined`() {
        val errors = ArrayList<String>()
        cloudCoverageStoreFile().writeText("{not json")

        CloudStore(cloudCoverageFolder.root) { message, _ -> errors += message }.load()

        assertEquals(1, errors.size)
        assertTrue(errors[0].contains("failed to read"))
        assertTrue(java.io.File(cloudCoverageFolder.root, "${CloudStore.FILE_NAME}.bad").exists())
    }

    @Test
    fun `a failed save is reported and does not throw`() {
        val errors = ArrayList<String>()
        // A directory with content cannot be deleted or overwritten by rename.
        cloudCoverageStoreFile().mkdirs()
        java.io.File(cloudCoverageStoreFile(), "child").writeText("x")

        CloudStore(cloudCoverageFolder.root) { message, _ -> errors += message }
            .save(listOf(CloudProvider("p", "P", "https://x/v1")), null)

        assertTrue(errors.any { it.contains("failed to save") })
    }

    @Test
    fun `unknown fields are ignored on load`() {
        cloudCoverageStoreFile().writeText(
            """
            {
              "version": 1,
              "futureTopLevel": {"a": 1},
              "providers": [
                {
                  "id": "p",
                  "name": "P",
                  "baseUrl": "https://x/v1",
                  "apiKey": "k",
                  "models": ["a", "b"],
                  "futureProviderField": true,
                  "compat": {"topK": false, "futureCompatField": 1}
                }
              ],
              "active": {"providerId": "p", "modelId": "b", "extra": 2}
            }
            """.trimIndent(),
        )

        val stored = CloudStore(cloudCoverageFolder.root).load()

        val provider = stored.providers.single()
        assertEquals("k", provider.apiKey)
        assertEquals(listOf("a", "b"), provider.models)
        assertFalse(provider.compat.topK)
        assertEquals(CloudModelRef("p", "b"), stored.active)
    }

    @Test
    fun `a provider without a base url is skipped`() {
        cloudCoverageStoreFile().writeText(
            """{"version":1,"providers":[{"id":"p","name":"P","baseUrl":"   "}]}""",
        )

        assertTrue(CloudStore(cloudCoverageFolder.root).load().providers.isEmpty())
    }

    @Test
    fun `a non-array providers field is treated as empty`() {
        cloudCoverageStoreFile().writeText("""{"version":1,"providers":{"id":"p"}}""")

        assertTrue(CloudStore(cloudCoverageFolder.root).load().providers.isEmpty())
    }

    // ================================================================ CloudWire

    @Test
    fun `contentOf reads strings arrays and rejects everything else`() {
        assertNull(CloudWire.contentOf(null, "content"))
        assertNull(CloudWire.contentOf(JSONObject(), "content"))
        assertNull(CloudWire.contentOf(JSONObject().put("content", JSONObject.NULL), "content"))
        assertNull(CloudWire.contentOf(JSONObject().put("content", ""), "content"))
        assertNull(CloudWire.contentOf(JSONObject().put("content", 5), "content"))
        assertEquals("x", CloudWire.contentOf(JSONObject().put("content", "x"), "content"))
        assertEquals(
            "ab",
            CloudWire.contentOf(
                JSONObject().put("content", JSONArray()
                    .put(JSONObject().put("text", "a"))
                    .put(JSONObject().put("text", "b"))),
                "content",
            ),
        )
        assertNull(CloudWire.contentOf(JSONObject().put("content", JSONArray().put("plain")), "content"))
    }

    @Test
    fun `toolCallDeltas reads modern and legacy shapes`() {
        assertTrue(CloudWire.toolCallDeltas(null).isEmpty())

        val modern = JSONObject().put("tool_calls", JSONArray()
            .put(JSONObject().put("id", "c1").put("function", JSONObject().put("name", "f").put("arguments", "{}")))
            .put(JSONObject().put("index", 7).put("function", JSONObject().put("name", "g")))
            .put(JSONObject().put("id", "c2"))
            .put("junk"))
        val deltas = CloudWire.toolCallDeltas(modern)
        assertEquals(3, deltas.size)
        assertEquals(0, deltas[0].index)
        assertEquals("c1", deltas[0].id)
        assertEquals("f", deltas[0].name)
        assertEquals("{}", deltas[0].arguments)
        assertEquals(7, deltas[1].index)
        assertEquals("", deltas[1].arguments)
        assertEquals("", deltas[2].name)

        val legacy = CloudWire.toolCallDeltas(
            JSONObject().put("function_call", JSONObject().put("name", "h").put("arguments", "1")),
        ).single()
        assertEquals(0, legacy.index)
        assertEquals("h", legacy.name)
        assertEquals("1", legacy.arguments)
    }

    @Test
    fun `withV1 returns null for an unparseable address`() {
        assertNull(CloudWire.withV1("http://["))
    }

    @Test
    fun `normalizeBaseUrl strips fragments and accepts uppercase schemes`() {
        assertEquals("https://h/v1", CloudWire.normalizeBaseUrl("https://h/v1#frag"))
        assertEquals("https://h/v1", CloudWire.normalizeBaseUrl("https://h/v1?q=1#frag"))
        assertEquals("HTTPS://h/v1", CloudWire.normalizeBaseUrl("HTTPS://h/v1"))
        assertEquals("HtTp://h/v1", CloudWire.normalizeBaseUrl("HtTp://h/v1"))
    }

    @Test
    fun `allowsPrivateScreen requires https without credentials`() {
        assertTrue(CloudWire.allowsPrivateScreen("https://h/v1"))
        assertTrue(CloudWire.allowsPrivateScreen("HTTPS://h/v1"))
        assertFalse(CloudWire.allowsPrivateScreen("http://h/v1"))
        assertFalse(CloudWire.allowsPrivateScreen("https://user:pw@h/v1"))
        assertFalse(CloudWire.allowsPrivateScreen("not a url"))
        assertFalse(CloudWire.allowsPrivateScreen(""))
    }

    @Test
    fun `errorMessage covers every status bucket`() {
        assertEquals("API отклонил запрос (HTTP 400)", CloudWire.errorMessage(400, ""))
        assertTrue(CloudWire.errorMessage(401, "").contains("Ключ не принят (HTTP 401)"))
        assertTrue(CloudWire.errorMessage(403, "").contains("Ключ не принят (HTTP 403)"))
        assertTrue(CloudWire.errorMessage(404, "").contains("Не найден"))
        assertTrue(CloudWire.errorMessage(405, "").contains("Метод"))
        assertTrue(CloudWire.errorMessage(408, "").contains("HTTP 408"))
        assertTrue(CloudWire.errorMessage(413, "").contains("слишком большой"))
        assertTrue(CloudWire.errorMessage(429, "").contains("Слишком много"))
        assertTrue(CloudWire.errorMessage(500, "").contains("HTTP 500"))
        assertTrue(CloudWire.errorMessage(599, "").contains("HTTP 599"))
        assertTrue(CloudWire.errorMessage(418, "").contains("HTTP 418"))
        // No detail: no trailing colon.
        assertFalse(CloudWire.errorMessage(400, "").contains(":"))
        // Plain text falls back to sanitize; json uses the provider message.
        assertTrue(CloudWire.errorMessage(400, "plain detail").endsWith("plain detail"))
        assertTrue(CloudWire.errorMessage(400, """{"error":{"message":"json detail"}}""").endsWith("json detail"))
    }

    @Test
    fun `providerError only reads object shaped error messages`() {
        assertNull(CloudWire.providerError("no json"))
        assertNull(CloudWire.providerError("{}"))
        assertNull(CloudWire.providerError("""{"error":{}}"""))
        assertNull(CloudWire.providerError("""{"error":{"message":""}}"""))
        assertNull(CloudWire.providerError("""{"error":"string"}"""))
        assertEquals("m", CloudWire.providerError("""{"error":{"message":"m"}}"""))
        assertEquals("nested", CloudWire.providerError("""{"error":{"error":"nested"}}"""))
    }

    @Test
    fun `downgrade handles tools and terminal token fields`() {
        val defaults = CloudCompat()
        assertFalse(CloudWire.downgrade(defaults, setOf("tools")).nativeTools)
        assertFalse(CloudWire.downgrade(defaults, setOf("tool_choice")).nativeTools)
        assertFalse(CloudWire.downgrade(defaults, setOf("temperature")).temperature)
        assertFalse(CloudWire.downgrade(defaults, setOf("top_p")).topP)
        assertEquals(
            MaxTokensField.MaxCompletionTokens,
            CloudWire.downgrade(CloudCompat(maxTokensField = MaxTokensField.MaxTokens), setOf("max_tokens")).maxTokensField,
        )
        assertEquals(
            MaxTokensField.None,
            CloudWire.downgrade(CloudCompat(maxTokensField = MaxTokensField.None), setOf("max_tokens")).maxTokensField,
        )
        assertEquals(
            MaxTokensField.None,
            CloudWire.downgrade(CloudCompat(maxTokensField = MaxTokensField.None), setOf("max_completion_tokens")).maxTokensField,
        )
    }

    @Test
    fun `looksLikeStreamProblem matches the stream wording only`() {
        assertTrue(CloudWire.looksLikeStreamProblem("stream is not supported"))
        assertTrue(CloudWire.looksLikeStreamProblem("STREAMING unavailable"))
        assertFalse(CloudWire.looksLikeStreamProblem("invalid api key"))
    }

    @Test
    fun `unsupportedParams respects word boundaries`() {
        val sent = setOf("top_k", "temperature")
        assertEquals(
            emptySet<String>(),
            CloudWire.unsupportedParams("""{"error":{"message":"unsupported parameter top_kx"}}""", sent),
        )
        assertEquals(
            setOf("top_k", "temperature"),
            CloudWire.unsupportedParams("""{"error":{"message":"unknown fields top_k and temperature"}}""", sent),
        )
    }

    @Test
    fun `model id parsing reads nested and odd shapes`() {
        assertEquals(listOf("m1"), CloudWire.parseModelIds("""{"data":[{"model":"m1"}]}"""))
        assertEquals(listOf("m2"), CloudWire.parseModelIds("""{"data":[{"name":"m2"}]}"""))
        assertEquals(emptyList<String>(), CloudWire.parseModelIds("""{"data":{"id":"x"}}"""))
        assertEquals(emptyList<String>(), CloudWire.parseModelIds("""{"data":[{}]}"""))
        assertEquals(listOf("a"), CloudWire.parseModelIds("""{"data":[123,"  a  "]}"""))
        assertEquals(listOf("a", "b"), CloudWire.parseModelIds("""{"data":[{"id":"a"}],"models":[{"id":"a"},{"id":"b"}]}"""))
    }

    @Test
    fun `imageObservation refuses empty bytes`() {
        assertThrows(IllegalArgumentException::class.java) {
            CloudWire.imageObservation("tree", "image/png", ByteArray(0))
        }
    }

    @Test
    fun `buildChatBody includes tools only when enabled and described`() {
        val tools = JSONArray().put(JSONObject().put("type", "function").put("function", JSONObject().put("name", "f")))
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "hi"))

        val withTools = CloudWire.buildChatBody("m", messages, 0f, 1f, 1, 1, CloudCompat(nativeTools = true), tools, "auto")
        assertTrue(withTools.has("tools"))
        assertEquals("auto", withTools.getString("tool_choice"))

        val blankChoice = CloudWire.buildChatBody("m", messages, 0f, 1f, 1, 1, CloudCompat(), tools, "  ")
        assertTrue(blankChoice.has("tools"))
        assertFalse(blankChoice.has("tool_choice"))

        val toolsOff = CloudWire.buildChatBody("m", messages, 0f, 1f, 1, 1, CloudCompat(nativeTools = false), tools, "auto")
        assertFalse(toolsOff.has("tools"))

        val emptyTools = CloudWire.buildChatBody("m", messages, 0f, 1f, 1, 1, CloudCompat(), JSONArray(), null)
        assertFalse(emptyTools.has("tools"))

        val noTools = CloudWire.buildChatBody("m", messages, 0f, 1f, 1, 1, CloudCompat())
        assertFalse(noTools.has("tools"))
    }

    @Test
    fun `buildChatBody omits zero limits and clamps sampling`() {
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "hi"))

        val zero = CloudWire.buildChatBody("m", messages, 0f, 1f, 0, 0, CloudCompat())
        assertFalse(zero.has("top_k"))
        assertFalse(zero.has("max_tokens"))

        val low = CloudWire.buildChatBody("m", messages, -1f, -1f, 1, 1, CloudCompat())
        assertEquals(0.0, low.getDouble("temperature"), 0.0001)
        assertEquals(0.0, low.getDouble("top_p"), 0.0001)
    }

    // ============================================== VisionChallenge and models

    private class CloudCoveragePng(val width: Int, val height: Int, val pixels: ByteArray)

    private object CloudCoveragePngReader {
        fun read(bytes: ByteArray): CloudCoveragePng {
            val input = DataInputStream(bytes.inputStream())
            val signature = ByteArray(8).also { input.readFully(it) }
            assertArrayEquals(
                byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a),
                signature,
            )
            var width = 0
            var height = 0
            var sawIend = false
            val idat = ByteArrayOutputStream()
            while (input.available() > 0) {
                val size = input.readInt()
                val name = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
                val chunk = ByteArray(size).also { input.readFully(it) }
                input.readInt() // CRC, not validated here
                when (name) {
                    "IHDR" -> {
                        val header = DataInputStream(chunk.inputStream())
                        width = header.readInt()
                        height = header.readInt()
                    }
                    "IDAT" -> idat.write(chunk)
                    "IEND" -> sawIend = true
                }
            }
            assertTrue("IEND chunk missing", sawIend)
            val pixels = InflaterInputStream(idat.toByteArray().inputStream()).use { it.readBytes() }
            return CloudCoveragePng(width, height, pixels)
        }
    }

    private fun cloudCoverageStripeNames(png: CloudCoveragePng): List<String> =
        (0 until 6).map { index ->
            val x = ((index + 0.5) * png.width / 6).toInt()
            val offset = 1 + x * 3
            val r = png.pixels[offset].toInt() and 0xff
            val g = png.pixels[offset + 1].toInt() and 0xff
            val b = png.pixels[offset + 2].toInt() and 0xff
            when {
                r > 200 && g > 150 -> "yellow"
                r > 200 -> "red"
                b > 200 -> "blue"
                g > 100 -> "green"
                else -> error("unknown stripe colour r=$r g=$g b=$b")
            }
        }

    @Test
    fun `vision challenge builds a valid png with six distinct stripes`() {
        val challenge = VisionChallenge.create(Random(1234))
        val png = CloudCoveragePngReader.read(challenge.png)

        assertEquals(256, png.width)
        assertEquals(96, png.height)
        assertEquals(png.height * (1 + png.width * 3), png.pixels.size)
        for (y in 0 until png.height) {
            assertEquals("row $y should use filter 0", 0, png.pixels[y * (1 + png.width * 3)].toInt())
        }
        val names = cloudCoverageStripeNames(png)
        assertEquals(6, names.size)
        names.zipWithNext().forEach { (a, b) -> assertTrue("adjacent stripes must differ: $names", a != b) }

        // The verifier accepts the real colours, with tolerant formatting.
        assertTrue(challenge.matches(names.joinToString(" ")))
        assertTrue(challenge.matches("  " + names.joinToString(" ").uppercase() + "."))
    }

    @Test
    fun `vision challenge rejects wrong colours counts and junk`() {
        val challenge = VisionChallenge.create(Random(99))
        val names = cloudCoverageStripeNames(CloudCoveragePngReader.read(challenge.png))

        val swapped = names.toMutableList().also { it[0] = if (it[0] == "red") "blue" else "red" }
        assertFalse(challenge.matches(swapped.joinToString(" ")))
        assertFalse(challenge.matches(names.dropLast(1).joinToString(" ")))
        assertFalse(challenge.matches(names.joinToString(" ") + " red"))
        assertFalse(challenge.matches(""))
        assertFalse(challenge.matches("one two three"))
    }

    @Test
    fun `cloud model presentation helpers stay in sync with the model id`() {
        val provider = CloudProvider("p1", "My Provider", "https://api.example.com/v1", models = listOf("m1"))

        assertEquals("api.example.com/v1", hostOf("https://api.example.com/v1"))
        assertEquals("api.example.com/v1", hostOf("https://api.example.com/v1/"))
        assertEquals("api.example.com/v1", hostOf("api.example.com/v1"))
        assertEquals("api.example.com", hostOf("https://api.example.com"))
        assertEquals("m1", cloudModelLabel(provider, "m1"))
        assertEquals("My Provider · m1 · облако", cloudInfoLine(provider, "m1"))
        assertFalse(provider.hasKey)
        assertTrue(provider.copy(apiKey = "k").hasKey)
    }

    @Test
    fun `enum wire values round trip and fall back safely`() {
        for (field in MaxTokensField.entries) assertEquals(field, MaxTokensField.fromWire(field.wire))
        assertEquals(MaxTokensField.MaxTokens, MaxTokensField.fromWire("MAX_TOKENS"))
        assertEquals(MaxTokensField.Auto, MaxTokensField.fromWire("weird"))
        assertEquals(MaxTokensField.Auto, MaxTokensField.fromWire(null))

        for (support in VisionSupport.entries) assertEquals(support, VisionSupport.fromWire(support.wire))
        assertEquals(VisionSupport.Unknown, VisionSupport.fromWire("enabled"))
    }

    // ========================================================= HttpUrlTransport

    // com.sun.net.httpserver is not on the Android unit-test compile classpath,
    // so this is a tiny raw-socket HTTP/1.1 server for the loopback tests only.
    private class CloudCoverageHeaderLookup(private val values: Map<String, String>) {
        fun getFirst(name: String): String? = values[name.lowercase()]
    }

    private class CloudCoverageHeaderCollector {
        val entries = ArrayList<Pair<String, String>>()
        fun add(name: String, value: String) {
            entries += name to value
        }
    }

    private class CloudCoverageExchange(
        val requestMethod: String,
        val requestURI: String,
        headerMap: Map<String, String>,
        val requestBody: InputStream,
        private val output: OutputStream,
    ) {
        val requestHeaders = CloudCoverageHeaderLookup(headerMap)
        val responseHeaders = CloudCoverageHeaderCollector()
        val responseBody = ByteArrayOutputStream()
        private var responseCode = -1
        private var declaredLength = -1L

        fun sendResponseHeaders(code: Int, length: Long) {
            responseCode = code
            declaredLength = length
        }

        fun close() {
            if (responseCode < 0) return
            val body = responseBody.toByteArray()
            val head = StringBuilder("HTTP/1.1 $responseCode ${reason()}\r\n")
            for ((name, value) in responseHeaders.entries) head.append("$name: $value\r\n")
            when {
                declaredLength == 0L -> head.append("Transfer-Encoding: chunked\r\n")
                declaredLength > 0L -> head.append("Content-Length: $declaredLength\r\n")
                else -> head.append("Content-Length: 0\r\n")
            }
            head.append("Connection: close\r\n\r\n")
            output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            if (declaredLength == 0L) {
                if (body.isNotEmpty()) {
                    output.write(Integer.toHexString(body.size).toByteArray(Charsets.US_ASCII))
                    output.write("\r\n".toByteArray(Charsets.US_ASCII))
                    output.write(body)
                    output.write("\r\n".toByteArray(Charsets.US_ASCII))
                }
                output.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
            } else {
                output.write(body)
            }
            output.flush()
        }

        private fun reason(): String = when (responseCode) {
            200 -> "OK"
            302 -> "Found"
            401 -> "Unauthorized"
            404 -> "Not Found"
            else -> "Status"
        }
    }

    private class CloudCoverageLoopbackServer : AutoCloseable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val routes = ConcurrentHashMap<String, (CloudCoverageExchange) -> Unit>()
        private val acceptThread = Thread { acceptLoop() }.apply {
            isDaemon = true
            name = "cloud-coverage-loopback"
            start()
        }

        val port: Int get() = serverSocket.localPort

        fun serve(path: String, handler: (CloudCoverageExchange) -> Unit) {
            routes[path] = handler
        }

        private fun acceptLoop() {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: IOException) {
                    return
                }
                Thread { handle(socket) }.apply { isDaemon = true }.start()
            }
        }

        private fun handle(socket: Socket) {
            socket.use { connection ->
                val input = BufferedInputStream(connection.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                val path = parts.getOrElse(1) { "" }.substringBefore('?')
                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                val body = readBody(input, headers)
                val exchange = CloudCoverageExchange(
                    requestMethod = parts.getOrElse(0) { "" },
                    requestURI = parts.getOrElse(1) { "" },
                    headerMap = headers,
                    requestBody = body.inputStream(),
                    output = BufferedOutputStream(connection.getOutputStream()),
                )
                try {
                    val route = routes[path]
                    if (route == null) {
                        exchange.sendResponseHeaders(404, 8L)
                        exchange.responseBody.write("no route".toByteArray(Charsets.UTF_8))
                    } else {
                        route(exchange)
                    }
                } finally {
                    runCatching { exchange.close() }
                }
            }
        }

        private fun readLine(input: InputStream): String? {
            val builder = StringBuilder()
            while (true) {
                val next = input.read()
                if (next < 0) return if (builder.isEmpty()) null else builder.toString()
                if (next == '\n'.code) return builder.toString()
                if (next != '\r'.code) builder.append(next.toChar())
            }
        }

        private fun readBody(input: InputStream, headers: Map<String, String>): ByteArray {
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (length > 0) {
                val bytes = ByteArray(length)
                var offset = 0
                while (offset < length) {
                    val read = input.read(bytes, offset, length - offset)
                    if (read < 0) break
                    offset += read
                }
                return if (offset == length) bytes else bytes.copyOf(offset)
            }
            if (headers["transfer-encoding"]?.contains("chunked") == true) {
                val out = ByteArrayOutputStream()
                while (true) {
                    val sizeLine = readLine(input) ?: break
                    val size = sizeLine.trim().substringBefore(';').toIntOrNull(16) ?: break
                    if (size == 0) {
                        readLine(input)
                        break
                    }
                    val chunk = ByteArray(size)
                    var offset = 0
                    while (offset < size) {
                        val read = input.read(chunk, offset, size - offset)
                        if (read < 0) break
                        offset += read
                    }
                    out.write(chunk, 0, offset)
                    readLine(input)
                }
                return out.toByteArray()
            }
            return ByteArray(0)
        }

        override fun close() {
            runCatching { serverSocket.close() }
        }
    }

    private lateinit var cloudCoverageServer: CloudCoverageLoopbackServer
    private var cloudCoveragePort = 0

    @Before
    fun cloudCoverageStartServer() {
        cloudCoverageServer = CloudCoverageLoopbackServer()
        cloudCoveragePort = cloudCoverageServer.port
    }

    @After
    fun cloudCoverageStopServer() {
        cloudCoverageServer.close()
    }

    private fun cloudCoverageServe(path: String, handler: (CloudCoverageExchange) -> Unit) {
        cloudCoverageServer.serve(path, handler)
    }

    private fun cloudCoverageRespond(exchange: CloudCoverageExchange, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    private fun cloudCoverageUrl(path: String) = "http://127.0.0.1:$cloudCoveragePort$path"

    @Test
    fun `loopback get reports the request line method and headers`() {
        var method = ""
        var path = ""
        var agent = ""
        var accept = ""
        cloudCoverageServe("/v1/models") { exchange ->
            method = exchange.requestMethod
            path = exchange.requestURI.toString()
            agent = exchange.requestHeaders.getFirst("User-Agent").orEmpty()
            accept = exchange.requestHeaders.getFirst("Accept").orEmpty()
            cloudCoverageRespond(exchange, 200, """{"data":[]}""")
        }

        val response = HttpUrlTransport().get(
            cloudCoverageUrl("/v1/models"),
            mapOf("User-Agent" to "LlamaPort/1.0 (Android)", "Accept" to "application/json"),
            5_000,
            5_000,
        )

        assertEquals(200, response.code)
        assertEquals("""{"data":[]}""", response.body)
        assertEquals("GET", method)
        assertEquals("/v1/models", path)
        assertEquals("LlamaPort/1.0 (Android)", agent)
        assertEquals("application/json", accept)
    }

    @Test
    fun `loopback post delivers the utf8 body and content type`() {
        var method = ""
        var contentType = ""
        var body = ""
        cloudCoverageServe("/v1/chat/completions") { exchange ->
            method = exchange.requestMethod
            contentType = exchange.requestHeaders.getFirst("Content-Type").orEmpty()
            body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            cloudCoverageRespond(exchange, 200, """{"ok":true}""")
        }

        val response = HttpUrlTransport().post(
            cloudCoverageUrl("/v1/chat/completions"),
            mapOf("Content-Type" to "application/json; charset=utf-8"),
            """{"model":"m","text":"привет"}""",
            5_000,
            5_000,
        )

        assertEquals(200, response.code)
        assertEquals("POST", method)
        assertEquals("application/json; charset=utf-8", contentType)
        assertEquals("""{"model":"m","text":"привет"}""", body)
    }

    @Test
    fun `a chunked response is exposed as a readable stream`() {
        cloudCoverageServe("/stream") { exchange ->
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0) // 0 means chunked
            exchange.responseBody.write("data: one\n\n".toByteArray(Charsets.UTF_8))
            exchange.responseBody.flush()
            exchange.responseBody.write("data: two\n\n".toByteArray(Charsets.UTF_8))
        }

        val response = HttpUrlTransport().post(cloudCoverageUrl("/stream"), emptyMap(), "", 5_000, 5_000)

        assertEquals(200, response.code)
        val text = response.stream!!.use { it.readBytes().toString(Charsets.UTF_8) }
        assertEquals("data: one\n\ndata: two\n\n", text)
    }

    @Test
    fun `non-2xx responses return the error body for get and post`() {
        cloudCoverageServe("/unauthorized") { exchange ->
            cloudCoverageRespond(exchange, 401, """{"error":{"message":"bad key"}}""")
        }
        cloudCoverageServe("/missing") { exchange ->
            cloudCoverageRespond(exchange, 404, "not found")
        }
        val transport = HttpUrlTransport()

        val unauthorized = transport.post(cloudCoverageUrl("/unauthorized"), emptyMap(), "", 5_000, 5_000)
        assertEquals(401, unauthorized.code)
        assertTrue(unauthorized.body.contains("bad key"))
        assertNull(unauthorized.stream)

        val missing = transport.get(cloudCoverageUrl("/missing"), emptyMap(), 5_000, 5_000)
        assertEquals(404, missing.code)
        assertEquals("not found", missing.body)
    }

    @Test
    fun `an ordinary transport follows redirects`() {
        cloudCoverageServe("/start") { exchange ->
            exchange.responseHeaders.add("Location", cloudCoverageUrl("/final"))
            exchange.sendResponseHeaders(302, -1)
        }
        cloudCoverageServe("/final") { exchange -> cloudCoverageRespond(exchange, 200, "arrived") }

        val response = HttpUrlTransport().get(cloudCoverageUrl("/start"), emptyMap(), 5_000, 5_000)

        assertEquals(200, response.code)
        assertEquals("arrived", response.body)
    }

    @Test
    fun `a truncated body fails while reading`() {
        cloudCoverageServe("/truncated") { exchange ->
            exchange.sendResponseHeaders(200, 64) // promises more than it writes
            exchange.responseBody.write("short".toByteArray(Charsets.UTF_8))
        }

        val response = HttpUrlTransport().post(cloudCoverageUrl("/truncated"), emptyMap(), "", 5_000, 5_000)

        assertEquals(200, response.code)
        // The promise was 64 bytes but only 5 arrived: the JDK either throws on
        // the premature EOF or hands back a short read, never a complete body.
        val read = runCatching { response.stream!!.readBytes() }
        assertTrue("truncated body read as complete", read.isFailure || read.getOrThrow().size < 64)
    }

    @Test
    fun `a read timeout surfaces as an io failure`() {
        val release = CountDownLatch(1)
        cloudCoverageServe("/slow") { exchange ->
            release.await(5, TimeUnit.SECONDS)
            runCatching { cloudCoverageRespond(exchange, 200, "late") }
        }

        try {
            assertThrows(IOException::class.java) {
                HttpUrlTransport().post(cloudCoverageUrl("/slow"), emptyMap(), "", 5_000, 150)
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `abort disconnects a request that is already in flight`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        cloudCoverageServe("/hang") { exchange ->
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            runCatching { cloudCoverageRespond(exchange, 200, "late") }
        }
        val transport = HttpUrlTransport()
        var failure: Throwable? = null
        val worker = Thread {
            failure = runCatching {
                transport.post(cloudCoverageUrl("/hang"), emptyMap(), "", 5_000, 5_000)
            }.exceptionOrNull()
        }

        worker.start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            transport.abort()
            worker.join(5_000)
            assertFalse("request thread still blocked after abort", worker.isAlive)
            assertNotNull(failure)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `private transport refuses cleartext and credentials before connecting`() {
        val transport = HttpUrlTransport(privateScreen = true)

        assertThrows(CloudConfigException::class.java) {
            transport.get(cloudCoverageUrl("/v1/models"), emptyMap(), 1_000, 1_000)
        }
        assertThrows(CloudConfigException::class.java) {
            transport.post("https://user:pw@example.com/v1", emptyMap(), "{}", 1_000, 1_000)
        }
    }

    @Test
    fun `private transport truncates an error body to four kibibytes`() {
        val transport = HttpUrlTransport(privateScreen = true) { CloudCoverageErrorConnection(it, 403, "x".repeat(5000)) }

        val response = transport.post("https://example.com/v1", emptyMap(), "{}", 1_000, 1_000)

        assertEquals(403, response.code)
        assertEquals(4096, response.body.length)
    }

    @Test
    fun `private transport caps a streamed response at one mebibyte`() {
        val transport = HttpUrlTransport(privateScreen = true) { CloudCoverageUnboundedConnection(it) }

        val response = transport.post("https://example.com/v1", emptyMap(), "{}", 1_000, 1_000)

        assertThrows(IOException::class.java) { response.stream!!.readBytes() }
    }

    // ========================================================= PhoneCloudBrain

    private fun cloudCoveragePhoneBrain(
        transport: CloudTransport,
        baseUrl: String = "https://provider.example/v1",
        models: List<String> = listOf("one"),
        vision: Map<String, VisionSupport> = emptyMap(),
        images: Boolean = false,
        trust: PhoneTrust = PhoneTrust.FULL_INPUT,
    ): PhoneCloudBrain {
        val provider = CloudProvider("p", "P", baseUrl, apiKey = "k", models = models, visionByModel = vision)
        return PhoneCloudBrain(provider, "one", PhoneConfig("s1", "one", trust, images), Settings()) {
            CloudClient(transport, privateScreen = true)
        }
    }

    private fun cloudCoveragePhoneHistory() = listOf(PhoneTurn("user", "hello", isCurrentTask = true))

    private fun cloudCoveragePhoneReply(
        brain: PhoneCloudBrain,
        allowActions: Boolean = false,
        active: () -> Boolean = { true },
    ): String = runBlocking { brain.reply(cloudCoveragePhoneHistory(), null, null, allowActions, active) }

    private fun cloudCoveragePhoneJson(content: String): String = JSONObject()
        .put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", content))))
        .toString()

    @Test
    fun `phone brain returns the plain answer and calls the chat endpoint`() {
        val marker = """<tool_call>{"name":"open_app","arguments":{"target":"Settings"}}</tool_call>"""
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, cloudCoveragePhoneJson(marker)) })

        val answer = cloudCoveragePhoneReply(cloudCoveragePhoneBrain(transport))

        assertEquals(marker, answer)
        assertTrue(transport.postUrls.single().endsWith("/chat/completions"))
        assertEquals("one", JSONObject(transport.postBodies.single()).getString("model"))
    }

    @Test
    fun `phone brain lets native tool markers win over the narrated text`() {
        val message = JSONObject()
            .put("content", "I will open it")
            .put("tool_calls", JSONArray().put(JSONObject()
                .put("index", 0)
                .put("id", "c1")
                .put("function", JSONObject().put("name", "open_app").put("arguments", """{"target":"Settings"}"""))))
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(200, JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message))).toString())
        })

        val answer = cloudCoveragePhoneReply(cloudCoveragePhoneBrain(transport))

        assertEquals("""<tool_call>{"name":"open_app","arguments":{"target":"Settings"}}</tool_call>""", answer)
        assertFalse(answer.contains("I will open it"))
    }

    @Test
    fun `phone brain explains a quota rejection`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(429, """{"error":{"message":"slow down"}}""")
        })

        val error = assertThrows(PhoneBrainException::class.java) {
            cloudCoveragePhoneReply(cloudCoveragePhoneBrain(transport))
        }

        assertEquals("Провайдер ограничил частоту запросов (HTTP 429)", error.message)
    }

    @Test
    fun `phone brain explains a failed status without leaking the body`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            CloudHttp(500, """{"error":{"message":"screen pixels here"}}""")
        })

        val error = assertThrows(PhoneBrainException::class.java) {
            cloudCoveragePhoneReply(cloudCoveragePhoneBrain(transport))
        }

        assertEquals("Ошибка облачного провайдера (HTTP 500)", error.message)
        assertFalse(error.message!!.contains("screen pixels"))
    }

    @Test
    fun `phone brain explains a lost connection when there is no status`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> throw IOException("down") })

        val error = assertThrows(PhoneBrainException::class.java) {
            cloudCoveragePhoneReply(cloudCoveragePhoneBrain(transport))
        }

        assertEquals("Связь с облачным провайдером потеряна", error.message)
    }

    @Test
    fun `phone brain stops immediately when the run deactivates inside the io block`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, cloudCoveragePhoneJson("done")) })
        val brain = cloudCoveragePhoneBrain(transport)
        // Entry check (1) passes; the first in-block check (2) already fails.
        var calls = 0

        assertThrows(CancellationException::class.java) {
            cloudCoveragePhoneReply(brain, active = { ++calls <= 1 })
        }
        assertTrue(transport.postBodies.isEmpty())
    }

    @Test
    fun `phone brain discards an answer that arrives after the run stopped`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, cloudCoveragePhoneJson("done")) })
        val brain = cloudCoveragePhoneBrain(transport)
        // The run stays active through the whole request (checks 1..8) and stops
        // only after the client returned, so the answer fails the last check.
        var calls = 0

        assertThrows(CancellationException::class.java) {
            cloudCoveragePhoneReply(brain, active = { ++calls <= 8 })
        }
        assertEquals(1, transport.postBodies.size)
    }

    @Test
    fun `phone brain stops before posting when the run is deactivated mid-build`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, cloudCoveragePhoneJson("done")) })
        val brain = cloudCoveragePhoneBrain(transport)
        // The entry check (1) and the first in-block check (2) pass; the check
        // after the request is built (3) sees a stopped run and throws.
        var calls = 0

        assertThrows(CancellationException::class.java) {
            cloudCoveragePhoneReply(brain, active = { ++calls <= 2 })
        }
        assertTrue(transport.postBodies.isEmpty())
    }

    @Test
    fun `phone brain maps a provider-side cancellation onto coroutine cancellation`() {
        val transport = CloudCoverageTransport(onPost = { _, _, _ -> CloudHttp(200, cloudCoveragePhoneJson("done")) })
        val brain = cloudCoveragePhoneBrain(transport)
        // The run stays active while the request is built (1..3) and stops just
        // as the client starts, which the client reports as CloudCancelled.
        var calls = 0

        assertThrows(CancellationException::class.java) {
            cloudCoveragePhoneReply(brain, active = { ++calls <= 3 })
        }
        assertTrue(transport.postBodies.isEmpty())
    }

    @Test
    fun `phone brain refuses to start when the run is no longer active`() {
        val transport = CloudCoverageTransport()

        assertThrows(CancellationException::class.java) {
            cloudCoveragePhoneReply(cloudCoveragePhoneBrain(transport), active = { false })
        }
        assertTrue(transport.postBodies.isEmpty())
    }

    @Test
    fun `phone brain rejects a non-public endpoint before creating a client`() {
        val transport = CloudCoverageTransport()

        assertThrows(IllegalStateException::class.java) {
            cloudCoveragePhoneReply(cloudCoveragePhoneBrain(transport, baseUrl = "http://192.168.1.5:8080/v1"))
        }
        assertTrue(transport.postBodies.isEmpty())
    }

    @Test
    fun `phone endpoint only accepts https without credentials`() {
        assertEquals("https://provider.example/v1", phoneEndpoint("provider.example/v1"))
        assertNull(phoneEndpoint("http://provider.example/v1"))
        assertNull(phoneEndpoint("https://user:pw@provider.example/v1"))
        assertNull(phoneEndpoint("not a url"))
    }

    @Test
    fun `phone brain abort reaches the injected transport`() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            CloudHttp(200, cloudCoveragePhoneJson("done"))
        })
        val brain = cloudCoveragePhoneBrain(transport)

        val deferred = async(Dispatchers.Default) {
            runCatching {
                brain.reply(cloudCoveragePhoneHistory(), null, null, false, { true })
            }.exceptionOrNull()
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            brain.abort()
            release.countDown()
            val error = deferred.await()
            assertTrue("abort must surface as cancellation, got $error", error is CancellationException)
            assertTrue("abort must reach the transport", transport.abortCount >= 1)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `phone brain refuses a second concurrent request`() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val transport = CloudCoverageTransport(onPost = { _, _, _ ->
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            CloudHttp(200, cloudCoveragePhoneJson("done"))
        })
        val brain = cloudCoveragePhoneBrain(transport)
        val first = async(Dispatchers.Default) {
            runCatching { brain.reply(cloudCoveragePhoneHistory(), null, null, false, { true }) }.exceptionOrNull()
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val second = runCatching { brain.reply(cloudCoveragePhoneHistory(), null, null, false, { true }) }.exceptionOrNull()
            assertTrue("expected a busy rejection, got $second", second is IllegalStateException)
            assertEquals("Запрос агента уже выполняется", second!!.message)
        } finally {
            release.countDown()
        }
        assertNull(first.await())
    }

    @Test
    fun `phone wire tools describe the action surface and gate the screenshot`() {
        val plain = PhoneWire.tools(vision = false)
        val names = (0 until plain.length()).map {
            plain.getJSONObject(it).getJSONObject("function").getString("name")
        }
        assertEquals(listOf("open_app", "global_action", "read_screen", "node_action"), names)

        val node = plain.getJSONObject(3).getJSONObject("function").getJSONObject("parameters")
        val required = node.getJSONArray("required")
        assertEquals(listOf("stamp", "node", "operation"), (0 until required.length()).map { required.getString(it) })
        assertFalse(node.getBoolean("additionalProperties"))
        assertTrue(node.getJSONObject("properties").has("text"))

        val withVision = PhoneWire.tools(vision = true)
        assertEquals(5, withVision.length())
        assertEquals(
            "take_screenshot",
            withVision.getJSONObject(4).getJSONObject("function").getString("name"),
        )
    }

    @Test
    fun `phone wire messages pause the agent and describe the screen only when acting`() {
        val history = cloudCoveragePhoneHistory()
        val paused = PhoneWire.messages(history, null, null, allowActions = false, vision = false, trust = PhoneTrust.READ_ONLY)
        assertTrue(paused.getJSONObject(0).getString("content").contains("You are paused"))

        val node = PhoneNode(1, "button", "Book", setOf("click"))
        val screen = PhoneScreen("stamp-1", 7, "com.example", "app", listOf(node))
        val acting = PhoneWire.messages(history, screen, null, allowActions = true, vision = false, trust = PhoneTrust.FULL_INPUT)
        val observation = acting.getJSONObject(acting.length() - 1).getString("content")
        assertTrue(observation.contains("stamp-1"))
        assertTrue(observation.contains("Book"))

        val own = PhoneWire.messages(history, screen.copy(surface = "own"), null, true, false, PhoneTrust.READ_ONLY)
        assertTrue(own.getJSONObject(own.length() - 1).getString("content").contains("surface=own"))

        val image = PhoneImage("image/png", byteArrayOf(1, 2, 3))
        val withImage = PhoneWire.messages(history, screen, image, allowActions = true, vision = true, trust = PhoneTrust.FULL_INPUT)
        val last = withImage.getJSONObject(withImage.length() - 1)
        assertEquals("user", last.getString("role"))
        assertTrue(last.get("content") is JSONArray)
    }

    @Test
    fun `phone wire messages archive old turns and mark autonomous runs`() {
        val history = listOf(
            PhoneTurn("user", "old task"),
            PhoneTurn("assistant", "old reply"),
            PhoneTurn("user", "current task", isCurrentTask = true),
            PhoneTurn("tool", "tool payload"),
        )

        val acting = PhoneWire.messages(history, null, null, allowActions = true, vision = false, trust = PhoneTrust.AUTONOMOUS)
        val texts = (0 until acting.length()).map { acting.getJSONObject(it).getString("content") }
        assertTrue(texts[0].contains("No confirmation will be requested"))
        assertTrue(texts.any { it.contains("Past conversation for reference only") })
        assertTrue(texts.any { it.contains("Tool result (data): tool payload") })

        val node = PhoneNode(1, "button", "Book", setOf("click"))
        val blockedScreen = PhoneScreen("s", 1, "com.example", "app", listOf(node), blocked = true)
        val blocked = PhoneWire.messages(history, blockedScreen, null, true, false, PhoneTrust.FULL_INPUT)
        val observation = blocked.getJSONObject(blocked.length() - 1).getString("content")
        assertFalse(observation.contains("Book"))
    }

    @Test
    fun `phone brain advertises the screenshot tool only for a verified vision model`() {
        var body = ""
        val transport = CloudCoverageTransport(onPost = { _, _, request ->
            body = request
            CloudHttp(200, cloudCoveragePhoneJson("ok"))
        })
        val brain = cloudCoveragePhoneBrain(
            transport,
            models = listOf("one"),
            vision = mapOf("one" to VisionSupport.Supported),
            images = true,
        )

        cloudCoveragePhoneReply(brain, allowActions = true)

        val request = JSONObject(body)
        val tools = request.getJSONArray("tools")
        val names = (0 until tools.length()).map {
            tools.getJSONObject(it).getJSONObject("function").getString("name")
        }
        assertTrue(names.contains("take_screenshot"))
        assertEquals("auto", request.getString("tool_choice"))
    }

    @Test
    fun `phone brain reuses the negotiated profile on the next reply`() {
        val transport = CloudCoverageTransport(onPost = { _, _, body ->
            if (body.contains("\"top_k\"")) {
                CloudHttp(400, """{"error":{"message":"Unsupported parameter: 'top_k'"}}""")
            } else {
                CloudHttp(200, cloudCoveragePhoneJson("ok"))
            }
        })
        val brain = cloudCoveragePhoneBrain(transport)

        assertEquals("ok", cloudCoveragePhoneReply(brain))
        assertEquals("ok", cloudCoveragePhoneReply(brain))

        assertEquals(3, transport.postBodies.size)
        assertFalse(transport.postBodies[2].contains("\"top_k\""))
    }
}
