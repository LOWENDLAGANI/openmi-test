package com.minetallest.openmi.agent

import com.minetallest.openmi.data.ChatConversation
import com.minetallest.openmi.data.ChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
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
    /** Number of old `tool` outputs replaced with the pruning placeholder. */
    val prunedToolOutputs: Int = 0,
    /** Number of messages folded into the handoff checkpoint. */
    val summarizedMessages: Int = 0,
) {
    val usedSummary: Boolean get() = summarizedMessages > 0
    val changed: Boolean get() = prunedToolOutputs > 0 || summarizedMessages > 0
}

data class PruneResult(
    val messages: List<ChatMessage>,
    val prunedCount: Int,
    val savedChars: Int,
)

data class WirePruneResult(
    val messages: List<JsonObject>,
    val prunedCount: Int,
    val savedChars: Int,
)

data class WireCompactionResult(
    val messages: List<JsonObject>,
    val changed: Boolean,
    val prunedToolOutputs: Int,
    val summarizedMessages: Int,
    val usedSummary: Boolean,
    val summaryBody: String? = null,
    val estimatedTokensBefore: Int,
    val estimatedTokensAfter: Int,
)

/**
 * Token-budget driven automatic context compaction plus manual compaction and chat export.
 *
 * This deliberately uses a lightweight character heuristic (`chars / 3.5`) instead of a native
 * tokenizer dependency: real provider `usage.prompt_tokens` anchors the estimate after every API
 * turn, and only the newly appended characters are estimated.
 */
object ChatCompactionAndExport {
    const val CHARS_PER_TOKEN = 3.5
    const val FALLBACK_CONTEXT_LIMIT = 128_000
    const val MIN_BUFFER_TOKENS = 16_000
    const val BUFFER_FRACTION = 0.15
    const val RECENT_TAIL_TOKEN_BUDGET = 15_000
    const val RECENT_TAIL_CHARS = 52_500 // 15_000 * 3.5
    const val MIN_RECENT_MESSAGES = 4
    const val MAX_ACTIVE_MESSAGES = 200
    const val PRUNED_TOOL_OUTPUT = "[Old tool output pruned - re-read file if needed]"
    const val MIN_TOOL_OUTPUT_PRUNE_CHARS = 200
    const val COMPACTED_SUMMARY_PREFIX = "[Compacted summary of"

    private val FILE_PATH_REGEX = Regex(
        """[A-Za-z0-9_./\\-]+\.(?:kt|kts|java|xml|json|md|gradle|py|js|ts|tsx|jsx|txt|sh|yaml|yml|toml|properties|c|h|cpp|cc|cs|go|rs|sql|html|css)\b""",
    )

    // ==================== Token accounting ====================

    fun estimateTokens(chars: Int): Int = (chars.coerceAtLeast(0) / CHARS_PER_TOKEN).toInt()

    fun messageChars(message: ChatMessage): Int =
        message.content.length + message.tools.sumOf { it.inputPreview.length + it.output.length }

    /** Total characters for the supplied messages (pass active/uncompacted messages for context size). */
    fun totalChars(messages: List<ChatMessage>): Int = messages.sumOf { messageChars(it) }

    /** Characters in messages that are still sent to the model (excludes archived/compacted messages). */
    fun activeChars(messages: List<ChatMessage>): Int = totalChars(activeMessages(messages))

    fun activeMessages(messages: List<ChatMessage>): List<ChatMessage> = messages.filterNot { it.compacted }

    fun activeMessageCount(messages: List<ChatMessage>): Int = activeMessages(messages).size

    /**
     * Current context size = real `usage.prompt_tokens` from the last completed request plus a
     * character-based estimate for messages appended since that request. Falls back to a pure
     * character estimate when no provider usage has been recorded yet.
     */
    fun estimateContextTokens(
        messages: List<ChatMessage>,
        lastPromptTokens: Int? = null,
        lastPromptChars: Int? = null,
    ): Int {
        val active = activeMessages(messages)
        val activeChars = totalChars(active)
        if (lastPromptTokens == null) return estimateTokens(activeChars)
        val baselineChars = (lastPromptChars ?: 0).coerceAtLeast(0)
        val newChars = (activeChars - baselineChars).coerceAtLeast(0)
        return lastPromptTokens + estimateTokens(newChars)
    }

    fun estimateContextTokens(conversation: ChatConversation, contextLimit: Int? = null): Int =
        estimateContextTokens(
            messages = conversation.messages,
            lastPromptTokens = conversation.lastPromptTokens,
            lastPromptChars = conversation.lastPromptChars,
        )

    fun normalizeContextLimit(contextLimit: Int?): Int =
        if (contextLimit != null && contextLimit > 0) contextLimit else FALLBACK_CONTEXT_LIMIT

