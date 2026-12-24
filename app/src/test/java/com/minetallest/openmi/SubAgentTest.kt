package com.minetallest.openmi

import com.minetallest.openmi.agent.*
import com.minetallest.openmi.data.ChatStreamEvent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SubAgentTest {
    private fun args(vararg p: Pair<String, String>) = buildJsonObject { p.forEach { put(it.first, it.second) } }

    @Test fun parse_requires_prompt() {
        assertTrue(SubAgents.parseSpawn(args(), 0) is SubAgents.SpawnRequest.Refused)
        assertTrue(SubAgents.parseSpawn(args("prompt" to "  "), 0) is SubAgents.SpawnRequest.Refused)
    }

    @Test fun parse_defaults_to_explore() {
        assertEquals(SubAgents.SpawnRequest.Ok("x"), SubAgents.parseSpawn(args("prompt" to "x"), 0))
    }

    @Test fun worker_and_nested_refused() {
        val w = SubAgents.parseSpawn(args("prompt" to "x", "subagent_type" to "worker"), 0)
        assertEquals(SubAgents.WORKER_REFUSAL, (w as SubAgents.SpawnRequest.Refused).message)
        val n = SubAgents.parseSpawn(args("prompt" to "x"), 1)
        assertEquals(SubAgents.NESTED_REFUSAL, (n as SubAgents.SpawnRequest.Refused).message)
    }

    @Test fun summary_format_and_truncate() {
        assertEquals(SubAgents.NO_OUTPUT, SubAgents.formatSummary("  "))
        assertTrue(SubAgents.formatSummary("hi").startsWith("[subagent:explore summary]\nhi"))
        val long = SubAgents.formatSummary("a".repeat(SubAgents.MAX_SUMMARY_CHARS + 50))
        assertTrue(long.endsWith("(truncated)"))
    }

    private fun call(id: String, name: String, vararg p: Pair<String, String>) =
        ChatStreamEvent.ToolCall(id, name, args(*p))

    @Test fun context_parsed_and_prompt_built() {
        val r = SubAgents.parseSpawn(args("prompt" to "x", "context" to "ctx"), 0) as SubAgents.SpawnRequest.Ok
        assertEquals("ctx", r.context)
        assertTrue(SubAgents.buildChildPrompt("x", "ctx").contains("ctx"))
        assertEquals("x", SubAgents.buildChildPrompt("x", ""))
    }

    @Test fun trim_history_elides_oldest_tool_outputs() {
        val w = mutableListOf(
            args("role" to "system", "content" to "s"),
            args("role" to "user", "content" to "u"),
            args("role" to "tool", "content" to "a".repeat(100)),
            args("role" to "tool", "content" to "b".repeat(100)),
        )
        assertTrue(SubAgents.trimHistory(w, 150))
        assertEquals(SubAgents.ELIDED, w[2]["content"]!!.jsonPrimitive.content)
        assertEquals(100, w[3]["content"]!!.jsonPrimitive.content.length)
    }

    @Test fun tool_result_capped() {
        assertTrue(SubAgents.capToolResult("a".repeat(50), 10).contains("truncated"))
        assertEquals("abc", SubAgents.capToolResult("abc", 10))
    }

    @Test fun parse_accepts_researcher_subagent_type() {
        val r = SubAgents.parseSpawn(args("prompt" to "latest kotlin release", "subagent_type" to "researcher"), 0)
        assertEquals(SubAgents.SpawnRequest.Ok("latest kotlin release", "", "researcher"), r)
        assertTrue(SubAgents.formatSummary("Kotlin 2.1", "researcher").startsWith("[subagent:researcher summary]\nKotlin 2.1"))
    }

    @Test fun researcher_tools_are_read_only_and_include_web_search() {
        assertTrue("web_search" in SubAgents.RESEARCHER_TOOLS)
        assertTrue("web_fetch" in SubAgents.RESEARCHER_TOOLS)
        assertTrue("read_file" in SubAgents.RESEARCHER_TOOLS)
        assertTrue("grep" in SubAgents.RESEARCHER_TOOLS)
        assertTrue("glob" in SubAgents.RESEARCHER_TOOLS)
        assertFalse("write_file" in SubAgents.RESEARCHER_TOOLS)
        assertFalse("edit_file" in SubAgents.RESEARCHER_TOOLS)
        assertFalse("run_command" in SubAgents.RESEARCHER_TOOLS)
        assertFalse("spawn_agent" in SubAgents.RESEARCHER_TOOLS)
        assertTrue("web_search" in SubAgents.EXPLORE_TOOLS)
        assertTrue("web_search" in SwarmSpec.RESEARCHER_TOOLS)
        assertTrue("web_search" in SwarmSpec.WORKER_TOOLS)
    }

    @Test fun payload_contains_allowed_tools() {
        val api = com.minetallest.openmi.data.OpenmiApi { com.minetallest.openmi.data.AppSettings() }
        val with = api.buildChatPayload("m", emptyList(), "auto", SubAgents.EXPLORE_TOOLS)
        assertEquals(SubAgents.EXPLORE_TOOLS.size, with["allowed_tools"]!!.jsonArray.size)
        val withResearcher = api.buildChatPayload("m", emptyList(), "auto", SubAgents.RESEARCHER_TOOLS)
        assertEquals(SubAgents.RESEARCHER_TOOLS.size, withResearcher["allowed_tools"]!!.jsonArray.size)
        assertNull(api.buildChatPayload("m", emptyList(), "auto")["allowed_tools"])
    }

    @Test fun disallowed_tool_never_executed() = runBlocking {
        val executed = mutableListOf<String>()
        var turn = 0
        val runner = OpenmiAgentRunner(
            stream = { _, _, onEvent ->
                if (turn++ == 0) {
                    onEvent(call("1", "write_file", "path" to "a"))
                    onEvent(call("2", "grep", "pattern" to "a"))
                } else onEvent(ChatStreamEvent.TextDelta("done"))
            },
            executeTool = { c, _ -> executed += c.toolName; ToolExecutionOutput("ok") },
        )
        val r = runner.run(emptyList(), RunConfig(allowedTools = SubAgents.EXPLORE_TOOLS))
        assertEquals(listOf("grep"), executed)
        assertEquals("done", r.finalText)
        assertEquals(2, r.requests)
        assertNull(r.error)
    }

    @Test fun iteration_cap_finalizes_with_summary() = runBlocking {
        var finalizeSeen = false
        val runner = OpenmiAgentRunner(
            stream = { msgs, _, onEvent ->
                val last = msgs.lastOrNull()?.get("content")?.jsonPrimitive?.content.orEmpty()
                if (last == SubAgents.FINALIZE_PROMPT) {
                    finalizeSeen = true
                    onEvent(ChatStreamEvent.TextDelta("partial summary"))
                } else onEvent(call("1", "grep", "pattern" to "a"))
            },
            executeTool = { _, _ -> ToolExecutionOutput("ok") },
        )
        val r = runner.run(emptyList(), RunConfig(allowedTools = SubAgents.EXPLORE_TOOLS, maxIterations = 3, finalizeOnFailure = true))
        assertTrue(finalizeSeen)
        assertEquals("partial summary", r.finalText)
        assertEquals(4, r.requests)
        assertNotNull(r.error)
    }

    @Test fun iteration_cap_without_finalize() = runBlocking {
        val runner = OpenmiAgentRunner(
            stream = { _, _, onEvent -> onEvent(call("1", "grep", "pattern" to "a")) },
            executeTool = { _, _ -> ToolExecutionOutput("ok") },
        )
        val r = runner.run(emptyList(), RunConfig(allowedTools = SubAgents.EXPLORE_TOOLS, maxIterations = 3))
        assertEquals(3, r.requests)
        assertNotNull(r.error)
    }

    @Test fun parallel_tools_run_concurrently_capped_at_five() = runBlocking {
        var running = 0
        var peak = 0
        var turn = 0
        val runner = OpenmiAgentRunner(
            stream = { _, _, onEvent ->
                if (turn++ == 0) (1..8).forEach { onEvent(call("$it", "spawn_agent", "prompt" to "p")) }
                else onEvent(ChatStreamEvent.TextDelta("ok"))
            },
            executeTool = { _, _ ->
                running++; peak = maxOf(peak, running)
                kotlinx.coroutines.delay(30)
                running--
                ToolExecutionOutput("r")
            },
            parallelTools = setOf("spawn_agent"),
        )
        runner.run(emptyList())
        assertEquals(5, peak)
    }

    @Test fun cancellation_propagates() {
        val runner = OpenmiAgentRunner(
            stream = { _, _, _ -> throw kotlinx.coroutines.CancellationException("stop") },
            executeTool = { _, _ -> ToolExecutionOutput("ok") },
        )
        try {
            runBlocking { runner.run(emptyList()) }
            fail("expected cancellation")
        } catch (e: kotlinx.coroutines.CancellationException) {
        }
    }

    @Test fun continues_on_length_and_interrupted_finish_reasons() = runBlocking {
        var turn = 0
        val runner = OpenmiAgentRunner(
            stream = { _, _, onEvent ->
                when (turn++) {
                    0 -> {
                        onEvent(ChatStreamEvent.TextDelta("Part 1"))
                        onEvent(ChatStreamEvent.Done(finishReason = "interrupted"))
                    }
                    1 -> {
                        onEvent(ChatStreamEvent.TextDelta("Part 2"))
                        onEvent(ChatStreamEvent.Done(finishReason = "length"))
                    }
                    else -> {
                        onEvent(ChatStreamEvent.TextDelta("Final"))
                        onEvent(ChatStreamEvent.Done(finishReason = "stop"))
                    }
                }
            },
            executeTool = { _, _ -> ToolExecutionOutput("ok") },
        )
        val r = runner.run(emptyList())
        assertEquals(3, r.requests)
        assertEquals("Final", r.finalText)
        assertNull(r.error)
    }

    @Test fun recovers_from_empty_turn_after_tool_call() = runBlocking {
        var turn = 0
        val runner = OpenmiAgentRunner(
            stream = { _, _, onEvent ->
                when (turn++) {
                    0 -> {
                        onEvent(call("1", "run_command", "command" to "mkdir -p server"))
                        onEvent(ChatStreamEvent.Done(finishReason = "tool_calls"))
                    }
                    1 -> {
                        // Slow provider emits only thinking or empty turn after tool execution
                        onEvent(ChatStreamEvent.ThinkingDelta("thinking..."))
                        onEvent(ChatStreamEvent.Done(finishReason = "stop"))
                    }
                    else -> {
                        onEvent(ChatStreamEvent.TextDelta("Scaffolded project."))
                        onEvent(ChatStreamEvent.Done(finishReason = "stop"))
                    }
                }
            },
            executeTool = { _, _ -> ToolExecutionOutput("ok") },
        )
        val r = runner.run(emptyList())
        assertEquals(3, r.requests)
        assertEquals("Scaffolded project.", r.finalText)
        assertNull(r.error)
    }

    @Test fun fails_loudly_if_provider_stays_empty_after_tools() = runBlocking {
        var turn = 0
        val runner = OpenmiAgentRunner(
            stream = { _, _, onEvent ->
                if (turn++ == 0) {
                    onEvent(call("1", "run_command", "command" to "echo hi"))
                    onEvent(ChatStreamEvent.Done(finishReason = "tool_calls"))
                } else {
                    onEvent(ChatStreamEvent.Done(finishReason = "stop"))
                }
            },
            executeTool = { _, _ -> ToolExecutionOutput("ok") },
        )
        val r = runner.run(emptyList())
        assertEquals(4, r.requests) // 1 tool turn + 1 empty + 2 empty retries
        assertNotNull(r.error)
    }
}
