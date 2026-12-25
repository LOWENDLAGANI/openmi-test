package com.minetallest.openmi

import com.minetallest.openmi.agent.AgentHooks
import com.minetallest.openmi.agent.ChatCompactionAndExport
import com.minetallest.openmi.agent.OpenmiAgentRunner
import com.minetallest.openmi.agent.RunConfig
import com.minetallest.openmi.agent.ToolExecutionOutput
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ChatStreamEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCompactTest {

    @Test
    fun shouldAutoCompactTriggersOnMessageCountOrOlderChars() {
        val short = List(10) { i ->
            ChatMessage(id = "m$i", role = if (i % 2 == 0) "user" else "assistant", content = "hello")
        }
        assertFalse(ChatCompactionAndExport.shouldAutoCompact(short))

        val many = List(ChatCompactionAndExport.AUTO_COMPACT_TRIGGER_MESSAGES + 1) { i ->
            ChatMessage(id = "m$i", role = "assistant", content = "hi")
        }
        assertTrue(ChatCompactionAndExport.shouldAutoCompact(many))

        val huge = List(10) { i ->
            ChatMessage(id = "h$i", role = "assistant", content = "x".repeat(50_000))
        }
        assertTrue(ChatCompactionAndExport.shouldAutoCompact(huge))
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