    fun bufferTokens(contextLimit: Int?): Int {
        val limit = normalizeContextLimit(contextLimit)
        return maxOf((limit * BUFFER_FRACTION).toInt(), MIN_BUFFER_TOKENS)
    }

    fun compactionThreshold(contextLimit: Int?): Int {
        val limit = normalizeContextLimit(contextLimit)
        return (limit - bufferTokens(limit)).coerceAtLeast(0)
    }

    fun shouldAutoCompact(
        messages: List<ChatMessage>,
        contextLimit: Int? = FALLBACK_CONTEXT_LIMIT,
        lastPromptTokens: Int? = null,
        lastPromptChars: Int? = null,
    ): Boolean {
        val active = activeMessages(messages)
        if (active.size > MAX_ACTIVE_MESSAGES) return true
        val estimated = estimateContextTokens(messages, lastPromptTokens, lastPromptChars)
        return estimated >= compactionThreshold(contextLimit)
    }

    fun shouldAutoCompact(conversation: ChatConversation, contextLimit: Int? = FALLBACK_CONTEXT_LIMIT): Boolean =
        shouldAutoCompact(
            messages = conversation.messages,
            contextLimit = contextLimit,
            lastPromptTokens = conversation.lastPromptTokens,
            lastPromptChars = conversation.lastPromptChars,
        )

    // ==================== Recent tail + boundary safety ====================

    /**
     * Returns the index where the protected recent tail starts. Walks backward from the newest
     * message until ~15k tokens (~52.5k chars) are accumulated, with a 4-message minimum floor.
     */
    fun findRecentTailStart(messages: List<ChatMessage>): Int {
        if (messages.isEmpty()) return 0
        var idx = messages.size
        var chars = 0
        var count = 0
        while (idx > 0) {
            chars += messageChars(messages[idx - 1])
            count++
            idx--
            if (count >= MIN_RECENT_MESSAGES && chars >= RECENT_TAIL_CHARS) break
        }
        return alignMessageCutPoint(messages, idx)
    }

    /**
     * Aligns a raw cut index to a clean message boundary: a `user` message or an `assistant`
     * message with no tool calls. Moves backward so a protected tail never begins with an orphaned
     * tool result or an assistant tool-call turn split from its preceding context.
     */
    fun alignMessageCutPoint(messages: List<ChatMessage>, rawCut: Int): Int {
        if (messages.isEmpty() || rawCut <= 0) return 0
        var idx = rawCut.coerceAtMost(messages.size - 1)
        while (idx > 0) {
            if (isCleanMessageBoundary(messages[idx])) return idx
            idx--
        }
        return 0
    }

    fun isCleanMessageBoundary(message: ChatMessage): Boolean =
        message.role == "user" || (message.role == "assistant" && message.tools.isEmpty())

    private fun fallbackMessageTailStart(messages: List<ChatMessage>): Int {
        val raw = (messages.size - MIN_RECENT_MESSAGES).coerceIn(1, messages.size - 1)
        val aligned = alignMessageCutPoint(messages, raw)
        if (aligned > 0) return aligned
        for (idx in raw until messages.size) {
            if (isCleanMessageBoundary(messages[idx])) return idx
        }
        return raw
    }

    /** Prunes bulky tool outputs in all messages before [tailStart]. */
    fun pruneOldToolOutputs(messages: List<ChatMessage>, tailStart: Int): PruneResult {
        var pruned = 0
        var saved = 0
        val out = messages.mapIndexed { idx, msg ->
            if (idx >= tailStart || msg.compacted) return@mapIndexed msg
            var anyChanged = false
            val nextTools = msg.tools.map { tool ->
                val current = tool.output
                if (current.length > MIN_TOOL_OUTPUT_PRUNE_CHARS && current != PRUNED_TOOL_OUTPUT) {
                    val delta = current.length - PRUNED_TOOL_OUTPUT.length
                    if (delta > 0) {
                        pruned++
                        saved += delta
                        anyChanged = true
                        tool.copy(output = PRUNED_TOOL_OUTPUT)
                    } else tool
                } else tool
            }
            if (anyChanged) msg.copy(tools = nextTools) else msg
        }
        return PruneResult(out, pruned, saved)
    }

    // ==================== Conversation-level compaction ====================

    private data class PreparedCompaction(
        val originalMessages: List<ChatMessage>,
        val messagesBefore: Int,
        val charsBefore: Int,
        val tokensBefore: Int,
        val threshold: Int,
        val originalActive: List<ChatMessage>,
        val prunedOlder: List<ChatMessage>,
        val recent: List<ChatMessage>,
        val prunedToolOutputs: Int,
        val tokensAfterPrune: Int,
        val needsSummary: Boolean,
        val messagesAfterPrune: List<ChatMessage>,
        val activeCountBefore: Int,
    )

