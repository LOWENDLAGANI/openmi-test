package com.minetallest.openmi.agent

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

enum class SafetyMode(val wireName: String, val label: String, val description: String) {
    READ_ONLY("read-only", "Read-only", "Read and search only; blocks all edits and commands"),
    ASK("ask", "Ask", "Asks before file edits or risky commands"),
    TRUSTED("trusted", "Trusted", "Auto-approves workspace edits; still checks risky commands"),
    FULL_ACCESS("full-access", "Full Access", "Unrestricted tool execution (requires confirmation phrase)");

    companion object {
        const val FULL_ACCESS_CONFIRM_PHRASE = "I UNDERSTAND FULL ACCESS"

        fun fromWire(raw: String?, legacyAutoApprove: Boolean = false): SafetyMode =
            when (raw?.trim()?.lowercase()) {
                "read-only", "readonly", "read_only" -> READ_ONLY
                "ask" -> ASK
                "trusted" -> TRUSTED
                "full-access", "fullaccess", "full_access" -> FULL_ACCESS
                else -> if (legacyAutoApprove) TRUSTED else ASK
            }
    }
}

@Serializable
data class ProjectPermissionRules(
    val allow: List<String> = emptyList(),
    val ask: List<String> = emptyList(),
    val deny: List<String> = emptyList(),
)

@Serializable
data class HookRuleConfig(
    val matcher: String = "*",
    val command: String = "",
    @SerialName("timeout_ms") val timeoutMs: Long? = null,
)

@Serializable
data class ProjectHooksConfig(
    @SerialName("PreToolUse") val preToolUse: List<HookRuleConfig> = emptyList(),
    @SerialName("pre_tool_use") val preToolUseSnake: List<HookRuleConfig> = emptyList(),
    @SerialName("PostToolUse") val postToolUse: List<HookRuleConfig> = emptyList(),
    @SerialName("post_tool_use") val postToolUseSnake: List<HookRuleConfig> = emptyList(),
    @SerialName("Stop") val stop: List<HookRuleConfig> = emptyList(),
    @SerialName("stop") val stopSnake: List<HookRuleConfig> = emptyList(),
) {
    fun effectivePreToolUse(): List<HookRuleConfig> = preToolUse + preToolUseSnake
    fun effectivePostToolUse(): List<HookRuleConfig> = postToolUse + postToolUseSnake
    fun effectiveStop(): List<HookRuleConfig> = stop + stopSnake
}

@Serializable
data class ProjectSettingsFile(
    @SerialName("read_only") val readOnly: Boolean? = null,
    val permissions: ProjectPermissionRules = ProjectPermissionRules(),
    val hooks: ProjectHooksConfig = ProjectHooksConfig(),
)

sealed class SafetyDecision {
    data object Allow : SafetyDecision()
    data class Ask(val reason: String) : SafetyDecision()
    data class Deny(val reason: String) : SafetyDecision()
}

object SafetyPolicy {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    val READ_ONLY_TOOLS = setOf(
        "read_file",
        "list_dir",
        "grep",
        "glob",
        "web_search",
        "web_fetch",
        "ask_user",
        "todo_write",
        "read_task_output",
        "spawn_agent",
        "mcp__openmi__browser",
    )

    val MUTATING_TOOLS = setOf(
        "write_file",
        "edit_file",
        "delete_file",
        "move_file",
        "run_command",
    )

    const val PLAN_MODE_SYSTEM_PROMPT =
        "## PLAN MODE ACTIVE (read-only)\n" +
            "This overrides every section above.\n" +
            "- Allowed: read_file, list_dir, grep, glob, and spawn_agent with `explore` or `researcher`.\n" +
            "- Not allowed: editing files, run_command, the browser, spawn_worker or custom agents.\n" +
            "- Return a step-by-step plan with exact file paths, changes, risks and how to verify. Then wait for approval."

    fun loadProjectSettings(workspaceDir: File): ProjectSettingsFile {
        val file = File(workspaceDir, ".openmi/settings.json")
        if (!file.isFile) return ProjectSettingsFile()
        return runCatching {
            json.decodeFromString(ProjectSettingsFile.serializer(), file.readText(Charsets.UTF_8))
        }.getOrDefault(ProjectSettingsFile())
    }

