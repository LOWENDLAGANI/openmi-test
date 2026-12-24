package com.minetallest.openmi.agent

import com.minetallest.openmi.data.MAX_SKILL_BYTES
import java.io.File

data class CustomHelperAgent(
    val name: String,
    val description: String,
    val allowedTools: List<String>?,
    val model: String?,
    val instructions: String,
    val origin: String, // project/.openmi | project/.claude
    val sourcePath: String,
)

object CustomAgentLoader {
    private val BUILTIN_NAMES = setOf("explore", "researcher", "worker")

    fun loadProjectAgents(workspaceDir: File): List<CustomHelperAgent> {
        if (!workspaceDir.isDirectory) return emptyList()
        val byName = linkedMapOf<String, CustomHelperAgent>()

        // 1. .claude/agents/*.md
        loadFromDir(File(workspaceDir, ".claude/agents"), "project/.claude", workspaceDir)
            .forEach { byName[it.name.lowercase()] = it }

        // 2. .openmi/agents/*.md (overrides .claude)
        loadFromDir(File(workspaceDir, ".openmi/agents"), "project/.openmi", workspaceDir)
            .forEach { byName[it.name.lowercase()] = it }

        return byName.values.sortedBy { it.name }
    }

    private fun loadFromDir(dir: File, origin: String, workspaceDir: File): List<CustomHelperAgent> {
        if (!dir.isDirectory) return emptyList()
        val out = mutableListOf<CustomHelperAgent>()
        dir.listFiles()?.sortedBy { it.name }?.forEach { file ->
            if (!file.isFile || !file.extension.equals("md", ignoreCase = true)) return@forEach
            if (file.length() > MAX_SKILL_BYTES) return@forEach
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return@forEach
            val rel = runCatching { file.relativeTo(workspaceDir).path.replace('\\', '/') }
                .getOrElse { file.name }
            parseAgentMarkdown(raw, file.nameWithoutExtension, origin, rel)?.let { agent ->
                if (agent.name.lowercase() !in BUILTIN_NAMES) {
                    out.add(agent)
                }
            }
        }
        return out
    }

    fun parseAgentMarkdown(
        raw: String,
        fallbackName: String,
        origin: String,
        sourcePath: String,
    ): CustomHelperAgent? {
        val normalized = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
        var name = fallbackName.trim().lowercase()
        var description = ""
        var allowedTools: MutableList<String>? = null
        var model: String? = null
        var body = normalized

        if (normalized.startsWith("---\n")) {
            val rest = normalized.substring(4)
            val endIdx = rest.indexOf("\n---\n").takeIf { it >= 0 } ?: rest.indexOf("\n---")
            if (endIdx >= 0) {
                val fm = rest.substring(0, endIdx)
                body = rest.substring(endIdx + 4).removePrefix("\n")
                var inToolsList = false
                for (line in fm.lines()) {
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                    if (inToolsList) {
                        if (trimmed.startsWith("- ")) {
                            val t = normalizeToolName(unquote(trimmed.removePrefix("- ").trim()))
                            if (t.isNotEmpty()) {
                                if (allowedTools == null) allowedTools = mutableListOf()
                                allowedTools!!.add(t)
                            }
                            continue
                        } else {
                            inToolsList = false
                        }
                    }
                    val colon = trimmed.indexOf(':')
                    if (colon > 0) {
                        val key = trimmed.substring(0, colon).trim().lowercase()
                        val value = trimmed.substring(colon + 1).trim()
                        when (key) {
                            "name" -> {
                                val cleaned = unquote(value).lowercase()
                                if (cleaned.isNotEmpty()) name = cleaned
                            }
                            "description" -> description = unquote(value)
                            "model" -> {
                                val cleaned = unquote(value)
                                if (cleaned.isNotEmpty() && cleaned != "inherit") model = cleaned
                            }
                            "tools", "allowed_tools", "allowed-tools" -> {
                                if (value.isEmpty()) {
                                    inToolsList = true
                                } else {
                                    val inner = if (value.startsWith("[") && value.endsWith("]")) {
                                        value.substring(1, value.length - 1)
                                    } else value
                                    val parsed = inner.split(',')
                                        .map { normalizeToolName(unquote(it.trim())) }
                                        .filter { it.isNotEmpty() }
                                    if (parsed.isNotEmpty()) allowedTools = parsed.toMutableList()
                                }
                            }
                        }
                    }
                }
            }
        }

        val trimmedBody = body.trim()
        if (name.isEmpty() || trimmedBody.isEmpty()) return null
        val finalDesc = description.trim().ifEmpty { "Custom helper agent `$name`" }
        return CustomHelperAgent(
            name = name,
            description = finalDesc,
            allowedTools = allowedTools?.filterNot { it == "spawn_agent" }?.distinct(),
            model = model,
            instructions = trimmedBody,
            origin = origin,
            sourcePath = sourcePath,
        )
    }

    fun normalizeToolName(raw: String): String = when (raw.trim().lowercase()) {
        "read" -> "read_file"
        "write" -> "write_file"
        "edit", "multiedit" -> "edit_file"
        "bash" -> "run_command"
        "ls" -> "list_dir"
        "grep" -> "grep"
        "glob" -> "glob"
        "webfetch" -> "web_fetch"
        "websearch" -> "web_search"
        "todowrite" -> "todo_write"
        else -> raw.trim()
    }

    private fun unquote(s: String): String {
        val t = s.trim()
        return if ((t.startsWith("\"") && t.endsWith("\"") && t.length >= 2) ||
            (t.startsWith("'") && t.endsWith("'") && t.length >= 2)
        ) t.substring(1, t.length - 1) else t
    }
}
