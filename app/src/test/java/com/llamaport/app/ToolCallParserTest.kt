package com.llamaport.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallParserTest {

    @Test
    fun `hermes style json block`() {
        val reply = """
            Сейчас посчитаю.
            <tool_call>{"name":"run_python","arguments":{"code":"print(2+2)"}}</tool_call>
        """.trimIndent()
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        val call = (parsed as ParsedToolCall.Success).call
        assertEquals("run_python", call.name)
        assertEquals("print(2+2)", JSONObject(call.arguments).getString("code"))
        assertEquals("Сейчас посчитаю.", ToolCallParser.strip(reply))
    }

    @Test
    fun `deepseek dsml invoke with full width bars`() {
        val reply = """
            <｜DSML｜ calls>
            <｜DSML｜ invoke name="write_file">
            <｜DSML｜ parameter name="path" string="true">hello.txt</｜DSML｜ parameter>
            <｜DSML｜ parameter name="content" string="true">Привет!</｜DSML｜ parameter>
            </｜DSML｜ invoke>
            </｜DSML｜ calls>
        """.trimIndent()
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        val call = (parsed as ParsedToolCall.Success).call
        assertEquals("write_file", call.name)
        val args = JSONObject(call.arguments)
        assertEquals("hello.txt", args.getString("path"))
        assertEquals("Привет!", args.getString("content"))
        assertEquals("", ToolCallParser.strip(reply))
    }

    @Test
    fun `dsml inside thinking block is detected and stripped`() {
        val reply = "<think>\n<|DSML| invoke name=\"list_dir\">\n" +
            "<|DSML| parameter name=\"path\" string=\"true\">.</|DSML| parameter>\n" +
            "</|DSML| invoke>\n</think>"
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        assertEquals("list_dir", (parsed as ParsedToolCall.Success).call.name)
        val stripped = ToolCallParser.strip(reply)
        assertTrue(stripped.contains("<think>"))
        assertTrue(stripped.contains("</think>"))
        assertFalse(stripped.contains("DSML"))
    }

    @Test
    fun `multiple invokes are all parsed in order`() {
        val reply = """
            <|DSML| calls>
            <|DSML| invoke name="write_file">
            <|DSML| parameter name="path" string="true">a.txt</|DSML| parameter>
            <|DSML| parameter name="content" string="true">one</|DSML| parameter>
            </|DSML| invoke>
            <|DSML| invoke name="write_file">
            <|DSML| parameter name="path" string="true">b.txt</|DSML| parameter>
            <|DSML| parameter name="content" string="true">two</|DSML| parameter>
            </|DSML| invoke>
            </|DSML| calls>
        """.trimIndent()
        val calls = ToolCallParser.parseAll(reply)
        assertEquals(2, calls.size)
        assertEquals("a.txt", JSONObject(calls[0].arguments).getString("path"))
        assertEquals("b.txt", JSONObject(calls[1].arguments).getString("path"))
    }

    @Test
    fun `anthropic style invoke parameters`() {
        val reply = """
            <function_calls>
            <invoke name="read_file">
            <parameter name="path">src/main.py</parameter>
            <parameter name="offset">5</parameter>
            </invoke>
            </function_calls>
        """.trimIndent()
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        val call = (parsed as ParsedToolCall.Success).call
        assertEquals("read_file", call.name)
        val args = JSONObject(call.arguments)
        assertEquals("src/main.py", args.getString("path"))
        assertEquals(5, args.getInt("offset"))
        assertFalse(ToolCallParser.strip(reply).contains("invoke"))
    }

    @Test
    fun `qwen function tag style`() {
        val reply = "<function=search_files><parameter name=\"query\">def main</parameter></function>"
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        assertEquals("search_files", (parsed as ParsedToolCall.Success).call.name)
        assertEquals(
            "def main",
            JSONObject((parsed as ParsedToolCall.Success).call.arguments).getString("query"),
        )
    }

    @Test
    fun `mistral tool calls array`() {
        val reply = "[TOOL_CALLS][{\"name\":\"list_dir\",\"arguments\":{\"path\":\"src\"}}]"
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        val call = (parsed as ParsedToolCall.Success).call
        assertEquals("list_dir", call.name)
        assertEquals("src", JSONObject(call.arguments).getString("path"))
    }

    @Test
    fun `llama python tag with parameters key`() {
        val reply = "<|python_tag|>{\"name\":\"get_time\",\"parameters\":{}}"
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        assertEquals("get_time", (parsed as ParsedToolCall.Success).call.name)
        assertFalse(ToolCallParser.strip(reply).contains("python_tag"))
    }

    @Test
    fun `harmony recipient with json body`() {
        val reply = "<|channel|>commentary to=functions.run_python <|constrain|>json" +
            "<|message|>{\"code\":\"print('hi')\"}<|call|>"
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        val call = (parsed as ParsedToolCall.Success).call
        assertEquals("run_python", call.name)
        assertEquals("print('hi')", JSONObject(call.arguments).getString("code"))
    }

    @Test
    fun `deepseek legacy separator framing`() {
        val reply = "<|tool▁calls▁begin|><|tool▁call▁begin|>function<|tool▁sep|>get_time" +
            "<|tool▁sep|>{}<|tool▁call▁end|><|tool▁calls▁end|>"
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        assertEquals("get_time", (parsed as ParsedToolCall.Success).call.name)
    }

    @Test
    fun `bare json with arguments string`() {
        val reply = "{\"name\":\"write_file\",\"arguments\":\"{\\\"path\\\":\\\"x.txt\\\",\\\"content\\\":\\\"y\\\"}\"}"
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        val call = (parsed as ParsedToolCall.Success).call
        val args = JSONObject(call.arguments)
        assertEquals("x.txt", args.getString("path"))
    }

    @Test
    fun `ordinary json in an answer is not a tool call`() {
        val reply = "Вот пример структуры: {\"name\": \"Иван\", \"age\": 30} — ничего не вызываю."
        assertEquals(ParsedToolCall.None, ToolCallParser.parse(reply))
        assertEquals(reply, ToolCallParser.strip(reply))
    }

    @Test
    fun `malformed marker reports a useful failure`() {
        val reply = "<tool_call>это не JSON</tool_call>"
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Failure)
        assertTrue((parsed as ParsedToolCall.Failure).message.contains("<tool_call>"))
    }

    @Test
    fun `native openai tool call deltas are decoded`() {
        val delta = JSONObject(
            """
            {"tool_calls":[{"index":0,"id":"call_1","type":"function",
             "function":{"name":"run_python","arguments":"{\"code\":\"print(1)\"}"}}]}
            """.trimIndent(),
        )
        val calls = com.llamaport.app.cloud.CloudWire.toolCallDeltas(delta)
        assertEquals(1, calls.size)
        assertEquals("run_python", calls[0].name)
        assertTrue(calls[0].arguments.contains("print(1)"))
    }

    @Test
    fun `cloud body only carries tools when the profile allows it`() {
        val tools = JSONArray().put(
            JSONObject().put("type", "function").put(
                "function",
                JSONObject().put("name", "get_time").put("description", "time")
                    .put("parameters", JSONObject().put("type", "object")),
            ),
        )
        val messages = JSONArray()
        val enabled = com.llamaport.app.cloud.CloudWire.buildChatBody(
            model = "m",
            messages = messages,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 40,
            maxTokens = 128,
            compat = com.llamaport.app.cloud.CloudCompat(stream = false, nativeTools = true),
            tools = tools,
            toolChoice = "auto",
        )
        assertTrue(enabled.has("tools"))
        assertEquals("auto", enabled.getString("tool_choice"))

        val disabled = com.llamaport.app.cloud.CloudWire.buildChatBody(
            model = "m",
            messages = messages,
            temperature = 0.7f,
            topP = 0.9f,
            topK = 40,
            maxTokens = 128,
            compat = com.llamaport.app.cloud.CloudCompat(stream = false, nativeTools = false),
            tools = tools,
            toolChoice = "auto",
        )
        assertFalse(disabled.has("tools"))
    }

    @Test
    fun `tools rejection downgrades the native tools flag`() {
        val compat = com.llamaport.app.cloud.CloudCompat(nativeTools = true)
        val next = com.llamaport.app.cloud.CloudWire.downgrade(compat, setOf("tools"))
        assertFalse(next.nativeTools)
    }
}
