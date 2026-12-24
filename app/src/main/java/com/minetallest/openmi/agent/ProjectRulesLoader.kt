package com.minetallest.openmi.agent

import java.io.File

data class LoadedProjectRules(
    val fileName: String,
    val file: File,
    val content: String,
)

/**
 * Loads project rules in priority order: OPENMI.md -> CLAUDE.md -> AGENTS.md.
 */
object ProjectRulesLoader {
    val RULE_FILENAMES = listOf("OPENMI.md", "CLAUDE.md", "AGENTS.md")
    private const val MAX_RULES_CHARS = 32_000

    fun load(workspaceDir: File): LoadedProjectRules? {
        if (!workspaceDir.isDirectory) return null
        for (name in RULE_FILENAMES) {
            val candidate = File(workspaceDir, name)
            if (candidate.isFile) {
                val text = runCatching { candidate.readText(Charsets.UTF_8).trim() }.getOrNull()
                if (!text.isNullOrEmpty()) {
                    return LoadedProjectRules(
                        fileName = name,
                        file = candidate,
                        content = text.take(MAX_RULES_CHARS),
                    )
                }
            }
        }
        return null
    }
}
