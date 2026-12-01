package com.llamaport.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Covers the tool-call protocol parser ([ToolCallParser]), the thinking-block
 * splitter ([splitThinking] / [hasThinkingTags]) and the chat persistence store
 * ([ChatStore]).
 *
 * The class runs under Robolectric because [ChatStore] logs through
 * `android.util.Log` on its failure paths (corrupt JSON, unsupported version,
 * unwritable directory); the plain JUnit classpath leaves that class unmocked,
 * so those branches cannot be exercised otherwise. Everything else here is pure
 * JVM code.
 */
@RunWith(RobolectricTestRunner::class)
class ParserAndStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun call(text: String): ToolCall {
        val parsed = ToolCallParser.parse(text)
        assertTrue("expected a parsed call but got $parsed", parsed is ParsedToolCall.Success)
        return (parsed as ParsedToolCall.Success).call
    }

    private fun args(call: ToolCall): JSONObject = JSONObject(call.arguments)

    private fun storeFile(dir: File) = File(dir, "sessions.json")

    // --------------------------------------------------------- looksLikeToolMarkup

    @Test
    fun `empty and plain text are not tool markup`() {
        assertFalse(ToolCallParser.looksLikeToolMarkup(""))
        assertFalse(ToolCallParser.looksLikeToolMarkup("Просто ответ без вызовов."))
        assertFalse(ToolCallParser.looksLikeToolMarkup("""{"name":"Иван","age":30}"""))
    }

    @Test
    fun `every supported marker family is recognised case insensitively`() {
        val markers = listOf(
            "<tool_call>",
            "<|tool_calls|>",
            "<TOOLCALL>",
            "DSML",
            "<invoke name=\"x\">",
            "antml:invoke",
            "function_calls",
            "minimax:tool_call",
            "[TOOL_CALLS]",
            "<|python_tag|>",
            "<function=get_time>",
            "tool_sep",
            "tool\u2581sep",
            "to=functions.get_time",
        )
        for (marker in markers) {
            assertTrue(marker, ToolCallParser.looksLikeToolMarkup(marker))
        }
    }

    // ------------------------------------------------------------ invoke protocol

    @Test
    fun `invoke with parameters builds an argument object`() {
        val parsed = call(
            """
            <invoke name="read_file">
            <parameter name="path">src/main.py</parameter>
            <parameter name="offset" string="false">5</parameter>
            </invoke>
            """.trimIndent(),
        )
        assertEquals("read_file", parsed.name)
        val a = args(parsed)
        // No string attribute means "keep the text", so the value stays a string.
        assertEquals("src/main.py", a.getString("path"))
        assertEquals(5, a.getInt("offset"))
    }

    @Test
    fun `invoke accepts single quoted and unquoted attributes`() {
        val single = call("""<invoke name='list_dir'><parameter name='path'>src</parameter></invoke>""")
        assertEquals("list_dir", single.name)
        assertEquals("src", args(single).getString("path"))

        val bare = call("""<invoke name=list_dir><parameter name=path>src</parameter></invoke>""")
        assertEquals("list_dir", bare.name)
        assertEquals("src", args(bare).getString("path"))
    }

    @Test
    fun `invoke with a JSON body re-encodes the body`() {
        val parsed = call("""<invoke name="edit_file">{"path":"a.txt","content":"x"}</invoke>""")
        assertEquals("edit_file", parsed.name)
        val a = args(parsed)
        assertEquals("a.txt", a.getString("path"))
        assertEquals("x", a.getString("content"))
    }

    @Test
    fun `invoke with a broken JSON body falls back to the raw body`() {
        val parsed = call("""<invoke name="run_python">{"code": </invoke>""")
        assertEquals("run_python", parsed.name)
        assertEquals("""{"code":""", parsed.arguments)
    }

    @Test
    fun `invoke without a usable name is a reported failure`() {
        val noName = ToolCallParser.parse("""<invoke><parameter name="a">1</parameter></invoke>""")
        assertTrue(noName is ParsedToolCall.Failure)
        assertTrue((noName as ParsedToolCall.Failure).message.contains("<tool_call>"))
        assertTrue(noName.message.contains("<invoke"))

        val emptyName = ToolCallParser.parse("""<invoke name=""><parameter name="a">1</parameter></invoke>""")
        assertTrue(emptyName is ParsedToolCall.Failure)
    }

    @Test
    fun `invoke with an implausible name is ignored`() {
        val spaced = ToolCallParser.parse("""<invoke name="run python"><parameter name="a">1</parameter></invoke>""")
        assertTrue(spaced is ParsedToolCall.Failure)

        val atSign = ToolCallParser.parse("""<invoke name="a@b"><parameter name="a">1</parameter></invoke>""")
        assertTrue(atSign is ParsedToolCall.Failure)
    }

    @Test
    fun `unterminated invoke keeps its parameters and strips to the end`() {
        val reply = """<invoke name="run_python"><parameter name="code">print(1)</parameter>"""
        val parsed = call(reply)
        assertEquals("run_python", parsed.name)
        assertEquals("print(1)", args(parsed).getString("code"))
        assertEquals("", ToolCallParser.strip(reply))
    }

    @Test
    fun `several sequential invokes are returned in order`() {
        val reply = """<invoke name="write_file"><parameter name="path">a.txt</parameter></invoke>""" +
            """<invoke name="write_file"><parameter name="path">b.txt</parameter></invoke>"""
        val calls = ToolCallParser.parseAll(reply)
        assertEquals(2, calls.size)
        assertEquals("a.txt", args(calls[0]).getString("path"))
        assertEquals("b.txt", args(calls[1]).getString("path"))
        // parse() only returns the first one.
        assertEquals("a.txt", args(call(reply)).getString("path"))
    }

    @Test
    fun `nested invoke stops at the first closing tag`() {
        val reply = """<invoke name="run_python"><parameter name="code">""" +
            """<invoke name="get_time"></invoke></parameter></invoke>"""
        val calls = ToolCallParser.parseAll(reply)
        assertEquals(1, calls.size)
        assertEquals("run_python", calls[0].name)
        assertEquals("{}", calls[0].arguments)
    }

    @Test
    fun `parameter without a name is skipped`() {
        val parsed = call("""<invoke name="run_python"><parameter string="true">x</parameter></invoke>""")
        assertEquals("{}", parsed.arguments)
    }

    @Test
    fun `parameter string attribute controls value coercion`() {
        val parsed = call(
            """
            <invoke name="edit_file">
            <parameter name="forced">123</parameter>
            <parameter name="textTrue" string="true">123</parameter>
            <parameter name="intFalse" string="false">123</parameter>
            <parameter name="longFalse" string="false">9223372036854775807</parameter>
            <parameter name="doubleFalse" string="false">1.5</parameter>
            <parameter name="boolUpper" string="false">TRUE</parameter>
            <parameter name="boolLower" string="false">false</parameter>
            <parameter name="nullish" string="false">NULL</parameter>
            <parameter name="obj" string="false">{"a":1}</parameter>
            <parameter name="arr" string="false">[1,2]</parameter>
            <parameter name="empty" string="false"></parameter>
            <parameter name="broken" string="false">{oops</parameter>
            <parameter name="quoted" string='false'>7</parameter>
            </invoke>
            """.trimIndent(),
        )
        val a = args(parsed)
        assertEquals("123", a.getString("forced"))
        assertEquals("123", a.getString("textTrue"))
        assertEquals(123, a.getInt("intFalse"))
        assertEquals(9223372036854775807L, a.getLong("longFalse"))
        assertEquals(1.5, a.getDouble("doubleFalse"), 0.0)
        assertTrue(a.getBoolean("boolUpper"))
        assertFalse(a.getBoolean("boolLower"))
        assertTrue(a.isNull("nullish"))
        assertEquals(1, a.getJSONObject("obj").getInt("a"))
        assertEquals(2, a.getJSONArray("arr").getInt(1))
        assertEquals("", a.getString("empty"))
        assertEquals("{oops", a.getString("broken"))
        assertEquals(7, a.getInt("quoted"))
    }

    // ---------------------------------------------------------- function tag style

    @Test
    fun `function tag accepts parameters and JSON bodies`() {
        val withParams = call("""<function name="edit_file"><parameter name="path">a.txt</parameter></function>""")
        assertEquals("edit_file", withParams.name)
        assertEquals("a.txt", args(withParams).getString("path"))

        val withJson = call("""<function=edit_file>{"path":"a.txt"}</function>""")
        assertEquals("edit_file", withJson.name)
        assertEquals("a.txt", args(withJson).getString("path"))

        val unknown = call("""<function=alpha>{"path":"a.txt"}</function>""")
        assertEquals("alpha", unknown.name)
    }

    @Test
    fun `function tag with a broken JSON body falls back to the raw body`() {
        val parsed = call("""<function=edit_file>{"path": </function>""")
        assertEquals("""{"path":""", parsed.arguments)
    }

    @Test
    fun `function tag with a dotted or over-long name is ignored`() {
        val dotted = ToolCallParser.parse("""<function=a.b>hello</function>""")
        assertTrue(dotted is ParsedToolCall.Failure)

        val longName = "a".repeat(65)
        val overlong = ToolCallParser.parse("""<function=$longName>hello</function>""")
        assertTrue(overlong is ParsedToolCall.Failure)
    }

    @Test
    fun `function tag inside an invoke body is not counted twice`() {
        val reply = """<invoke name="run_python"><parameter name="code">x</parameter>""" +
            """<function=inner>{"a":1}</function></invoke>"""
        val calls = ToolCallParser.parseAll(reply)
        assertEquals(1, calls.size)
        assertEquals("run_python", calls[0].name)
        assertEquals("x", args(calls[0]).getString("code"))
    }

    @Test
    fun `nested function tags stop at the first closing tag`() {
        val calls = ToolCallParser.parseAll("""<function=a><function=b>x</function></function>""")
        assertEquals(1, calls.size)
        assertEquals("a", calls[0].name)
        assertEquals("{}", calls[0].arguments)
    }

    // ------------------------------------------------------------ JSON call protocol

    @Test
    fun `bare JSON known tool call is accepted`() {
        val parsed = call("""{"name":"get_time","arguments":{}}""")
        assertEquals("get_time", parsed.name)
        assertEquals("{}", parsed.arguments)

        val ls = call("""{"name":"ls","arguments":{"path":"."}}""")
        assertEquals("ls", ls.name)
        assertEquals(".", args(ls).getString("path"))
    }

    @Test
    fun `bare JSON unknown name is not a tool call`() {
        assertEquals(ParsedToolCall.None, ToolCallParser.parse("""{"name":"Иван","arguments":{}}"""))
        assertEquals(ParsedToolCall.None, ToolCallParser.parse("""{"name":"unknown_tool","arguments":{}}"""))
        assertEquals(ParsedToolCall.None, ToolCallParser.parse("[]"))
        // Balanced brackets that are not valid JSON decode to nothing.
        assertEquals(ParsedToolCall.None, ToolCallParser.parse("[1,]"))
        assertEquals(ParsedToolCall.None, ToolCallParser.parse("{oops}"))
    }

    @Test
    fun `argument aliases and fallbacks are honoured`() {
        assertEquals("run_python", call("""{"tool":"run_python","arguments":{}}""").name)
        assertEquals("run_python", call("""{"tool_name":"run_python","args":{"code":"1"}}""").name)
        assertEquals("run_python", call("""{"toolName":"run_python","input":{"code":"1"}}""").name)
        val recipient = call("""{"recipient":"functions.get_time","parameter":{"x":1}}""")
        assertEquals("get_time", recipient.name)
        assertEquals(1, args(recipient).getInt("x"))
        val argument = call("""{"name":"get_time","argument":{"x":1}}""")
        assertEquals(1, args(argument).getInt("x"))
    }

    @Test
    fun `arguments null falls through to the next alias`() {
        val parsed = call("""{"name":"get_time","arguments":null,"parameters":{"a":1}}""")
        assertEquals(1, args(parsed).getInt("a"))
    }

    @Test
    fun `arguments normalisation covers every value kind`() {
        assertEquals("{}", call("""{"name":"get_time"}""").arguments)
        assertEquals("{}", call("""{"name":"get_time","arguments":"   "}""").arguments)
        assertEquals("x", call("""{"name":"get_time","arguments":" x "}""").arguments)
        assertEquals("not json", call("""{"name":"get_time","arguments":"not json"}""").arguments)
        assertEquals("5", call("""{"name":"get_time","arguments":5}""").arguments)
        assertEquals("[1,2]", call("""{"name":"get_time","arguments":[1,2]}""").arguments)
    }

    @Test
    fun `call name is trimmed and reduced to its last path segment`() {
        assertEquals("run_python", call("""{"name":"functions.run_python","arguments":{}}""").name)
        assertEquals("list_dir", call("""{"name":"ns/list_dir","arguments":{}}""").name)
        assertEquals("get_time", call("""{"name":"  get_time  ","arguments":{}}""").name)
        assertEquals("run_python", call("""{"name":".run_python","arguments":{}}""").name)
    }

    @Test
    fun `function object wrapper carries name and arguments`() {
        val objectArgs = call("""{"function":{"name":"run_python","arguments":{"code":"1"}}}""")
        assertEquals("run_python", objectArgs.name)
        assertEquals("1", args(objectArgs).getString("code"))

        val stringArgs = call("""{"function":{"name":"run_python","arguments":"{\"code\":\"1\"}"}}""")
        assertEquals("run_python", stringArgs.name)
        assertEquals("""{"code":"1"}""", stringArgs.arguments)

        val shared = call("""{"name":"run_python","function":{"arguments":{"a":1}}}""")
        assertEquals("run_python", shared.name)
        assertEquals(1, args(shared).getInt("a"))
    }

    @Test
    fun `function wrapper without a usable name is ignored`() {
        assertEquals(ParsedToolCall.None, ToolCallParser.parse("""{"function":{"name":"  ","arguments":{}}}"""))
        assertEquals(
            ParsedToolCall.None,
            ToolCallParser.parse("""{"function":{"name":"bad name","arguments":{}}}"""),
        )
    }

    @Test
    fun `array wrappers recurse into the first decodable call`() {
        val single = call("""[{"name":"run_python","arguments":{"code":"1"}}]""")
        assertEquals("run_python", single.name)

        val mixed = call("""[1,"x",{"name":"run_python","arguments":{"code":"1"}}]""")
        assertEquals("run_python", mixed.name)
        assertEquals("1", args(mixed).getString("code"))

        val nested = call("""[[{"name":"run_python","arguments":{}}]]""")
        assertEquals("run_python", nested.name)
        assertEquals("{}", nested.arguments)
    }

    @Test
    fun `wrappers and prefix markers allow unknown tool names`() {
        assertEquals("custom_tool", call("""<tool_call>{"name":"custom_tool","arguments":{"x":1}}</tool_call>""").name)
        assertEquals("custom_tool", call("""<|DSML| calls>{"name":"custom_tool","arguments":{}}</|DSML| calls>""").name)
        assertEquals("custom_tool", call("""<minimax:tool_call>{"name":"custom_tool","arguments":{}}</minimax:tool_call>""").name)
        assertEquals("custom_tool", call("""<TOOLCALL>{"name":"custom_tool","arguments":{}}</TOOLCALL>""").name)
        assertEquals("custom_tool", call("""[TOOL_CALLS][{"name":"custom_tool","arguments":{}}]""").name)
        assertEquals("custom_tool", call("""<|python_tag|>{"name":"custom_tool","arguments":{}}""").name)
        // A wrapper reopened after its close tag still marks the following JSON.
        assertEquals(
            "custom_tool",
            call("""<function_calls></function_calls><function_calls>{"name":"custom_tool","arguments":{}}</function_calls>""").name,
        )
    }

    @Test
    fun `wrapper without a closing tag still marks its JSON body`() {
        assertEquals("custom_tool", call("""<function_calls>{"name":"custom_tool","arguments":{}}""").name)
    }

    @Test
    fun `JSON after a closed wrapper is not treated as marked`() {
        // insideWrapper sees the close tag after the open tag and returns false;
        // an unknown name is then rejected. The text is still reported as markup.
        val afterClose = ToolCallParser.parse("""<function_calls></function_calls>{"name":"custom_tool","arguments":{}}""")
        assertTrue(afterClose is ParsedToolCall.Failure)

        // Same for a wrapper that fell out of the 240 character look-back window.
        val padded = "<tool_call>" + "x".repeat(100) + "</tool_call>" + """{"name":"custom_tool","arguments":{}}"""
        assertTrue(ToolCallParser.parse(padded) is ParsedToolCall.Failure)
    }

    @Test
    fun `code fence acts as a prefix marker`() {
        val reply = "```json\n{\"name\":\"custom_tool\",\"arguments\":{}}\n```"
        assertEquals("custom_tool", call(reply).name)
        assertEquals("", ToolCallParser.strip(reply))
    }

    @Test
    fun `duplicated JSON calls are all returned in order`() {
        // Wrapped so that strip() treats the duplicated JSON as tool markup at all.
        val reply = """<tool_call>{"name":"get_time","arguments":{}}</tool_call> and """ +
            """<tool_call>{"name":"get_time","arguments":{}}</tool_call>"""
        val calls = ToolCallParser.parseAll(reply)
        assertEquals(2, calls.size)
        assertEquals("get_time", calls[0].name)
        assertEquals("get_time", calls[1].name)
        assertEquals("and", ToolCallParser.strip(reply))
    }

    @Test
    fun `truncated JSON is ignored or reported depending on markup`() {
        assertEquals(ParsedToolCall.None, ToolCallParser.parse("""{"name":"run_python","arguments":{"code":"pri"""))
        val marked = ToolCallParser.parse("""<tool_call>{"name":"run_python","arguments":{"code":"pri</tool_call>""")
        assertTrue(marked is ParsedToolCall.Failure)
    }

    @Test
    fun `JSON strings with escapes and nested braces are decoded`() {
        val reply = """{"name":"run_python","arguments":{"code":"print(\"}\")"}}"""
        val parsed = call(reply)
        assertEquals("""print("}")""", args(parsed).getString("code"))
    }

    @Test
    fun `implausible top level JSON names are ignored`() {
        assertEquals(ParsedToolCall.None, ToolCallParser.parse("""{"name":"bad name","arguments":{}}"""))
    }

    // ------------------------------------------------------------- recipient style

    @Test
    fun `recipient style call takes bare JSON arguments`() {
        val parsed = call("""to=functions.run_python {"code":"print(1)"}""")
        assertEquals("run_python", parsed.name)
        assertEquals("print(1)", args(parsed).getString("code"))

        val array = call("""to=functions.get_time [1,2]""")
        assertEquals("get_time", array.name)
        assertEquals("[1,2]", array.arguments)

        val spaced = call("""to=functions.get_time much later {"x":1}""")
        assertEquals(1, args(spaced).getInt("x"))
    }

    @Test
    fun `recipient style with malformed arguments yields an empty object`() {
        val parsed = call("""to=functions.get_time {"a":}""")
        assertEquals("get_time", parsed.name)
        assertEquals("{}", parsed.arguments)
    }

    @Test
    fun `recipient style skips an unbalanced outer object`() {
        val parsed = call("""to=functions.get_time {unbalanced {"a":1}""")
        assertEquals("get_time", parsed.name)
        assertEquals(1, args(parsed).getInt("a"))
    }

    @Test
    fun `recipient style without JSON or with a bad name is a failure`() {
        assertTrue(ToolCallParser.parse("""to=functions.get_time""") is ParsedToolCall.Failure)
        assertTrue(ToolCallParser.parse("""to=functions.a.b {"x":1}""") is ParsedToolCall.Failure)
    }

    @Test
    fun `harmony recipient keeps its arguments and strips all control tokens`() {
        val reply = "<|channel|>commentary to=functions.custom_tool <|constrain|>json" +
            "<|message|>{\"x\":1}<|call|>"
        val parsed = call(reply)
        assertEquals("custom_tool", parsed.name)
        assertEquals(1, args(parsed).getInt("x"))
        // The call span and every control token are removed; only the plain word stays.
        assertEquals("commentary", ToolCallParser.strip(reply))
    }

    // ------------------------------------------------------------- separator style

    @Test
    fun `separator framing handles the functions prefix and arrays`() {
        val plain = call("""<|tool_sep|>functions.get_time<|tool_sep|>{"a":1}""")
        assertEquals("get_time", plain.name)
        assertEquals(1, args(plain).getInt("a"))

        val array = call("""<|tool_sep|>get_time<|tool_sep|>[1]""")
        assertEquals("get_time", array.name)
        assertEquals("[1]", array.arguments)
    }

    @Test
    fun `separator framing without JSON or with a bad name is a failure`() {
        assertTrue(ToolCallParser.parse("""<|tool_sep|>get_time<|tool_sep|>""") is ParsedToolCall.Failure)
        assertTrue(ToolCallParser.parse("""<|tool_sep|>a.b<|tool_sep|>{"x":1}""") is ParsedToolCall.Failure)
    }

    @Test
    fun `separator framing inside another call is not duplicated`() {
        val reply = """<invoke name="run_python"><parameter name="code">""" +
            """<|tool▁sep|>get_time<|tool▁sep|></parameter></invoke>"""
        val calls = ToolCallParser.parseAll(reply)
        assertEquals(1, calls.size)
        assertEquals("run_python", calls[0].name)
    }

    @Test
    fun `recipient nested inside an invoke is not duplicated`() {
        val reply = """<invoke name="run_python"><parameter name="code">to=functions.get_time</parameter></invoke>"""
        val calls = ToolCallParser.parseAll(reply)
        assertEquals(1, calls.size)
        assertEquals("run_python", calls[0].name)
    }

    @Test
    fun `spans are sorted by their position in the text`() {
        // Stage 4 (recipient) matches earlier in the string than stage 1 (invoke),
        // so the result must be re-sorted by offset.
        val reply = """to=functions.get_time {"a":1} """ +
            """<invoke name="run_python"><parameter name="code">x</parameter></invoke>"""
        val calls = ToolCallParser.parseAll(reply)
        assertEquals(listOf("get_time", "run_python"), calls.map { it.name })
    }

    @Test
    fun `fullwidth separators are normalised`() {
        val reply = "<\uFF5Cinvoke name=\"get_time\">"
        val parsed = ToolCallParser.parse(reply)
        assertTrue(parsed is ParsedToolCall.Success)
        assertEquals("get_time", (parsed as ParsedToolCall.Success).call.name)
    }

    // ---------------------------------------------------------------------- strip

    @Test
    fun `strip leaves text without markup untouched`() {
        assertEquals("", ToolCallParser.strip(""))
        val plain = "Просто ответ."
        assertEquals(plain, ToolCallParser.strip(plain))
    }

    @Test
    fun `strip keeps a bare JSON call in the visible text`() {
        // looksLikeToolMarkup() does not recognise bare JSON, so strip returns early.
        val bare = """{"name":"get_time","arguments":{}}"""
        assertEquals(bare, ToolCallParser.strip(bare))
    }

    @Test
    fun `strip removes empty markers, fences and control tokens`() {
        assertEquals("", ToolCallParser.strip("<tool_call></tool_call>"))
        assertEquals("", ToolCallParser.strip("<|DSML| calls></|DSML| calls>"))
        assertEquals("", ToolCallParser.strip("[TOOL_CALLS]<|tool\u2581calls\u2581begin|><|tool\u2581call\u2581end|>"))
        assertEquals("", ToolCallParser.strip("```\n```"))
        assertEquals("", ToolCallParser.strip("<antml:invoke>"))
        assertEquals("", ToolCallParser.strip("<minimax:tool_call>"))
        assertEquals("", ToolCallParser.strip("<TOOLCALL>"))
    }

    @Test
    fun `strip removes a dangling recipient reference`() {
        val reply = "Зову to=functions.get_time сейчас"
        val stripped = ToolCallParser.strip(reply)
        assertFalse(stripped.contains("to=functions"))
        assertTrue(stripped.contains("Зову"))
        assertTrue(stripped.contains("сейчас"))
    }

    @Test
    fun `strip removes the call and keeps the surrounding answer`() {
        val reply = "Думаю…\n<tool_call>{\"name\":\"get_time\",\"arguments\":{}}</tool_call>\nГотово."
        val stripped = ToolCallParser.strip(reply)
        assertTrue(stripped.contains("Думаю"))
        assertTrue(stripped.contains("Готово."))
        assertFalse(stripped.contains("get_time"))
        assertFalse(stripped.contains("<tool_call>"))
    }

    @Test
    fun `strip collapses stray whitespace left behind`() {
        val reply = "line   \n<tool_call></tool_call>\n\n\n\nend"
        val stripped = ToolCallParser.strip(reply)
        assertFalse(stripped.contains(" \n"))
        assertFalse(stripped.contains("\n\n\n"))
        assertTrue(stripped.startsWith("line"))
        assertTrue(stripped.endsWith("end"))
    }

    // -------------------------------------------------------------------- thinking

    // The DeepSeek chat template tokens are the model's special sequences, which
    // are unsafe to embed verbatim in a test source. Assemble them from fragments
    // so the surrounding text is never tokenised as a special token.
    private val thinkOpen = "<" + "think" + ">"
    private val thinkClose = "<" + "/think" + ">"

    @Test
    fun `hasThinkingTags recognises all tag spellings`() {
        val markers = listOf(thinkOpen, thinkClose, "<thinking>", "</thinking>", "<|thinking|>", "<|/thinking|>")
        for (marker in markers) assertTrue(marker, hasThinkingTags("x $marker y"))
        assertFalse(hasThinkingTags(""))
        assertFalse(hasThinkingTags("обычный ответ"))
    }

    @Test
    fun `splitThinking without tags returns the trimmed answer`() {
        assertEquals(ThinkingParts(null, ""), splitThinking(""))
        assertEquals(ThinkingParts(null, "ответ"), splitThinking("  ответ  "))
    }

    @Test
    fun `splitThinking splits a plain think block`() {
        assertEquals(ThinkingParts("reason", "answer"), splitThinking("${thinkOpen}reason${thinkClose}answer"))
    }

    @Test
    fun `splitThinking supports the thinking and pipe spellings`() {
        assertEquals(ThinkingParts("r", "a"), splitThinking("<thinking>r</thinking>a"))
        assertEquals(ThinkingParts("r", "a"), splitThinking("<|thinking|>r<|/thinking|>a"))
    }

    @Test
    fun `splitThinking picks the earliest opening tag`() {
        val parts = splitThinking("<thinking>a</thinking>${thinkOpen}b${thinkClose}")
        assertEquals("a", parts.thinking)
        assertEquals("${thinkOpen}b${thinkClose}", parts.answer)
    }

    @Test
    fun `splitThinking handles a closing tag without an opening one`() {
        assertEquals(ThinkingParts("reason", "answer"), splitThinking("reason${thinkClose}answer"))
        // The literal word "thinking" is not treated as content.
        assertEquals(ThinkingParts(null, "answer"), splitThinking("thinking${thinkClose}answer"))
        assertEquals(ThinkingParts(null, "answer"), splitThinking("${thinkClose}answer"))
    }

    @Test
    fun `splitThinking hides an unterminated block and keeps no visible answer`() {
        assertEquals(ThinkingParts("still reasoning", ""), splitThinking("${thinkOpen}still reasoning"))
        assertEquals(ThinkingParts(null, ""), splitThinking("${thinkOpen}   "))
    }

    @Test
    fun `splitThinking treats the literal word thinking as empty reasoning`() {
        assertEquals(ThinkingParts(null, "answer"), splitThinking("${thinkOpen}thinking${thinkClose}answer"))
        assertEquals(ThinkingParts(null, ""), splitThinking("${thinkOpen}thinking"))
    }

    @Test
    fun `splitThinking removes an empty block`() {
        assertEquals(ThinkingParts(null, "answer"), splitThinking("${thinkOpen}${thinkClose}answer"))
        assertEquals(ThinkingParts(null, "answer"), splitThinking("${thinkOpen}    ${thinkClose}answer"))
        assertEquals(ThinkingParts(null, ""), splitThinking("${thinkOpen}${thinkClose}"))
    }

    @Test
    fun `splitThinking only splits the first of several blocks`() {
        val parts = splitThinking("${thinkOpen}one${thinkClose}mid ${thinkOpen}two${thinkClose}")
        assertEquals("one", parts.thinking)
        assertEquals("mid ${thinkOpen}two${thinkClose}", parts.answer)
    }

    @Test
    fun `splitThinking discards text before the opening tag`() {
        assertEquals(ThinkingParts("r", "посередине после"), splitThinking("до  ${thinkOpen}r${thinkClose} посередине после"))
        assertEquals(ThinkingParts("r", "only"), splitThinking("только  ${thinkOpen}r${thinkClose} only"))
    }

    @Test
    fun `splitThinking ignores code fences`() {
        val raw = "```\n${thinkOpen}not reasoning${thinkClose}\n```"
        val parts = splitThinking(raw)
        assertEquals("not reasoning", parts.thinking)
        assertEquals("```", parts.answer)
        assertTrue(hasThinkingTags(raw))
    }

    // ------------------------------------------------------------------ ChatStore

    @Test
    fun `store without a file loads empty`() {
        val dir = tmp.newFolder("empty-store")
        val loaded = ChatStore(dir).load()
        assertTrue(loaded.sessions.isEmpty())
        assertTrue(loaded.messages.isEmpty())
        assertNull(loaded.activeId)
    }

    @Test
    fun `round trip preserves every message and session field`() {
        val dir = tmp.newFolder("round-trip")
        val store = ChatStore(dir)
        val attachments = listOf(
            Attachment("image", "/files/a.png", "a.png", "image/png"),
            Attachment("audio", "/files/b.m4a", "b.m4a", "audio/mp4"),
        )
        val message = ChatMessage(
            id = 42L,
            role = "assistant",
            text = "готово",
            streaming = true,
            stats = "legacy 1.2 tok/s",
            metrics = MessageMetrics(
                promptTokens = 7,
                promptTokensPerSecond = 2.5f,
                generatedTokens = 9,
                generationTokensPerSecond = 4.5f,
                durationMs = 1234L,
            ),
            isError = true,
            toolName = "run_python",
            toolArgs = """{"code":"print(1)"}""",
            toolResult = "1",
            attachments = attachments,
        )
        val summary = SessionSummary(
            id = "s1",
            title = "Заголовок",
            createdAt = 111L,
            updatedAt = 222L,
            messageCount = 8,
            preview = "превью",
            modelName = "qwen",
        )
        assertTrue(store.save(listOf(summary), mapOf("s1" to listOf(message)), "s1").isSuccess)

        val loaded = store.load()
        assertEquals(summary, loaded.sessions.single())
        // streaming is deliberately not persisted.
        assertEquals(message.copy(streaming = false), loaded.messages.getValue("s1").single())
        assertEquals("s1", loaded.activeId)
        assertTrue(storeFile(dir).isFile)
        assertFalse(File(dir, "sessions.json.tmp").exists())
    }

    @Test
    fun `save groups messages per session and ignores unknown keys`() {
        val store = ChatStore(tmp.newFolder("grouping"))
        val a = SessionSummary("a", "A", 1L, 10L)
        val b = SessionSummary("b", "B", 2L, 20L)
        val messages = mapOf(
            "a" to listOf(ChatMessage(id = 1L, role = "user", text = "a1"), ChatMessage(id = 2L, role = "assistant", text = "a2")),
            "b" to listOf(ChatMessage(id = 3L, role = "user", text = "b1")),
            "ghost" to listOf(ChatMessage(id = 4L, role = "user", text = "never saved")),
        )
        store.save(listOf(a, b), messages, "b").getOrThrow()

        val loaded = store.load()
        assertEquals(listOf("a", "b"), loaded.sessions.map { it.id })
        assertEquals(listOf("a1", "a2"), loaded.messages.getValue("a").map { it.text })
        assertEquals(listOf("b1"), loaded.messages.getValue("b").map { it.text })
        assertFalse(loaded.messages.containsKey("ghost"))
        assertEquals("b", loaded.activeId)
    }

    @Test
    fun `save writes a versioned file with a null active id`() {
        val dir = tmp.newFolder("empty-save")
        val store = ChatStore(dir)
        store.save(emptyList(), emptyMap(), null).getOrThrow()
        val raw = JSONObject(storeFile(dir).readText())
        assertEquals(1, raw.getInt("version"))
        assertTrue(raw.isNull("activeId"))
        assertEquals(0, raw.getJSONArray("sessions").length())
        assertFalse(File(dir, "sessions.json.tmp").exists())

        val loaded = store.load()
        assertTrue(loaded.sessions.isEmpty())
        assertNull(loaded.activeId)
    }

    @Test
    fun `save creates missing parent directories and replaces old content`() {
        val dir = File(tmp.root, "nested/deeper")
        val store = ChatStore(dir)
        store.save(listOf(SessionSummary("a", "A", 1L, 1L)), mapOf("a" to listOf(ChatMessage(role = "user", text = "1"))), "a").getOrThrow()
        assertTrue(storeFile(dir).isFile)

        store.save(listOf(SessionSummary("b", "B", 2L, 2L)), mapOf("b" to listOf(ChatMessage(role = "user", text = "2"))), "b").getOrThrow()
        val loaded = store.load()
        assertEquals(listOf("b"), loaded.sessions.map { it.id })
        assertEquals("2", loaded.messages.getValue("b").single().text)
        assertFalse(File(dir, "sessions.json.tmp").exists())
    }

    @Test
    fun `save reports failure when the directory cannot be created`() {
        val blocker = File(tmp.root, "blocker").apply { writeText("not a directory") }
        val result = ChatStore(blocker).save(listOf(SessionSummary("a", "A", 1L, 1L)), emptyMap(), "a")
        assertTrue(result.isFailure)
    }

    @Test
    fun `load reads full session and message shapes with defaults`() {
        val dir = tmp.newFolder("shapes")
        val raw = """
            {
              "version": 1,
              "activeId": "s1",
              "unknownTop": {"a": 1},
              "sessions": [
                {
                  "id": "s1",
                  "title": "Первый",
                  "createdAt": 100,
                  "updatedAt": 200,
                  "extraSession": true,
                  "messages": [
                    {
                      "id": 1,
                      "role": "assistant",
                      "text": "hi",
                      "stats": "",
                      "metrics": {"promptTokens": 10, "promptTokensPerSecond": 2.5, "generatedTokens": 20, "generationTokensPerSecond": 3.5, "durationMs": 500, "unknownMetric": 1},
                      "isError": true,
                      "toolName": "run_python",
                      "toolArgs": "{}",
                      "toolResult": "ok",
                      "extraMessage": 2,
                      "attachments": [
                        {"kind": "audio", "path": "/x/a.mp3", "name": "a.mp3", "mime": "audio/mpeg"},
                        {"path": "/x/b.png"},
                        {"path": ""},
                        {"kind": "image", "path": "/x/c.png", "name": "", "mime": ""},
                        1
                      ]
                    },
                    {"role": "user", "text": "yo", "toolName": "null", "toolArgs": "null", "toolResult": "null", "stats": "null", "metrics": {}, "attachments": "nope"},
                    "junk",
                    7
                  ]
                },
                "not-a-session",
                {"title": "no id"},
                {
                  "id": "s2",
                  "kind": "user",
                  "phoneBinding": "dropped",
                  "title": "Второй",
                  "createdAt": 50,
                  "updatedAt": 300,
                  "messageCount": 7,
                  "messages": "not-an-array"
                }
              ]
            }
        """.trimIndent()
        storeFile(dir).writeText(raw)

        val loaded = ChatStore(dir).load()
        assertEquals(listOf("s1", "s2"), loaded.sessions.map { it.id })

        val s1 = loaded.sessions[0]
        assertEquals("Первый", s1.title)
        assertEquals(100L, s1.createdAt)
        assertEquals(200L, s1.updatedAt)
        assertEquals(2, s1.messageCount)
        assertEquals("", s1.preview)
        assertEquals("", s1.modelName)
        assertFalse(s1.isPhone)
        assertEquals("", s1.phoneBinding)

        val messages = loaded.messages.getValue("s1")
        assertEquals(2, messages.size)
        val first = messages[0]
        assertEquals(1L, first.id)
        assertEquals("assistant", first.role)
        assertEquals("hi", first.text)
        assertFalse(first.streaming)
        assertNull(first.stats)
        assertEquals(MessageMetrics(10, 2.5f, 20, 3.5f, 500L), first.metrics)
        assertTrue(first.isError)
        assertEquals("run_python", first.toolName)
        assertEquals("{}", first.toolArgs)
        assertEquals("ok", first.toolResult)
        assertEquals(3, first.attachments.size)
        assertEquals(Attachment("audio", "/x/a.mp3", "a.mp3", "audio/mpeg"), first.attachments[0])
        assertEquals(Attachment("image", "/x/b.png", "b.png", ""), first.attachments[1])
        assertEquals(Attachment("image", "/x/c.png", "", ""), first.attachments[2])

        val second = messages[1]
        assertEquals("user", second.role)
        assertEquals("yo", second.text)
        assertNull(second.stats)
        assertNull(second.toolName)
        assertNull(second.toolArgs)
        assertNull(second.toolResult)
        assertEquals(MessageMetrics(0, 0f, 0, 0f, 0L), second.metrics)
        assertTrue(second.id != 0L)
        assertTrue(second.attachments.isEmpty())

        val s2 = loaded.sessions[1]
        assertEquals("Второй", s2.title)
        assertEquals(50L, s2.createdAt)
        assertEquals(300L, s2.updatedAt)
        assertEquals(7, s2.messageCount)
        assertFalse(s2.isPhone)
        assertEquals("", s2.phoneBinding)
        assertTrue(loaded.messages.getValue("s2").isEmpty())
        assertEquals("s1", loaded.activeId)
    }

    @Test
    fun `load applies defaults to a minimal session and message`() {
        val dir = tmp.newFolder("minimal")
        storeFile(dir).writeText(
            """{"sessions":[{"id":"s3","messages":[{"id":5},{"id":6,"metrics":{"promptTokens":3}}]}]}""",
        )
        val loaded = ChatStore(dir).load()
        val s3 = loaded.sessions.single()
        assertEquals("Новый чат", s3.title)
        assertTrue(s3.createdAt > 0L)
        assertTrue(s3.updatedAt > 0L)
        assertEquals(2, s3.messageCount)
        assertEquals("", s3.preview)
        assertEquals("", s3.modelName)
        assertFalse(s3.isPhone)
        assertEquals("", s3.phoneBinding)
        assertEquals("s3", loaded.activeId)

        val messages = loaded.messages.getValue("s3")
        assertEquals("user", messages[0].role)
        assertEquals("", messages[0].text)
        assertNull(messages[0].stats)
        assertNull(messages[0].metrics)
        assertFalse(messages[0].isError)
        assertNull(messages[0].toolName)
        assertNull(messages[0].toolArgs)
        assertNull(messages[0].toolResult)
        assertNull(messages[0].phoneRun)
        assertFalse(messages[0].phoneTerminal)
        assertNotNull(messages[1].metrics)
        assertEquals(3, messages[1].metrics!!.promptTokens)
        assertEquals(0, messages[1].metrics!!.generatedTokens)
        assertEquals(0L, messages[1].metrics!!.durationMs)
    }

    @Test
    fun `blank and missing titles fall back to the default`() {
        val dir = tmp.newFolder("titles")
        storeFile(dir).writeText("""{"sessions":[{"id":"a","title":""},{"id":"b","title":"   "}]}""")
        val loaded = ChatStore(dir).load()
        assertEquals(listOf("Новый чат", "Новый чат"), loaded.sessions.map { it.title })
    }

    @Test
    fun `non-object sessions, blank ids and non-object messages are skipped`() {
        val dir = tmp.newFolder("skips")
        storeFile(dir).writeText(
            """{"sessions":[1,"x",{"id":""},{"title":"no id"},{"id":"ok","messages":[1,{"role":"tool"},"x"]}]}""",
        )
        val loaded = ChatStore(dir).load()
        assertEquals(listOf("ok"), loaded.sessions.map { it.id })
        val messages = loaded.messages.getValue("ok")
        assertEquals(1, messages.size)
        assertEquals("tool", messages[0].role)
        assertEquals("ok", loaded.activeId)
    }

    @Test
    fun `active id falls back to the most recently updated session`() {
        fun loaded(raw: String): StoredChats {
            val dir = tmp.newFolder()
            storeFile(dir).writeText(raw)
            return ChatStore(dir).load()
        }

        assertEquals("a", loaded("""{"sessions":[{"id":"a","updatedAt":10}],"activeId":"a"}""").activeId)
        assertEquals("b", loaded("""{"sessions":[{"id":"a","updatedAt":10},{"id":"b","updatedAt":20}]}""").activeId)
        assertEquals("b", loaded("""{"sessions":[{"id":"a","updatedAt":10},{"id":"b","updatedAt":20}],"activeId":"ghost"}""").activeId)
        assertEquals("b", loaded("""{"sessions":[{"id":"a","updatedAt":10},{"id":"b","updatedAt":20}],"activeId":null}""").activeId)
    }

    @Test
    fun `missing or wrongly typed sessions keys load empty without renaming`() {
        val dir = tmp.newFolder("no-sessions")
        val store = ChatStore(dir)

        storeFile(dir).writeText("""{"version":1}""")
        assertTrue(store.load().sessions.isEmpty())

        storeFile(dir).writeText("""{"sessions":"nope"}""")
        val loaded = store.load()
        assertTrue(loaded.sessions.isEmpty())
        assertNull(loaded.activeId)
        assertTrue(storeFile(dir).exists())
        assertFalse(File(dir, "sessions.json.bad").exists())
    }

    @Test
    fun `a newer file version is still readable`() {
        val dir = tmp.newFolder("newer-version")
        storeFile(dir).writeText("""{"version":2,"sessions":[{"id":"a","updatedAt":5}]}""")
        val loaded = ChatStore(dir).load()
        assertEquals(listOf("a"), loaded.sessions.map { it.id })
        assertEquals("a", loaded.activeId)
        assertFalse(File(dir, "sessions.json.bad").exists())
    }

    @Test
    fun `corrupt JSON is moved aside and loads empty`() {
        val dir = tmp.newFolder("corrupt")
        val store = ChatStore(dir)
        storeFile(dir).writeText("{ this is not json")
        val loaded = store.load()
        assertTrue(loaded.sessions.isEmpty())
        assertTrue(loaded.messages.isEmpty())
        assertNull(loaded.activeId)
        assertFalse(storeFile(dir).exists())
        val bad = File(dir, "sessions.json.bad")
        assertTrue(bad.exists())
        assertEquals("{ this is not json", bad.readText(Charsets.UTF_8))

        // Loading again sees no file at all.
        assertTrue(store.load().sessions.isEmpty())
    }

    @Test
    fun `a top level JSON array is treated as corrupt`() {
        val dir = tmp.newFolder("array-root")
        val store = ChatStore(dir)
        storeFile(dir).writeText("[]")
        assertTrue(store.load().sessions.isEmpty())
        assertTrue(File(dir, "sessions.json.bad").exists())
    }

    @Test
    fun `a corrupt store can be saved again`() {
        val dir = tmp.newFolder("recover")
        val store = ChatStore(dir)
        storeFile(dir).writeText("nonsense")
        store.load()
        assertTrue(File(dir, "sessions.json.bad").exists())
        store.save(listOf(SessionSummary("s", "t", 0L, 0L)), mapOf("s" to listOf(ChatMessage(role = "user", text = "x"))), "s").getOrThrow()
        assertEquals("x", store.load().messages.getValue("s").single().text)
    }

    @Test
    fun `phone run fields are not persisted without a private history`() {
        val dir = tmp.newFolder("phone-off")
        val store = ChatStore(dir)
        val message = ChatMessage(id = 1L, role = "tool", text = "t", toolName = "node_action", phoneRun = "run-1", phoneTerminal = true)
        store.save(listOf(SessionSummary("s", "t", 0L, 0L)), mapOf("s" to listOf(message)), null).getOrThrow()

        val raw = storeFile(dir).readText()
        assertFalse(raw.contains("phoneRun"))
        assertFalse(raw.contains("phoneTerminal"))
        val loaded = store.load().messages.getValue("s").single()
        assertNull(loaded.phoneRun)
        assertFalse(loaded.phoneTerminal)
    }

    @Test
    fun `private history round trips phone run and terminal flags`() {
        val dir = tmp.newFolder("phone-on")
        val store = ChatStore(dir, privatePhoneHistory = true)
        val withRun = ChatMessage(id = 1L, role = "tool", text = "t", phoneRun = "run-1", phoneTerminal = true)
        val withoutRun = ChatMessage(id = 2L, role = "user", text = "q")
        store.save(listOf(SessionSummary("s", "t", 0L, 0L)), mapOf("s" to listOf(withRun, withoutRun)), "s").getOrThrow()

        val loaded = store.load().messages.getValue("s")
        assertEquals(withRun, loaded[0])
        assertEquals(withoutRun, loaded[1])
        val raw = storeFile(dir).readText()
        assertTrue(raw.contains("phoneRun"))
        assertTrue(raw.contains("phoneTerminal"))
    }

    @Test
    fun `private history stores phone binding and hides foreign sessions otherwise`() {
        val bindingDir = tmp.newFolder("binding")
        val phone = SessionSummary("p", "Агент", 1L, 2L, isPhone = true, phoneBinding = "bind-1")
        ChatStore(bindingDir, privatePhoneHistory = true)
            .save(listOf(phone), mapOf("p" to emptyList()), "p")
            .getOrThrow()
        assertEquals(phone, ChatStore(bindingDir, privatePhoneHistory = true).load().sessions.single())

        val publicDir = tmp.newFolder("public")
        val publicStore = ChatStore(publicDir)
        publicStore.save(listOf(phone), mapOf("p" to listOf(ChatMessage(role = "tool", text = "secret"))), "p").getOrThrow()
        val stub = publicStore.load().sessions.single()
        assertTrue(stub.isPhone)
        assertEquals("Агент телефона", stub.title)
        assertEquals(0L, stub.createdAt)
        assertEquals(0L, stub.updatedAt)
        assertEquals("", stub.phoneBinding)
        assertTrue(publicStore.load().messages.getValue("p").isEmpty())
    }
}
