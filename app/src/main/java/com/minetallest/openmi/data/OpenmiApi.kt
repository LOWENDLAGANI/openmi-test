package com.minetallest.openmi.data

import android.net.Uri
import com.minetallest.openmi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

class ApiException(val statusCode: Int, val errorCode: String, override val message: String) : Exception(message)

/**
 * HTTP & SSE client wired directly to the live Openmi-cli Supabase backend
 * (`https://umjlmqeghfrfpduhkits.supabase.co` by default, configurable in Settings).
 */
class OpenmiApi(private val settingsProvider: () -> AppSettings) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    val baseUrl: String
        get() = settingsProvider().customSupabaseUrl.trim().removeSuffix("/")
            .ifBlank { BuildConfig.SUPABASE_URL.trim().removeSuffix("/") }

    val apiKey: String
        get() = settingsProvider().customSupabaseKey.trim()
            .ifBlank { BuildConfig.SUPABASE_KEY.trim() }

    suspend fun reportError(message: String, context: String): Boolean = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("event", "error_report")
            put("path", "")
            put("props", buildJsonObject {
                put("platform", "android")
                put("message", message.take(500))
                put("context", context.take(96))
                put("app_version", BuildConfig.VERSION_NAME.take(40))
            })
        }.toString()
        val endpoint = "${BuildConfig.SUPABASE_URL.trim().removeSuffix("/")}/functions/v1/track"
        val req = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(jsonMedia))
            .build()
        val response = executeJson(
            req,
            http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build(),
        ).jsonObject
        response["notified"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
    }

    // ==================== Supabase Auth ====================

    suspend fun signInWithPassword(email: String, password: String): AuthSession = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("email", email.trim())
            put("password", password)
        }.toString()
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/token?grant_type=password")
            .header("apikey", apiKey)
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(jsonMedia))
            .build()
        val obj = executeJson(req).jsonObject
        parseAuthSession(obj)
    }

    suspend fun signUpWithPassword(email: String, password: String): Result<AuthSession?> = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject {
                put("email", email.trim())
                put("password", password)
                put("data", buildJsonObject {
                    put("signup_platform", "android")
                })
            }.toString()
            val req = Request.Builder()
                .url("$baseUrl/auth/v1/signup")
                .header("apikey", apiKey)
                .header("Content-Type", "application/json")
                .post(body.toRequestBody(jsonMedia))
                .build()
            val obj = executeJson(req).jsonObject
            // If email confirmation is required, access_token is absent until confirmed
            if (obj["access_token"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()) null
            else parseAuthSession(obj)
        }
    }

    suspend fun refreshSession(refreshToken: String): AuthSession = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("refresh_token", refreshToken)
        }.toString()
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/token?grant_type=refresh_token")
            .header("apikey", apiKey)
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(jsonMedia))
            .build()
        val obj = executeJson(req).jsonObject
        parseAuthSession(obj)
    }

    suspend fun fetchCurrentUser(accessToken: String): AuthSession = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/user")
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        val userObj = executeJson(req).jsonObject
        parseUserObject(userObj, accessToken = accessToken)
    }

    suspend fun logout(accessToken: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (accessToken.isBlank()) return@runCatching
            val req = Request.Builder()
                .url("$baseUrl/auth/v1/logout?scope=local")
                .header("apikey", apiKey)
                .header("Authorization", "Bearer $accessToken")
                .post("{}".toRequestBody(jsonMedia))
                .build()
            http.newCall(req).execute().use { /* best-effort server-side token revocation */ }
        }
    }

    data class OAuthStartResult(
        val authorizeUrl: String,
        val pendingPkce: PendingOAuthPkce,
    )

    fun buildOAuthAuthorizeUrl(
        provider: String,
        redirectTo: String = "openmi://auth-callback",
    ): OAuthStartResult {
        val pkce = generatePkce()
        // Keep redirect_to clean (no custom query params) so it matches Supabase's exact
        // Redirect URLs allowlist (`openmi://auth-callback`), and pass `state` as a top-level
        // authorize query parameter alongside PKCE S256.
        val url = "$baseUrl/auth/v1/authorize".toHttpUrl()
            .newBuilder()
            .addQueryParameter("provider", provider)
            .addQueryParameter("redirect_to", redirectTo)
            .addQueryParameter("code_challenge", computePkceChallenge(pkce.codeVerifier))
            .addQueryParameter("code_challenge_method", "s256")
            .addQueryParameter("state", pkce.state)
            .build()
            .toString()
        return OAuthStartResult(authorizeUrl = url, pendingPkce = pkce)
    }

    /**
     * Initiates Supabase manual OAuth identity linking for an already signed-in user
     * using PKCE (S256).
     */
    suspend fun startLinkOAuthIdentity(
        accessToken: String,
        provider: String,
        redirectTo: String = "openmi://auth-callback",
    ): OAuthStartResult = withContext(Dispatchers.IO) {
        val pkce = generatePkce()
        val url = "$baseUrl/auth/v1/user/identities/authorize".toHttpUrl()
            .newBuilder()
            .addQueryParameter("provider", provider)
            .addQueryParameter("redirect_to", redirectTo)
            .addQueryParameter("code_challenge", computePkceChallenge(pkce.codeVerifier))
            .addQueryParameter("code_challenge_method", "s256")
            .addQueryParameter("state", pkce.state)
            .addQueryParameter("skip_http_redirect", "true")
            .build()
            .toString()
        val req = authedRequest(url, accessToken).get().build()
        val obj = executeJson(req).jsonObject
        val authUrl = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (authUrl.isBlank()) {
            throw ApiException(500, "link_url_missing", "Supabase did not return an authorization URL.")
        }
        OAuthStartResult(authorizeUrl = authUrl, pendingPkce = pkce)
    }

    /** Unlinks a secondary OAuth or email identity from the signed-in Supabase user. */
    suspend fun unlinkIdentity(accessToken: String, identityId: String) = withContext(Dispatchers.IO) {
        val req = authedRequest(
            "$baseUrl/auth/v1/user/identities/${Uri.encode(identityId)}",
            accessToken,
        ).delete().build()
        executeJson(req)
    }

    /**
     * Binds or updates email and/or password on the currently signed-in Supabase user
     * (`PUT /auth/v1/user`). Returns the updated user session metadata.
     */
    suspend fun updateUserCredentials(
        accessToken: String,
        email: String? = null,
        password: String? = null,
    ): AuthSession = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            if (!email.isNullOrBlank()) put("email", email.trim())
            if (!password.isNullOrBlank()) put("password", password)
        }.toString()
        val req = authedRequest("$baseUrl/auth/v1/user", accessToken)
            .header("Content-Type", "application/json")
            .put(body.toRequestBody(jsonMedia))
            .build()
        val userObj = executeJson(req).jsonObject
        parseUserObject(userObj, accessToken = accessToken)
    }

    suspend fun exchangeOAuthCodeForSession(authCode: String, codeVerifier: String): AuthSession = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("auth_code", authCode)
            put("code_verifier", codeVerifier)
        }.toString()
        val req = Request.Builder()
            .url("$baseUrl/auth/v1/token?grant_type=pkce")
            .header("apikey", apiKey)
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(jsonMedia))
            .build()
        val obj = executeJson(req).jsonObject
        val session = parseAuthSession(obj)
        stampAndroidSignupPlatformIfNew(obj["user"]?.jsonObject, session.accessToken)
        session
    }

    private fun stampAndroidSignupPlatformIfNew(userObj: JsonObject?, accessToken: String) {
        if (userObj == null || accessToken.isBlank()) return
        val existing = userObj["user_metadata"]?.jsonObject
            ?.get("signup_platform")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (existing.isNotBlank()) return
        val createdAtRaw = userObj["created_at"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val createdMs = parseIsoUtcMillis(createdAtRaw) ?: return
        val ageMs = System.currentTimeMillis() - createdMs
        if (ageMs < -60_000L || ageMs > NEW_USER_SIGNUP_WINDOW_MS) return
        runCatching {
            val body = buildJsonObject {
                put("data", buildJsonObject {
                    put("signup_platform", "android")
                })
            }.toString()
            val req = authedRequest("$baseUrl/auth/v1/user", accessToken)
                .header("Content-Type", "application/json")
                .put(body.toRequestBody(jsonMedia))
                .build()
            http.newCall(req).execute().use { /* best-effort signup platform tracking */ }
        }
    }

    private fun parseIsoUtcMillis(iso: String): Long? {
        if (iso.length < 19) return null
        val core = iso.substring(0, 19)
        return runCatching {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
            fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
            fmt.parse(core)?.time
        }.getOrNull()
    }

    suspend fun handleOAuthCallback(uri: Uri, pendingPkce: PendingOAuthPkce?): AuthSession? {
        // Parse query and fragment parameters; errors may appear in either.
        val fragment = uri.fragment.orEmpty()
        val query = uri.encodedQuery.orEmpty()
        val queryParams = parseQueryPairs(query)
        val fragmentParams = parseQueryPairs(fragment)
        val code = validateOAuthCallbackParams(queryParams, fragmentParams, pendingPkce) ?: return null
        return exchangeOAuthCodeForSession(code, pendingPkce!!.codeVerifier)
    }

    internal fun validateOAuthCallbackParams(
        queryParams: Map<String, String>,
        fragmentParams: Map<String, String>,
        pendingPkce: PendingOAuthPkce?,
    ): String? {
        val params = queryParams + fragmentParams

        val oauthError = params["error_description"] ?: params["error"]
        if (!oauthError.isNullOrBlank()) {
            throw ApiException(400, params["error"] ?: "oauth_error", oauthError.replace('+', ' '))
        }

        // Verify pending PKCE session (15-minute TTL).
        if (pendingPkce == null || pendingPkce.codeVerifier.isBlank()) {
            throw ApiException(400, "oauth_state_missing", "No active OAuth sign-in session. Please try again.")
        }
        val ageMs = System.currentTimeMillis() - pendingPkce.createdAtMs
        if (ageMs < 0L || ageMs > PKCE_TTL_MS) {
            throw ApiException(400, "oauth_state_expired", "OAuth sign-in expired. Please try again.")
        }
        // Supabase GoTrue uses its own internal OAuth state with upstream IdPs and redirects
        // back with `?code=<uuid>` (omitting any client-supplied `state`), relying on PKCE S256
        // (`code_verifier` bound to `code_challenge`) to prevent login CSRF. If `state` IS echoed
        // back in query or fragment, verify it matches `pendingPkce.state` in constant time.
        val returnedState = queryParams["state"]?.takeIf { it.isNotBlank() }
            ?: fragmentParams["state"].orEmpty()
        if (pendingPkce.state.isNotBlank() &&
            returnedState.isNotBlank() &&
            !constantTimeEquals(returnedState, pendingPkce.state)
        ) {
            throw ApiException(400, "oauth_state_mismatch", "OAuth state verification failed. Please try signing in again.")
        }

        // Reject implicit fragment tokens — only PKCE authorization code exchange is accepted.
        val code = queryParams["code"]?.trim().orEmpty()
        if (code.isNotBlank()) {
            return code
        }
        if (!fragmentParams["access_token"].isNullOrBlank()) {
            throw ApiException(400, "implicit_grant_rejected", "Implicit OAuth tokens are not accepted; PKCE code flow is required.")
        }
        return null
    }

    // ==================== Openmi-cli Edge Functions ====================

    suspend fun fetchCredits(accessToken: String): CreditStatus = withContext(Dispatchers.IO) {
        val req = authedRequest("$baseUrl/functions/v1/credits", accessToken).get().build()
        json.decodeFromJsonElement(CreditStatus.serializer(), executeJson(req))
    }

    suspend fun convertCoinsToPass(accessToken: String, planId: String): JsonObject = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("plan_id", planId) }.toString()
        val req = authedRequest("$baseUrl/functions/v1/credits", accessToken)
            .post(body.toRequestBody(jsonMedia))
            .build()
        executeJson(req).jsonObject
    }

    suspend fun convertCoinsToQuota(accessToken: String, coins: Int): JsonObject = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("action", "convert_quota")
            put("coins", coins)
        }.toString()
        val req = authedRequest("$baseUrl/functions/v1/credits", accessToken)
            .post(body.toRequestBody(jsonMedia))
            .build()
        executeJson(req).jsonObject
    }

    suspend fun fetchModels(accessToken: String): List<ModelInfo> = withContext(Dispatchers.IO) {
        val req = authedRequest("$baseUrl/functions/v1/models", accessToken).get().build()
        val elem = executeJson(req)
        val arr = when {
            elem is JsonArray -> elem
            elem is JsonObject && elem["models"] is JsonArray -> elem["models"]!!.jsonArray
            else -> JsonArray(emptyList())
        }
        arr.mapNotNull { runCatching { json.decodeFromJsonElement(ModelInfo.serializer(), it) }.getOrNull() }
    }

    suspend fun acceptModelDataConsent(accessToken: String, modelId: String) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("action", "accept_data_consent")
            put("model_id", modelId)
        }.toString()
        val req = authedRequest("$baseUrl/functions/v1/models", accessToken)
            .post(body.toRequestBody(jsonMedia))
            .build()
        executeJson(req)
    }

    suspend fun fetchPayments(accessToken: String): PaymentsOverview = withContext(Dispatchers.IO) {
        val req = authedRequest("$baseUrl/functions/v1/payments", accessToken).get().build()
        json.decodeFromJsonElement(PaymentsOverview.serializer(), executeJson(req))
    }

    suspend fun createPaymentIntent(accessToken: String, planId: String): PaymentIntentInfo = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("action", "create_intent")
            put("plan_id", planId)
        }.toString()
        val req = authedRequest("$baseUrl/functions/v1/payments", accessToken)
            .post(body.toRequestBody(jsonMedia))
            .build()
        val obj = executeJson(req).jsonObject
        val intentElem = obj["intent"] ?: obj
        json.decodeFromJsonElement(PaymentIntentInfo.serializer(), intentElem)
    }

    suspend fun uploadPaymentReceipt(
        accessToken: String,
        planId: String,
        amountMyr: Double,
        reference: String,
        note: String,
        fileName: String,
        mimeType: String,
        fileBytes: ByteArray,
        turnstileToken: String = "",
    ): JsonObject = withContext(Dispatchers.IO) {
        val mediaType = runCatching { mimeType.toMediaType() }.getOrElse { "application/octet-stream".toMediaType() }
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("plan_id", planId)
            .addFormDataPart("amount_myr", String.format(java.util.Locale.US, "%.2f", amountMyr))
            .addFormDataPart("reference", reference.trim())
            .addFormDataPart("note", note.trim().take(500))
            .addFormDataPart("turnstile_token", turnstileToken.trim())
            .addFormDataPart(
                "receipt",
                fileName.ifBlank { "receipt.png" },
                fileBytes.toRequestBody(mediaType),
            )
            .build()
        val req = authedRequest("$baseUrl/functions/v1/payments", accessToken)
            .post(multipart)
            .build()
        executeJson(req).jsonObject
    }

    suspend fun fetchCaptchaEnabled(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/functions/v1/cli-auth/config")
                .header("apikey", apiKey)
                .get()
                .build()
            val obj = executeJson(req).jsonObject
            obj["captcha_enabled"]?.jsonPrimitive?.booleanOrNull != false
        }.getOrDefault(false)
    }

    suspend fun fetchLiveFxRatesMyr(): Map<String, Double>? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(CurrencyManager.FX_API_URL)
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body.string()
                val obj = json.parseToJsonElement(raw).jsonObject
                if (obj["result"]?.jsonPrimitive?.contentOrNull != "success") return@use null
                val ratesObj = obj["rates"]?.jsonObject ?: return@use null
                buildMap<String, Double> {
                    put("MYR", 1.0)
                    for ((k, v) in ratesObj) {
                        val rate = (v as? JsonPrimitive)?.doubleOrNull
                        if (rate != null && rate.isFinite() && rate > 0.0) {
                            put(k.uppercase(), rate)
                        }
                    }
                }
            }
        }.getOrNull()
    }

    private fun parseUserProvider(elem: JsonElement): UserProviderInfo? {
        val obj = runCatching { elem.jsonObject }.getOrNull() ?: return null
        val models = obj["models"]?.jsonArray?.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                is JsonObject -> item["id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                else -> null
            }
        } ?: emptyList()
        return UserProviderInfo(
            id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            preset = obj["preset"]?.jsonPrimitive?.contentOrNull ?: "custom",
            baseUrl = obj["base_url"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            apiKeyHint = obj["api_key_hint"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            models = models,
            isFreeApi = obj["is_free_api"]?.jsonPrimitive?.booleanOrNull ?: false,
            freeApiEnabled = obj["free_api_enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
            freeApiPriority = obj["free_api_priority"]?.jsonPrimitive?.intOrNull ?: 100,
            freeApiModel = obj["free_api_model"]?.jsonPrimitive?.contentOrNull,
            freeApiContextWindow = obj["free_api_context_window"]?.jsonPrimitive?.intOrNull ?: 32768,
            cooldownRemainingSecs = obj["cooldown_remaining_secs"]?.jsonPrimitive?.intOrNull ?: 0,
            lastError = obj["last_error"]?.jsonPrimitive?.contentOrNull,
        )
    }

    suspend fun fetchProviders(accessToken: String): List<UserProviderInfo> = withContext(Dispatchers.IO) {
        val req = authedRequest("$baseUrl/functions/v1/providers", accessToken).get().build()
        val obj = executeJson(req).jsonObject
        val arr = obj["providers"]?.jsonArray ?: return@withContext emptyList()
        arr.mapNotNull { parseUserProvider(it) }
    }

    suspend fun createProvider(
        accessToken: String,
        name: String,
        preset: String,
        baseUrlStr: String,
        providerApiKey: String,
        models: List<String>,
        isFreeApi: Boolean = false,
        freeApiPriority: Int? = null,
        freeApiModel: String? = null,
        freeApiContextWindow: Int? = null,
    ): UserProviderInfo = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("name", name)
            put("preset", preset)
            put("base_url", baseUrlStr)
            put("api_key", providerApiKey)
            putJsonArray("models") { models.forEach { add(it) } }
            if (isFreeApi) {
                put("is_free_api", true)
                put("free_api_enabled", true)
                freeApiPriority?.let { put("free_api_priority", it) }
                freeApiModel?.let { put("free_api_model", it) }
                freeApiContextWindow?.let { put("free_api_context_window", it) }
            }
        }.toString()
        val req = authedRequest("$baseUrl/functions/v1/providers", accessToken)
            .post(body.toRequestBody(jsonMedia))
            .build()
        val obj = executeJson(req).jsonObject
        val prov = obj["provider"] ?: obj
        parseUserProvider(prov) ?: UserProviderInfo(name = name, preset = preset, baseUrl = baseUrlStr, models = models)
    }

    suspend fun patchProvider(
        accessToken: String,
        payload: JsonObject,
    ) = withContext(Dispatchers.IO) {
        val req = authedRequest("$baseUrl/functions/v1/providers", accessToken)
            .patch(payload.toString().toRequestBody(jsonMedia))
            .build()
        executeJson(req)
    }

    suspend fun reorderFreeApiProviders(
        accessToken: String,
        orderedIds: List<String>,
    ) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            putJsonArray("reorder_free_api") { orderedIds.forEach { add(it) } }
        }
        patchProvider(accessToken, body)
    }

    suspend fun deleteProvider(accessToken: String, providerId: String) = withContext(Dispatchers.IO) {
        val req = authedRequest("$baseUrl/functions/v1/providers?id=${Uri.encode(providerId)}", accessToken)
            .delete()
            .build()
        executeJson(req)
    }

    suspend fun fetchAnnouncements(accessToken: String): List<Announcement> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authedRequest(
                "$baseUrl/rest/v1/app_announcements?is_active=eq.true&order=created_at.desc&limit=5",
                accessToken,
            ).get().build()
            val arr = executeJson(req).jsonArray
            arr.mapNotNull { runCatching { json.decodeFromJsonElement(Announcement.serializer(), it) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    suspend fun fetchUserNotifications(accessToken: String, userId: String): List<AppNotification> = withContext(Dispatchers.IO) {
        runCatching {
            val notifReq = authedRequest(
                "$baseUrl/rest/v1/app_notifications?order=created_at.desc&limit=30",
                accessToken,
            ).get().build()
            val notifArr = executeJson(notifReq).jsonArray
            val list = notifArr.mapNotNull {
                runCatching { json.decodeFromJsonElement(AppNotification.serializer(), it) }.getOrNull()
            }
            if (list.isEmpty()) return@runCatching emptyList()

            val readsReq = authedRequest(
                "$baseUrl/rest/v1/user_notification_reads?select=notification_id&user_id=eq.${Uri.encode(userId)}",
                accessToken,
            ).get().build()
            val readIds = runCatching {
                executeJson(readsReq).jsonArray
                    .mapNotNull { it.jsonObject["notification_id"]?.jsonPrimitive?.contentOrNull }
                    .toSet()
            }.getOrDefault(emptySet())

            list.map { it.copy(isRead = it.id in readIds) }
        }.getOrDefault(emptyList())
    }

    suspend fun markNotificationRead(accessToken: String, userId: String, notificationId: String) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("user_id", userId)
            put("notification_id", notificationId)
        }.toString()
        val req = authedRequest("$baseUrl/rest/v1/user_notification_reads", accessToken)
            .header("Prefer", "resolution=ignore-duplicates,return=minimal")
            .post(body.toRequestBody(jsonMedia))
            .build()
        runCatching { executeJson(req) }
    }

    // ==================== Web Search (/functions/v1/search) ====================

    data class WebSearchResult(
        val title: String,
        val url: String,
        val snippet: String,
        val published: String? = null,
    )

    suspend fun webSearch(
        accessToken: String,
        query: String,
        maxResults: Int = 5,
        domains: List<String> = emptyList(),
        recency: String? = null,
    ): List<WebSearchResult> = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("query", query)
            put("max_results", maxResults)
            if (domains.isNotEmpty()) {
                put("domains", JsonArray(domains.map { JsonPrimitive(it) }))
            }
            if (!recency.isNullOrBlank()) {
                put("recency", recency)
            }
        }.toString()
        val req = authedRequest("$baseUrl/functions/v1/search", accessToken)
            .post(body.toRequestBody(jsonMedia))
            .build()
        val obj = executeJson(req).jsonObject
        val arr = obj["results"]?.jsonArray ?: JsonArray(emptyList())
        arr.mapNotNull { elem ->
            val item = elem as? JsonObject ?: return@mapNotNull null
            val url = item["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (url.isBlank()) return@mapNotNull null
            WebSearchResult(
                title = item["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { url },
                url = url,
                snippet = item["snippet"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                published = item["published"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { null },
            )
        }
    }

    // ==================== Streaming AI Chat (/functions/v1/chat) ====================

    fun buildChatPayload(
        model: String,
        messages: List<JsonObject>,
        reasoningEffort: String = "auto",
        allowedTools: List<String>? = null,
        extraTools: List<JsonObject> = emptyList(),
    ): JsonObject {
        val effort = normalizeReasoningEffort(reasoningEffort)
        return buildJsonObject {
            put("model", model)
            if (effort != "auto") {
                put("reasoning_effort", effort)
            }
            if (allowedTools != null) {
                putJsonArray("allowed_tools") { allowedTools.forEach { add(it) } }
            }
            if (extraTools.isNotEmpty()) {
                putJsonArray("tools") { extraTools.forEach { add(it) } }
            }
            putJsonArray("messages") { messages.forEach { add(it) } }
        }
    }

    private fun isTransientSseError(code: String, message: String): Boolean {
        val normCode = code.trim().lowercase()
        if (normCode in setOf(
                "502",
                "503",
                "504",
                "upstream_error",
                "upstream_timeout",
                "upstream_unreachable",
                "stream_truncated",
                "stream_error",
                "overloaded",
            )
        ) {
            return true
        }
        val lowerMsg = message.lowercase()
        return lowerMsg.contains("timed out") ||
            lowerMsg.contains("timeout") ||
            lowerMsg.contains("stalled") ||
            lowerMsg.contains("closed the stream") ||
            lowerMsg.contains("edge time limit") ||
            lowerMsg.contains("temporarily unavailable") ||
            lowerMsg.contains("overloaded") ||
            lowerMsg.contains("bad gateway") ||
            lowerMsg.contains("retry your request")
    }

    suspend fun streamChat(
        accessToken: String,
        model: String,
        messages: List<JsonObject>,
        reasoningEffort: String = "auto",
        allowedTools: List<String>? = null,
        extraTools: List<JsonObject> = emptyList(),
        onEvent: suspend (ChatStreamEvent) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val payload = buildChatPayload(model, messages, reasoningEffort, allowedTools, extraTools).toString()
        var queueTicket: String? = null
        var handoffCount = 0
        var rateLimitAttempt = 0
        var transientAttempt = 0
        val maxHandoffs = 24
        val maxRateLimitRetries = 4
        val maxTransientRetries = 3

        while (currentCoroutineContext().isActive) {
            val reqBuilder = authedRequest("$baseUrl/functions/v1/chat", accessToken)
                .header("Accept", "text/event-stream")
            queueTicket?.takeIf { it.isNotBlank() }?.let { ticket ->
                reqBuilder.header("X-Openmi-Queue-Ticket", ticket)
            }
            val req = reqBuilder
                .post(payload.toRequestBody(jsonMedia))
                .build()

            val call = http.newCall(req)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }
            var resumeAfterSecs: Long? = null
            var sawDone = false
            var sawError = false
            var emittedText = false
            var emittedToolCall = false
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val errText = resp.body.string()
                        val errObj = runCatching { json.parseToJsonElement(errText).jsonObject }.getOrNull()
                        val detail = errObj?.get("error") as? JsonObject
                        val code = (detail?.get("code") as? JsonPrimitive)?.contentOrNull
                            ?: (errObj?.get("error") as? JsonPrimitive)?.contentOrNull ?: "http_${resp.code}"
                        val msg = (detail?.get("message") as? JsonPrimitive)?.contentOrNull
                            ?: (errObj?.get("message") as? JsonPrimitive)?.contentOrNull
                            ?: errText.take(300).ifBlank { "Request failed (${resp.code})" }
                        val isTransient429 = resp.code == 429 && code in setOf(
                            "rate_limited_burst",
                            "rate_limited_rpm",
                            "rate_limited_tpm",
                            "concurrency_limit",
                            "rate_limited_ip",
                            "global_rate_limited",
                            "queue_full",
                        )
                        if (isTransient429 && rateLimitAttempt < maxRateLimitRetries) {
                            rateLimitAttempt++
                            val retryHdr = resp.header("Retry-After")?.trim()?.toLongOrNull()
                            val retryBody = errObj?.get("retry_after")?.jsonPrimitive?.longOrNull
                            val maxWait = if (code == "rate_limited_tpm") 65L else 20L
                            val waitSecs = (retryHdr ?: retryBody ?: (3L * rateLimitAttempt)).coerceIn(1L, maxWait)
                            resumeAfterSecs = waitSecs
                            onEvent(
                                ChatStreamEvent.QueueStatus(
                                    status = "waiting",
                                    position = 1,
                                    estimatedWaitSec = waitSecs.toInt(),
                                    tier = "cooldown",
                                    pool = code,
                                ),
                            )
                            return@use
                        }
                        if (resp.code in 502..504 && transientAttempt < maxTransientRetries) {
                            transientAttempt++
                            val waitSecs = (2L * transientAttempt).coerceAtMost(8L)
                            resumeAfterSecs = waitSecs
                            onEvent(
                                ChatStreamEvent.QueueStatus(
                                    status = "waiting",
                                    position = transientAttempt,
                                    estimatedWaitSec = waitSecs.toInt(),
                                    tier = "retrying",
                                    pool = code,
                                ),
                            )
                            return@use
                        }
                        throw ApiException(resp.code, code, msg)
                    }

                    val reader = BufferedReader(InputStreamReader(resp.body.byteStream(), Charsets.UTF_8))
                    var line: String?
                    while (currentCoroutineContext().isActive) {
                        line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (!trimmed.startsWith("data:")) continue
                        val dataStr = trimmed.removePrefix("data:").trim()
                        if (dataStr.isEmpty() || dataStr == "[DONE]") continue
                        val event = parseSseEvent(dataStr) ?: continue
                        when (event) {
                            is ChatStreamEvent.QueueStatus -> {
                                if (event.ticketId.isNotBlank()) queueTicket = event.ticketId
                                onEvent(event)
                            }
                            is ChatStreamEvent.QueueHandoff -> {
                                if (event.ticketId.isNotBlank()) queueTicket = event.ticketId
                                onEvent(event)
                                if (handoffCount >= maxHandoffs) {
                                    throw ApiException(429, "queue_timeout", "Queue wait timed out during high traffic. Please try again.")
                                }
                                handoffCount++
                                resumeAfterSecs = event.retryAfter.coerceIn(1L, 5L)
                                break
                            }
                            is ChatStreamEvent.TextDelta -> {
                                if (event.text.isNotEmpty()) emittedText = true
                                onEvent(event)
                            }
                            is ChatStreamEvent.ToolCall -> {
                                emittedToolCall = true
                                onEvent(event)
                            }
                            is ChatStreamEvent.Done -> {
                                sawDone = true
                                onEvent(event)
                                break
                            }
                            is ChatStreamEvent.Error -> {
                                if (!emittedText &&
                                    !emittedToolCall &&
                                    transientAttempt < maxTransientRetries &&
                                    isTransientSseError(event.code, event.message)
                                ) {
                                    transientAttempt++
                                    val waitSecs = (2L * transientAttempt).coerceAtMost(8L)
                                    resumeAfterSecs = waitSecs
                                    onEvent(
                                        ChatStreamEvent.QueueStatus(
                                            status = "waiting",
                                            position = transientAttempt,
                                            estimatedWaitSec = waitSecs.toInt(),
                                            tier = "retrying",
                                            pool = event.code,
                                        ),
                                    )
                                    break
                                }
                                sawError = true
                                onEvent(event)
                                break
                            }
                            else -> onEvent(event)
                        }
                    }
                }
            } catch (e: java.io.IOException) {
                if (!currentCoroutineContext().isActive) throw e
                if (emittedToolCall) {
                    sawDone = true
                    onEvent(ChatStreamEvent.Done(finishReason = "tool_calls"))
                } else if (emittedText) {
                    sawDone = true
                    onEvent(ChatStreamEvent.Done(finishReason = "interrupted"))
                } else if (transientAttempt < maxTransientRetries) {
                    transientAttempt++
                    val waitSecs = (2L * transientAttempt).coerceAtMost(8L)
                    resumeAfterSecs = waitSecs
                    onEvent(
                        ChatStreamEvent.QueueStatus(
                            status = "waiting",
                            position = transientAttempt,
                            estimatedWaitSec = waitSecs.toInt(),
                            tier = "retrying",
                            pool = "network_retry",
                        ),
                    )
                } else {
                    throw e
                }
            } finally {
                cancelHandle?.dispose()
            }

            if (resumeAfterSecs != null) {
                delay(resumeAfterSecs!! * 1000L)
                continue
            }

            if (!sawDone && !sawError && currentCoroutineContext().isActive) {
                when {
                    emittedToolCall -> {
                        onEvent(ChatStreamEvent.Done(finishReason = "tool_calls"))
                    }
                    emittedText -> {
                        onEvent(ChatStreamEvent.Done(finishReason = "interrupted"))
                    }
                    transientAttempt < maxTransientRetries -> {
                        transientAttempt++
                        val waitSecs = (2L * transientAttempt).coerceAtMost(8L)
                        onEvent(
                            ChatStreamEvent.QueueStatus(
                                status = "waiting",
                                position = transientAttempt,
                                estimatedWaitSec = waitSecs.toInt(),
                                tier = "retrying",
                                pool = "stream_truncated",
                            ),
                        )
                        delay(waitSecs * 1000L)
                        continue
                    }
                    else -> {
                        throw ApiException(
                            502,
                            "stream_truncated",
                            "The provider closed the stream before finishing its response. Please try again.",
                        )
                    }
                }
            }
            break
        }
    }

    fun parseSseEvent(dataStr: String): ChatStreamEvent? {
        val obj = runCatching { json.parseToJsonElement(dataStr).jsonObject }.getOrNull() ?: return null
        return when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "thinking_delta" -> ChatStreamEvent.ThinkingDelta(obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
            "text_delta" -> ChatStreamEvent.TextDelta(obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
            "failover" -> ChatStreamEvent.Failover(
                fromProvider = obj["from_provider"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                toProvider = obj["to_provider"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                toModel = obj["to_model"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                message = obj["message"]?.jsonPrimitive?.contentOrNull
                    ?: "Switched to backup Free API",
            )
            "queue" -> ChatStreamEvent.QueueStatus(
                status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "waiting",
                position = obj["position"]?.jsonPrimitive?.intOrNull ?: 1,
                estimatedWaitSec = obj["estimated_wait_sec"]?.jsonPrimitive?.intOrNull ?: 5,
                tier = obj["tier"]?.jsonPrimitive?.contentOrNull ?: "free",
                pool = obj["pool"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                ticketId = obj["ticket_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
            "queue_handoff" -> ChatStreamEvent.QueueHandoff(
                ticketId = obj["ticket_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                position = obj["position"]?.jsonPrimitive?.intOrNull ?: 1,
                estimatedWaitSec = obj["estimated_wait_sec"]?.jsonPrimitive?.intOrNull ?: 5,
                tier = obj["tier"]?.jsonPrimitive?.contentOrNull ?: "free",
                pool = obj["pool"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                retryAfter = obj["retry_after"]?.jsonPrimitive?.longOrNull ?: 2L,
            )
            "tool_call" -> {
                val callId = obj["call_id"]?.jsonPrimitive?.contentOrNull
                    ?: obj["id"]?.jsonPrimitive?.contentOrNull
                    ?: "call_${System.nanoTime()}"
                val toolName = obj["tool_name"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull
                    ?: return null
                val argsElem = obj["arguments"]
                val argsObj = when (argsElem) {
                    is JsonObject -> argsElem
                    is JsonPrimitive -> runCatching { json.parseToJsonElement(argsElem.content).jsonObject }.getOrDefault(JsonObject(emptyMap()))
                    else -> JsonObject(emptyMap())
                }
                ChatStreamEvent.ToolCall(callId, toolName, argsObj)
            }
            "done" -> {
                val usageObj = (obj["usage"] as? JsonObject)
                    ?: ((obj["metadata"] as? JsonObject)?.get("usage") as? JsonObject)
                    ?: ((obj["response"] as? JsonObject)?.get("usage") as? JsonObject)
                fun usageInt(key: String): Int? =
                    (usageObj?.get(key) as? JsonPrimitive)?.intOrNull
                        ?: (obj[key] as? JsonPrimitive)?.intOrNull
                ChatStreamEvent.Done(
                    finishReason = obj["finish_reason"]?.jsonPrimitive?.contentOrNull,
                    chargedUnits = obj["charged_units"]?.jsonPrimitive?.longOrNull,
                    passQuotaRemaining = obj["pass_quota_remaining"]?.jsonPrimitive?.longOrNull,
                    quotaWallet = obj["quota_wallet"]?.jsonPrimitive?.longOrNull,
                    debtUnits = obj["debt_units"]?.jsonPrimitive?.longOrNull,
                    promptTokens = usageInt("prompt_tokens"),
                    completionTokens = usageInt("completion_tokens"),
                )
            }
            "error" -> ChatStreamEvent.Error(
                code = obj["code"]?.jsonPrimitive?.contentOrNull ?: "error",
                message = obj["message"]?.jsonPrimitive?.contentOrNull ?: "Unknown stream error",
            )
            else -> null
        }
    }

    // ==================== In-App Admin Panel (/functions/v1/mobile-admin) ====================

    private fun adminRequest(accessToken: String, passphrase: String, payload: JsonObject): Request {
        val builder = authedRequest("$baseUrl/functions/v1/mobile-admin", accessToken)
        if (passphrase.isNotBlank()) {
            builder.header("X-Openmi-Admin-Passphrase", passphrase.trim())
        }
        return builder.post(payload.toString().toRequestBody(jsonMedia)).build()
    }

    suspend fun adminCheckAccess(accessToken: String, passphrase: String): Boolean = withContext(Dispatchers.IO) {
        val payload = buildJsonObject { put("action", "whoami") }
        val res = executeJson(adminRequest(accessToken, passphrase, payload)).jsonObject
        res["is_admin"]?.jsonPrimitive?.booleanOrNull == true
    }

    suspend fun adminDashboard(accessToken: String, passphrase: String): AdminDashboardStats = withContext(Dispatchers.IO) {
        val payload = buildJsonObject { put("action", "dashboard") }
        json.decodeFromJsonElement(AdminDashboardStats.serializer(), executeJson(adminRequest(accessToken, passphrase, payload)))
    }

    suspend fun adminSearchUsers(accessToken: String, passphrase: String, query: String): List<AdminUserRow> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "list_users")
            put("query", query.trim())
        }
        val obj = executeJson(adminRequest(accessToken, passphrase, payload)).jsonObject
        val arr = obj["users"]?.jsonArray ?: return@withContext emptyList()
        arr.mapNotNull { runCatching { json.decodeFromJsonElement(AdminUserRow.serializer(), it) }.getOrNull() }
    }

    suspend fun adminSetBan(accessToken: String, passphrase: String, targetUserId: String, banned: Boolean) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "ban_user")
            put("user_id", targetUserId)
            put("banned", banned)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminSetUserRole(accessToken: String, passphrase: String, targetUserId: String, isAdmin: Boolean) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "set_user_role")
            put("user_id", targetUserId)
            put("is_admin", isAdmin)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminGrantQuota(accessToken: String, passphrase: String, targetUserId: String, unitsDelta: Long, note: String) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "grant_quota")
            put("user_id", targetUserId)
            put("units_delta", unitsDelta)
            put("note", note)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminAdjustCoins(accessToken: String, passphrase: String, targetUserId: String, coinDelta: Long, note: String) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "adjust_coins")
            put("user_id", targetUserId)
            put("coin_delta", coinDelta)
            put("note", note)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminResetUserUsage(accessToken: String, passphrase: String, targetUserId: String, clearDebt: Boolean, note: String) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "reset_user_usage")
            put("user_id", targetUserId)
            put("clear_debt", clearDebt)
            put("note", note)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminUserLedger(accessToken: String, passphrase: String, targetUserId: String): List<AdminLedgerEntry> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "user_ledger")
            put("user_id", targetUserId)
        }
        val obj = executeJson(adminRequest(accessToken, passphrase, payload)).jsonObject
        val arr = obj["entries"]?.jsonArray ?: return@withContext emptyList()
        arr.mapNotNull { runCatching { json.decodeFromJsonElement(AdminLedgerEntry.serializer(), it) }.getOrNull() }
    }

    suspend fun adminGrantPass(
        accessToken: String,
        passphrase: String,
        targetUserId: String,
        tier: String, // paid | ultra | revoke
        days: Int,
        bundleUnits: Long,
        note: String,
    ) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "set_pass")
            put("user_id", targetUserId)
            put("tier", tier)
            put("days", days)
            put("bundle_units", bundleUnits)
            put("note", note)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminDecidePayment(accessToken: String, passphrase: String, paymentId: String, approve: Boolean, note: String) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", if (approve) "approve_payment" else "reject_payment")
            put("payment_id", paymentId)
            put("note", note)
            put("notify_user", true)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminReviewPayment(
        accessToken: String,
        passphrase: String,
        paymentId: String,
        decision: String, // approved | rejected | converted
        decisionNote: String,
        creditGranted: Int? = null,
        overridePlanId: String? = null,
    ): JsonObject = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "review_payment")
            put("payment_id", paymentId)
            put("decision", decision)
            put("decision_note", decisionNote.trim().take(500))
            if (creditGranted != null) put("credit_granted", creditGranted)
            if (!overridePlanId.isNullOrBlank()) put("override_plan_id", overridePlanId.trim())
            put("notify_user", true)
        }
        executeJson(adminRequest(accessToken, passphrase, payload)).jsonObject
    }

    suspend fun adminSimulateWebhook(
        accessToken: String,
        passphrase: String,
        supporterEmail: String,
        amount: Double,
        currency: String,
        message: String,
        externalId: String = "",
    ): JsonObject = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "simulate_webhook")
            put("supporter_email", supporterEmail.trim())
            put("amount", amount)
            put("currency", currency.trim().uppercase().ifBlank { "MYR" })
            put("message", message.trim())
            if (externalId.isNotBlank()) put("external_id", externalId.trim())
        }
        executeJson(adminRequest(accessToken, passphrase, payload)).jsonObject
    }

    suspend fun adminGetSettings(accessToken: String, passphrase: String): AdminAppSettings = withContext(Dispatchers.IO) {
        val payload = buildJsonObject { put("action", "get_settings") }
        json.decodeFromJsonElement(AdminAppSettings.serializer(), executeJson(adminRequest(accessToken, passphrase, payload)))
    }

    suspend fun adminPatchSettings(
        accessToken: String,
        passphrase: String,
        fields: JsonObject,
    ): AdminAppSettings = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "save_settings")
            fields.forEach { (k, v) ->
                if (k != "action") put(k, v)
            }
        }
        json.decodeFromJsonElement(AdminAppSettings.serializer(), executeJson(adminRequest(accessToken, passphrase, payload)))
    }

    suspend fun adminSaveSettings(
        accessToken: String,
        passphrase: String,
        settings: AdminAppSettings,
        newGlobalApiKey: String? = null,
        includeStepLimits: Boolean = false,
    ): AdminAppSettings = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "save_settings")
            put("ai_enabled", settings.aiEnabled)
            put("maintenance_mode", settings.maintenanceMode)
            put("maintenance_message", settings.maintenanceMessage)
            put("min_app_version", settings.minAppVersion)
            put("force_update", settings.forceUpdate)
            put("signups_enabled", settings.signupsEnabled)
            put("byok_enabled", settings.byokEnabled)
            put("linux_terminal_enabled", settings.linuxTerminalEnabled)
            putJsonArray("admin_emails") {
                settings.adminEmails.forEach { add(it.trim().lowercase()) }
            }
            put("llm_base_url", settings.llmBaseUrl)
            if (!newGlobalApiKey.isNullOrBlank()) put("llm_api_key", newGlobalApiKey.trim())
            put("llm_default_model", settings.llmDefaultModel)
            put("system_prompt", settings.systemPrompt)
            put("free_starter_quota", settings.freeStarterQuota)
            put("pass_15_quota", settings.pass15Quota)
            put("pass_30_quota", settings.pass30Quota)
            put("ultra_30_quota", settings.ultra30Quota)
            put("pass_15_coin_cost", settings.pass15CoinCost)
            put("pass_30_coin_cost", settings.pass30CoinCost)
            put("ultra_30_coin_cost", settings.ultra30CoinCost)
            put("coin_quota_units", settings.coinQuotaUnits)
            if (includeStepLimits) {
                put("free_max_steps", settings.freeMaxSteps)
                put("paid_max_steps", settings.paidMaxSteps)
            }
            put("payment_link", settings.paymentLink)
            put("pay_url", settings.payUrl)
            put("topup_paused", settings.topupPaused)
            putJsonArray("models") {
                settings.models.forEach { m ->
                    addJsonObject {
                        put("id", m.id)
                        put("label", m.label.ifBlank { m.id })
                        put("display_name", m.displayName)
                        put("description", m.description)
                        put("base_url", m.baseUrl)
                        if (m.apiKey.isNotBlank()) put("api_key", m.apiKey)
                        put("context_window", m.contextWindow)
                        put("token_multiplier", m.tokenMultiplier)
                        put("credit_cost", m.creditCost)
                        put("paid_only", m.paidOnly || m.ultraOnly)
                        put("ultra_only", m.ultraOnly)
                        m.supportsVision?.let { put("supports_vision", it) }
                    }
                }
            }
        }
        json.decodeFromJsonElement(AdminAppSettings.serializer(), executeJson(adminRequest(accessToken, passphrase, payload)))
    }

    suspend fun adminListNotifications(accessToken: String, passphrase: String): List<AppNotification> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject { put("action", "list_notifications") }
            val obj = executeJson(adminRequest(accessToken, passphrase, payload)).jsonObject
            val arr = obj["notifications"]?.jsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { runCatching { json.decodeFromJsonElement(AppNotification.serializer(), it) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    suspend fun adminSendNotification(
        accessToken: String,
        passphrase: String,
        targetUserId: String?,
        targetEmail: String?,
        title: String,
        body: String,
        severity: String,
        actionUrl: String = "",
        expiresInHours: Int = 0,
    ) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "send_notification")
            if (!targetUserId.isNullOrBlank()) put("target_user_id", targetUserId.trim())
            if (!targetEmail.isNullOrBlank()) put("target_email", targetEmail.trim())
            put("title", title.trim())
            put("body", body.trim())
            put("severity", severity)
            if (actionUrl.isNotBlank()) put("action_url", actionUrl.trim())
            if (expiresInHours > 0) put("expires_in_hours", expiresInHours)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminDeleteNotification(accessToken: String, passphrase: String, id: String) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "delete_notification")
            put("id", id)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminListAuditLogs(accessToken: String, passphrase: String): List<AdminAuditLog> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject { put("action", "list_audit_logs") }
            val obj = executeJson(adminRequest(accessToken, passphrase, payload)).jsonObject
            val arr = obj["logs"]?.jsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { runCatching { json.decodeFromJsonElement(AdminAuditLog.serializer(), it) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    suspend fun adminListAnnouncements(accessToken: String, passphrase: String): List<Announcement> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject { put("action", "list_announcements") }
        val obj = executeJson(adminRequest(accessToken, passphrase, payload)).jsonObject
        val arr = obj["announcements"]?.jsonArray ?: return@withContext emptyList()
        arr.mapNotNull { runCatching { json.decodeFromJsonElement(Announcement.serializer(), it) }.getOrNull() }
    }

    suspend fun adminSaveAnnouncement(
        accessToken: String,
        passphrase: String,
        id: String?,
        title: String,
        body: String,
        severity: String,
        isActive: Boolean,
    ) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "save_announcement")
            if (!id.isNullOrBlank()) put("id", id)
            put("title", title)
            put("body", body)
            put("severity", severity)
            put("is_active", isActive)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    suspend fun adminDeleteAnnouncement(accessToken: String, passphrase: String, id: String) = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("action", "delete_announcement")
            put("id", id)
        }
        executeJson(adminRequest(accessToken, passphrase, payload))
    }

    // ==================== Internal Helpers ====================

    private fun authedRequest(url: String, accessToken: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("apikey", apiKey)
            .header("Authorization", "Bearer $accessToken")

    private fun executeJson(req: Request, client: OkHttpClient = http): JsonElement {
        client.newCall(req).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful) {
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                val code = obj?.get("error")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("error_code")?.jsonPrimitive?.contentOrNull
                    ?: "http_${resp.code}"
                val msg = obj?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("msg")?.jsonPrimitive?.contentOrNull
                    ?: obj?.get("error_description")?.jsonPrimitive?.contentOrNull
                    ?: raw.take(300).ifBlank { "HTTP ${resp.code}" }
                throw ApiException(resp.code, code, msg)
            }
            if (raw.isBlank()) return JsonObject(emptyMap())
            return json.parseToJsonElement(raw)
        }
    }

    fun parseUserObject(
        userObj: JsonObject,
        accessToken: String = "",
        refreshToken: String = "",
        expiresAtEpochSec: Long = 0L,
    ): AuthSession {
        val appMeta = userObj["app_metadata"]?.jsonObject
        val userMeta = userObj["user_metadata"]?.jsonObject
        val role = appMeta?.get("role")?.jsonPrimitive?.contentOrNull ?: "user"
        val displayName = userMeta?.get("full_name")?.jsonPrimitive?.contentOrNull
            ?: userMeta?.get("name")?.jsonPrimitive?.contentOrNull
            ?: userMeta?.get("user_name")?.jsonPrimitive?.contentOrNull
            ?: ""
        val identities = parseUserIdentities(userObj)
        return AuthSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtEpochSec = expiresAtEpochSec,
            userId = userObj["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            email = userObj["email"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            displayName = displayName,
            role = role,
            isAdmin = role.equals("admin", ignoreCase = true) || appMeta?.get("is_admin")?.jsonPrimitive?.booleanOrNull == true,
            identities = identities,
        )
    }

    fun parseUserIdentities(userObj: JsonObject): List<LinkedIdentity> {
        val arr = userObj["identities"]?.jsonArray ?: return emptyList()
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val provider = obj["provider"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            if (provider.isBlank()) return@mapNotNull null
            val identityId = obj["identity_id"]?.jsonPrimitive?.contentOrNull
                ?: obj["id"]?.jsonPrimitive?.contentOrNull
                ?: ""
            val data = obj["identity_data"] as? JsonObject
            val email = data?.get("email")?.jsonPrimitive?.contentOrNull.orEmpty()
            val name = data?.get("full_name")?.jsonPrimitive?.contentOrNull
                ?: data?.get("name")?.jsonPrimitive?.contentOrNull
                ?: data?.get("user_name")?.jsonPrimitive?.contentOrNull
                ?: ""
            LinkedIdentity(
                identityId = identityId,
                provider = provider,
                email = email,
                displayName = name,
                createdAt = obj["created_at"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }
    }

    private fun parseAuthSession(obj: JsonObject): AuthSession {
        val access = obj["access_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val refresh = obj["refresh_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val expiresAt = obj["expires_at"]?.jsonPrimitive?.longOrNull
            ?: ((System.currentTimeMillis() / 1000L) + (obj["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L))
        val user = obj["user"]?.jsonObject ?: return AuthSession(
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochSec = expiresAt,
        )
        return parseUserObject(
            userObj = user,
            accessToken = access,
            refreshToken = refresh,
            expiresAtEpochSec = expiresAt,
        )
    }

    private fun parseQueryPairs(raw: String): Map<String, String> =
        raw.split('&')
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null
                else Uri.decode(part.substring(0, idx)) to Uri.decode(part.substring(idx + 1))
            }
            .toMap()

    companion object {
        internal const val PKCE_TTL_MS: Long = 15 * 60 * 1000L
        internal const val NEW_USER_SIGNUP_WINDOW_MS: Long = 15 * 60 * 1000L
        private const val BASE64URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        internal fun base64UrlNoPad(bytes: ByteArray): String {
            val out = StringBuilder((bytes.size * 4 + 2) / 3)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val has1 = i + 1 < bytes.size
                val has2 = i + 2 < bytes.size
                val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
                val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
                out.append(BASE64URL_ALPHABET[b0 ushr 2])
                out.append(BASE64URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                if (has1) out.append(BASE64URL_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
                if (has2) out.append(BASE64URL_ALPHABET[b2 and 0x3F])
                i += 3
            }
            return out.toString()
        }

        internal fun generatePkce(): PendingOAuthPkce {
            val rng = java.security.SecureRandom()
            val verifierBytes = ByteArray(64).also { rng.nextBytes(it) }
            val stateBytes = ByteArray(32).also { rng.nextBytes(it) }
            return PendingOAuthPkce(
                codeVerifier = base64UrlNoPad(verifierBytes),
                state = base64UrlNoPad(stateBytes),
                createdAtMs = System.currentTimeMillis(),
            )
        }

        internal fun computePkceChallenge(codeVerifier: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
            return base64UrlNoPad(digest)
        }

        internal fun constantTimeEquals(a: String, b: String): Boolean {
            if (a.isEmpty() || b.isEmpty()) return false
            val ab = a.toByteArray(Charsets.UTF_8)
            val bb = b.toByteArray(Charsets.UTF_8)
            if (ab.size != bb.size) return false
            var diff = 0
            for (i in ab.indices) diff = diff or (ab[i].toInt() xor bb[i].toInt())
            return diff == 0
        }
    }
}
