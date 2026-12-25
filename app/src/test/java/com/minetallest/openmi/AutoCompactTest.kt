package com.minetallest.openmi

import com.minetallest.openmi.agent.AgentHooks
import com.minetallest.openmi.agent.ChatCompactionAndExport
import com.minetallest.openmi.agent.OpenmiAgentRunner
import com.minetallest.openmi.agent.RunConfig
import com.minetallest.openmi.agent.ToolExecutionOutput
import com.minetallest.openmi.data.ApiException
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ChatStreamEvent
import com.minetallest.openmi.data.ToolExecutionItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCompactTest {

    @Test
    fun shouldAutoCompactUsesTokenBudgetAndPromptUsage() {
        val short = List(10) { i ->
            ChatMessage(id = "m$i", role = if (i % 2 == 0) "user" else "assistant", content = "hello")
        }
        assertFalse(ChatCompactionAndExport.shouldAutoCompact(short, 128_000))

        // 128k context with 15% buffer = 108,800 token threshold.
        val nearLimit = List(10) { i ->
            ChatMessage(id = "n$i", role = if (i % 2 == 0) "user" else "assistant", content = "x".repeat(3_500))
        }
        val activeChars = ChatCompactionAndExport.activeChars(nearLimit)
        // lastPromptTokens 100k + 35k delta chars => 110k tokens >= threshold.
        assertEquals(100_000 + (35_000 / 3.5).toInt(), ChatCompactionAndExport.estimateContextTokens(
            messages = nearLimit,
            lastPromptTokens = 100_000,
            lastPromptChars = 0,
        ))
        assertTrue(
            ChatCompactionAndExport.shouldAutoCompact(
                messages = nearLimit,
                contextLimit = 128_000,
                lastPromptTokens = 100_000,
                lastPromptChars = 0,
            ),
        )
        assertFalse(
            ChatCompactionAndExport.shouldAutoCompact(
                messages = nearLimit,
                contextLimit = 128_000,
                lastPromptTokens = 50_000,
                lastPromptChars = activeChars,
            ),
        )

        // Without provider usage, fall back to chars / 3.5.
        val huge = List(10) { i ->
            ChatMessage(id = "h$i", role = "assistant", content = "x".repeat(50_000))
        }
        assertEquals((500_000 / 3.5).toInt(), ChatCompactionAndExport.estimateContextTokens(huge))
        assertTrue(ChatCompactionAndExport.shouldAutoCompact(huge, 128_000))
    }

    @Test
    fun recentTailProtectsFifteenThousandTokensWithFourMessageFloor() {
        val msgs = List(10) { i ->
            ChatMessage(
                id = "t$i",
                role = if (i % 2 == 0) "user" else "assistant",
                content = "x".repeat(60_000),
            )
        }
        // Newest message alone exceeds 15k tokens, so the 4-message floor wins.
        assertEquals(6, ChatCompactionAndExport.findRecentTailStart(msgs))
    }

    @Test
    fun cutPointNeverSeparatesToolCallFromToolResult() {
        val wire = listOf(
            buildJsonObject { put("role", "system"); put("content", "sys") },
            buildJsonObject { put("role", "user"); put("content", "do task") },
            buildJsonObject {
                put("role", "assistant")
                put("content", "running")
                putJsonArray("tool_calls") {
                    addJsonObject {
                        put("id", "tc1")
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", "read_file")
                            put("arguments", "{}")
                        }
                    }
                }
            },
            buildJsonObject {
                put("role", "tool")
                put("tool_call_id", "tc1")
                put("name", "read_file")
                put("content", "result")
            },
            buildJsonObject { put("role", "assistant"); put("content", "done") },
        )
        // Raw cut at the tool result must move backward to the user boundary, keeping the
        // assistant tool_calls message paired with its tool result in the recent tail.
        assertEquals(1, ChatCompactionAndExport.alignWireCutPoint(wire, 3))
    }

    @Test
    fun pruningOldToolOutputsSkipsLlmSummaryWhenUnderThreshold() = runBlocking {
        val bigTool = ToolExecutionItem(
            callId = "tc1",
            toolName = "read_file",
            summary = "read_file main.kt",
            inputPreview = "main.kt",
            output = "x".repeat(300_000),
            isRunning = false,
        )
        val oldAssistant = ChatMessage(
            id = "old",
            role = "assistant",
            content = "Read file",
            tools = listOf(bigTool),
        )
        val recent = List(4) { i ->
            ChatMessage(
                id = "r$i",
                role = if (i % 2 == 0) "user" else "assistant",
                content = "y".repeat(15_000),
            )
        }
        val msgs = listOf(oldAssistant) + recent
        var summaryCalls = 0
        val res = ChatCompactionAndExport.compactConversationForContext(
            messages = msgs,
            contextLimit = 128_000,
            lastPromptTokens = 90_000,
            lastPromptChars = 0,
            summarize = {
                summaryCalls++
                "SHOULD NOT BE CALLED"
            },
        )
        assertEquals(0, summaryCalls)
        assertTrue(res.prunedToolOutputs > 0)
        assertFalse(res.usedSummary)
        assertEquals(ChatCompactionAndExport.PRUNED_TOOL_OUTPUT, res.newMessages.first().tools.first().output)
    }

    @Test
    fun pruningThenSummaryMarksArchivedMessagesAndSkipsWhenPruningSuffices() = runBlocking {
        val bigTool = ToolExecutionItem(
            callId = "tc1",
            toolName = "read_file",
            summary = "read_file main.kt",
            inputPreview = "main.kt",
            output = "x".repeat(300_000),
            isRunning = false,
        )
        val oldAssistant = ChatMessage(
            id = "old",
            role = "assistant",
            content = "Read file",
            tools = listOf(bigTool),
        )
        val recent = List(4) { i ->
            ChatMessage(
                id = "r$i",
                role = if (i % 2 == 0) "user" else "assistant",
                content = "y".repeat(15_000),
            )
        }
        val msgs = listOf(oldAssistant) + recent
        var summaryCalls = 0
        val res = ChatCompactionAndExport.compactConversationForContext(
            messages = msgs,
            contextLimit = 128_000,
            lastPromptTokens = 110_000,
            lastPromptChars = 0,
            autoCompacted = true,
            summarize = {
                summaryCalls++
                "## User Goal\nBuild it\n## Files Modified/Read\n- main.kt\n## Key Decisions & State\n- state\n## Next Step\n- continue"
            },
        )
        assertEquals(1, summaryCalls)
        assertTrue(res.usedSummary)
        assertEquals(1, res.summarizedMessages)
        assertEquals(1 + 4, res.messagesAfter)
        // Archived message remains visible in scrollback but is marked compacted and not sent.
        val archived = res.newMessages.first { it.id == "old" }
        assertTrue(archived.compacted)
        val summary = res.newMessages.first { it.compactedMessageCount > 0 }
        assertTrue(summary.content.contains("## User Goal"))
        assertTrue(summary.content.contains("## Files Read".replace("Files Read", "Files Modified/Read")))
        // Only active summary + recent tail count toward future context.
        assertEquals(5, ChatCompactionAndExport.activeMessageCount(res.newMessages))
    }

    @Test
    fun wirePreflightPrunesOldToolOutputBeforeCallingSummarizer() = runBlocking {
        val messages = listOf(
            buildJsonObject { put("role", "system"); put("content", "sys") },
            buildJsonObject { put("role", "user"); put("content", "task") },
            buildJsonObject {
                put("role", "assistant")
                put("content", "reading")
                putJsonArray("tool_calls") {
                    addJsonObject {
                        put("id", "tc1")
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", "read_file")
                            put("arguments", "{}")
                        }
                    }
                }
            },
            buildJsonObject {
                put("role", "tool")
                put("tool_call_id", "tc1")
                put("name", "read_file")
                put("content", "x".repeat(300_000))
            },
        ) + List(4) { i ->
            buildJsonObject {
                put("role", if (i % 2 == 0) "assistant" else "user")
                put("content", "y".repeat(15_000))
            }
        }
        var summaryCalls = 0
        val res = ChatCompactionAndExport.compactWireMessages(
            messages = messages,
            contextLimit = 128_000,
            lastPromptTokens = 90_000,
            lastPromptChars = 0,
            summarize = {
                summaryCalls++
                "SHOULD NOT RUN"
            },
        )
        assertEquals(0, summaryCalls)
        assertTrue(res.prunedToolOutputs > 0)
        assertFalse(res.usedSummary)
        assertEquals(
            ChatCompactionAndExport.PRUNED_TOOL_OUTPUT,
            res.messages[3]["content"]?.jsonPrimitive?.contentOrNull,
        )
    }

    @Test
    fun overflowRetryForcesStage2CompactionAndRetriesOnce() = runBlocking {
        var calls = 0
        val runner = OpenmiAgentRunner(
            stream = { _, _, onEvent ->
                calls++
                if (calls == 1) {
                    throw ApiException(400, "context_length_exceeded", "maximum context length exceeded")
                }
                onEvent(ChatStreamEvent.TextDelta("ok"))
                onEvent(ChatStreamEvent.Done(finishReason = "stop"))
            },
            executeTool = { _, _ -> ToolExecutionOutput("ok") },
        )
        val big = "z".repeat(20_000)
        val wire = mutableListOf(
            buildJsonObject { put("role", "system"); put("content", "sys") },
            buildJsonObject { put("role", "user"); put("content", "task") },
        )
        repeat(5) { i ->
            wire += buildJsonObject { put("role", "assistant"); put("content", "a$i $big") }
            wire += buildJsonObject { put("role", "user"); put("content", "u$i $big") }
        }
        val res = runner.run(wire, RunConfig(modelContextLimit = 128_000), AgentHooks.None)
        assertNull(res.error)
        assertEquals(2, calls)
    }

    @Test
    fun overflowRetrySendsCheckpointOnRetriedRequest() = runBlocking {
        var calls = 0
        val seen = mutableListOf<List<JsonObject>>()
        val runner = OpenmiAgentRunner(
            stream = { msgs, _, onEvent ->
                calls++
                seen += msgs
                if (calls == 1) {
                    throw ApiException(413, "payload_too_large", "too many tokens in request")
                }
                onEvent(ChatStreamEvent.TextDelta("ok"))
                onEvent(ChatStreamEvent.Done(finishReason = "stop"))
            },
            executeTool = { _, _ -> ToolExecutionOutput("ok") },
        )
        val big = "z".repeat(20_000)
        val wire = mutableListOf(
            buildJsonObject { put("role", "system"); put("content", "sys") },
            buildJsonObject { put("role", "user"); put("content", "task") },
        )
        repeat(5) { i ->
            wire += buildJsonObject { put("role", "assistant"); put("content", "a$i $big") }
            wire += buildJsonObject { put("role", "user"); put("content", "u$i $big") }
        }
        runner.run(wire, RunConfig(modelContextLimit = 128_000), AgentHooks.None)
        assertEquals(2, calls)
        assertTrue(
            seen[1].any { msg ->
                msg["content"]?.jsonPrimitive?.contentOrNull?.contains("## User Goal") == true
            },
        )
    }

    @Test
    fun longChatOfTinyMessagesHasNoHardMessageCountLimit() {
        // More than 200 active messages must never trigger a count-based stop/compaction
        // on its own; only the token budget decides when compaction runs.
        val active = List(500) { i ->
            ChatMessage(
                id = "m$i",
                role = if (i % 2 == 0) "user" else "assistant",
                content = "hi",
            )
        }
        assertFalse(ChatCompactionAndExport.shouldAutoCompact(active, 128_000))
        val res = ChatCompactionAndExport.compactForContext(
            messages = active,
            contextLimit = 128_000,
            autoCompacted = true,
        )
        assertFalse(res.changed)
        assertEquals(500, ChatCompactionAndExport.activeMessageCount(res.newMessages))

        // Archived messages remain in the UI list but never contribute to context size.
        val withArchived = List(150) { i ->
            ChatMessage(id = "old$i", role = "user", content = "old", compacted = true)
        } + List(50) { i ->
            ChatMessage(id = "live$i", role = "user", content = "live")
        }
        assertFalse(ChatCompactionAndExport.shouldAutoCompact(withArchived, 128_000))
        assertEquals(50, ChatCompactionAndExport.activeMessageCount(withArchived))
    }

    @Test
    fun tokenBudgetCompactionRunsRepeatedlyAcrossUnlimitedRounds() {
        val big = "x".repeat(100_000)
        fun roundMessages(prefix: String) = List(6) { i ->
            ChatMessage(
                id = "$prefix$i",
                role = if (i % 2 == 0) "user" else "assistant",
                content = big,
            )
        }
        var messages = roundMessages("r0_")
        repeat(8) { round ->
            val res = ChatCompactionAndExport.compactForContext(
                messages = messages,
                contextLimit = 128_000,
                autoCompacted = true,
            )
            assertTrue(res.usedSummary)
            assertTrue(res.summarizedMessages > 0)
            assertTrue(res.newMessages.any { it.compacted })
            messages = res.newMessages + roundMessages("r${round + 1}_")
        }
    }

    @Test
    fun compactMarksSummaryWithMetadataAndKeepsRecentTail() {
        val msgs = List(12) { i ->
            ChatMessage(
                id = "m$i",
                role = if (i % 2 == 0) "user" else "assistant",
                content = "Message $i ".repeat(40),
            )
        }
        val result = ChatCompactionAndExport.compact(msgs, keepRecent = 4, autoCompacted = true)
        assertEquals(12, result.messagesBefore)
        assertEquals(5, result.messagesAfter)
        val summary = result.newMessages.first()
        assertEquals(8, summary.compactedMessageCount)
        assertTrue(summary.autoCompacted)
        assertTrue(summary.content.startsWith("[Compacted summary of 8 earlier messages]"))
        assertEquals(msgs.takeLast(4), result.newMessages.drop(1))
        assertTrue(summary.compactedTokensSaved >= 0)
    }

    @Test
    fun repeatedAutoCompactionPreservesEarlierSummaryAndInitialTask() {
        val initialTask = "Build an offline-first Android app with tests and clean architecture."
        val first = List(10) { i ->
            ChatMessage(
                id = "a$i",
                role = if (i == 0) "user" else if (i % 2 == 0) "assistant" else "user",
                content = if (i == 0) initialTask else "First pass message $i with details.",
            )
        }
        val firstCompacted = ChatCompactionAndExport.compact(first, keepRecent = 4, autoCompacted = true)
        val next = firstCompacted.newMessages + List(6) { i ->
            ChatMessage(id = "b$i", role = if (i % 2 == 0) "user" else "assistant", content = "Follow-up $i")
        }
        val secondCompacted = ChatCompactionAndExport.compact(next, keepRecent = 4, autoCompacted = true)
        val summary = secondCompacted.newMessages.first().content
        assertTrue(summary.contains("Earlier compacted summary:"))
        assertTrue(summary.contains(initialTask))
    }

    @Test
    fun runnerNotifiesUiWhenOldToolOutputsAreAutoTrimmed() = runBlocking {
        var trimmed = false
        var turn = 0
        val runner = OpenmiAgentRunner(
            stream = { _, _, onEvent ->
                if (turn++ == 0) onEvent(ChatStreamEvent.TextDelta("done"))
                onEvent(ChatStreamEvent.Done(finishReason = "stop"))
            },
            executeTool = { _, _ -> ToolExecutionOutput("ok") },
        )
        val wire = mutableListOf(
            buildJsonObject { put("role", "system"); put("content", "sys") },
            buildJsonObject { put("role", "user"); put("content", "task") },
            buildJsonObject {
                put("role", "tool")
                put("tool_call_id", "tc_1")
                put("name", "read_file")
                put("content", "File: Main.kt (lines 1..400 of 900)\n" + "x".repeat(1000))
            },
            buildJsonObject { put("role", "assistant"); put("content", "a") },
            buildJsonObject { put("role", "assistant"); put("content", "b") },
            buildJsonObject { put("role", "assistant"); put("content", "c") },
            buildJsonObject { put("role", "assistant"); put("content", "d") },
            buildJsonObject { put("role", "assistant"); put("content", "e") },
        )
        runner.run(wire, RunConfig(maxHistoryChars = 200), object : AgentHooks {
            override fun onContextTrimmed() {
                trimmed = true
            }
        })
        assertTrue(trimmed)
    }
}
