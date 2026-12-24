package com.minetallest.openmi.agent

import com.minetallest.openmi.data.ChatConversation
import com.minetallest.openmi.data.ChatMessage
import java.util.UUID

data class TurnChatSnapshot(
    val turnNumber: Int,
    val checkpointId: String,
    val promptPreview: String,
    val messages: List<ChatMessage>,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class CompactConversationResult(
    val newMessages: List<ChatMessage>,
    val messagesBefore: Int,
    val messagesAfter: Int,
    val charsBefore: Int,
    val charsAfter: Int,
    val savedChars: Int,
    val estimatedTokensSaved: Int,
)

object ChatCompactionAndExport {
    fun compact(
        messages: List<ChatMessage>,
        keepRecent: Int = 4,
        focus: String? = null,
        summaryOverride: String? = null,
    ): CompactConversationResult {
        val charsBefore = messages.sumOf { it.content.length }
        if (messages.size <= keepRecent + 1) {
            return CompactConversationResult(
                newMessages = messages,
                messagesBefore = messages.size,
                messagesAfter = messages.size,
                charsBefore = charsBefore,
                charsAfter = charsBefore,
                savedChars = 0,
                estimatedTokensSaved = 0,
            )
        }
        val older = messages.dropLast(keepRecent)
        val recent = messages.takeLast(keepRecent)
        val summaryText = summaryOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: buildLocalSummary(older, focus)
        val summaryMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "assistant",
            content = "[Compacted summary of ${older.size} earlier messages]\n\n$summaryText",
        )
        val newMessages = listOf(summaryMsg) + recent
        val charsAfter = newMessages.sumOf { it.content.length }
        val savedChars = (charsBefore - charsAfter).coerceAtLeast(0)
        return CompactConversationResult(
            newMessages = newMessages,
            messagesBefore = messages.size,
            messagesAfter = newMessages.size,
            charsBefore = charsBefore,
            charsAfter = charsAfter,
            savedChars = savedChars,
            estimatedTokensSaved = savedChars / 4,
        )
    }

    private fun buildLocalSummary(older: List<ChatMessage>, focus: String?): String = buildString {
        if (!focus.isNullOrBlank()) {
            appendLine("Focus: ${focus.trim()}")
        }
        val initialUserIdx = older.indexOfFirst { it.role == "user" && it.content.isNotBlank() }
        if (initialUserIdx >= 0) {
            val initialTask = older[initialUserIdx].content.trim().take(2000)
            appendLine("Initial Task:")
            appendLine(initialTask)
            appendLine()
            appendLine("Earlier conversation:")
        }
        older.forEachIndexed { idx, msg ->
            if (idx == initialUserIdx) return@forEachIndexed
            val roleLabel = if (msg.role == "user") "User" else "Assistant"
            val snippet = msg.content.replace('\n', ' ').trim().take(240)
            if (snippet.isNotEmpty()) {
                appendLine("- **$roleLabel:** $snippet")
            }
        }
    }.trim()

    fun formatAsMarkdown(conversation: ChatConversation): String = buildString {
        appendLine("# ${conversation.title.ifBlank { "Openmi Chat" }}")
        appendLine()
        conversation.messages.forEach { msg ->
            val heading = if (msg.role == "user") "User" else "Assistant"
            appendLine("## $heading")
            appendLine()
            appendLine(msg.content.trim())
            if (msg.tools.isNotEmpty()) {
                appendLine()
                appendLine("_Tools used: ${msg.tools.joinToString(", ") { it.summary }}_")
            }
            appendLine()
        }
    }

    fun formatAsPlainText(conversation: ChatConversation): String = buildString {
        appendLine(conversation.title.ifBlank { "Openmi Chat" })
        appendLine("=".repeat(40))
        appendLine()
        conversation.messages.forEach { msg ->
            val label = if (msg.role == "user") "USER" else "ASSISTANT"
            appendLine("[$label]")
            appendLine(msg.content.trim())
            appendLine()
        }
    }
}
