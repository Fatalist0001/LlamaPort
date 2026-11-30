package com.llamaport.app.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.InflaterInputStream

class ScreenCloudTest {
    private open class Fake(private val respond: (JSONObject) -> CloudHttp) : CloudTransport {
        var posts = 0
        override fun get(url: String, headers: Map<String, String>, connectTimeoutMs: Int, readTimeoutMs: Int): CloudHttp = error("unexpected GET")
        override fun post(url: String, headers: Map<String, String>, body: String, connectTimeoutMs: Int, readTimeoutMs: Int): CloudHttp {
            posts++
            return respond(JSONObject(body))
        }
        override fun abort() = Unit
    }

    private fun req(url: String = "https://provider.example/v1", stream: Boolean = false) = CloudChatRequest(
        url, "test-key", "one", JSONArray().put(JSONObject().put("role", "user").put("content", "private")),
        0f, 1f, 0, 64, CloudCompat(stream = stream),
    )

    @Test fun `image part is inline and ordinary text stays a string`() {
        for (mime in listOf("image/png", "image/jpeg", "image/webp")) {
            val observation = CloudWire.imageObservation("tree", mime, byteArrayOf(1, 2, 3))
            assertEquals("user", observation.getString("role"))
            val parts = observation.getJSONArray("content")
            assertEquals(2, parts.length())
            assertEquals("tree", parts.getJSONObject(0).getString("text"))
            assertEquals("image_url", parts.getJSONObject(1).getString("type"))
            assertEquals("data:$mime;base64,AQID", parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
        }
        assertThrows(IllegalArgumentException::class.java) { CloudWire.imageObservation("", "image/*", byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { CloudWire.imageObservation("", "image/png", ByteArray(2 * 1024 * 1024 + 1)) }
        assertTrue(req().messages.getJSONObject(0).get("content") is String)
    }

    // Read actual PNG pixels independently of the production verifier. No Android graphics needed.
    private fun readStripes(dataUrl: String): String {
        val png = DataInputStream(Base64.getDecoder().decode(dataUrl.substringAfter("data:image/png;base64,")).inputStream())
        assertEquals(0x89504e470d0a1a0auL.toLong(), png.readLong())
        var width = 0
        val compressed = ByteArrayOutputStream()
        while (png.available() > 0) {
            val size = png.readInt()
            val name = ByteArray(4).also(png::readFully).toString(Charsets.US_ASCII)
            val chunk = ByteArray(size).also(png::readFully)
            png.readInt()
            if (name == "IHDR") width = DataInputStream(chunk.inputStream()).readInt()
            if (name == "IDAT") compressed.write(chunk)
        }
        val pixels = InflaterInputStream(compressed.toByteArray().inputStream()).use { it.readBytes() }
        val colors = (0 until 6).map { index ->
            val x = ((index + 0.5) * width / 6).toInt()
            val off = 1 + 3 * x
            val r = pixels[off].toInt() and 255
            val g = pixels[off + 1].toInt() and 255
            val b = pixels[off + 2].toInt() and 255
            when { r > 200 && g > 150 -> "yellow"; r > 200 -> "red"; b > 200 -> "blue"; g > 100 -> "green"; else -> error("unknown pixel") }
        }
        return colors.joinToString(" ")
    }

    @Test fun `vision probe requires recognition not just successful http`() = runBlocking {
        fun response(answer: String) = CloudHttp(200, JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject().put("content", answer)))).toString())
        val working = Fake { body ->
            assertEquals("one", body.getString("model")); assertFalse(body.has("tools"))
            val messages = body.getJSONArray("messages")
            assertEquals(1, messages.length())
            val parts = messages.getJSONObject(0).getJSONArray("content")
            val expected = readStripes(parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
            assertFalse(parts.getJSONObject(0).getString("text").contains(expected))
            response(expected)
        }
        suspend fun probe(fake: Fake) = CloudClient(fake, privateScreen = true)
            .probeVision("https://provider.example/v1", "", "one", CloudCompat(stream = false)).support
        assertEquals(VisionSupport.Supported, probe(working))
        assertEquals(VisionSupport.Unknown, probe(Fake { response("ok") }))
        assertEquals(VisionSupport.Unsupported, probe(Fake { CloudHttp(422, "this model does not support images") }))
        for (code in listOf(401, 403, 413, 429, 500)) {
            assertEquals(VisionSupport.Unknown, probe(Fake { CloudHttp(code, "images are not supported") }))
        }
    }

    @Test fun `private api does not send cleartext credentials or follow redirects and redacts errors`() = runBlocking {
        val transport = Fake { CloudHttp(307, "echo private tree, secret") }
        val c = CloudClient(transport, privateScreen = true)
        for (url in listOf("http://provider.example", "https://user:pw@provider.example")) {
            try { c.chat(req(url)); fail("unsafe URL accepted") } catch (_: CloudException) { }
        }
        assertEquals(0, transport.posts)
        try { c.chat(req()); fail("redirected") } catch (e: CloudException) {
            assertEquals(307, e.httpCode); assertEquals("", e.body); assertFalse(e.message.orEmpty().contains("private"))
        }
        assertEquals(1, transport.posts)
    }

    @Test fun `real private transport disables redirects and closes the successful socket`() {
        val connection = object : HttpURLConnection(URL("https://provider.example/v1")) {
            var closed = false
            override fun getOutputStream() = ByteArrayOutputStream()
            override fun getResponseCode() = 200
            override fun getInputStream() = byteArrayOf(1).inputStream()
            override fun connect() = Unit
            override fun disconnect() { closed = true }
            override fun usingProxy() = false
        }
        val transport = HttpUrlTransport(true) { connection }
        transport.post("https://provider.example/v1", emptyMap(), "tree", 1, 1).stream!!.close()
        assertFalse(connection.instanceFollowRedirects)
        assertTrue(connection.closed)
    }

    @Test fun `abort between opening and registering a socket prevents output and stays sticky`() {
        var writes = 0
        var opened = 0
        lateinit var transport: HttpUrlTransport
        transport = HttpUrlTransport(true) { url ->
            opened++
            transport.abort()
            object : HttpURLConnection(url) {
                override fun getOutputStream(): ByteArrayOutputStream { writes++; return ByteArrayOutputStream() }
                override fun connect() = Unit
                override fun disconnect() = Unit
                override fun usingProxy() = false
            }
        }
        repeat(2) { assertThrows(CloudCancelled::class.java) { transport.post("https://provider.example", emptyMap(), "tree", 1, 1) } }
        assertEquals(1, opened); assertEquals(0, writes)
    }

    @Test fun `abort during blocked plain and SSE reads cannot deliver a late success`() = runBlocking {
        for (stream in listOf(false, true)) {
            val reading = CountDownLatch(1); val unblock = CountDownLatch(1)
            val input = object : InputStream() { override fun read(): Int {
                reading.countDown(); check(unblock.await(5, TimeUnit.SECONDS)); return -1
            } }
            val transport = object : Fake({ CloudHttp(200, stream = input) }) { override fun abort() { unblock.countDown() } }
            val client = CloudClient(transport, privateScreen = true)
            val answer = async(Dispatchers.Default) { runCatching { client.chat(req(stream = stream)) }.exceptionOrNull() }
            assertTrue(reading.await(5, TimeUnit.SECONDS)); client.abort()
            assertTrue(answer.await() is CloudCancelled)
            assertTrue(runCatching { client.chat(req()) }.exceptionOrNull() is CloudCancelled)
            assertEquals(1, transport.posts)
        }
    }
}
