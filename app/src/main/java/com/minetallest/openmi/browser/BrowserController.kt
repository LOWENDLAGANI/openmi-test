package com.minetallest.openmi.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class BrowserConsoleEntry(
    val level: String, // ERROR | WARN | LOG | NET_ERROR
    val message: String,
    val source: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
)

data class BrowserUiState(
    val isActive: Boolean = false,
    val url: String = "",
    val title: String = "",
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val statusText: String = "",
    val userTakeOver: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val actionCount: Int = 0,
    val maxActions: Int = BrowserTool.DEFAULT_MAX_ACTIONS_PER_RUN,
    val consoleErrorCount: Int = 0,
    val lastScreenshotDataUrl: String? = null,
)

data class BrowserExecutionResult(
    val text: String,
    val exitCode: Int = 0,
    val screenshotDataUrl: String? = null,
)

/**
 * Owns a single in-app Android [WebView] instance for AI-assisted browsing and live user viewing.
 * Survives Activity recreation because it is held by [com.minetallest.openmi.OpenmiApp].
 */
class BrowserController(
    private val appContext: Context,
) {
    private val actionMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val snapshotGen = AtomicLong(0L)

    private val _state = MutableStateFlow(BrowserUiState())
    val state: StateFlow<BrowserUiState> = _state.asStateFlow()

    private val consoleLock = Any()
    private val consoleEntries = ArrayDeque<BrowserConsoleEntry>(MAX_CONSOLE_ENTRIES)

    // Session-scoped approved external domains (cleared when conversation changes or browser closes)
    private val sessionApprovedDomains = mutableSetOf<String>()

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var activeWorkspaceDir: File? = null

    @Volatile
    private var pendingLoad: CompletableDeferred<Unit>? = null

    @Volatile
    private var takeOverGate: CompletableDeferred<Unit>? = null

    @Volatile
    private var stopRequested = false

    @Volatile
    private var onStopCallback: (() -> Unit)? = null

    fun setOnStopAgentCallback(cb: (() -> Unit)?) {
        onStopCallback = cb
    }

    /** Reset per-run action counter at the start of a new agent run. */
    fun onAgentRunStarted(maxActions: Int) {
        stopRequested = false
        _state.update {
            it.copy(
                actionCount = 0,
                maxActions = maxActions.coerceIn(5, 200),
            )
        }
    }

    fun resetSessionApprovals() {
        synchronized(sessionApprovedDomains) {
            sessionApprovedDomains.clear()
        }
    }

    /**
     * Pauses/resumes AI browser actions at the next action boundary so the user can interact directly.
     */
    fun setUserTakeOver(enabled: Boolean) {
        if (enabled) {
            if (takeOverGate == null || takeOverGate?.isCompleted == true) {
                takeOverGate = CompletableDeferred()
            }
            _state.update { it.copy(userTakeOver = true, statusText = "You are in control — tap Hand back when ready") }
        } else {
            val gate = takeOverGate
            takeOverGate = null
            // Invalidate snapshot generation so the agent re-snapshots after user changes
            snapshotGen.incrementAndGet()
            _state.update { it.copy(userTakeOver = false, statusText = "Handed back to AI") }
            gate?.complete(Unit)
        }
    }

    fun requestStopAgent() {
        stopRequested = true
        val gate = takeOverGate
        takeOverGate = null
        _state.update { it.copy(userTakeOver = false, statusText = "Stopped by user") }
        gate?.complete(Unit)
        onStopCallback?.invoke()
    }

    /**
     * Attaches the managed [WebView] into a Compose [ViewGroup] container on the Main thread.
     * Creates the WebView lazily if needed.
     */
    fun attachToContainer(container: ViewGroup): WebView {
        val wv = getOrCreateWebViewOnMain()
        val prevParent = wv.parent as? ViewGroup
        if (prevParent !== container) {
            prevParent?.removeView(wv)
            container.removeAllViews()
            container.addView(
                wv,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        return wv
    }

    fun detachFromContainer(container: ViewGroup) {
        val wv = webView ?: return
        if (wv.parent === container) {
            container.removeView(wv)
        }
    }

    /** Manual user navigation from the BrowserPanel URL bar or nav buttons. */
    fun userNavigate(rawUrl: String, workspaceDir: File?) {
        activeWorkspaceDir = workspaceDir
        val check = BrowserPolicy.classifyUrl(rawUrl, workspaceDir)
        if (!check.isAllowedScheme) {
            _state.update { it.copy(statusText = check.reason) }
            return
        }
        val wv = getOrCreateWebViewOnMain()
        _state.update { it.copy(isActive = true, url = check.normalizedUrl, statusText = "Loading…") }
        wv.loadUrl(check.normalizedUrl)
    }

    fun userGoBack() {
        webView?.let { if (it.canGoBack()) it.goBack() }
    }

    fun userGoForward() {
        webView?.let { if (it.canGoForward()) it.goForward() }
    }

    fun userReload() {
        webView?.reload()
    }

    suspend fun clearBrowserData() = withContext(Dispatchers.Main) {
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
        runCatching { WebStorage.getInstance().deleteAllData() }
        webView?.let { wv ->
            wv.clearCache(true)
            wv.clearHistory()
            wv.clearFormData()
            wv.loadUrl("about:blank")
        }
        clearConsoleEntries()
        resetSessionApprovals()
        snapshotGen.incrementAndGet()
        _state.update {
            BrowserUiState(maxActions = it.maxActions)
        }
    }

    suspend fun closeSession() = withContext(Dispatchers.Main) {
        takeOverGate?.complete(Unit)
        takeOverGate = null
        val wv = webView
        webView = null
        if (wv != null) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            runCatching {
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.destroy()
            }
        }
        clearConsoleEntries()
        resetSessionApprovals()
        snapshotGen.incrementAndGet()
        _state.update { BrowserUiState(maxActions = it.maxActions) }
    }

    /**
     * Executes a parsed [BrowserTool.Action] safely with mutex serialization,
     * take-over gating, domain/sensitive-action approvals, and per-action timeout.
     */
    suspend fun execute(
        action: BrowserTool.Action,
        workspaceDir: File,
        supportsVision: Boolean,
        alwaysAllowedDomains: Set<String>,
        autoApproveDomains: Boolean,
        maxActionsPerRun: Int,
        requestApproval: (suspend (command: String, reason: String) -> Boolean)?,
    ): BrowserExecutionResult = actionMutex.withLock {
        if (stopRequested) {
            return BrowserExecutionResult("Browser action cancelled because the user stopped the agent.", exitCode = 1)
        }

        // Wait if user has taken over control of the browser
        val gate = takeOverGate
        if (gate != null && !gate.isCompleted) {
            _state.update { it.copy(statusText = "Waiting for user to hand back control…") }
            gate.await()
            if (stopRequested) {
                return BrowserExecutionResult("Browser action cancelled because the user stopped the agent.", exitCode = 1)
            }
        }

        if (action is BrowserTool.Action.Close) {
            closeSession()
            return BrowserExecutionResult("Browser session closed.")
        }

        val currentCount = _state.value.actionCount
        val cap = maxActionsPerRun.coerceIn(5, 200)
        if (currentCount >= cap) {
            return BrowserExecutionResult(
                "Error: Reached browser action cap ($cap actions in this run). Summarize your progress or ask the user to continue.",
                exitCode = 1,
            )
        }
        _state.update { it.copy(actionCount = currentCount + 1, maxActions = cap) }
        activeWorkspaceDir = workspaceDir

        return try {
            withTimeout(ACTION_TIMEOUT_MS) {
                when (action) {
                    is BrowserTool.Action.Open -> execOpen(
                        rawUrl = action.url,
                        workspaceDir = workspaceDir,
                        alwaysAllowedDomains = alwaysAllowedDomains,
                        autoApproveDomains = autoApproveDomains,
                        requestApproval = requestApproval,
                    )
                    BrowserTool.Action.Snapshot -> execSnapshot()
                    is BrowserTool.Action.Screenshot -> execScreenshot(action.fullPage, supportsVision)
                    is BrowserTool.Action.Click -> execClick(action.id, requestApproval)
                    is BrowserTool.Action.Type -> execType(action.id, action.text, action.submit, requestApproval)
                    is BrowserTool.Action.Press -> execPress(action.key)
                    is BrowserTool.Action.Scroll -> execScroll(action.direction, action.amountPx)
                    BrowserTool.Action.Back -> execHistoryNav(back = true)
                    BrowserTool.Action.Forward -> execHistoryNav(back = false)
                    BrowserTool.Action.Reload -> execReload()
                    is BrowserTool.Action.Eval -> execEval(action.js)
                    BrowserTool.Action.Console -> execConsole()
                    is BrowserTool.Action.Wait -> execWait(action.ms, action.text)
                    BrowserTool.Action.Close -> BrowserExecutionResult("Browser session closed.")
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            _state.update { it.copy(statusText = "Timed out") }
            BrowserExecutionResult("Error: Browser action timed out after ${ACTION_TIMEOUT_MS / 1000}s.", exitCode = 1)
        }
    }

    private suspend fun execOpen(
        rawUrl: String,
        workspaceDir: File,
        alwaysAllowedDomains: Set<String>,
        autoApproveDomains: Boolean,
        requestApproval: (suspend (command: String, reason: String) -> Boolean)?,
    ): BrowserExecutionResult {
        val check = BrowserPolicy.classifyUrl(rawUrl, workspaceDir)
        if (!check.isAllowedScheme) {
            return BrowserExecutionResult("Error: ${check.reason}", exitCode = 1)
        }

        if (check.category == BrowserPolicy.UrlCategory.EXTERNAL) {
            val alreadyAllowed = synchronized(sessionApprovedDomains) {
                BrowserPolicy.isDomainAllowed(check.host, sessionApprovedDomains)
            } || BrowserPolicy.isDomainAllowed(check.host, alwaysAllowedDomains)

            if (check.isSensitivePage) {
                val approved = requestApproval?.invoke(
                    "browser open ${check.normalizedUrl}",
                    "AI wants to open a sensitive page (${check.host} — login/payment/account). Approve only if you want it to navigate here.",
                ) ?: false
                if (!approved) {
                    return BrowserExecutionResult("User denied opening sensitive page: ${check.normalizedUrl}", exitCode = 1)
                }
            } else if (!alreadyAllowed && !autoApproveDomains) {
                val approved = requestApproval?.invoke(
                    "browser open ${check.host}",
                    "Allow the AI browser to visit ${check.host} for this chat session?",
                ) ?: false
                if (!approved) {
                    return BrowserExecutionResult("User denied browsing ${check.host}.", exitCode = 1)
                }
                synchronized(sessionApprovedDomains) {
                    sessionApprovedDomains.add(check.host)
                }
            }
        }

        _state.update { it.copy(isActive = true, statusText = "AI is opening ${check.host.ifBlank { check.normalizedUrl }}…") }

        val loadDeferred = CompletableDeferred<Unit>()
        pendingLoad = loadDeferred
        withContext(Dispatchers.Main) {
            val wv = getOrCreateWebViewOnMain()
            ensureMeasuredForHeadless(wv)
            wv.loadUrl(check.normalizedUrl)
        }
        // Wait for page finish (up to 15s), then give SPAs a brief settle moment
        runCatching { withTimeout(15_000L) { loadDeferred.await() } }
        delay(350L)

        val snap = takeSnapshotInternal()
        _state.update { it.copy(statusText = "Loaded ${it.title.ifBlank { it.url }}") }
        return BrowserExecutionResult(snap)
    }

    private suspend fun execSnapshot(): BrowserExecutionResult {
        if (webView == null) {
            return BrowserExecutionResult("Error: No page is open yet. Call browser(action=\"open\", url=...) first.", exitCode = 1)
        }
        _state.update { it.copy(statusText = "AI is reading page…") }
        val snap = takeSnapshotInternal()
        _state.update { it.copy(statusText = "Read page snapshot") }
        return BrowserExecutionResult(snap)
    }

    private suspend fun execClick(
        id: Int,
        requestApproval: (suspend (command: String, reason: String) -> Boolean)?,
    ): BrowserExecutionResult {
        if (webView == null) {
            return BrowserExecutionResult("Error: No page is open. Call browser(action=\"open\", url=...) first.", exitCode = 1)
        }
        val gen = snapshotGen.get()
        val inspectRaw = evalJsOnMain(PageSnapshot.buildInspectElementJs(id, gen))
        val info = PageSnapshot.parseInspection(inspectRaw)
        if (info.stale) {
            return BrowserExecutionResult("Error: Snapshot is out of date. Call browser(action=\"snapshot\") first.", exitCode = 1)
        }
        if (!info.found) {
            return BrowserExecutionResult("Error: Element [$id] not found. Call browser(action=\"snapshot\") to refresh.", exitCode = 1)
        }

        val currentUrl = _state.value.url
        val isExternal = BrowserPolicy.classifyUrl(currentUrl, activeWorkspaceDir).category == BrowserPolicy.UrlCategory.EXTERNAL
        if (info.isSensitive || (isExternal && info.isSubmit)) {
            val what = info.label.ifBlank { "${info.tag}[$id]" }
            val reason = if (info.isSensitive) {
                "AI wants to interact with a sensitive password/payment field (\"$what\")."
            } else {
                "AI wants to submit a form or click \"$what\" on $currentUrl."
            }
            val approved = requestApproval?.invoke("browser click [$id] \"$what\"", reason) ?: false
            if (!approved) {
                return BrowserExecutionResult("User denied clicking [$id] \"$what\".", exitCode = 1)
            }
        }

        val labelPreview = info.label.take(36).ifBlank { "[$id]" }
        _state.update { it.copy(statusText = "AI is clicking \"$labelPreview\"…") }

        val prevUrl = _state.value.url
        val raw = evalJsOnMain(PageSnapshot.buildClickJs(id, gen))
        val decoded = PageSnapshot.decodeEvaluateJavascriptString(raw)
        val obj = decoded?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
        if (obj?.get("ok")?.jsonPrimitive?.booleanOrNull != true) {
            val err = obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "Click failed."
            return BrowserExecutionResult("Error: $err", exitCode = 1)
        }

        // Wait briefly for navigation or SPA DOM update
        delay(450L)
        pendingLoad?.let { d ->
            if (!d.isCompleted) runCatching { withTimeout(8_000L) { d.await() } }
            delay(250L)
        }
        val afterUrl = _state.value.url
        val snap = takeSnapshotInternal()
        val navNote = if (afterUrl != prevUrl) "Clicked [$id] \"$labelPreview\" (navigated to $afterUrl).\n\n" else "Clicked [$id] \"$labelPreview\".\n\n"
        _state.update { it.copy(statusText = "Clicked \"$labelPreview\"") }
        return BrowserExecutionResult(navNote + snap)
    }

    private suspend fun execType(
        id: Int,
        text: String,
        submit: Boolean,
        requestApproval: (suspend (command: String, reason: String) -> Boolean)?,
    ): BrowserExecutionResult {
        if (webView == null) {
            return BrowserExecutionResult("Error: No page is open. Call browser(action=\"open\", url=...) first.", exitCode = 1)
        }
        val gen = snapshotGen.get()
        val inspectRaw = evalJsOnMain(PageSnapshot.buildInspectElementJs(id, gen))
        val info = PageSnapshot.parseInspection(inspectRaw)
        if (info.stale) {
            return BrowserExecutionResult("Error: Snapshot is out of date. Call browser(action=\"snapshot\") first.", exitCode = 1)
        }
        if (!info.found) {
            return BrowserExecutionResult("Error: Element [$id] not found. Call browser(action=\"snapshot\") to refresh.", exitCode = 1)
        }

        val currentUrl = _state.value.url
        val isExternal = BrowserPolicy.classifyUrl(currentUrl, activeWorkspaceDir).category == BrowserPolicy.UrlCategory.EXTERNAL
        if (info.isSensitive || (isExternal && submit)) {
            val what = info.label.ifBlank { "${info.tag}[$id]" }
            val reason = if (info.isSensitive) {
                "AI wants to type into a password or payment field (\"$what\"). Consider using Take over instead."
            } else {
                "AI wants to type into \"$what\" and submit the form on $currentUrl."
            }
            val approved = requestApproval?.invoke("browser type [$id] (submit=$submit)", reason) ?: false
            if (!approved) {
                return BrowserExecutionResult("User denied typing into [$id] \"$what\".", exitCode = 1)
            }
        }

        _state.update { it.copy(statusText = "AI is typing into [${id}]…") }
        val raw = evalJsOnMain(PageSnapshot.buildTypeJs(id, gen, text, submit))
        val decoded = PageSnapshot.decodeEvaluateJavascriptString(raw)
        val obj = decoded?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
        if (obj?.get("ok")?.jsonPrimitive?.booleanOrNull != true) {
            val err = obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "Type failed."
            return BrowserExecutionResult("Error: $err", exitCode = 1)
        }
        if (submit) {
            delay(500L)
            pendingLoad?.let { d ->
                if (!d.isCompleted) runCatching { withTimeout(8_000L) { d.await() } }
            }
        } else {
            delay(200L)
        }
        val snap = takeSnapshotInternal()
        _state.update { it.copy(statusText = if (submit) "Submitted form" else "Typed into [$id]") }
        return BrowserExecutionResult("Typed into [$id]${if (submit) " and submitted" else ""}.\n\n$snap")
    }

    private suspend fun execPress(key: String): BrowserExecutionResult {
        if (webView == null) {
            return BrowserExecutionResult("Error: No page is open.", exitCode = 1)
        }
        _state.update { it.copy(statusText = "AI pressed $key") }
        val raw = evalJsOnMain(PageSnapshot.buildPressKeyJs(key))
        val decoded = PageSnapshot.decodeEvaluateJavascriptString(raw)
        delay(250L)
        return BrowserExecutionResult("Pressed key '$key': ${decoded ?: "ok"}")
    }

    private suspend fun execScroll(direction: String, amountPx: Int): BrowserExecutionResult {
        if (webView == null) {
            return BrowserExecutionResult("Error: No page is open.", exitCode = 1)
        }
        _state.update { it.copy(statusText = "AI scrolled $direction") }
        evalJsOnMain(PageSnapshot.buildScrollJs(direction, amountPx))
        delay(200L)
        val snap = takeSnapshotInternal()
        return BrowserExecutionResult("Scrolled $direction.\n\n$snap")
    }

    private suspend fun execHistoryNav(back: Boolean): BrowserExecutionResult {
        val wv = webView ?: return BrowserExecutionResult("Error: No page is open.", exitCode = 1)
        val canNav = withContext(Dispatchers.Main) {
            if (back) wv.canGoBack() else wv.canGoForward()
        }
        if (!canNav) {
            return BrowserExecutionResult("Cannot go ${if (back) "back" else "forward"}: no history entry.", exitCode = 1)
        }
        val d = CompletableDeferred<Unit>()
        pendingLoad = d
        withContext(Dispatchers.Main) {
            if (back) wv.goBack() else wv.goForward()
        }
        runCatching { withTimeout(10_000L) { d.await() } }
        delay(300L)
        return BrowserExecutionResult(takeSnapshotInternal())
    }

    private suspend fun execReload(): BrowserExecutionResult {
        val wv = webView ?: return BrowserExecutionResult("Error: No page is open.", exitCode = 1)
        val d = CompletableDeferred<Unit>()
        pendingLoad = d
        withContext(Dispatchers.Main) { wv.reload() }
        runCatching { withTimeout(10_000L) { d.await() } }
        delay(300L)
        return BrowserExecutionResult(takeSnapshotInternal())
    }

    private suspend fun execEval(js: String): BrowserExecutionResult {
        if (webView == null) {
            return BrowserExecutionResult("Error: No page is open.", exitCode = 1)
        }
        val err = BrowserPolicy.validateEvalScript(js)
        if (err != null) return BrowserExecutionResult("Error: $err", exitCode = 1)
        _state.update { it.copy(statusText = "AI is evaluating JS…") }
        val raw = evalJsOnMain(PageSnapshot.buildSafeEvalJs(js))
        val decoded = PageSnapshot.decodeEvaluateJavascriptString(raw)
        val obj = decoded?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
        return if (obj?.get("ok")?.jsonPrimitive?.booleanOrNull == true) {
            val res = obj["result"]?.jsonPrimitive?.contentOrNull ?: "undefined"
            BrowserExecutionResult(
                BrowserPolicy.wrapUntrustedOutput(_state.value.url, _state.value.title, "JS result:\n$res"),
            )
        } else {
            val e = obj?.get("error")?.jsonPrimitive?.contentOrNull ?: "eval failed"
            BrowserExecutionResult("Error: JS eval failed: $e", exitCode = 1)
        }
    }

    private fun execConsole(): BrowserExecutionResult {
        val list = synchronized(consoleLock) { consoleEntries.toList() }
        if (list.isEmpty()) {
            return BrowserExecutionResult("Console log is clean (no errors or warnings recorded).")
        }
        val formatted = buildString {
            appendLine("Recent browser console & network entries (${list.size}):")
            for (e in list.takeLast(50)) {
                append("[${e.level}] ${e.message}")
                if (e.source.isNotBlank()) append(" (${e.source})")
                appendLine()
            }
        }
        return BrowserExecutionResult(
            BrowserPolicy.wrapUntrustedOutput(_state.value.url, _state.value.title, formatted),
        )
    }

    private suspend fun execWait(ms: Int?, text: String?): BrowserExecutionResult {
        if (webView == null) {
            return BrowserExecutionResult("Error: No page is open.", exitCode = 1)
        }
        if (text != null) {
            _state.update { it.copy(statusText = "Waiting for \"$text\"…") }
            val deadline = System.currentTimeMillis() + (ms ?: 8_000).coerceIn(500, BrowserTool.MAX_WAIT_MS)
            while (System.currentTimeMillis() < deadline) {
                val res = PageSnapshot.decodeEvaluateJavascriptString(
                    evalJsOnMain(PageSnapshot.buildTextCheckJs(text)),
                )
                if (res == "true") {
                    val snap = takeSnapshotInternal()
                    return BrowserExecutionResult("Found text \"$text\".\n\n$snap")
                }
                delay(350L)
            }
            return BrowserExecutionResult("Timed out waiting for text \"$text\".", exitCode = 1)
        }
        val waitMs = (ms ?: 1000).coerceIn(100, BrowserTool.MAX_WAIT_MS)
        _state.update { it.copy(statusText = "Waiting ${waitMs}ms…") }
        delay(waitMs.toLong())
        return BrowserExecutionResult("Waited ${waitMs}ms.")
    }

    private suspend fun execScreenshot(fullPage: Boolean, supportsVision: Boolean): BrowserExecutionResult {
        if (webView == null) {
            return BrowserExecutionResult("Error: No page is open.", exitCode = 1)
        }
        _state.update { it.copy(statusText = "AI is taking screenshot…") }
        val snap = takeSnapshotInternal()
        if (!supportsVision) {
            return BrowserExecutionResult(
                "Note: The currently selected model does not support vision images; returning text snapshot instead.\n\n$snap",
            )
        }
        val dataUrl = captureScreenshotDataUrl(fullPage)
            ?: return BrowserExecutionResult(
                "Screenshot capture failed (WebView not laid out yet); returning text snapshot instead.\n\n$snap",
                exitCode = 1,
            )
        _state.update { it.copy(lastScreenshotDataUrl = dataUrl, statusText = "Captured screenshot") }
        return BrowserExecutionResult(
            text = "Screenshot captured (${if (fullPage) "full page" else "viewport"}) and attached to the next message.\n\n$snap",
            screenshotDataUrl = dataUrl,
        )
    }

    private suspend fun captureScreenshotDataUrl(fullPage: Boolean): String? = withContext(Dispatchers.Main) {
        val wv = webView ?: return@withContext null
        ensureMeasuredForHeadless(wv)
        val width = wv.width.coerceAtLeast(1)
        val rawHeight = if (fullPage) {
            val contentH = (wv.contentHeight * wv.resources.displayMetrics.density).toInt()
            contentH.coerceIn(wv.height.coerceAtLeast(1), 3200)
        } else {
            wv.height.coerceAtLeast(1)
        }
        runCatching {
            val bmp = Bitmap.createBitmap(width, rawHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            if (fullPage) {
                val oldY = wv.scrollY
                wv.scrollTo(0, 0)
                wv.draw(canvas)
                wv.scrollTo(0, oldY)
            } else {
                canvas.translate(0f, -wv.scrollY.toFloat())
                wv.draw(canvas)
            }
            // Scale down to max 960px wide to keep token & bandwidth cost reasonable
            val maxW = 960
            val finalBmp = if (bmp.width > maxW) {
                val scale = maxW.toFloat() / bmp.width.toFloat()
                val scaled = Bitmap.createScaledBitmap(bmp, maxW, (bmp.height * scale).toInt().coerceAtLeast(1), true)
                bmp.recycle()
                scaled
            } else bmp
            val out = ByteArrayOutputStream()
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 72, out)
            finalBmp.recycle()
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        }.getOrNull()
    }

    private suspend fun takeSnapshotInternal(): String {
        val gen = snapshotGen.incrementAndGet()
        val raw = evalJsOnMain(PageSnapshot.buildSnapshotJs(gen))
        return PageSnapshot.formatSnapshot(raw)
    }

    private suspend fun evalJsOnMain(script: String): String? = withContext(Dispatchers.Main) {
        val wv = webView ?: return@withContext null
        val deferred = CompletableDeferred<String?>()
        wv.evaluateJavascript(script) { value ->
            if (!deferred.isCompleted) deferred.complete(value)
        }
        withTimeout(10_000L) { deferred.await() }
    }

    private fun ensureMeasuredForHeadless(wv: WebView) {
        if (wv.width > 0 && wv.height > 0) return
        val w = 1080
        val h = 1920
        wv.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        wv.layout(0, 0, w, h)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun getOrCreateWebViewOnMain(): WebView {
        webView?.let { return it }
        val wv = WebView(appContext).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = false
                allowFileAccess = true
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                loadsImagesAutomatically = true
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    safeBrowsingEnabled = true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    val check = BrowserPolicy.classifyUrl(target, activeWorkspaceDir)
                    if (!check.isAllowedScheme) {
                        appendConsole("NET_ERROR", "Blocked navigation to $target: ${check.reason}")
                        return true
                    }
                    // Invalidate snapshot on top-level navigation
                    if (request?.isForMainFrame == true) {
                        snapshotGen.incrementAndGet()
                    }
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    snapshotGen.incrementAndGet()
                    _state.update {
                        it.copy(
                            isActive = true,
                            url = url ?: it.url,
                            isLoading = true,
                            progress = 10,
                            canGoBack = view?.canGoBack() == true,
                            canGoForward = view?.canGoForward() == true,
                        )
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    _state.update {
                        it.copy(
                            isActive = true,
                            url = url ?: it.url,
                            title = view?.title?.takeIf { t -> t.isNotBlank() } ?: it.title,
                            isLoading = false,
                            progress = 100,
                            canGoBack = view?.canGoBack() == true,
                            canGoForward = view?.canGoForward() == true,
                        )
                    }
                    pendingLoad?.let { if (!it.isCompleted) it.complete(Unit) }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    val msg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        "${error?.description} (code ${error?.errorCode})"
                    } else {
                        "Load error"
                    }
                    appendConsole("NET_ERROR", msg, request?.url?.toString().orEmpty())
                    if (request?.isForMainFrame == true) {
                        pendingLoad?.let { if (!it.isCompleted) it.complete(Unit) }
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    val code = errorResponse?.statusCode ?: return
                    if (code >= 400) {
                        appendConsole("NET_ERROR", "HTTP $code ${errorResponse.reasonPhrase.orEmpty()}", request?.url?.toString().orEmpty())
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    _state.update { it.copy(progress = newProgress, isLoading = newProgress < 100) }
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) {
                        _state.update { it.copy(title = title) }
                    }
                }

                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    if (consoleMessage != null) {
                        val lvl = when (consoleMessage.messageLevel()) {
                            ConsoleMessage.MessageLevel.ERROR -> "ERROR"
                            ConsoleMessage.MessageLevel.WARNING -> "WARN"
                            else -> "LOG"
                        }
                        val src = consoleMessage.sourceId()?.let { "$it:${consoleMessage.lineNumber()}" }.orEmpty()
                        appendConsole(lvl, consoleMessage.message().orEmpty(), src)
                    }
                    return true
                }
            }
        }
        webView = wv
        return wv
    }

    private fun appendConsole(level: String, message: String, source: String = "") {
        var errorCount = 0
        synchronized(consoleLock) {
            if (consoleEntries.size >= MAX_CONSOLE_ENTRIES) consoleEntries.removeFirst()
            consoleEntries.addLast(BrowserConsoleEntry(level = level, message = message.take(500), source = source.take(120)))
            errorCount = consoleEntries.count { it.level == "ERROR" || it.level == "NET_ERROR" }
        }
        _state.update { it.copy(consoleErrorCount = errorCount) }
    }

    private fun clearConsoleEntries() {
        synchronized(consoleLock) {
            consoleEntries.clear()
        }
    }

    companion object {
        private const val ACTION_TIMEOUT_MS = 30_000L
        private const val MAX_CONSOLE_ENTRIES = 80
    }
}
