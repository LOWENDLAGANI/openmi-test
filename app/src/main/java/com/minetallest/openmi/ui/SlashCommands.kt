package com.minetallest.openmi.ui

import com.minetallest.openmi.data.SavedSkill

data class SlashSuggestion(
    val command: String,
    val description: String,
    val isSkill: Boolean = false,
)

sealed class ParsedSlashCommand {
    data class Plan(val arg: String?) : ParsedSlashCommand()
    data class Undo(val arg: String?) : ParsedSlashCommand()
    data object Diff : ParsedSlashCommand()
    data class Compact(val focus: String?) : ParsedSlashCommand()
    data object NewChat : ParsedSlashCommand()
    data object Resume : ParsedSlashCommand()
    data object Skills : ParsedSlashCommand()
    data object Model : ParsedSlashCommand()
    data object Help : ParsedSlashCommand()
    data class Rewind(val arg: String?) : ParsedSlashCommand()
    data class Export(val format: String?) : ParsedSlashCommand()
    data object Mcp : ParsedSlashCommand()
    data object Agents : ParsedSlashCommand()
    data class RunSkill(val skill: SavedSkill, val args: String?) : ParsedSlashCommand()
    data class Unknown(val rawCommand: String) : ParsedSlashCommand()
}

object SlashCommands {
    val BUILTINS: List<SlashSuggestion> = listOf(
        SlashSuggestion("/plan", "Toggle read-only planning mode (/plan [on|off])"),
        SlashSuggestion("/undo", "Undo last change, one file, or whole turn"),
        SlashSuggestion("/diff", "View changed files for recent turns"),
        SlashSuggestion("/rewind", "Rewind chat, files, or both to a prior turn"),
        SlashSuggestion("/compact", "Summarize older messages to save context"),
        SlashSuggestion("/new", "Start a fresh chat"),
        SlashSuggestion("/resume", "Open chat history to resume a conversation"),
        SlashSuggestion("/skills", "Manage and import skills"),
        SlashSuggestion("/mcp", "Manage MCP tool servers"),
        SlashSuggestion("/agents", "View built-in and custom helper agents"),
        SlashSuggestion("/model", "Switch AI model"),
        SlashSuggestion("/export", "Share chat as Markdown or text (/export [md|txt])"),
        SlashSuggestion("/help", "Show all slash commands"),
    )

    fun filterSuggestions(input: String, enabledSkills: List<SavedSkill>): List<SlashSuggestion> {
        if (!input.startsWith("/") || input.contains('\n') || input.any { it.isWhitespace() }) {
            return emptyList()
        }
        val query = input.lowercase()
        val out = mutableListOf<SlashSuggestion>()
        BUILTINS.filter { it.command.startsWith(query) }.forEach { out.add(it) }
        enabledSkills.filter { it.enabled }.forEach { skill ->
            val cmd = "/${skill.name}"
            if (cmd.startsWith(query) && out.none { it.command.equals(cmd, ignoreCase = true) }) {
                out.add(SlashSuggestion(cmd, skill.description, isSkill = true))
            }
        }
        return out
    }

    fun parse(input: String, enabledSkills: List<SavedSkill>): ParsedSlashCommand? {
        val trimmed = input.trim()
        if (!trimmed.startsWith("/")) return null
        val spaceIdx = trimmed.indexOfFirst { it.isWhitespace() }
        val cmd = (if (spaceIdx >= 0) trimmed.substring(0, spaceIdx) else trimmed).lowercase()
        val arg = if (spaceIdx >= 0) trimmed.substring(spaceIdx + 1).trim().takeIf { it.isNotEmpty() } else null

        val nameNoSlash = cmd.removePrefix("/")
        val matchedSkill = enabledSkills.firstOrNull {
            it.enabled && it.name.equals(nameNoSlash, ignoreCase = true)
        }
        if (matchedSkill != null) {
            return ParsedSlashCommand.RunSkill(matchedSkill, arg)
        }

        return when (cmd) {
            "/plan" -> ParsedSlashCommand.Plan(arg)
            "/undo" -> ParsedSlashCommand.Undo(arg)
            "/diff" -> ParsedSlashCommand.Diff
            "/compact" -> ParsedSlashCommand.Compact(arg)
            "/new", "/clear" -> ParsedSlashCommand.NewChat
            "/resume" -> ParsedSlashCommand.Resume
            "/skills" -> ParsedSlashCommand.Skills
            "/model" -> ParsedSlashCommand.Model
            "/help" -> ParsedSlashCommand.Help
            "/rewind" -> ParsedSlashCommand.Rewind(arg)
            "/export" -> ParsedSlashCommand.Export(arg)
            "/mcp" -> ParsedSlashCommand.Mcp
            "/agents" -> ParsedSlashCommand.Agents
            else -> ParsedSlashCommand.Unknown(cmd)
        }
    }

    fun helpText(enabledSkills: List<SavedSkill>): String = buildString {
        appendLine("**Available Slash Commands**")
        BUILTINS.forEach { appendLine("- `${it.command}` — ${it.description}") }
        val activeSkills = enabledSkills.filter { it.enabled }
        if (activeSkills.isNotEmpty()) {
            appendLine()
            appendLine("**Enabled Skills**")
            activeSkills.forEach { appendLine("- `/${it.name}` — ${it.description}") }
        }
    }
}
