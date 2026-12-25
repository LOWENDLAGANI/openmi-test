package com.minetallest.openmi.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
data class CustomPalette(
    val id: String,
    val name: String,
    val primary: Int,
    val secondary: Int? = null,
    val tertiary: Int? = null,
    val style: String = "balanced",
)

@Serializable
data class AppSettings(
    val theme: String = "system", // system | light | dusk | dark | oled
    val isOled: Boolean = false,
    val palette: String = "openmi",
    val materialYouEnabled: Boolean = true,
    val customPalettes: List<CustomPalette> = emptyList(),
    val appFont: String = "outfit",
    val fontScale: Float = 1.0f,
    val disableAnimations: Boolean = false,
    val hapticEnabled: Boolean = true,
    val compactMode: Boolean = false,
    val navDock: String = "pill", // pill | labels | shapes | vibrant | bar
    val terminalFontSizeSp: Int = 13,
    val terminalKeepAwake: Boolean = true,
    val selectedModel: String = "openmi-default",
    val selectedModelKey: String = "",
    val reasoningEffort: String = "auto", // auto | low | medium | high
    val activeWorkspacePath: String = "",
    val savedProjects: List<SavedProject> = emptyList(),
    val dismissedAnnouncementIds: Set<String> = emptySet(),
    val seenNotificationIds: Set<String> = emptySet(),
    val customSupabaseUrl: String = "",
    val customSupabaseKey: String = "",
    val linuxSetupCompleted: Boolean = false,
    val installedLinuxDistro: String = "",
    val autoCheckUpdates: Boolean = true,
    val autoDownloadOnWifi: Boolean = true,
    val commandTimeoutSec: Int = 30,
    val autoApproveCommands: Boolean = false,
    val safetyMode: String = "", // "" migrates from autoApproveCommands -> ask | trusted | read-only | full-access
    val planMode: Boolean = false,
    val subAgentsEnabled: Boolean = true,
    val browserEnabled: Boolean = true,
    val browserMaxActionsPerRun: Int = 40,
    val browserAlwaysAllowedDomains: List<String> = emptyList(),
    val selectedCountryCode: String = "", // "" = auto-detect from device; ISO2 = manual override
)