    private fun prepareCompaction(
        messages: List<ChatMessage>,
        contextLimit: Int?,
        lastPromptTokens: Int?,
        lastPromptChars: Int?,
        force: Boolean,
        forceStage2: Boolean,
    ): PreparedCompaction? {
        val active = activeMessages(messages)
        val charsBefore = totalChars(active)
        val tokensBefore = estimateContextTokens(messages, lastPromptTokens, lastPromptChars)
        val threshold = compactionThreshold(contextLimit)
        val countExceeded = active.size > MAX_ACTIVE_MESSAGES
        if (!force && !forceStage2 && tokensBefore < threshold && !countExceeded) return null
        if (active.isEmpty()) return null

        var tailStart = findRecentTailStart(active)
        if (tailStart <= 0 && (forceStage2 || force) && active.size > 1) {
            // Overflow/manual fallback: keep the recent floor when possible, otherwise fold
            // everything into the checkpoint.
            tailStart = if (active.size > MIN_RECENT_MESSAGES) fallbackMessageTailStart(active) else active.size
        } else if (tailStart <= 0 && countExceeded && active.size > MIN_RECENT_MESSAGES) {
            // Message-count guard fallback for long chats of tiny messages that never hit the
            // 15k-token recent-tail budget.
            tailStart = fallbackMessageTailStart(active)
        }
        if (tailStart < 0 || tailStart > active.size) tailStart = 0
        if (tailStart <= 0) {
            return PreparedCompaction(
                originalMessages = messages,
                messagesBefore = active.size,
                charsBefore = charsBefore,
                tokensBefore = tokensBefore,
                threshold = threshold,
                originalActive = active,
                prunedOlder = emptyList(),
                recent = active,
                prunedToolOutputs = 0,
                tokensAfterPrune = tokensBefore,
                needsSummary = false,
                messagesAfterPrune = messages,
                activeCountBefore = active.size,
            )
        }

        val older = active.subList(0, tailStart).toList()
        val recent = active.subList(tailStart, active.size).toList()
        val prune = pruneOldToolOutputs(older, older.size)
        val prunedOlder = prune.messages
        val charsAfterPrune = totalChars(prunedOlder) + totalChars(recent)
        val tokensAfterPrune = (tokensBefore - estimateTokens(prune.savedChars))
            .coerceAtLeast(estimateTokens(charsAfterPrune))

        val prunedActive = prunedOlder + recent
        var activeIdx = 0
        val messagesAfterPrune = messages.map { m ->
            if (m.compacted) m else prunedActive[activeIdx++]
        }

        val needsSummary = forceStage2 || force || tokensAfterPrune >= threshold || countExceeded
        return PreparedCompaction(
            originalMessages = messages,
            messagesBefore = active.size,
            charsBefore = charsBefore,
            tokensBefore = tokensBefore,
            threshold = threshold,
            originalActive = active,
            prunedOlder = prunedOlder,
            recent = recent,
            prunedToolOutputs = prune.prunedCount,
            tokensAfterPrune = tokensAfterPrune,
            needsSummary = needsSummary,
            messagesAfterPrune = messagesAfterPrune,
            activeCountBefore = active.size,
        )
    }

    private fun noOpResult(
        messages: List<ChatMessage>,
        charsBefore: Int,
        tokensBefore: Int,
    ): CompactConversationResult = CompactConversationResult(
        newMessages = messages,
        messagesBefore = activeMessageCount(messages),
        messagesAfter = activeMessageCount(messages),
        charsBefore = charsBefore,
        charsAfter = charsBefore,
        savedChars = 0,
        estimatedTokensSaved = 0,
    )

    private fun pruneOnlyResult(prep: PreparedCompaction): CompactConversationResult {
        val charsAfter = activeChars(prep.messagesAfterPrune)
        val saved = (prep.charsBefore - charsAfter).coerceAtLeast(0)
        return CompactConversationResult(
            newMessages = prep.messagesAfterPrune,
            messagesBefore = prep.messagesBefore,
            messagesAfter = prep.activeCountBefore,
            charsBefore = prep.charsBefore,
            charsAfter = charsAfter,
            savedChars = saved,
            estimatedTokensSaved = estimateTokens(saved),
            prunedToolOutputs = prep.prunedToolOutputs,
            summarizedMessages = 0,
        )
    }

