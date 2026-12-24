package com.minetallest.openmi

import com.minetallest.openmi.agent.OpenmiAgentRunner
import com.minetallest.openmi.agent.OpenmiToolExecutor
import com.minetallest.openmi.data.ChatStreamEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskUserTest {

    @Test
    fun `executeAskUser forwards question, filtered options, and allow_custom and returns user selection`() = runBlocking {
        var seenQuestion = ""
        var seenOptions = emptyList<String>()
        var seenAllowCustom = true
        val liveChunks = mutableListOf<String>()

        val args = buildJsonObject {
            put("question", "  Which database should we use?  ")
            putJsonArray("options") {
                add("PostgreSQL")
                add("  ")
                add("SQLite")
            }
            put("allow_custom", false)
        }

        val out = OpenmiToolExecutor.executeAskUser(
            args = args,
            onLiveOutput = { liveChunks += it },
            askUser = { q, opts, allowCustom ->
                seenQuestion = q
                seenOptions = opts
                seenAllowCustom = allowCustom
                "  PostgreSQL  "
            },
        )

        assertEquals("Which database should we use?", seenQuestion)
        assertEquals(listOf("PostgreSQL", "SQLite"), seenOptions)
        assertFalse(seenAllowCustom)
        assertEquals(0, out.exitCode)
        assertEquals("user selected: PostgreSQL", out.resultText)
        assertEquals(listOf("Selected: PostgreSQL"), liveChunks)
    }

    @Test
    fun `executeAskUser defaults allow_custom to true and handles dismissal cleanly`() = runBlocking {
        var seenAllowCustom = false
        val args = buildJsonObject {
            put("question", "Pick a theme")
            putJsonArray("options") {
                add("Light")
                add("Dark")
            }
        }

        val out = OpenmiToolExecutor.executeAskUser(
            args = args,
            askUser = { _, _, allowCustom ->
                seenAllowCustom = allowCustom
                null
            },
        )

        assertTrue(seenAllowCustom)
        assertEquals(0, out.exitCode)
        assertTrue(out.resultText.contains("dismissed", ignoreCase = true))
    }

    @Test
    fun `executeAskUser rejects blank question`() = runBlocking {
        val args = buildJsonObject {
            put("question", "   ")
            putJsonArray("options") { add("Yes") }
        }

        val out = OpenmiToolExecutor.executeAskUser(args = args, askUser = { _, _, _ -> "Yes" })
        assertEquals(1, out.exitCode)
        assertTrue(out.resultText.contains("question is required"))
    }

    @Test
    fun `executeAskUser returns non-interactive fallback when callback is null`() = runBlocking {
        val args = buildJsonObject {
            put("question", "Proceed?")
            putJsonArray("options") { add("Yes"); add("No") }
        }

        val out = OpenmiToolExecutor.executeAskUser(args = args, askUser = null)
        assertEquals(0, out.exitCode)
        assertTrue(out.resultText.contains("no answer provided"))
    }

    @Test
    fun `OpenmiAgentRunner feeds ask_user answer back to the next LLM turn`() = runBlocking {
        var turn = 0
        var secondTurnToolContent = ""
        val runner = OpenmiAgentRunner(
            stream = { messages, _, onEvent ->
                if (turn++ == 0) {
                    onEvent(
                        ChatStreamEvent.ToolCall(
                            callId = "ask_1",
                            toolName = "ask_user",
                            arguments = buildJsonObject {
                                put("question", "Deploy target?")
                                putJsonArray("options") {
                                    add("Staging")
                                    add("Production")
                                }
                            },
                        ),
                    )
                } else {
                    secondTurnToolContent = messages.lastOrNull()?.get("content").toString()
                    onEvent(ChatStreamEvent.TextDelta("Deploying to Staging."))
                }
            },
            executeTool = { tc, onLive ->
                OpenmiToolExecutor.executeAskUser(tc.arguments, onLive) { _, _, _ -> "Staging" }
            },
        )

        val result = runner.run(
            listOf(buildJsonObject { put("role", "user"); put("content", "Deploy it") }),
        )

        assertEquals(2, result.requests)
        assertEquals("Deploying to Staging.", result.finalText)
        assertTrue(secondTurnToolContent.contains("user selected: Staging"))
    }
}
