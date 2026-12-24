package com.minetallest.openmi.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

sealed class HookExecutionOutcome {
    data class Allow(val note: String? = null) : HookExecutionOutcome()
    data class Block(val reason: String) : HookExecutionOutcome()
}

data class HookShellResult(
    val exitCode: Int,
    val output: String,
)

/**
 * Executes lifecycle hooks (PreToolUse, PostToolUse, Stop) configured in `.openmi/settings.json`.
 */
object HooksEngine {
    fun matcherMatches(matcher: String, toolName: String): Boolean {
        val trimmed = matcher.trim()
        if (trimmed.isEmpty() || trimmed == "*") return true
        return trimmed.split('|').any { part ->
            val pat = part.trim()
            pat.isNotEmpty() && SafetyPolicy.globMatch(pat, toolName)
        }
    }

    suspend fun runPreToolHooks(
        hooks: List<HookRuleConfig>,
        toolName: String,
        toolInput: JsonObject,
        workspaceDir: File,
        runner: suspend (command: String, env: Map<String, String>, stdinJson: String, cwd: File, timeoutMs: Long) -> HookShellResult,
    ): HookExecutionOutcome {
        if (hooks.isEmpty()) return HookExecutionOutcome.Allow()
        val payload = buildJsonObject {
            put("event", "PreToolUse")
            put("tool_name", toolName)
            put("arguments", toolInput)
        }.toString()

        for (rule in hooks) {
            if (rule.command.isBlank() || !matcherMatches(rule.matcher, toolName)) continue
            val env = mapOf(
                "OPENMI_HOOK_EVENT" to "PreToolUse",
                "OPENMI_TOOL_NAME" to toolName,
                "OPENMI_TOOL_INPUT" to toolInput.toString(),
            )
            val res = runCatching {
                runner(rule.command, env, payload, workspaceDir, (rule.timeoutMs ?: 30_000L).coerceIn(1_000L, 120_000L))
            }.getOrElse { err ->
                return HookExecutionOutcome.Block("PreToolUse hook `${rule.command}` failed: ${err.message}")
            }
            if (res.exitCode != 0) {
                val detail = res.output.trim()
                val msg = if (detail.isEmpty()) {
                    "PreToolUse hook `${rule.command}` blocked `$toolName` (exit ${res.exitCode})"
                } else {
                    "PreToolUse hook blocked `$toolName` (exit ${res.exitCode}): $detail"
                }
                return HookExecutionOutcome.Block(msg)
            }
        }
        return HookExecutionOutcome.Allow()
    }

    suspend fun runPostToolHooks(
        hooks: List<HookRuleConfig>,
        toolName: String,
        toolInput: JsonObject,
        toolOutput: String,
        workspaceDir: File,
        runner: suspend (command: String, env: Map<String, String>, stdinJson: String, cwd: File, timeoutMs: Long) -> HookShellResult,
    ): String? {
        if (hooks.isEmpty()) return null
        val payload = buildJsonObject {
            put("event", "PostToolUse")
            put("tool_name", toolName)
            put("arguments", toolInput)
            put("output", toolOutput.take(4096))
        }.toString()

        val notes = mutableListOf<String>()
        for (rule in hooks) {
            if (rule.command.isBlank() || !matcherMatches(rule.matcher, toolName)) continue
            val env = mapOf(
                "OPENMI_HOOK_EVENT" to "PostToolUse",
                "OPENMI_TOOL_NAME" to toolName,
                "OPENMI_TOOL_INPUT" to toolInput.toString(),
            )
            val res = runCatching {
                runner(rule.command, env, payload, workspaceDir, (rule.timeoutMs ?: 30_000L).coerceIn(1_000L, 120_000L))
            }.getOrNull()
            if (res != null && res.exitCode != 0) {
                notes.add("[PostToolUse hook `${rule.command}` exited ${res.exitCode}: ${res.output.trim()}]")
            }
        }
        return notes.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    suspend fun runStopHooks(
        hooks: List<HookRuleConfig>,
        finishReason: String,
        workspaceDir: File,
        runner: suspend (command: String, env: Map<String, String>, stdinJson: String, cwd: File, timeoutMs: Long) -> HookShellResult,
    ) {
        if (hooks.isEmpty()) return
        val payload = buildJsonObject {
            put("event", "Stop")
            put("finish_reason", finishReason)
        }.toString()
        for (rule in hooks) {
            if (rule.command.isBlank()) continue
            val env = mapOf("OPENMI_HOOK_EVENT" to "Stop")
            runCatching {
                runner(rule.command, env, payload, workspaceDir, (rule.timeoutMs ?: 30_000L).coerceIn(1_000L, 120_000L))
            }
        }
    }
}