@Serializable
data class SavedProject(
    val id: String,
    val name: String,
    val path: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class LinkedIdentity(
    val identityId: String = "",
    val provider: String = "", // email | google | github
    val email: String = "",
    val displayName: String = "",
    val createdAt: String = "",
)

@Serializable
data class AuthSession(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("expires_at") val expiresAtEpochSec: Long = 0L,
    val userId: String = "",
    val email: String = "",
    val displayName: String = "",
    val role: String = "user",
    val isAdmin: Boolean = false,
    val identities: List<LinkedIdentity> = emptyList(),
) {
    val isSignedIn: Boolean get() = accessToken.isNotBlank() && userId.isNotBlank()
}

@Serializable
data class CreditStatus(
    val plan: String = "free",
    @SerialName("is_ultra") val isUltra: Boolean = false,
    @SerialName("is_paid") val isPaid: Boolean = false,
    @SerialName("has_paid") val hasPaid: Boolean = false,
    @SerialName("ultra_until") val ultraUntil: String? = null,
    @SerialName("paid_until") val paidUntil: String? = null,
    val balance: Long = 0,
    @SerialName("wallet_credit") val walletCredit: Long = 0,
    @SerialName("daily_tokens_used") val dailyTokensUsed: Long = 0,
    @SerialName("daily_token_limit") val dailyTokenLimit: Long = 0,
    @SerialName("free_starter_quota") val freeStarterQuota: Long = 2_000_000,
    @SerialName("starter_quota_granted") val starterQuotaGranted: Boolean = false,
    @SerialName("pass_quota_remaining") val passQuotaRemaining: Long = 0,
    @SerialName("pass_quota_total") val passQuotaTotal: Long = 0,
    @SerialName("quota_wallet") val quotaWallet: Long = 0,
    @SerialName("debt_units") val debtUnits: Long = 0,
    @SerialName("payg_mode") val paygMode: Boolean = true,
    @SerialName("coin_quota_units") val coinQuotaUnits: Long = 250_000,
    @SerialName("pass_15_quota") val pass15Quota: Long = 25_000_000,
    @SerialName("pass_30_quota") val pass30Quota: Long = 50_000_000,
    @SerialName("ultra_30_quota") val ultra30Quota: Long = 200_000_000,
    @SerialName("total_tokens_used") val totalTokensUsed: Long = 0,
    @SerialName("pass_15_coin_cost") val pass15CoinCost: Int = 15,
    @SerialName("pass_30_coin_cost") val pass30CoinCost: Int = 29,
    @SerialName("ultra_30_coin_cost") val ultra30CoinCost: Int = 89,
    @SerialName("ai_enabled") val aiEnabled: Boolean = true,
    @SerialName("payment_link") val paymentLink: String = "https://sociabuzz.com/minetallestmc/tribe",
    @SerialName("pay_url") val payUrl: String = "https://www.openmi.space/pay",
    @SerialName("topup_paused") val topupPaused: Boolean = false,
) {
    /** Total immediately spendable units (active expiring pass bundle + non-expiring starter/wallet). */
    val totalAvailableUnits: Long
        get() = (passQuotaRemaining.coerceAtLeast(0L) + quotaWallet.coerceAtLeast(0L) - debtUnits.coerceAtLeast(0L))
            .coerceAtLeast(0L)
}

@Serializable
data class ModelInfo(
    val id: String,
    val label: String,
    @SerialName("context_window") val contextWindow: Int = 128_000,
    @SerialName("token_multiplier") val tokenMultiplier: Double = 1.0,
    @SerialName("credit_cost") val creditCost: Int = 3,
    @SerialName("paid_only") val paidOnly: Boolean = false,
    @SerialName("ultra_only") val ultraOnly: Boolean = false,
    @SerialName("display_name") val displayName: String? = null,
    val description: String? = null,
    @SerialName("is_byok") val isByok: Boolean = false,
    @SerialName("provider_name") val providerName: String? = null,
    @SerialName("supports_vision") val supportsVision: Boolean? = null,
    @SerialName("requires_data_consent") val requiresDataConsent: Boolean = false,
    @SerialName("data_consent_accepted") val dataConsentAccepted: Boolean = false,
) {
    val shownName: String get() = displayName?.takeIf { it.isNotBlank() } ?: label.ifBlank { id }
    val selectionKey: String
        get() = buildString {
            append(id)
            append('|')
            append(shownName)
            append('|')
            append(if (isByok) "byok" else if (ultraOnly) "ultra" else if (paidOnly) "pro" else "free")
            append('|')
            append(tokenMultiplier)
        }
    val isVisionCapable: Boolean
        get() = isVisionModel(
            modelId = id,
            label = label,
            displayName = displayName,
            explicitSupportsVision = supportsVision,
            isByok = isByok,
        )
}

/**
 * Determines whether a model can accept inline image attachments (`image_url`).
 * Respects explicit backend `supports_vision` metadata when present, and falls back
 * to a curated family matcher for managed & BYOK models.
 */
fun isVisionModel(
    modelId: String,
    label: String = "",
    displayName: String? = null,
    explicitSupportsVision: Boolean? = null,
    isByok: Boolean = false,
): Boolean {
    if (explicitSupportsVision != null) return explicitSupportsVision
    val rawId = modelId.trim().lowercase()
    val normId = if (rawId.startsWith("byok:")) rawId.substringAfterLast(':') else rawId
    val haystack = listOf(normId, label.lowercase(), displayName.orEmpty().lowercase()).joinToString(" ")

    if (normId.isBlank() || normId == "openmi-default") return true

    // Explicit vision/multimodal tokens always win
    val explicitVisionTokens = listOf("vision", "-vl", "_vl", " vl", "multimodal", "omni", "pixtral", "llava", "internvl", "qvq")
    if (explicitVisionTokens.any { haystack.contains(it) }) return true

    // Known text-only models that reject image_url payloads
    val textOnlyTokens = listOf(
        "deepseek-r1", "deepseek-reasoner", "deepseek-chat", "deepseek-coder", "deepseek-v3", "deepseek-v2",
        "qwen2.5-coder", "qwen-2.5-coder", "qwen3-coder", "codestral", "mixtral",
        "llama-3.1", "llama-3.3", "llama-3-", "llama3-",
        "o1-mini", "o3-mini", "gpt-3.5", "command-r", "phi-3", "phi-4-mini",
        "gemma-2-", "mistral-7b", "mistral-nemo",
    )
    if (textOnlyTokens.any { haystack.contains(it) }) return false

    // Known multimodal / vision-capable families
    val visionFamilies = listOf(
        "gpt-4o", "gpt-4.1", "gpt-4.5", "gpt-5", "gpt-4-turbo", "o1", "o3", "o4-mini",
        "claude-3", "claude-4", "claude-sonnet", "claude-opus", "claude-haiku",
        "gemini-1.5", "gemini-2", "gemini-2.5", "gemini-3", "gemini-flash", "gemini-pro",
        "llama-3.2-11b", "llama-3.2-90b", "llama-4",
        "grok-2", "grok-3", "grok-4",
        "glm-4v", "glm-4.5v", "kimi-k2.5", "kimi-vl",
        "mistral-small-3.1", "mistral-medium-3", "mistral-large-3",
    )
    if (visionFamilies.any { haystack.contains(it) }) return true

    // Allow BYOK custom models by default unless they matched a known text-only family above
    return isByok
}

@Serializable
data class PlanInfo(
    val id: String,
    val name: String,
    @SerialName("price_myr") val priceMyr: Double = 0.0,
    val days: Int = 30,
    @SerialName("bundle_units") val bundleUnits: Long = 50_000_000,
    @SerialName("coin_cost") val coinCost: Int = 29,
)

@Serializable
data class PaymentIntentInfo(
    val id: String = "",
    val code: String = "",
    @SerialName("plan_id") val planId: String = "",
    @SerialName("expires_at") val expiresAt: String? = null,
)

@Serializable
data class PaymentRequestInfo(
    val id: String = "",
    @SerialName("plan_id") val planId: String = "",
    @SerialName("amount_myr") val amountMyr: Double = 0.0,
    val reference: String = "",
    val note: String = "",
    val status: String = "pending",
    @SerialName("credit_granted") val creditGranted: Long = 0,
    val source: String? = null,
    @SerialName("intent_code") val intentCode: String? = null,
    @SerialName("receipt_url") val receiptUrl: String? = null,
    @SerialName("receipt_path") val receiptPath: String? = null,
    @SerialName("decision_note") val decisionNote: String = "",
    @SerialName("created_at") val createdAt: String = "",
)

data class ReceiptFileDraft(
    val displayName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val sizeBytes: Long,
)

@Serializable
data class PaymentsOverview(
    val plans: List<PlanInfo> = emptyList(),
    @SerialName("payment_link") val paymentLink: String = "https://sociabuzz.com/minetallestmc/tribe",
    @SerialName("topup_paused") val topupPaused: Boolean = false,
    @SerialName("free_starter_quota") val freeStarterQuota: Long = 2_000_000,
    @SerialName("coin_quota_units") val coinQuotaUnits: Long = 250_000,
    val requests: List<PaymentRequestInfo> = emptyList(),
)

@Serializable
data class UserProviderInfo(
    val id: String = "",
    val name: String = "",
    val preset: String = "custom",
    @SerialName("base_url") val baseUrl: String = "",
    @SerialName("api_key_hint") val apiKeyHint: String = "",
    val models: List<String> = emptyList(),
    @SerialName("is_free_api") val isFreeApi: Boolean = false,
    @SerialName("free_api_enabled") val freeApiEnabled: Boolean = true,
    @SerialName("free_api_priority") val freeApiPriority: Int = 100,
    @SerialName("free_api_model") val freeApiModel: String? = null,
    @SerialName("free_api_context_window") val freeApiContextWindow: Int = 32768,
    @SerialName("cooldown_remaining_secs") val cooldownRemainingSecs: Int = 0,
    @SerialName("last_error") val lastError: String? = null,
)

@Serializable
data class FreeApiPreset(
    val id: String,
    val label: String,
    @SerialName("base_url") val baseUrl: String,
    @SerialName("default_model") val defaultModel: String,
    @SerialName("context_window") val contextWindow: Int = 32768,
    @SerialName("key_url") val keyUrl: String = "",
    val hint: String = "",
)

val DEFAULT_FREE_API_PRESETS = listOf(
    FreeApiPreset("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-3.8-flash", 1_000_000, "https://aistudio.google.com/apikey", "Free tier via Google AI Studio (1M ctx)"),
    FreeApiPreset("groq", "Groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-120b", 32_768, "https://console.groq.com/keys", "Ultra-fast free tier (GPT-OSS 120B)"),
    FreeApiPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openrouter/free", 128_000, "https://openrouter.ai/keys", "Free community models router"),
    FreeApiPreset("mistral", "Mistral", "https://api.mistral.ai/v1", "mistral-small-latest", 32_768, "https://console.mistral.ai/api-keys", "Free La Plateforme experiment tier"),
    FreeApiPreset("cerebras", "Cerebras", "https://api.cerebras.ai/v1", "llama-3.3-70b", 65_536, "https://cloud.cerebras.ai", "High-speed free inference tier"),
    FreeApiPreset("sambanova", "SambaNova", "https://api.sambanova.ai/v1", "gpt-oss-120b", 16_384, "https://cloud.sambanova.ai/apis", "Free developer tier (GPT-OSS 120B)"),
)

@Serializable
data class Announcement(
    val id: String,
    val title: String,
    val body: String,
    val severity: String = "info", // info | warning | critical
    @SerialName("is_active") val isActive: Boolean = true,
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class AppNotification(
    val id: String,
    @SerialName("target_user_id") val targetUserId: String? = null,
    @SerialName("target_email") val targetEmail: String = "",
    val title: String,
    val body: String = "",
    val severity: String = "info", // info | success | warning | critical
    @SerialName("action_url") val actionUrl: String = "",
    @SerialName("created_by") val createdBy: String = "",
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    val isRead: Boolean = false,
) {
    val isGlobal: Boolean get() = targetUserId.isNullOrBlank()
}

// ==================== Chat & Tool Execution Models ====================

@Serializable
data class ToolExecutionItem(
    val callId: String,
    val toolName: String,
    val summary: String,
    val inputPreview: String = "",
    val output: String = "",
    val exitCode: Int? = null,
    val isRunning: Boolean = true,
    val durationMs: Long = 0L,
    val timedOut: Boolean = false,
    val timeoutSec: Int = 0,
    val progressLog: String = "",
    val subRequests: Int = 0,
)

@Serializable
data class ChatAttachment(
    val id: String,
    val kind: String, // "image" | "file"
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long = 0L,
    val localPath: String = "",
    val textPreview: String = "",
    val truncated: Boolean = false,
) {
    val isImage: Boolean get() = kind == "image"
}

@Serializable
data class ChatSegment(
    val id: String = "",
    val kind: String, // "thinking" | "text" | "tool"
    val text: String = "",
    val toolCallId: String = "",
)

@Serializable
data class ChatMessage(
    val id: String,
    val role: String, // user | assistant | system
    val content: String = "",
    val thinking: String = "",
    val failoverNote: String = "",
    val queueNote: String = "",
    val contextNote: String = "",
    val compactedMessageCount: Int = 0,
    val compactedTokensSaved: Int = 0,
    val autoCompacted: Boolean = false,
    val tools: List<ToolExecutionItem> = emptyList(),
    val segments: List<ChatSegment> = emptyList(),
    val attachments: List<ChatAttachment> = emptyList(),
    val isStreaming: Boolean = false,
    val error: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val compacted: Boolean = false,
) {
    /** Appends a streamed thinking delta to the chronological timeline and aggregate thinking text. */
    fun withThinkingDelta(delta: String): ChatMessage {
        if (delta.isEmpty()) return this
        val nextThinking = thinking + delta
        val last = segments.lastOrNull()
        val nextSegments = if (last != null && last.kind == SEGMENT_THINKING) {
            segments.dropLast(1) + last.copy(text = last.text + delta)
        } else {
            segments + ChatSegment(
                id = "t_${segments.size}",
                kind = SEGMENT_THINKING,
                text = delta,
            )
        }
        return copy(thinking = nextThinking, segments = nextSegments, queueNote = "")
    }

    /** Appends a streamed text delta to the chronological timeline and aggregate content text. */
    fun withTextDelta(delta: String): ChatMessage {
        if (delta.isEmpty()) return this
        val nextContent = content + delta
        val last = segments.lastOrNull()
        val nextSegments = if (last != null && last.kind == SEGMENT_TEXT) {
            segments.dropLast(1) + last.copy(text = last.text + delta)
        } else {
            segments + ChatSegment(
                id = "x_${segments.size}",
                kind = SEGMENT_TEXT,
                text = delta,
            )
        }
        return copy(content = nextContent, segments = nextSegments, queueNote = "")
    }

    /** Records a newly started tool call in both `tools` and the chronological `segments` timeline. */
    fun withToolStarted(item: ToolExecutionItem): ChatMessage {
        val nextTools = tools + item
        val alreadyInSegments = segments.any { it.kind == SEGMENT_TOOL && it.toolCallId == item.callId }
        val nextSegments = if (alreadyInSegments) {
            segments
        } else {
            segments + ChatSegment(
                id = "tool_${item.callId}",
                kind = SEGMENT_TOOL,
                toolCallId = item.callId,
            )
        }
        return copy(tools = nextTools, segments = nextSegments)
    }

    /** Adds paragraph spacing to aggregate `content` between consecutive turns while keeping segments clean. */
    fun withTurnBoundary(): ChatMessage {
        val nextContent = if (content.isNotBlank() && !content.endsWith("\n\n")) content + "\n\n" else content
        return if (nextContent != content) copy(content = nextContent) else this
    }

    companion object {
        const val SEGMENT_THINKING = "thinking"
        const val SEGMENT_TEXT = "text"
        const val SEGMENT_TOOL = "tool"
    }
}

@Serializable
data class ChatConversation(
    val id: String,
    val title: String = "New Chat",
    val modelId: String = "openmi-default",
    val workspacePath: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val lastPromptTokens: Int? = null,
    val lastCompletionTokens: Int? = null,
    val lastPromptChars: Int? = null,
)

@Serializable
data class TodoItem(
    val id: String,
    val content: String,
    val status: String = "pending", // pending | in_progress | completed
)

sealed interface ChatStreamEvent {
    data class ThinkingDelta(val text: String) : ChatStreamEvent
    data class TextDelta(val text: String) : ChatStreamEvent
    data class Failover(
        val fromProvider: String,
        val toProvider: String,
        val toModel: String,
        val message: String,
    ) : ChatStreamEvent
    data class QueueStatus(
        val status: String,
        val position: Int,
        val estimatedWaitSec: Int,
        val tier: String,
        val pool: String,
        val ticketId: String = "",
    ) : ChatStreamEvent
    data class QueueHandoff(
        val ticketId: String,
        val position: Int,
        val estimatedWaitSec: Int,
        val tier: String,
        val pool: String,
        val retryAfter: Long = 2L,
    ) : ChatStreamEvent
    data class ToolCall(val callId: String, val toolName: String, val arguments: JsonObject) : ChatStreamEvent
    data class Done(
        val finishReason: String?,
        val chargedUnits: Long? = null,
        val passQuotaRemaining: Long? = null,
        val quotaWallet: Long? = null,
        val debtUnits: Long? = null,
        val promptTokens: Int? = null,
        val completionTokens: Int? = null,
        /** Active conversation chars present when the request that produced this usage was sent. */
        val requestPromptChars: Int? = null,
    ) : ChatStreamEvent
    data class Error(val code: String, val message: String) : ChatStreamEvent
}

// ==================== Admin Panel Models ====================

@Serializable
data class AdminFinancialKpis(
    @SerialName("window_days") val windowDays: Int = 30,
    @SerialName("gross_revenue_myr") val grossRevenueMyr: Double = 0.0,
    @SerialName("total_units_30d") val totalUnits30d: Long = 0,
    @SerialName("est_cogs_usd") val estCogsUsd: Double = 0.0,
    @SerialName("est_cogs_myr") val estCogsMyr: Double = 0.0,
    @SerialName("est_gross_margin_pct") val estGrossMarginPct: Double = 100.0,
    @SerialName("cogs_usd_per_million_units") val cogsUsdPerMillionUnits: Double = 0.5,
    @SerialName("myr_per_usd") val myrPerUsd: Double = 4.45,
)

@Serializable
data class AdminDashboardStats(
    @SerialName("total_users") val totalUsers: Int = 0,
    @SerialName("banned_users") val bannedUsers: Int = 0,
    @SerialName("active_paid_users") val activePaidUsers: Int = 0,
    @SerialName("active_ultra_users") val activeUltraUsers: Int = 0,
    @SerialName("total_tokens_used") val totalTokensUsed: Long = 0,
    @SerialName("total_revenue_myr") val totalRevenueMyr: Double = 0.0,
    @SerialName("pending_payments") val pendingPayments: Int = 0,
    @SerialName("ai_enabled") val aiEnabled: Boolean = true,
    @SerialName("maintenance_mode") val maintenanceMode: Boolean = false,
    @SerialName("topup_paused") val topupPaused: Boolean = false,
    @SerialName("financial_kpis") val financialKpis: AdminFinancialKpis? = null,
    @SerialName("recent_payments") val recentPayments: List<AdminPaymentRow> = emptyList(),
)

@Serializable
data class AdminPaymentRow(
    val id: String = "",
    @SerialName("user_id") val userId: String = "",
    @SerialName("user_email") val userEmail: String = "",
    @SerialName("plan_id") val planId: String = "",
    @SerialName("amount_myr") val amountMyr: Double = 0.0,
    val reference: String = "",
    val note: String = "",
    val status: String = "pending",
    val source: String = "",
    @SerialName("intent_code") val intentCode: String = "",
    @SerialName("receipt_url") val receiptUrl: String? = null,
    @SerialName("receipt_path") val receiptPath: String? = null,
    @SerialName("credit_granted") val creditGranted: Long = 0,
    @SerialName("decision_note") val decisionNote: String = "",
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class AdminUserRow(
    val id: String,
    val email: String = "",
    val plan: String = "free",
    @SerialName("is_banned") val isBanned: Boolean = false,
    @SerialName("is_admin") val isAdmin: Boolean = false,
    @SerialName("quota_wallet") val quotaWallet: Long = 0,
    @SerialName("pass_quota_remaining") val passQuotaRemaining: Long = 0,
    @SerialName("pass_quota_total") val passQuotaTotal: Long = 0,
    @SerialName("wallet_credit") val walletCredit: Long = 0,
    @SerialName("total_tokens_used") val totalTokensUsed: Long = 0,
    @SerialName("daily_tokens_used") val dailyTokensUsed: Long = 0,
    @SerialName("debt_units") val debtUnits: Long = 0,
    @SerialName("paid_until") val paidUntil: String? = null,
    @SerialName("ultra_until") val ultraUntil: String? = null,
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class AdminLedgerEntry(
    val id: String = "",
    val kind: String = "",
    @SerialName("coin_delta") val coinDelta: Long = 0,
    @SerialName("unit_delta") val unitDelta: Long = 0,
    val reference: String = "",
    val note: String = "",
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class AdminAuditLog(
    val id: String = "",
    @SerialName("actor_email") val actorEmail: String = "",
    val action: String = "",
    val target: String = "",
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class AdminModelEntry(
    val id: String,
    val label: String = "",
    @SerialName("display_name") val displayName: String = "",
    val description: String = "",
    @SerialName("base_url") val baseUrl: String = "",
    @SerialName("api_key") val apiKey: String = "",
    @SerialName("api_key_hint") val apiKeyHint: String = "",
    @SerialName("context_window") val contextWindow: Int = 128_000,
    @SerialName("token_multiplier") val tokenMultiplier: Double = 1.0,
    @SerialName("credit_cost") val creditCost: Int = 3,
    @SerialName("paid_only") val paidOnly: Boolean = false,
    @SerialName("ultra_only") val ultraOnly: Boolean = false,
    @SerialName("supports_vision") val supportsVision: Boolean? = null,
) {
    val isVisionCapable: Boolean
        get() = isVisionModel(
            modelId = id,
            label = label,
            displayName = displayName,
            explicitSupportsVision = supportsVision,
            isByok = false,
        )
}

@Serializable
data class AdminAppSettings(
    @SerialName("ai_enabled") val aiEnabled: Boolean = true,
    @SerialName("maintenance_mode") val maintenanceMode: Boolean = false,
    @SerialName("maintenance_message") val maintenanceMessage: String = "",
    @SerialName("min_app_version") val minAppVersion: String = "",
    @SerialName("force_update") val forceUpdate: Boolean = false,
    @SerialName("signups_enabled") val signupsEnabled: Boolean = true,
    @SerialName("byok_enabled") val byokEnabled: Boolean = true,
    @SerialName("linux_terminal_enabled") val linuxTerminalEnabled: Boolean = true,
    @SerialName("admin_emails") val adminEmails: List<String> = emptyList(),
    @SerialName("llm_base_url") val llmBaseUrl: String = "https://openrouter.ai/api/v1",
    @SerialName("llm_api_key_hint") val llmApiKeyHint: String = "",
    @SerialName("llm_default_model") val llmDefaultModel: String = "openai/gpt-4o-mini",
    @SerialName("system_prompt") val systemPrompt: String = "",
    @SerialName("free_starter_quota") val freeStarterQuota: Long = 2_000_000,
    @SerialName("pass_15_quota") val pass15Quota: Long = 25_000_000,
    @SerialName("pass_30_quota") val pass30Quota: Long = 50_000_000,
    @SerialName("ultra_30_quota") val ultra30Quota: Long = 200_000_000,
    @SerialName("pass_15_coin_cost") val pass15CoinCost: Int = 15,
    @SerialName("pass_30_coin_cost") val pass30CoinCost: Int = 29,
    @SerialName("ultra_30_coin_cost") val ultra30CoinCost: Int = 89,
    @SerialName("coin_quota_units") val coinQuotaUnits: Long = 250_000,
    @SerialName("free_max_steps") val freeMaxSteps: Int = 40,
    @SerialName("paid_max_steps") val paidMaxSteps: Int = 70,
    @SerialName("payment_link") val paymentLink: String = "https://sociabuzz.com/minetallestmc/tribe",
    @SerialName("pay_url") val payUrl: String = "https://www.openmi.space/pay",
    @SerialName("topup_paused") val topupPaused: Boolean = false,
    val models: List<AdminModelEntry> = emptyList(),
)

/** Helper to format large token counts cleanly (e.g. 1,000,000 -> "1.00M", 250,000 -> "250.0K"). */
fun formatTokens(units: Long): String {
    val abs = kotlin.math.abs(units)
    val sign = if (units < 0) "-" else ""
    return when {
        abs >= 1_000_000L -> {
            val m = abs / 1_000_000.0
            if (m >= 10.0) {
                "$sign${String.format(java.util.Locale.US, "%.1f", m)}M"
            } else {
                "$sign${String.format(java.util.Locale.US, "%.2f", m)}M"
            }
        }
        abs >= 1_000L -> "$sign${String.format(java.util.Locale.US, "%.1f", abs / 1_000.0)}K"
        else -> "$sign$abs"
    }
}

/**
 * Higher-precision formatter for live user token balances so per-turn deductions
 * of ~1k+ tokens visibly tick down immediately (e.g. 1.000M -> 0.996M).
 */
fun formatTokenBalance(units: Long): String {
    val abs = kotlin.math.abs(units)
    val sign = if (units < 0) "-" else ""
    return when {
        abs >= 1_000_000L -> "$sign${String.format(java.util.Locale.US, "%.3f", abs / 1_000_000.0)}M"
        abs >= 1_000L -> "$sign${String.format(java.util.Locale.US, "%.1f", abs / 1_000.0)}K"
        else -> "$sign$abs"
    }
}

/** Exact comma-separated token count (e.g. "942,048"). */
fun formatExactTokens(units: Long): String = String.format(java.util.Locale.US, "%,d", units)

/** Provider presets for easy configuration in Admin Panel and user BYOK settings. */
val AI_PROVIDER_PRESETS: List<Pair<String, String>> = listOf(
    "OpenRouter" to "https://openrouter.ai/api/v1",
    "OpenAI" to "https://api.openai.com/api/v1",
    "Google Gemini (OpenAI compat)" to "https://generativelanguage.googleapis.com/v1beta/openai",
    "Anthropic (OpenAI compat)" to "https://api.anthropic.com/v1",
    "DeepSeek" to "https://api.deepseek.com/v1",
    "Groq" to "https://api.groq.com/openai/v1",
    "Together AI" to "https://api.together.xyz/v1",
    "Custom OpenAI-Compatible" to "",
)

data class ReasoningEffortOption(
    val id: String,
    val label: String,
    val shortLabel: String,
    val description: String,
)

val REASONING_EFFORT_OPTIONS: List<ReasoningEffortOption> = listOf(
    ReasoningEffortOption("auto", "Auto", "Auto", "Use the model's default reasoning depth"),
    ReasoningEffortOption("low", "Low", "Low", "Fast responses with light thinking"),
    ReasoningEffortOption("medium", "Medium", "Med", "Balanced speed and reasoning depth"),
    ReasoningEffortOption("high", "High", "High", "Deep step-by-step reasoning for hard tasks"),
)

fun normalizeReasoningEffort(raw: String?): String = when (raw?.trim()?.lowercase()) {
    "low" -> "low"
    "medium", "med" -> "medium"
    "high" -> "high"
    else -> "auto"
}

fun reasoningEffortOption(raw: String?): ReasoningEffortOption {
    val norm = normalizeReasoningEffort(raw)
    return REASONING_EFFORT_OPTIONS.firstOrNull { it.id == norm } ?: REASONING_EFFORT_OPTIONS.first()
}

/** Human-readable file size formatter (e.g. "512 B", "14.2 KB", "1.8 MB"). */
fun formatFileSize(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L)
    return when {
        b >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
        b >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", b / 1024.0)
        else -> "$b B"
    }
}

