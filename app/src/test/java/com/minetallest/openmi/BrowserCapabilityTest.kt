package com.minetallest.openmi

import com.minetallest.openmi.agent.AgentHooks
import com.minetallest.openmi.agent.OpenmiAgentRunner
import com.minetallest.openmi.agent.RunConfig
import com.minetallest.openmi.agent.SubAgents
import com.minetallest.openmi.agent.ToolExecutionOutput
import com.minetallest.openmi.browser.BrowserPolicy
import com.minetallest.openmi.browser.BrowserTool
import com.minetallest.openmi.browser.PageSnapshot
import com.minetallest.openmi.data.ChatStreamEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BrowserCapabilityTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `classifyUrl auto-allows localhost and loopback variants`() {
        val ws = tmp.newFolder("ws")
        val c1 = BrowserPolicy.classifyUrl("http://127.0.0.1:5173/app", ws)
        assertEquals(BrowserPolicy.UrlCategory.LOCAL, c1.category)
        assertFalse(c1.isSensitivePage)

        val c2 = BrowserPolicy.classifyUrl("localhost:3000/login", ws)
        assertEquals(BrowserPolicy.UrlCategory.LOCAL, c2.category)
        assertEquals("http://localhost:3000/login", c2.normalizedUrl)
        assertFalse(c2.isSensitivePage)

        val c3 = BrowserPolicy.classifyUrl("http://[::1]:8080/", ws)
        assertEquals(BrowserPolicy.UrlCategory.LOCAL, c3.category)
    }

    @Test
    fun `classifyUrl restricts file URLs strictly to active workspace`() {
        val ws = tmp.newFolder("ws")
        val inside = File(ws, "index.html").apply { writeText("<h1>Hi</h1>") }
        val outside = tmp.newFile("secret.txt").apply { writeText("nope") }

        val ok = BrowserPolicy.classifyUrl(inside.toURI().toString(), ws)
        assertEquals(BrowserPolicy.UrlCategory.WORKSPACE_FILE, ok.category)

        val escaped = BrowserPolicy.classifyUrl(outside.toURI().toString(), ws)
        assertEquals(BrowserPolicy.UrlCategory.BLOCKED, escaped.category)

        val traversal = BrowserPolicy.classifyUrl("file://${ws.absolutePath}/../secret.txt", ws)
        assertEquals(BrowserPolicy.UrlCategory.BLOCKED, traversal.category)
    }

    @Test
    fun `classifyUrl blocks dangerous schemes, external HTTP, private IPs, and embedded credentials`() {
        val ws = tmp.newFolder("ws")
        val blockedUrls = listOf(
            "javascript:alert(1)",
            "intent://scan/#Intent;end",
            "market://details?id=com.example",
            "content://com.android.contacts/data",
            "data:text/html,<h1>x</h1>",
            "http://example.com",
            "https://192.168.1.10/admin",
            "https://169.254.169.254/latest/meta-data/",
            "https://user:pass@example.com/",
        )
        for (url in blockedUrls) {
            val check = BrowserPolicy.classifyUrl(url, ws)
            assertEquals("Expected BLOCKED for $url", BrowserPolicy.UrlCategory.BLOCKED, check.category)
        }
    }

    @Test
    fun `classifyUrl detects external HTTPS and sensitive auth or checkout pages`() {
        val ws = tmp.newFolder("ws")
        val normal = BrowserPolicy.classifyUrl("https://docs.openmi.space/guide", ws)
        assertEquals(BrowserPolicy.UrlCategory.EXTERNAL, normal.category)
        assertEquals("docs.openmi.space", normal.host)
        assertFalse(normal.isSensitivePage)

        val login = BrowserPolicy.classifyUrl("https://example.com/login?next=/app", ws)
        assertEquals(BrowserPolicy.UrlCategory.EXTERNAL, login.category)
        assertTrue(login.isSensitivePage)

        val accounts = BrowserPolicy.classifyUrl("https://accounts.example.com/", ws)
        assertTrue(accounts.isSensitivePage)
    }

    @Test
    fun `domain allowlist matches exact hosts and subdomains`() {
        val allowed = listOf("openmi.space", "*.github.com")
        assertTrue(BrowserPolicy.isDomainAllowed("openmi.space", allowed))
        assertTrue(BrowserPolicy.isDomainAllowed("docs.openmi.space", allowed))
        assertTrue(BrowserPolicy.isDomainAllowed("api.github.com", allowed))
        assertFalse(BrowserPolicy.isDomainAllowed("evil-openmi.space", allowed))
    }

    @Test
    fun `validateEvalScript blocks cookie and storage access`() {
        assertNotNull(BrowserPolicy.validateEvalScript("document.cookie"))
        assertNotNull(BrowserPolicy.validateEvalScript("window.localStorage.getItem('token')"))
        assertNotNull(BrowserPolicy.validateEvalScript("sessionStorage.clear()"))
        assertNotNull(BrowserPolicy.validateEvalScript("navigator.credentials.get({})"))
        assertNull(BrowserPolicy.validateEvalScript("document.querySelectorAll('.card').length"))
    }

    @Test
    fun `BrowserTool schema is compact and parses all actions cleanly`() {
        val schema = BrowserTool.toolSchema()
        assertTrue("Schema must stay well under 32KB cap", schema.toString().length < 4_096)

        val open = BrowserTool.parseArgs(buildJsonObject { put("action", "open"); put("url", "localhost:5173") })
        assertTrue(open is BrowserTool.ParseResult.Ok && open.action is BrowserTool.Action.Open)

        val click = BrowserTool.parseArgs(buildJsonObject { put("action", "click"); put("id", 7) })
        assertTrue(click is BrowserTool.ParseResult.Ok && click.action == BrowserTool.Action.Click(7))

        val badClick = BrowserTool.parseArgs(buildJsonObject { put("action", "click"); put("id", 0) })
        assertTrue(badClick is BrowserTool.ParseResult.Invalid)

        val type = BrowserTool.parseArgs(buildJsonObject { put("action", "type"); put("id", 3); put("text", "hello"); put("submit", true) })
        assertTrue(type is BrowserTool.ParseResult.Ok && type.action == BrowserTool.Action.Type(3, "hello", true))

        val badEval = BrowserTool.parseArgs(buildJsonObject { put("action", "eval"); put("js", "document.cookie") })
        assertTrue(badEval is BrowserTool.ParseResult.Invalid)
    }

    @Test
    fun `PageSnapshot decodes WebView JSON and wraps output as untrusted data`() {
        val rawInner = """{"ok":true,"gen":1,"url":"http://127.0.0.1:5173","title":"Demo App","scrollY":0,"scrollHeight":900,"viewportHeight":600,"iframeCount":1,"elements":[{"id":1,"tag":"button","label":"Submit"},{"id":2,"tag":"input","type":"password","label":"Password","value":"•••","sensitive":true}],"text":"Welcome to Demo App"}"""
        // Simulate WebView.evaluateJavascript double-quoted JSON string
        val doubleEncoded = PageSnapshot.escapeJsString(rawInner)
        val formatted = PageSnapshot.formatSnapshot(doubleEncoded)
        assertTrue(formatted.contains("Untrusted browser content"))
        assertTrue(formatted.contains("[1] button \"Submit\""))
        assertTrue(formatted.contains("[2] input(password) \"Password\" value=\"•••\" [sensitive]"))
        assertTrue(formatted.contains("1 opaque iframe(s)"))
        assertTrue(formatted.contains("Welcome to Demo App"))
    }

    @Test
    fun `researcher sub-agent has browser tool while explore does not`() {
        assertTrue(
            "Browser tool name must match chat Edge Function MCP regex",
            Regex("^mcp__[A-Za-z0-9_-]+__[A-Za-z0-9_-]+$").matches(BrowserTool.TOOL_NAME),
        )
        assertTrue(BrowserTool.TOOL_NAME in SubAgents.RESEARCHER_TOOLS)
        assertFalse(BrowserTool.TOOL_NAME in SubAgents.EXPLORE_TOOLS)
    }

    @Test
    fun `OpenmiAgentRunner attaches follow-up image message for browser screenshots`() = runBlocking {
        val seenMessages = mutableListOf<List<JsonObject>>()
        var turn = 0
        val runner = OpenmiAgentRunner(
            stream = { msgs, _, onEvent ->
                seenMessages += msgs.toList()
                turn++
                if (turn == 1) {
                    onEvent(
                        ChatStreamEvent.ToolCall(
                            callId = "c1",
                            toolName = BrowserTool.TOOL_NAME,
                            arguments = buildJsonObject { put("action", "screenshot") },
                        ),
                    )
                    onEvent(ChatStreamEvent.Done(finishReason = "tool_calls"))
                } else {
                    onEvent(ChatStreamEvent.TextDelta("Layout looks good."))
                    onEvent(ChatStreamEvent.Done(finishReason = "stop"))
                }
            },
            executeTool = { _, _ ->
                ToolExecutionOutput(
                    resultText = "Screenshot captured.",
                    exitCode = 0,
                    followUpImageDataUrl = "data:image/jpeg;base64,AAAA",
                )
            },
        )
        val res = runner.run(
            messages = listOf(buildJsonObject { put("role", "user"); put("content", "Check the page") }),
            cfg = RunConfig(maxIterations = 4),
            hooks = AgentHooks.None,
        )
        assertNull(res.error)
        assertEquals("Layout looks good.", res.finalText)
        assertEquals(2, seenMessages.size)
        val secondTurnMsgs = seenMessages[1]
        val imgMsg = secondTurnMsgs.last()
        assertEquals("user", imgMsg["role"]?.jsonPrimitive?.contentOrNull)
        val parts = imgMsg["content"] as JsonArray
        assertEquals(2, parts.size)
        assertEquals("image_url", parts[1].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals(
            "data:image/jpeg;base64,AAAA",
            parts[1].jsonObject["image_url"]?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull,
        )
    }
}