    private fun finalizeSummaryResult(
        prep: PreparedCompaction,
        summaryOverride: String?,
        focus: String?,
        autoCompacted: Boolean,
    ): CompactConversationResult {
        val older = prep.prunedOlder
        if (older.isEmpty()) return pruneOnlyResult(prep)
        val body = summaryOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: buildLocalSummary(older, focus)
        val summaryContent = if (body.startsWith(COMPACTED_SUMMARY_PREFIX)) {
            body
        } else {
            "$COMPACTED_SUMMARY_PREFIX ${older.size} earlier messages]\n\n$body"
        }
        val compactedOlder = older.map { it.copy(compacted = true) }
        val archivedPrefix = prep.originalMessages.filter { it.compacted }
        val recentChars = totalChars(prep.recent)
        val summaryMsgProto = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "assistant",
            content = summaryContent,
            compactedMessageCount = older.size,
            autoCompacted = autoCompacted,
        )
        val charsAfter = messageChars(summaryMsgProto) + recentChars
        val savedChars = (prep.charsBefore - charsAfter).coerceAtLeast(0)
        val savedTokens = (prep.tokensBefore - estimateTokens(charsAfter)).coerceAtLeast(0)
        val summaryMsg = summaryMsgProto.copy(compactedTokensSaved = savedTokens)
        val newMessages = archivedPrefix + compactedOlder + summaryMsg + prep.recent
        return CompactConversationResult(
            newMessages = newMessages,
            messagesBefore = prep.messagesBefore,
            messagesAfter = 1 + prep.recent.size,
            charsBefore = prep.charsBefore,
            charsAfter = charsAfter,
            savedChars = savedChars,
            estimatedTokensSaved = savedTokens,
            prunedToolOutputs = prep.prunedToolOutputs,
            summarizedMessages = older.size,
        )
    }

    /**
     * Synchronous Stage 1 (prune) + Stage 2 (checkpoint summary) context compaction.
     * Used by MainViewModel preflight and manual `/compact`. A production LLM summary can be
     * supplied through [summaryOverride] or by using [compactConversationForContext].
     */
    fun compactForContext(
        messages: List<ChatMessage>,
        contextLimit: Int? = FALLBACK_CONTEXT_LIMIT,
        lastPromptTokens: Int? = null,
        lastPromptChars: Int? = null,
        focus: String? = null,
        summaryOverride: String? = null,
        autoCompacted: Boolean = true,
        force: Boolean = false,
        forceStage2: Boolean = false,
    ): CompactConversationResult {
        val prep = prepareCompaction(
            messages = messages,
            contextLimit = contextLimit,
            lastPromptTokens = lastPromptTokens,
            lastPromptChars = lastPromptChars,
            force = force,
            forceStage2 = forceStage2,
        ) ?: return noOpResult(messages, activeChars(messages), estimateContextTokens(messages, lastPromptTokens, lastPromptChars))
        if (!prep.needsSummary) return pruneOnlyResult(prep)
        return finalizeSummaryResult(prep, summaryOverride, focus, autoCompacted)
    }

    /**
     * Suspend variant that only invokes [summarize] when Stage 2 is actually needed. Stage 1
     * pruning is always attempted first and a summary call is skipped when pruning drops the
     * context below the budget threshold.
     */
    suspend fun compactConversationForContext(
        messages: List<ChatMessage>,
        contextLimit: Int? = FALLBACK_CONTEXT_LIMIT,
        lastPromptTokens: Int? = null,
        lastPromptChars: Int? = null,
        focus: String? = null,
        summaryOverride: String? = null,
        autoCompacted: Boolean = true,
        force: Boolean = false,
        forceStage2: Boolean = false,
        summarize: (suspend (List<ChatMessage>) -> String?)? = null,
    ): CompactConversationResult {
        val prep = prepareCompaction(
            messages = messages,
            contextLimit = contextLimit,
            lastPromptTokens = lastPromptTokens,
            lastPromptChars = lastPromptChars,
            force = force,
            forceStage2 = forceStage2,
        ) ?: return noOpResult(messages, activeChars(messages), estimateContextTokens(messages, lastPromptTokens, lastPromptChars))
        if (!prep.needsSummary) return pruneOnlyResult(prep)
        var resolved = summaryOverride?.trim()?.takeIf { it.isNotEmpty() }
        if (resolved == null && summarize != null && prep.prunedOlder.isNotEmpty()) {
            resolved = try {
                summarize(prep.prunedOlder)?.trim()?.takeIf { it.isNotEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        return finalizeSummaryResult(prep, resolved, focus, autoCompacted)
    }

    // ==================== Wire-level compaction (inside agent loop) ====================

    fun wireMessageChars(message: JsonObject): Int {
        val contentChars = when (val content = message["content"]) {
            is JsonPrimitive -> if (content.isString) content.content.length else content.toString().length
            is JsonArray -> content.sumOf { element ->
                when (element) {
                    is JsonPrimitive -> element.content.length
                    else -> element.toString().length
                }
            }
            else -> 0
        }
        val toolCallsChars = (message["tool_calls"] as? JsonArray)?.sumOf { call ->
            val fn = (call as? JsonObject)?.get("function") as? JsonObject
            val args = (fn?.get("arguments") as? JsonPrimitive)?.contentOrNull.orEmpty()
            args.length + ((fn?.get("name") as? JsonPrimitive)?.contentOrNull.orEmpty().length)
        } ?: 0
        return contentChars + toolCallsChars
    }

    fun wireTotalChars(messages: List<JsonObject>): Int = messages.sumOf { wireMessageChars(it) }

    fun estimateWireTokens(messages: List<JsonObject>): Int = estimateTokens(wireTotalChars(messages))

    fun wireRole(message: JsonObject): String = (message["role"] as? JsonPrimitive)?.contentOrNull.orEmpty()

    fun firstNonSystemIndex(messages: List<JsonObject>): Int {
        var idx = 0
        while (idx < messages.size && wireRole(messages[idx]) == "system") idx++
        return idx
    }

    fun isCleanWireBoundary(message: JsonObject): Boolean {
        val role = wireRole(message)
        if (role == "user") return true
        if (role != "assistant") return false
        val calls = message["tool_calls"] as? JsonArray
        return calls == null || calls.isEmpty()
    }

    fun alignWireCutPoint(messages: List<JsonObject>, rawCut: Int): Int {
        if (messages.isEmpty()) return 0
        val firstNonSystem = firstNonSystemIndex(messages)
        if (firstNonSystem >= messages.size) return firstNonSystem
        val capped = rawCut.coerceIn(firstNonSystem, messages.size)
        if (capped <= firstNonSystem) return firstNonSystem
        var idx = capped.coerceAtMost(messages.size - 1)
        while (idx > firstNonSystem) {
            if (isCleanWireBoundary(messages[idx])) return idx
            idx--
        }
        return if (isCleanWireBoundary(messages[firstNonSystem]) ||
            wireRole(messages[firstNonSystem]) != "tool"
        ) {
            firstNonSystem
        } else {
            messages.size
        }
    }

    fun findWireRecentTailStart(messages: List<JsonObject>): Int {
        if (messages.isEmpty()) return 0
        val firstNonSystem = firstNonSystemIndex(messages)
        var idx = messages.size
        var chars = 0
        var count = 0
        while (idx > firstNonSystem) {
            chars += wireMessageChars(messages[idx - 1])
            count++
            idx--
            if (count >= MIN_RECENT_MESSAGES && chars >= RECENT_TAIL_CHARS) break
        }
        return alignWireCutPoint(messages, idx)
    }

    fun pruneWireToolOutputs(messages: List<JsonObject>, tailStart: Int): WirePruneResult {
        var pruned = 0
        var saved = 0
        val out = messages.mapIndexed { idx, message ->
            if (idx >= tailStart || wireRole(message) != "tool") return@mapIndexed message
            val content = (message["content"] as? JsonPrimitive)?.contentOrNull
            if (content != null && content.length > MIN_TOOL_OUTPUT_PRUNE_CHARS && content != PRUNED_TOOL_OUTPUT) {
                val delta = content.length - PRUNED_TOOL_OUTPUT.length
                if (delta > 0) {
                    pruned++
                    saved += delta
                    val next = message.toMutableMap()
                    next["content"] = JsonPrimitive(PRUNED_TOOL_OUTPUT)
                    return@mapIndexed JsonObject(next)
                }
            }
            message
        }
        return WirePruneResult(out, pruned, saved)
    }

    /**
     * Runs the two-stage preflight on an OpenAI-style wire message list.
     * Stage 1 prunes bulky tool outputs older than the protected tail. Stage 2 is only invoked
     * when pruning was not enough (or [forceSummary] is set), and replaces the summarized prefix
     * with a single structured handoff checkpoint while keeping leading system messages intact.
     */
    suspend fun compactWireMessages(
        messages: List<JsonObject>,
        contextLimit: Int? = FALLBACK_CONTEXT_LIMIT,
        lastPromptTokens: Int? = null,
        lastPromptChars: Int? = null,
        forceSummary: Boolean = false,
        focus: String? = null,
        summarize: (suspend (List<JsonObject>) -> String?)? = null,
    ): WireCompactionResult {
        val totalBefore = wireTotalChars(messages)
        val tokensBefore = if (lastPromptTokens != null) {
            lastPromptTokens + estimateTokens((totalBefore - (lastPromptChars ?: 0)).coerceAtLeast(0))
        } else {
            estimateTokens(totalBefore)
        }
        val threshold = compactionThreshold(contextLimit)
        val firstNonSystem = firstNonSystemIndex(messages)
        val activeCount = messages.count { wireRole(it) != "system" }
        val triggered = forceSummary || tokensBefore >= threshold || activeCount > MAX_ACTIVE_MESSAGES
        if (!triggered || messages.isEmpty()) {
            return WireCompactionResult(
                messages = messages,
                changed = false,
                prunedToolOutputs = 0,
                summarizedMessages = 0,
                usedSummary = false,
                estimatedTokensBefore = tokensBefore,
                estimatedTokensAfter = tokensBefore,
            )
        }

        var tailStart = findWireRecentTailStart(messages)
        if (tailStart <= firstNonSystem && forceSummary && firstNonSystem < messages.size) {
            // Overflow retry fallback: no clean boundary leaves an older prefix, so fold all
            // non-system context into the checkpoint and let the retried request proceed.
            tailStart = messages.size
        } else if (tailStart <= firstNonSystem && activeCount > MAX_ACTIVE_MESSAGES) {
            val raw = (messages.size - MIN_RECENT_MESSAGES).coerceIn(firstNonSystem + 1, messages.size - 1)
            val aligned = alignWireCutPoint(messages, raw)
            tailStart = if (aligned > firstNonSystem) aligned else raw
        }
        if (tailStart <= firstNonSystem) {
            return WireCompactionResult(
                messages = messages,
                changed = false,
                prunedToolOutputs = 0,
                summarizedMessages = 0,
                usedSummary = false,
                estimatedTokensBefore = tokensBefore,
                estimatedTokensAfter = tokensBefore,
            )
        }

        val prune = pruneWireToolOutputs(messages, tailStart)
        val totalAfterPrune = wireTotalChars(prune.messages)
        val tokensAfterPrune = (tokensBefore - estimateTokens(prune.savedChars))
            .coerceAtLeast(estimateTokens(totalAfterPrune))
        val needsSummary = forceSummary || tokensAfterPrune >= threshold || activeCount > MAX_ACTIVE_MESSAGES
        if (!needsSummary) {
            return WireCompactionResult(
                messages = prune.messages,
                changed = prune.prunedCount > 0,
                prunedToolOutputs = prune.prunedCount,
                summarizedMessages = 0,
                usedSummary = false,
                estimatedTokensBefore = tokensBefore,
                estimatedTokensAfter = tokensAfterPrune,
            )
        }

        val olderPruned = prune.messages.subList(firstNonSystem, tailStart).toList()
        val recent = prune.messages.subList(tailStart, prune.messages.size).toList()
        val leadingSystem = messages.subList(0, firstNonSystem).toList()
        if (olderPruned.isEmpty()) {
            return WireCompactionResult(
                messages = prune.messages,
                changed = prune.prunedCount > 0,
                prunedToolOutputs = prune.prunedCount,
                summarizedMessages = 0,
                usedSummary = false,
                estimatedTokensBefore = tokensBefore,
                estimatedTokensAfter = tokensAfterPrune,
            )
        }
        var resolved = try {
            summarize?.invoke(olderPruned)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (resolved == null) resolved = buildWireLocalSummary(olderPruned, focus)
        val summaryBody = resolved
        val content = if (summaryBody.startsWith(COMPACTED_SUMMARY_PREFIX)) {
            summaryBody
        } else {
            "$COMPACTED_SUMMARY_PREFIX ${olderPruned.size} earlier messages]\n\n$summaryBody"
        }
        val checkpoint = buildJsonObject {
            put("role", "system")
            put("content", content)
        }
        val newMessages = leadingSystem + checkpoint + recent
        val tokensAfter = estimateWireTokens(newMessages)
        return WireCompactionResult(
            messages = newMessages,
            changed = true,
            prunedToolOutputs = prune.prunedCount,
            summarizedMessages = olderPruned.size,
            usedSummary = true,
            summaryBody = summaryBody,
            estimatedTokensBefore = tokensBefore,
            estimatedTokensAfter = tokensAfter,
        )
    }

    /**
     * Detects provider context-window overflow failures. Phrase matching is used for SSE error
     * events, while HTTP status (if known) must be 400 or 413 for network exceptions.
     */
    fun isContextOverflowError(
        message: String?,
        errorCode: String? = null,
        statusCode: Int? = null,
    ): Boolean {
        val text = buildString {
            append(errorCode.orEmpty())
            append(' ')
            append(message.orEmpty())
        }.lowercase()
        val phraseMatch = text.contains("context_length_exceeded") ||
            text.contains("maximum context length") ||
            text.contains("too many tokens") ||
            text.contains("context length exceeded") ||
            text.contains("context window exceeded")
        if (!phraseMatch) return false
        if (statusCode != null && statusCode != 400 && statusCode != 413) return false
        return true
    }

    // ==================== Summary generation helpers ====================

    fun buildSummaryPrompt(transcript: String): String = """
        You are compacting an ongoing coding-agent conversation into a handoff checkpoint.
        Preserve concrete facts, file paths and decisions needed to continue the task.
        Return concise Markdown with exactly these sections:

        ## User Goal
        ## Files Modified/Read
        ## Key Decisions & State
        ## Next Step

        Conversation transcript:
        $transcript
    """.trimIndent()

    fun formatMessagesForSummary(messages: List<ChatMessage>, maxChars: Int = 40_000): String = buildString {
        val limit = maxChars.coerceAtLeast(1_000)
        messages.forEach { msg ->
            if (length >= limit) return@buildString
            append("[${msg.role}] ")
            append(msg.content.replace('\n', ' ').trim())
            msg.tools.forEach { tool ->
                append(" [tool ${tool.toolName}: ${tool.inputPreview.take(120)} -> ")
                append(tool.output.replace('\n', ' ').trim().take(400))
                append("]")
            }
            append('\n')
        }
    }.take(maxChars)

    fun formatWireForSummary(messages: List<JsonObject>, maxChars: Int = 40_000): String = buildString {
        messages.forEach { msg ->
            if (length >= maxChars) return@buildString
            val role = wireRole(msg)
            val content = when (val c = msg["content"]) {
                is JsonPrimitive -> c.contentOrNull.orEmpty()
                else -> c?.toString().orEmpty()
            }
            append("[$role")
            (msg["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { append(" $it") }
            append("] ")
            append(content.replace('\n', ' ').trim().take(1_200))
            append('\n')
        }
    }.take(maxChars)

    private fun extractFilePaths(older: List<ChatMessage>): List<String> {
        val found = LinkedHashSet<String>()
        fun scan(text: String) {
            if (text.isBlank()) return
            FILE_PATH_REGEX.findAll(text).forEach { m ->
                val path = m.value.trim().removePrefix("./")
                if (path.isNotBlank() && found.size < 40) found += path
            }
        }
        older.forEach { msg ->
            msg.tools.forEach { tool ->
                scan(tool.inputPreview)
                scan(tool.output.take(600))
                scan(tool.summary)
            }
        }
        return found.toList()
    }

    private fun buildLocalSummary(older: List<ChatMessage>, focus: String?): String = buildString {
        if (!focus.isNullOrBlank()) {
            appendLine("Focus: ${focus.trim()}")
            appendLine()
        }
        val priorSummaries = older.filter {
            it.compactedMessageCount > 0 || it.content.startsWith(COMPACTED_SUMMARY_PREFIX)
        }
        val initialUser = older.firstOrNull { it.role == "user" && it.content.isNotBlank() }

        appendLine("## User Goal")
        if (initialUser != null) {
            appendLine(initialUser.content.trim().take(4_000))
        } else {
            appendLine("(No explicit user goal recorded)")
        }
        // Preserve any additional user requests that materially narrowed the task.
        older.filter { it.role == "user" && it !== initialUser && it.content.isNotBlank() }
            .forEach { msg ->
                appendLine("- Follow-up: ${msg.content.replace('\n', ' ').trim().take(400)}")
            }
        appendLine()

        appendLine("## Files Modified/Read")
        val files = extractFilePaths(older)
        if (files.isEmpty()) {
            appendLine("- (none recorded)")
        } else {
            files.forEach { appendLine("- $it") }
        }
        appendLine()

        appendLine("## Key Decisions & State")
        if (priorSummaries.isNotEmpty()) {
            appendLine("Earlier compacted summary:")
            priorSummaries.forEach { summary ->
                appendLine(summary.content.trim())
                appendLine()
            }
        }
        older.forEach { msg ->
            if (msg.compactedMessageCount > 0 || msg.content.startsWith(COMPACTED_SUMMARY_PREFIX)) {
                return@forEach
            }
            val snippet = msg.content.replace('\n', ' ').trim().take(240)
            if (snippet.isNotEmpty()) {
                val roleLabel = when (msg.role) {
                    "user" -> "User"
                    "system" -> "System"
                    else -> "Assistant"
                }
                appendLine("- **$roleLabel:** $snippet")
            }
            msg.tools.forEach { tool ->
                appendLine("- **Tool ${tool.toolName}:** ${tool.inputPreview.take(160)} ${tool.output.replace('\n', ' ').trim().take(160)}".trim())
            }
        }
        appendLine()

        appendLine("## Next Step")
        val last = older.lastOrNull { it.content.isNotBlank() || it.tools.isNotEmpty() }
        val nextStep = when {
            last == null -> "Continue from the current task state."
            last.content.isNotBlank() -> last.content.replace('\n', ' ').trim().take(400)
            else -> "Continue after ${last.tools.lastOrNull()?.toolName ?: "the previous tool"} result."
        }
        appendLine(nextStep)
    }.trim()

    private fun buildWireLocalSummary(older: List<JsonObject>, focus: String?): String = buildString {
        if (!focus.isNullOrBlank()) {
            appendLine("Focus: ${focus.trim()}")
            appendLine()
        }
        fun contentOf(msg: JsonObject): String = when (val c = msg["content"]) {
            is JsonPrimitive -> c.contentOrNull.orEmpty()
            else -> c?.toString().orEmpty()
        }

        val priorSummaries = older.filter { contentOf(it).startsWith(COMPACTED_SUMMARY_PREFIX) }
        val initialUser = older.firstOrNull { wireRole(it) == "user" && contentOf(it).isNotBlank() }

        appendLine("## User Goal")
        if (initialUser != null) appendLine(contentOf(initialUser).trim().take(4_000))
        else appendLine("(No explicit user goal recorded)")
        older.filter { wireRole(it) == "user" && it !== initialUser && contentOf(it).isNotBlank() }
            .forEach { appendLine("- Follow-up: ${contentOf(it).replace('\n', ' ').trim().take(400)}") }
        appendLine()

        appendLine("## Files Modified/Read")
        val files = LinkedHashSet<String>()
        older.forEach { msg ->
            val role = wireRole(msg)
            val hay = if (role == "tool") {
                val name = (msg["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                "$name ${contentOf(msg).take(600)}"
            } else {
                contentOf(msg).take(300)
            }
            FILE_PATH_REGEX.findAll(hay).forEach { m ->
                val p = m.value.trim().removePrefix("./")
                if (p.isNotBlank() && files.size < 40) files += p
            }
        }
        if (files.isEmpty()) appendLine("- (none recorded)") else files.forEach { appendLine("- $it") }
        appendLine()

        appendLine("## Key Decisions & State")
        if (priorSummaries.isNotEmpty()) {
            appendLine("Earlier compacted summary:")
            priorSummaries.forEach { appendLine(contentOf(it).trim()); appendLine() }
        }
        older.forEach { msg ->
            if (contentOf(msg).startsWith(COMPACTED_SUMMARY_PREFIX)) return@forEach
            val role = wireRole(msg)
            val snippet = contentOf(msg).replace('\n', ' ').trim().take(240)
            when {
                role == "tool" -> {
                    val name = (msg["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    if (snippet.isNotEmpty()) appendLine("- **Tool $name:** $snippet")
                }
                snippet.isNotEmpty() -> {
                    val label = when (role) {
                        "user" -> "User"
                        "system" -> "System"
                        else -> "Assistant"
                    }
                    appendLine("- **$label:** $snippet")
                }
            }
        }
        appendLine()

        appendLine("## Next Step")
        val last = older.lastOrNull { contentOf(it).isNotBlank() }
        appendLine(
            when {
                last == null -> "Continue from the current task state."
                else -> contentOf(last).replace('\n', ' ').trim().take(400)
            },
        )
    }.trim()

    /**
     * Legacy/manual compaction: replaces the older prefix with a local summary message while
     * keeping the requested number of recent messages. Automatic budget compaction uses
     * [compactForContext] / [compactConversationForContext] so archived messages stay visible.
     */
    fun compact(
        messages: List<ChatMessage>,
        keepRecent: Int = 4,
        focus: String? = null,
        summaryOverride: String? = null,
        autoCompacted: Boolean = false,
        contextLimit: Int? = null,
        lastPromptTokens: Int? = null,
        lastPromptChars: Int? = null,
        forceStage2: Boolean = false,
    ): CompactConversationResult {
        if (contextLimit != null || lastPromptTokens != null || lastPromptChars != null || forceStage2) {
            return compactForContext(
                messages = messages,
                contextLimit = contextLimit,
                lastPromptTokens = lastPromptTokens,
                lastPromptChars = lastPromptChars,
                focus = focus,
                summaryOverride = summaryOverride,
                autoCompacted = autoCompacted,
                force = false,
                forceStage2 = forceStage2,
            )
        }
        val charsBefore = totalChars(messages)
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
            content = "$COMPACTED_SUMMARY_PREFIX ${older.size} earlier messages]\n\n$summaryText",
            compactedMessageCount = older.size,
            autoCompacted = autoCompacted,
        )
        val newMessages = listOf(summaryMsg) + recent
        val charsAfter = totalChars(newMessages)
        val savedChars = (charsBefore - charsAfter).coerceAtLeast(0)
        val savedTokens = estimateTokens(savedChars)
        return CompactConversationResult(
            newMessages = newMessages,
            messagesBefore = messages.size,
            messagesAfter = newMessages.size,
            charsBefore = charsBefore,
            charsAfter = charsAfter,
            savedChars = savedChars,
            estimatedTokensSaved = savedTokens,
            summarizedMessages = older.size,
        ).let { res ->
            res.copy(
                newMessages = listOf(res.newMessages.first().copy(compactedTokensSaved = savedTokens)) +
                    res.newMessages.drop(1),
            )
        }
    }

    // ==================== Export ====================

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