    fun evaluate(
        mode: SafetyMode,
        planMode: Boolean,
        toolName: String,
        args: JsonObject,
        rules: ProjectPermissionRules,
        riskyCommandReason: String? = null,
    ): SafetyDecision {
        // 1. Plan mode or Read-only strictly blocks mutating tools
        if (planMode && toolName !in READ_ONLY_TOOLS) {
            return SafetyDecision.Deny("Blocked by Plan Mode (read-only). Approve the plan or disable Plan Mode to edit.")
        }
        if (mode == SafetyMode.READ_ONLY && toolName !in READ_ONLY_TOOLS) {
            return SafetyDecision.Deny("Blocked by Read-only safety mode.")
        }

        val targetArg = extractRuleTarget(toolName, args)

        // 2. Explicit deny rules ALWAYS win (even in Full Access)
        rules.deny.firstOrNull { ruleMatches(it, toolName, targetArg) }?.let { matched ->
            return SafetyDecision.Deny("Blocked by `.openmi/settings.json` deny rule: `$matched`")
        }

        // 3. Explicit ask rules
        rules.ask.firstOrNull { ruleMatches(it, toolName, targetArg) }?.let { matched ->
            return SafetyDecision.Ask("Matched `.openmi/settings.json` ask rule: `$matched`")
        }

        // 4. Explicit allow rules (unless command is flagged risky by assessCommandRisk in non-full-access)
        if (rules.allow.any { ruleMatches(it, toolName, targetArg) }) {
            if (riskyCommandReason != null && mode != SafetyMode.FULL_ACCESS) {
                return SafetyDecision.Ask("Risky command ($riskyCommandReason)")
            }
            return SafetyDecision.Allow
        }

        // 5. Mode defaults
        return when (mode) {
            SafetyMode.FULL_ACCESS -> SafetyDecision.Allow
            SafetyMode.TRUSTED -> {
                if (riskyCommandReason != null) {
                    SafetyDecision.Ask(riskyCommandReason)
                } else {
                    SafetyDecision.Allow
                }
            }
            SafetyMode.ASK -> {
                if (toolName == "run_command" && riskyCommandReason != null) {
                    SafetyDecision.Ask(riskyCommandReason)
                } else if (toolName in MUTATING_TOOLS) {
                    SafetyDecision.Ask("Ask mode requires confirmation for `$toolName`")
                } else {
                    SafetyDecision.Allow
                }
            }
            SafetyMode.READ_ONLY -> {
                if (toolName in READ_ONLY_TOOLS) SafetyDecision.Allow
                else SafetyDecision.Deny("Blocked by Read-only safety mode.")
            }
        }
    }

    fun ruleMatches(rule: String, toolName: String, targetArg: String): Boolean {
        val trimmed = rule.trim()
        if (trimmed.isEmpty()) return false
        val openIdx = trimmed.indexOf('(')
        return if (openIdx > 0 && trimmed.endsWith(")")) {
            val ruleTool = normalizeToolAlias(trimmed.substring(0, openIdx).trim())
            val pattern = trimmed.substring(openIdx + 1, trimmed.length - 1).trim()
            (ruleTool == "*" || ruleTool.equals(toolName, ignoreCase = true)) &&
                globMatch(pattern, targetArg)
        } else {
            val ruleTool = normalizeToolAlias(trimmed)
            ruleTool == "*" || ruleTool.equals(toolName, ignoreCase = true)
        }
    }

    private fun extractRuleTarget(toolName: String, args: JsonObject): String {
        fun str(k: String) = args[k]?.jsonPrimitive?.contentOrNull.orEmpty()
        return when (toolName) {
            "run_command" -> str("command")
            "move_file" -> str("from").ifBlank { str("to") }
            else -> str("path").ifBlank { str("file_path") }
        }
    }

    private fun normalizeToolAlias(raw: String): String = when (raw.lowercase()) {
        "bash" -> "run_command"
        "read" -> "read_file"
        "write" -> "write_file"
        "edit", "multiedit" -> "edit_file"
        "delete" -> "delete_file"
        "move" -> "move_file"
        else -> raw
    }

    fun globMatch(pattern: String, text: String): Boolean {
        if (pattern == "*" || pattern.isEmpty()) return true
        val regexStr = buildString {
            append('^')
            for (ch in pattern) {
                when (ch) {
                    '*' -> append(".*")
                    '?' -> append('.')
                    '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|', '\\' -> {
                        append('\\')
                        append(ch)
                    }
                    else -> append(ch)
                }
            }
            append('$')
        }
        return Regex(regexStr, RegexOption.DOT_MATCHES_ALL).matches(text)
    }
}
