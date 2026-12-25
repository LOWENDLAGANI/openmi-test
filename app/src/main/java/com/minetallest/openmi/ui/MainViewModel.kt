package com.minetallest.openmi.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.minetallest.openmi.OpenmiApp
import com.minetallest.openmi.agent.PendingCommandApproval
import com.minetallest.openmi.agent.PendingUserQuestion
import com.minetallest.openmi.data.*
import com.minetallest.openmi.termux.BootstrapState
import com.minetallest.openmi.termux.DevPackState
import com.minetallest.openmi.termux.OpenmiTerminalService
import com.minetallest.openmi.update.AppReleaseInfo
import com.minetallest.openmi.update.UpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

enum class MainTab { CHAT, TERMINAL, WORKSPACE, SETTINGS }
enum class OverlayScreen { NONE, PLANS, RECEIPT, ADMIN, ABOUT, LIVE_VIEW, SKILLS, MCP }
enum class H { LIGHT, MEDIUM, HEAVY, SELECTION, SUCCESS, WARNING, ERROR }

private val HAPTICS = mapOf(
    H.SELECTION to (longArrayOf(0, 30) to intArrayOf(0, 120)),
    H.LIGHT to (longArrayOf(0, 50) to intArrayOf(0, 110)),
    H.MEDIUM to (longArrayOf(0, 43) to intArrayOf(0, 180)),
    H.HEAVY to (longArrayOf(0, 60) to intArrayOf(0, 255)),
    H.SUCCESS to (longArrayOf(0, 35, 65, 21) to intArrayOf(0, 250, 0, 180)),
    H.WARNING to (longArrayOf(0, 30, 40, 30) to intArrayOf(0, 255, 0, 255)),
    H.ERROR to (longArrayOf(0, 27, 45, 50) to intArrayOf(0, 120, 0, 250)),
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as OpenmiApp
    private val vib: Vibrator? by lazy {
        if (Build.VERSION.SDK_INT >= 31) {
            app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }
    private val vibExec = Executors.newSingleThreadExecutor { r -> Thread(r, "openmi-haptic").apply { isDaemon = true } }
    @Volatile
    private var lastVibAt = 0L
    private var toastJob: Job? = null
    val store = app.settingsStore
    val skillsStore = app.skillsStore
    val checkpointManager = app.checkpointManager
    val mcpManager = app.mcpManager
    val paths = app.paths
    val bootstrap = app.bootstrapManager
    val shellEngine = app.shellEngine
    val toolExecutor = app.toolExecutor
    val browserController = app.browserController
    val api = app.api
    val updater = app.updater
    val agentController = app.agentController

    val settings: StateFlow<AppSettings> = store.settings
    val skills: StateFlow<List<SavedSkill>> = skillsStore.skills
    val mcpStatuses: StateFlow<List<com.minetallest.openmi.agent.McpServerRuntimeStatus>> = mcpManager.statuses
    val turnSnapshots: StateFlow<List<com.minetallest.openmi.agent.TurnChatSnapshot>> = agentController.turnSnapshots
    val session: StateFlow<AuthSession> = store.session
    val conversations: StateFlow<List<ChatConversation>> = store.conversations
    val bootstrapState: StateFlow<BootstrapState> = bootstrap.state
    val devPackState: StateFlow<DevPackState> = bootstrap.devPackState
    val adminPassphrase: StateFlow<String> = store.adminPassphrase
    val updateState: StateFlow<UpdateState> = updater.state

    val snackbar = SnackbarHostState()

    var currentTab by mutableStateOf(MainTab.CHAT)
    var overlay by mutableStateOf(OverlayScreen.NONE)
    var navShown by mutableStateOf(true)
    var showPaletteMaker by mutableStateOf(false)
    var showHistorySheet by mutableStateOf(false)
    var showModelSheet by mutableStateOf(false)
    var showEffortSheet by mutableStateOf(false)
    var showByokSheet by mutableStateOf(false)
    var showBindAccountSheet by mutableStateOf(false)
    var showLinuxSetup by mutableStateOf(false)
    var showUpdateSheet by mutableStateOf(false)
    var showAccountSheet by mutableStateOf(false)
    var showSearchSheet by mutableStateOf(false)
    var showDiffDialog by mutableStateOf(false)
    var showRewindDialog by mutableStateOf(false)
    var discoveredProjectSkills by mutableStateOf<List<DiscoveredProjectSkill>>(emptyList())
    var customHelperAgents by mutableStateOf<List<com.minetallest.openmi.agent.CustomHelperAgent>>(emptyList())
    var loadedProjectRuleFile by mutableStateOf<String?>(null)
    var showNotificationsSheet by mutableStateOf(false)
    var showAdminUnlockDialog by mutableStateOf(false)
    var showSwarmSheet by mutableStateOf(false)
    var showBrowserSheet by mutableStateOf(false)
    var liveViewFocusAgent by mutableStateOf<String?>(null)

    fun openBrowserSheet() {
        haptic(H.LIGHT)
        showBrowserSheet = true
    }

    fun closeBrowserSession() {
        showBrowserSheet = false
        viewModelScope.launch {
            browserController.closeSession()
        }
    }

    fun clearBrowserData() {
        viewModelScope.launch {
            browserController.clearBrowserData()
            showToast("Browser cookies, cache & history cleared")
        }
    }

    fun syncLiveViewForActiveWorkspace() {
        val workspaceDir = activeWorkspaceDir()
        val conv = activeConversation()
        viewModelScope.launch(Dispatchers.IO) {
            agentController.liveViewController.hydrateFromHistoryOrWorkspace(workspaceDir, conv)
        }
    }

    fun openLiveView(agentName: String? = null) {
        liveViewFocusAgent = agentName
        showSwarmSheet = false
        syncLiveViewForActiveWorkspace()
        overlay = OverlayScreen.LIVE_VIEW
    }

    fun postSwarmUserNote(note: String) {
        val clean = note.trim()
        if (clean.isEmpty()) return
        agentController.swarmController.postToBoard(
            author = "user",
            content = clean,
            kind = com.minetallest.openmi.agent.SwarmPostKind.USER,
        )
        haptic(H.LIGHT)
    }
    var pendingCommandApproval by mutableStateOf<PendingCommandApproval?>(agentController.pendingCommandApproval.value)
        private set

    fun resolveCommandApproval(approved: Boolean, alwaysApprove: Boolean = false) {
        if (approved && alwaysApprove) {
            updateSettings { it.copy(autoApproveCommands = true) }
            showToast("Auto-approve enabled · change anytime in Settings")
        }
        agentController.resolveCommandApproval(approved)
    }

    var pendingUserQuestion by mutableStateOf<PendingUserQuestion?>(agentController.pendingUserQuestion.value)
        private set

    fun resolveUserQuestion(answer: String?) {
        agentController.resolveUserQuestion(answer)
    }

    private var logoTapCount = 0
    private var lastLogoTapMs = 0L

    var pendingChatDraft by mutableStateOf("")
    var workspaceRefreshTick by mutableStateOf(0)

    // Auth UI state
    var authBusy by mutableStateOf(false)
    var authError by mutableStateOf<String?>(null)
    var authNotice by mutableStateOf<String?>(null)

    // Account Binding UI state
    var bindAccountBusy by mutableStateOf(false)
    var bindAccountError by mutableStateOf<String?>(null)
    var bindAccountNotice by mutableStateOf<String?>(null)

    // Account, Credits, Models, Plans, Notices, Notifications
    var credits by mutableStateOf(CreditStatus())
        private set
    var models by mutableStateOf<List<ModelInfo>>(defaultFallbackModels())
        private set
    var pendingDataConsentModel by mutableStateOf<ModelInfo?>(null)
        private set
    var pendingDataConsentPrompt by mutableStateOf<String?>(null)
        private set
    var dataConsentSaving by mutableStateOf(false)
        private set
    var dataConsentError by mutableStateOf<String?>(null)
        private set
    var paymentsOverview by mutableStateOf(PaymentsOverview())
        private set
    var activePaymentIntent by mutableStateOf<PaymentIntentInfo?>(null)
        private set
    var awaitingCheckoutReturn by mutableStateOf(false)
    var selectedPlanDeepLink by mutableStateOf<String?>(null)
    var pendingPostAuthOverlay by mutableStateOf<OverlayScreen?>(null)
        private set
    var pendingPostAuthPlanId by mutableStateOf<String?>(null)
        private set
    var fxRates by mutableStateOf<Map<String, Double>>(CurrencyManager.FALLBACK_RATES_MYR)
        private set
    var fxRatesLive by mutableStateOf(false)
        private set
    private var fxLastFetchMs: Long = 0L
    var receiptUploadBusy by mutableStateOf(false)
        private set
    var receiptCaptchaEnabled by mutableStateOf(false)
        private set
    var userProviders by mutableStateOf<List<UserProviderInfo>>(emptyList())
        private set
    var announcements by mutableStateOf<List<Announcement>>(emptyList())
        private set
    var userNotifications by mutableStateOf<List<AppNotification>>(emptyList())
        private set
    val unreadNotificationsCount: Int get() = userNotifications.count { !it.isRead }
    var isRefreshingAccount by mutableStateOf(false)
        private set

    // Chat state (mirrored from Application-scoped OpenmiAgentController)
    var activeConversationId by mutableStateOf(agentController.activeConversationId.value)
        private set
    var isAgentRunning by mutableStateOf(agentController.isRunning.value)
        private set
    var activeTodos by mutableStateOf(agentController.activeTodos.value)
        private set
    // Small non-blocking UI sign shown after automatic context compaction (never asks the user).
    var autoCompactNotice by mutableStateOf<String?>(null)
        private set
    private var autoCompactNoticeJob: Job? = null
    var pendingChatAttachments by mutableStateOf<List<ChatAttachment>>(emptyList())
        private set
    var isPreparingAttachment by mutableStateOf(false)
        private set

    // Terminal service binding
    private val _terminalService = MutableStateFlow<OpenmiTerminalService?>(null)
    val terminalService: StateFlow<OpenmiTerminalService?> = _terminalService.asStateFlow()

    // Admin Panel state
    var hasAdminAccess by mutableStateOf(false)
        private set
    var adminBackendMissing by mutableStateOf(false)
        private set
    var adminBusy by mutableStateOf(false)
        private set
    var adminDashboard by mutableStateOf<AdminDashboardStats?>(null)
        private set
    var adminUsers by mutableStateOf<List<AdminUserRow>>(emptyList())
        private set
    var adminAppSettings by mutableStateOf<AdminAppSettings?>(null)
        private set
    var adminAnnouncements by mutableStateOf<List<Announcement>>(emptyList())
        private set
    var adminNotifications by mutableStateOf<List<AppNotification>>(emptyList())
        private set
    var adminAuditLogs by mutableStateOf<List<AdminAuditLog>>(emptyList())
        private set
    var selectedUserLedger by mutableStateOf<List<AdminLedgerEntry>>(emptyList())
        private set
    var adminSimWebhookBusy by mutableStateOf(false)
        private set
    var adminSimWebhookResult by mutableStateOf<String?>(null)
        private set

    init {
        bootstrap.checkStatus()
        bootstrap.resumeBackgroundDevPackIfNeeded()
        if (settings.value.activeWorkspacePath.isBlank()) {
            store.updateSettings { it.copy(activeWorkspacePath = paths.projectsDir.absolutePath) }
        }
        val initialConv = agentController.ensureActiveConversation(activeWorkspaceDir().absolutePath)
        activeConversationId = initialConv.id
        viewModelScope.launch {
            agentController.activeConversationId.collect { id ->
                if (id.isNotBlank()) activeConversationId = id
            }
        }
        viewModelScope.launch {
            agentController.isRunning.collect { running ->
                isAgentRunning = running
            }
        }
        viewModelScope.launch {
            agentController.activeTodos.collect { todos ->
                activeTodos = todos
            }
        }
        viewModelScope.launch {
            agentController.pendingCommandApproval.collect { pending ->
                val isNew = pending != null && pending !== pendingCommandApproval
                pendingCommandApproval = pending
                if (isNew && agentController.isAppInForeground.value) {
                    haptic(H.WARNING)
                }
            }
        }
        viewModelScope.launch {
            agentController.pendingUserQuestion.collect { pending ->
                val isNew = pending != null && pending !== pendingUserQuestion
                pendingUserQuestion = pending
                if (isNew && agentController.isAppInForeground.value) {
                    haptic(H.MEDIUM)
                }
            }
        }
        viewModelScope.launch {
            agentController.turnUsageEvents.collect { done ->
                applyTurnUsage(done)
            }
        }
        viewModelScope.launch {
            agentController.runFinishedEvents.collect { ev ->
                agentController.consumePendingAccountRefresh()
                if (ev.wasCancelled) {
                    // Give the server's abort handler a moment to commit partial turn usage before fetching credits.
                    delay(700)
                    refreshCreditsOnly()
                } else {
                    refreshAccountData()
                }
                if (ev.conversationId.isNotBlank()) {
                    autoCompactConversationIfNeeded(
                        convId = ev.conversationId,
                        announce = ev.conversationId == activeConversationId,
                    )
                }
            }
        }
        refreshFxRates()
        if (session.value.isSignedIn) {
            agentController.consumePendingAccountRefresh()
            refreshAccountData()
        }
        if (settings.value.autoCheckUpdates) {
            checkForUpdates(manual = false)
        }
        viewModelScope.launch {
            while (true) {
                delay(60_000L)
                if (session.value.isSignedIn) {
                    runCatching { syncUserNotifications(validAccessToken()) }
                }
            }
        }
    }

    fun checkForUpdates(manual: Boolean = true) {
        viewModelScope.launch {
            val found = updater.checkForUpdates(
                autoDownloadOnWifi = settings.value.autoDownloadOnWifi,
                silent = !manual,
            )
            if (manual) {
                when (val st = updater.state.value) {
                    is UpdateState.ReadyToInstall -> {
                        showUpdateSheet = true
                        showToast("Openmi ${st.release.versionTag} is ready to install")
                    }
                    is UpdateState.Available -> {
                        showUpdateSheet = true
                    }
                    is UpdateState.UpToDate -> {
                        showToast("Openmi v${st.checkedVersion} is up to date")
                    }
                    is UpdateState.Error -> {
                        showErrorToast("Update check failed: ${st.message}", "update check")
                    }
                    else -> if (found != null) showUpdateSheet = true
                }
            }
        }
    }

    fun downloadUpdate(release: AppReleaseInfo) {
        viewModelScope.launch {
            updater.downloadRelease(release)
                .onSuccess {
                    haptic(H.SUCCESS)
                    showToast("Update ${release.versionTag} downloaded — tap Install")
                }
                .onFailure { err ->
                    haptic(H.ERROR)
                    showErrorToast(err.message ?: "Download failed", "update download")
                }
        }
    }

    fun openPromptInChat(prompt: String, autoSend: Boolean = false) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        currentTab = MainTab.CHAT
        overlay = OverlayScreen.NONE
        if (autoSend && !isAgentRunning && session.value.isSignedIn) {
            sendMessage(clean)
        } else {
            pendingChatDraft = if (pendingChatDraft.isBlank()) clean else "$pendingChatDraft\n\n$clean"
        }
    }

    fun handleShortcut(target: String) {
        overlay = OverlayScreen.NONE
        when (target) {
            "new_chat" -> {
                createNewConversation()
                currentTab = MainTab.CHAT
            }
            "terminal" -> {
                currentTab = MainTab.TERMINAL
            }
            "files" -> {
                currentTab = MainTab.WORKSPACE
            }
            "updates" -> {
                currentTab = MainTab.SETTINGS
                checkForUpdates(manual = true)
            }
            else -> currentTab = MainTab.CHAT
        }
    }

    fun importFilesToWorkspace(uris: List<Uri>, targetDir: File = activeWorkspaceDir()) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val imported = WorkspaceTransfer.importUrisIntoDir(app, uris, targetDir)
            if (imported.isNotEmpty()) {
                workspaceRefreshTick++
                haptic(H.SUCCESS)
                val label = if (imported.size == 1) imported.first().name else "${imported.size} files"
                showToast("Imported $label into ${targetDir.name}")
            } else {
                showToast("Could not import selected file(s)")
            }
        }
    }

    fun exportWorkspaceToZip(destUri: Uri, sourceDir: File = activeWorkspaceDir()) {
        viewModelScope.launch {
            runCatching { WorkspaceTransfer.exportDirToZip(app, sourceDir, destUri) }
                .onSuccess { count ->
                    haptic(H.SUCCESS)
                    showToast("Backed up $count file(s) from ${sourceDir.name}")
                }
                .onFailure { err ->
                    haptic(H.ERROR)
                    showErrorToast(err.message ?: "Workspace backup failed", "workspace backup")
                }
        }
    }

    fun restoreWorkspaceFromZip(zipUri: Uri, targetDir: File = activeWorkspaceDir()) {
        viewModelScope.launch {
            runCatching { WorkspaceTransfer.restoreZipIntoDir(app, zipUri, targetDir) }
                .onSuccess { count ->
                    workspaceRefreshTick++
                    haptic(H.SUCCESS)
                    showToast("Restored $count file(s) into ${targetDir.name}")
                }
                .onFailure { err ->
                    haptic(H.ERROR)
                    showErrorToast(err.message ?: "Restore failed", "workspace restore")
                }
        }
    }

    fun haptic(h: H) {
        if (!settings.value.hapticEnabled) return
        val now = SystemClock.elapsedRealtime()
        if ((h == H.SELECTION || h == H.LIGHT) && now - lastVibAt < 40L) return
        lastVibAt = now
        val (t, a) = HAPTICS.getValue(h)
        val buzz = {
            runCatching {
                val v = vib ?: return@runCatching
                if (Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(VibrationEffect.createWaveform(t, a, -1))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(t.sum())
                }
            }
            Unit
        }
        vibExec.execute(buzz)
    }

    fun showToast(msg: String, ms: Long = 3200L, action: String? = null, onAction: () -> Unit = {}) {
        toastJob?.cancel()
        snackbar.currentSnackbarData?.dismiss()
        toastJob = viewModelScope.launch {
            withTimeoutOrNull(ms) {
                if (snackbar.showSnackbar(msg, action, withDismissAction = action == null, duration = SnackbarDuration.Indefinite) == SnackbarResult.ActionPerformed) {
                    onAction()
                }
            }
            snackbar.currentSnackbarData?.dismiss()
        }
    }

    fun reportError(message: String, context: String = "chat") {
        val safeMessage = message.take(500)
        if (safeMessage.isBlank()) return
        viewModelScope.launch {
            try {
                val notified = api.reportError(safeMessage, context)
                showToast(
                    if (notified) "Error report sent. Openmi has been notified."
                    else "Report saved, but operator email notification was not delivered.",
                )
            } catch (err: Exception) {
                showToast(
                    "Could not send error report: ${err.message ?: "Network error"}",
                    ms = 10_000L,
                    action = "Retry",
                ) {
                    reportError(safeMessage, context)
                }
            }
        }
    }

    fun showErrorToast(message: String, context: String = "app") {
        showToast(message, ms = 10_000L, action = "Report") {
            reportError(message, context)
        }
    }

    fun onLogoTap() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLogoTapMs > 2500L) {
            logoTapCount = 0
        }
        lastLogoTapMs = now
        logoTapCount++
        if (logoTapCount >= 10) {
            logoTapCount = 0
            haptic(H.SUCCESS)
            if (hasAdminAccess) {
                loadAdminAll()
                overlay = OverlayScreen.ADMIN
            } else {
                showAdminUnlockDialog = true
            }
        }
    }

    fun back(): Boolean {
        if (showAdminUnlockDialog) { showAdminUnlockDialog = false; return true }
        if (showNotificationsSheet) { showNotificationsSheet = false; return true }
        if (showSearchSheet) { showSearchSheet = false; return true }
        if (showAccountSheet) { showAccountSheet = false; return true }
        if (showUpdateSheet) { showUpdateSheet = false; return true }
        if (showPaletteMaker) { showPaletteMaker = false; return true }
        if (showHistorySheet) { showHistorySheet = false; return true }
        if (showEffortSheet) { showEffortSheet = false; return true }
        if (showModelSheet) { showModelSheet = false; return true }
        if (showByokSheet) { showByokSheet = false; return true }
        if (showBindAccountSheet) { showBindAccountSheet = false; return true }
        if (overlay != OverlayScreen.NONE) { overlay = OverlayScreen.NONE; return true }
        if (currentTab != MainTab.CHAT) { currentTab = MainTab.CHAT; return true }
        return false
    }

    fun attachTerminalService(service: OpenmiTerminalService) {
        _terminalService.value = service
        service.setWakeLock(settings.value.terminalKeepAwake)
        service.ensureDefaultSession()
    }

    fun detachTerminalService() {
        _terminalService.value = null
    }

    // ==================== On-Device Linux Setup ====================

    fun installBootstrap(
        customUrl: String? = null,
        installDevPack: Boolean = true,
    ) {
        viewModelScope.launch {
            val res = bootstrap.installBootstrap(
                customUrl = customUrl,
                installDevPack = installDevPack,
                shellEngine = shellEngine,
            )
            res.onSuccess {
                store.updateSettings {
                    it.copy(
                        linuxSetupCompleted = paths.isNativeTermuxInstalled,
                        installedLinuxDistro = "termux",
                    )
                }
                showLinuxSetup = !paths.isNativeTermuxInstalled
                haptic(H.SUCCESS)
                val toastMsg = if (bootstrap.devPackState.value is DevPackState.Complete) {
                    "Native Termux Linux & AI Dev Pack are ready"
                } else {
                    "Termux core ready! Installing AI Dev Pack in background…"
                }
                showToast(toastMsg)
                _terminalService.value?.let { svc ->
                    svc.closeAllSessions()
                    svc.createSession(cwd = activeWorkspaceDir(ensureExists = true).absolutePath)
                }
            }.onFailure { err ->
                haptic(H.ERROR)
                showErrorToast(err.message ?: "Termux setup failed", "Termux setup")
            }
        }
    }

    fun retryAiDevPack(includeIgnored: Boolean = true) {
        if (!paths.isNativeTermuxInstalled) {
            openLinuxSetup()
            return
        }
        bootstrap.startBackgroundDevPackInstall(forceRetryIgnored = includeIgnored)
        showToast("Installing AI Dev Pack in background…")
    }

    fun dismissBootstrapWarning() {
        bootstrap.dismissWarning()
    }

    fun openLinuxSetup() {
        showLinuxSetup = true
    }

    fun resetBootstrap() {
        viewModelScope.launch {
            bootstrap.resetBootstrap()
            store.updateSettings {
                it.copy(
                    linuxSetupCompleted = false,
                    installedLinuxDistro = "",
                )
            }
            showLinuxSetup = true
            showToast("Linux environment removed. Reinstall required to continue.")
        }
    }

    // ==================== Auth ====================

    fun signIn(email: String, password: String) {
        if (email.isBlank() || password.isBlank()) {
            authError = "Enter both email and password."
            return
        }
        viewModelScope.launch {
            authBusy = true
            authError = null
            authNotice = null
            runCatching { api.signInWithPassword(email, password) }
                .onSuccess { s ->
                    store.saveSession(s)
                    refreshAccountData()
                    consumePostAuthDestination()
                }
                .onFailure { err ->
                    authError = err.message ?: "Sign-in failed."
                }
            authBusy = false
        }
    }

    fun signUp(email: String, password: String) {
        if (email.isBlank() || password.length < 6) {
            authError = "Enter a valid email and password (min 6 characters)."
            return
        }
        viewModelScope.launch {
            authBusy = true
            authError = null
            authNotice = null
            api.signUpWithPassword(email, password)
                .onSuccess { s ->
                    if (s != null && s.isSignedIn) {
                        store.saveSession(s)
                        refreshAccountData()
                        consumePostAuthDestination()
                        showToast("Welcome! 2,000,000 starter tokens ready.")
                    } else {
                        authNotice = "Verification email sent! Confirm your inbox, then sign in to claim your 2,000,000 free starter tokens."
                    }
                }
                .onFailure { err ->
                    authError = err.message ?: "Sign-up failed."
                }
            authBusy = false
        }
    }

    fun oauthUrl(provider: String): String {
        val started = api.buildOAuthAuthorizeUrl(provider)
        store.savePendingOAuth(started.pendingPkce)
        return started.authorizeUrl
    }

    fun handleOAuthCallback(uri: Uri) {
        viewModelScope.launch {
            val wasSignedIn = session.value.isSignedIn
            authBusy = true
            authError = null
            if (wasSignedIn) {
                bindAccountBusy = true
                bindAccountError = null
                bindAccountNotice = null
            }
            val pendingPkce = store.consumePendingOAuth()
            runCatching { api.handleOAuthCallback(uri, pendingPkce) }
                .onSuccess { s ->
                    if (s != null && s.isSignedIn) {
                        val existingRefresh = session.value.refreshToken
                        store.saveSession(
                            s.copy(
                                refreshToken = s.refreshToken.ifBlank { existingRefresh },
                            ),
                        )
                        refreshAccountData()
                        haptic(H.SUCCESS)
                        if (wasSignedIn) {
                            bindAccountNotice = "Account linked successfully."
                            showToast("Account bound successfully")
                        } else {
                            consumePostAuthDestination()
                            showToast("Signed in as ${s.email}")
                        }
                    } else if (wasSignedIn) {
                        // Some Supabase linking callbacks redirect without new tokens in fragment
                        refreshLinkedIdentities()
                        bindAccountNotice = "Account sync complete."
                        showToast("Account synced")
                    } else {
                        authError = "Could not complete OAuth sign-in."
                    }
                }
                .onFailure { err ->
                    val msg = err.message ?: "OAuth callback failed."
                    haptic(H.ERROR)
                    if (wasSignedIn) {
                        bindAccountError = msg
                        showToast(msg)
                    } else {
                        authError = msg
                    }
                }
            authBusy = false
            bindAccountBusy = false
        }
    }

    fun openBindAccountSheet() {
        bindAccountError = null
        bindAccountNotice = null
        showBindAccountSheet = true
        refreshLinkedIdentities()
    }

    fun refreshLinkedIdentities() {
        if (!session.value.isSignedIn) return
        viewModelScope.launch {
            bindAccountBusy = true
            runCatching {
                val token = validAccessToken()
                api.fetchCurrentUser(token)
            }.onSuccess { user ->
                store.saveSession(
                    session.value.copy(
                        email = user.email.ifBlank { session.value.email },
                        displayName = user.displayName.ifBlank { session.value.displayName },
                        role = user.role,
                        isAdmin = user.isAdmin,
                        identities = user.identities,
                    ),
                )
            }
            bindAccountBusy = false
        }
    }

    fun linkOAuthProvider(provider: String, onOpenUrl: (String) -> Unit) {
        viewModelScope.launch {
            bindAccountBusy = true
            bindAccountError = null
            bindAccountNotice = null
            runCatching {
                val token = validAccessToken()
                api.startLinkOAuthIdentity(token, provider)
            }.onSuccess { started ->
                store.savePendingOAuth(started.pendingPkce)
                bindAccountBusy = false
                onOpenUrl(started.authorizeUrl)
            }.onFailure { err ->
                bindAccountBusy = false
                haptic(H.ERROR)
                bindAccountError = err.message ?: "Could not start $provider account binding."
            }
        }
    }

    fun unlinkIdentity(identity: LinkedIdentity) {
        val currentIdentities = session.value.identities
        if (currentIdentities.size <= 1) {
            bindAccountError = "Keep at least one sign-in method linked to your account."
            return
        }
        if (identity.identityId.isBlank()) {
            bindAccountError = "Missing identity ID. Refresh and try again."
            return
        }
        viewModelScope.launch {
            bindAccountBusy = true
            bindAccountError = null
            bindAccountNotice = null
            runCatching {
                val token = validAccessToken()
                api.unlinkIdentity(token, identity.identityId)
                api.fetchCurrentUser(token)
            }.onSuccess { user ->
                store.saveSession(
                    session.value.copy(
                        email = user.email.ifBlank { session.value.email },
                        displayName = user.displayName.ifBlank { session.value.displayName },
                        role = user.role,
                        isAdmin = user.isAdmin,
                        identities = user.identities,
                    ),
                )
                haptic(H.SUCCESS)
                val label = identity.provider.replaceFirstChar { it.uppercase() }
                bindAccountNotice = "$label account unlinked."
                showToast("Unlinked $label")
            }.onFailure { err ->
                haptic(H.ERROR)
                bindAccountError = err.message ?: "Could not unlink account."
            }
            bindAccountBusy = false
        }
    }

    fun bindEmailPassword(email: String, password: String) {
        val cleanEmail = email.trim()
        val currentEmail = session.value.email.trim()
        val emailChanged = cleanEmail.isNotBlank() && !cleanEmail.equals(currentEmail, ignoreCase = true)
        if (cleanEmail.isBlank() && password.isBlank()) {
            bindAccountError = "Enter an email or password to bind."
            return
        }
        if (password.isNotBlank() && password.length < 6) {
            bindAccountError = "Password must be at least 6 characters."
            return
        }
        viewModelScope.launch {
            bindAccountBusy = true
            bindAccountError = null
            bindAccountNotice = null
            runCatching {
                val token = validAccessToken()
                api.updateUserCredentials(
                    accessToken = token,
                    email = if (emailChanged || currentEmail.isBlank()) cleanEmail.takeIf { it.isNotBlank() } else null,
                    password = password.takeIf { it.isNotBlank() },
                )
                api.fetchCurrentUser(token)
            }.onSuccess { user ->
                store.saveSession(
                    session.value.copy(
                        email = user.email.ifBlank { session.value.email },
                        displayName = user.displayName.ifBlank { session.value.displayName },
                        role = user.role,
                        isAdmin = user.isAdmin,
                        identities = user.identities,
                    ),
                )
                haptic(H.SUCCESS)
                bindAccountNotice = if (emailChanged) {
                    "Credentials saved! Check $cleanEmail to confirm your new email address."
                } else {
                    "Email & password bound to your account."
                }
                showToast("Email & password updated")
            }.onFailure { err ->
                haptic(H.ERROR)
                bindAccountError = err.message ?: "Could not bind email & password."
            }
            bindAccountBusy = false
        }
    }

    fun setReasoningEffort(effort: String) {
        val normalized = normalizeReasoningEffort(effort)
        store.updateSettings { it.copy(reasoningEffort = normalized) }
        haptic(H.SELECTION)
        showToast("Effort: ${reasoningEffortOption(normalized).label}")
    }

    fun signOut() {
        val tokenToRevoke = store.session.value.accessToken
        stopAgent()
        agentController.clearTodos()
        store.clearSession()
        store.saveAdminPassphrase("")
        if (tokenToRevoke.isNotBlank()) {
            viewModelScope.launch {
                api.logout(tokenToRevoke)
            }
        }
        hasAdminAccess = false
        adminBackendMissing = false
        showBindAccountSheet = false
        bindAccountError = null
        bindAccountNotice = null
        overlay = OverlayScreen.NONE
        credits = CreditStatus()
        paymentsOverview = PaymentsOverview()
        activePaymentIntent = null
        userProviders = emptyList()
        announcements = emptyList()
        userNotifications = emptyList()
        activeTodos = emptyList()
        adminDashboard = null
        adminUsers = emptyList()
        adminAppSettings = null
        adminAnnouncements = emptyList()
        adminNotifications = emptyList()
        adminAuditLogs = emptyList()
        selectedUserLedger = emptyList()
        showToast("Signed out")
    }

    private suspend fun validAccessToken(): String = agentController.validAccessToken()

    fun refreshAccountData() {
        if (!session.value.isSignedIn) return
        viewModelScope.launch {
            isRefreshingAccount = true
            runCatching {
                val token = validAccessToken()
                launch {
                    runCatching { api.fetchCredits(token) }.onSuccess { credits = it }
                }
                launch {
                    runCatching { api.fetchModels(token) }.onSuccess { list ->
                        if (list.isNotEmpty()) models = list
                    }
                }
                launch {
                    runCatching { api.fetchPayments(token) }.onSuccess { paymentsOverview = it }
                }
                launch {
                    runCatching { api.fetchProviders(token) }.onSuccess { userProviders = it }
                }
                launch {
                    runCatching { api.fetchAnnouncements(token) }.onSuccess { announcements = it }
                }
                launch {
                    runCatching { syncUserNotifications(token) }
                }
                launch {
                    val user = runCatching { api.fetchCurrentUser(token) }.getOrNull()
                    if (user != null) {
                        store.saveSession(
                            session.value.copy(
                                email = user.email.ifBlank { session.value.email },
                                displayName = user.displayName.ifBlank { session.value.displayName },
                                role = user.role,
                                isAdmin = user.isAdmin,
                                identities = user.identities,
                            ),
                        )
                    }
                    val remoteAdmin = runCatching { api.adminCheckAccess(token, adminPassphrase.value) }.getOrDefault(false)
                    hasAdminAccess = (user?.isAdmin == true) || session.value.isAdmin || remoteAdmin
                }
            }
            delay(250)
            isRefreshingAccount = false
        }
    }

    private suspend fun syncUserNotifications(token: String) {
        val uid = session.value.userId
        if (uid.isBlank()) return
        val fetched = api.fetchUserNotifications(token, uid)
        userNotifications = fetched
        val seen = settings.value.seenNotificationIds
        val newlyArrived = fetched.filter { !it.isRead && it.id !in seen }
        if (newlyArrived.isNotEmpty()) {
            // Post Android OS notification for up to 3 most recent unseen alerts
            newlyArrived.take(3).forEach { item ->
                OpenmiNotifications.show(app, item)
            }
            val updatedSeen = (seen + newlyArrived.map { it.id }).toList().takeLast(200).toSet()
            store.updateSettings { it.copy(seenNotificationIds = updatedSeen) }
        }
    }

    fun markNotificationRead(id: String) {
        userNotifications = userNotifications.map { if (it.id == id) it.copy(isRead = true) else it }
        viewModelScope.launch {
            runCatching {
                val uid = session.value.userId
                if (uid.isNotBlank()) api.markNotificationRead(validAccessToken(), uid, id)
            }
        }
    }

    fun markAllNotificationsRead() {
        val unreadIds = userNotifications.filter { !it.isRead }.map { it.id }
        if (unreadIds.isEmpty()) return
        userNotifications = userNotifications.map { it.copy(isRead = true) }
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                val uid = session.value.userId
                if (uid.isNotBlank()) {
                    unreadIds.forEach { id -> api.markNotificationRead(token, uid, id) }
                }
            }
        }
    }

    // ==================== Settings & Palettes ====================

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        store.updateSettings(transform)
        _terminalService.value?.setWakeLock(settings.value.terminalKeepAwake)
    }

    fun saveCustomPalette(cp: CustomPalette) {
        updateSettings { s ->
            val updated = s.customPalettes.filterNot { it.id == cp.id } + cp
            s.copy(customPalettes = updated, palette = cp.id, materialYouEnabled = false)
        }
        showToast("Applied palette '${cp.name}'")
    }

    fun dismissAnnouncement(id: String) {
        updateSettings { it.copy(dismissedAnnouncementIds = it.dismissedAnnouncementIds + id) }
    }

    // ==================== Plans, Multi-Currency, Receipt & SociaBuzz ====================

    fun activeCountry(): CountryCurrency {
        val manual = settings.value.selectedCountryCode.trim()
        val code = if (manual.isNotBlank()) manual else CurrencyManager.guessCountryFromDevice()
        return CurrencyManager.getCountry(code)
    }

    fun isCountryManual(): Boolean = settings.value.selectedCountryCode.isNotBlank()

    fun setCountryManual(iso2: String) {
        val clean = iso2.trim().uppercase()
        updateSettings { it.copy(selectedCountryCode = clean) }
    }

    fun resetCountryToAuto() {
        updateSettings { it.copy(selectedCountryCode = "") }
    }

    fun refreshFxRates(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && fxRatesLive && now - fxLastFetchMs < CurrencyManager.FX_TTL_MS) return
        viewModelScope.launch {
            val live = api.fetchLiveFxRatesMyr()
            if (live != null && live.isNotEmpty()) {
                fxRates = CurrencyManager.FALLBACK_RATES_MYR + live + ("MYR" to 1.0)
                fxRatesLive = true
                fxLastFetchMs = System.currentTimeMillis()
            }
        }
    }

    fun openPayDeepLink(planId: String?) {
        val cleanPlan = planId?.trim()?.takeIf { it in setOf("pass-15", "pass-30", "ultra-30", "wallet-topup") }
        if (!session.value.isSignedIn) {
            pendingPostAuthOverlay = OverlayScreen.PLANS
            pendingPostAuthPlanId = cleanPlan
            authNotice = if (cleanPlan != null) {
                "Sign in to continue to checkout for $cleanPlan."
            } else {
                "Sign in to view plans and checkout."
            }
            return
        }
        selectedPlanDeepLink = cleanPlan
        overlay = OverlayScreen.PLANS
        refreshAccountData()
    }

    fun openReceiptDeepLink(planId: String? = null) {
        val cleanPlan = planId?.trim()?.takeIf { it in setOf("pass-15", "pass-30", "ultra-30", "wallet-topup") }
        if (!session.value.isSignedIn) {
            pendingPostAuthOverlay = OverlayScreen.RECEIPT
            pendingPostAuthPlanId = cleanPlan
            authNotice = "Sign in to upload your proof of payment."
            return
        }
        selectedPlanDeepLink = cleanPlan
        overlay = OverlayScreen.RECEIPT
        refreshAccountData()
        refreshCaptchaConfig()
    }

    private fun consumePostAuthDestination() {
        val dest = pendingPostAuthOverlay ?: return
        val plan = pendingPostAuthPlanId
        pendingPostAuthOverlay = null
        pendingPostAuthPlanId = null
        selectedPlanDeepLink = plan
        overlay = dest
        if (dest == OverlayScreen.RECEIPT) {
            refreshCaptchaConfig()
        }
    }

    fun refreshCaptchaConfig() {
        viewModelScope.launch {
            receiptCaptchaEnabled = api.fetchCaptchaEnabled()
        }
    }

    fun uploadReceipt(
        planId: String,
        localAmount: Double,
        reference: String,
        rawNote: String,
        file: ReceiptFileDraft,
        turnstileToken: String = "",
        onSuccess: () -> Unit = {},
    ) {
        if (receiptUploadBusy) return
        if (!localAmount.isFinite() || localAmount <= 0.0) {
            showToast("Please enter a valid payment amount greater than 0.")
            return
        }
        if (reference.isBlank()) {
            showToast("Please enter your SociaBuzz transaction reference.")
            return
        }
        if (file.sizeBytes > 5L * 1024L * 1024L) {
            showToast("Receipt file must be 5 MB or smaller.")
            return
        }

        val country = activeCountry()
        val convUnit = CurrencyManager.convertFromMyr(1.0, country.currency, fxRates)
        val activeCurr = convUnit.currency
        val amountMyr = kotlin.math.round(CurrencyManager.convertToMyr(localAmount, activeCurr, fxRates) * 100.0) / 100.0
        val cleanNote = rawNote.trim()
        val noteWithCurrency = if (activeCurr == "MYR") {
            cleanNote
        } else {
            val tag = "[Paid ${CurrencyManager.formatMoney(localAmount, activeCurr)}]"
            if (cleanNote.isBlank()) tag else "$tag $cleanNote"
        }.take(500)

        viewModelScope.launch {
            receiptUploadBusy = true
            runCatching {
                val token = validAccessToken()
                api.uploadPaymentReceipt(
                    accessToken = token,
                    planId = planId,
                    amountMyr = amountMyr,
                    reference = reference.trim(),
                    note = noteWithCurrency,
                    fileName = file.displayName,
                    mimeType = file.mimeType,
                    fileBytes = file.bytes,
                    turnstileToken = turnstileToken,
                )
            }.onSuccess {
                haptic(H.SUCCESS)
                showToast("Receipt submitted! Your pass will activate once approved.")
                refreshAccountData()
                onSuccess()
            }.onFailure { err ->
                haptic(H.ERROR)
                showErrorToast(err.message ?: "Receipt upload failed", "receipt upload")
            }
            receiptUploadBusy = false
        }
    }

    fun createSociaBuzzIntent(planId: String, onReady: (PaymentIntentInfo, String) -> Unit) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                val intent = api.createPaymentIntent(token, planId)
                activePaymentIntent = intent
                val payLink = paymentsOverview.paymentLink.ifBlank { credits.paymentLink }
                onReady(intent, payLink)
            }.onFailure { err ->
                showErrorToast(err.message ?: "Could not create payment code", "payment code")
            }
        }
    }

    fun convertCoinsToPass(planId: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.convertCoinsToPass(token, planId)
            }.onSuccess {
                showToast("Pass activated from Coins!")
                refreshAccountData()
            }.onFailure { err ->
                showErrorToast(err.message ?: "Coin conversion failed", "coin conversion")
            }
        }
    }

    fun addUserByokProvider(name: String, preset: String, baseUrl: String, key: String, modelCsv: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                val modelList = modelCsv.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                api.createProvider(token, name, preset, baseUrl, key, modelList)
            }.onSuccess {
                showToast("Provider '${it.name}' saved")
                refreshAccountData()
            }.onFailure { err ->
                showErrorToast(err.message ?: "Failed to save provider", "provider settings")
            }
        }
    }

    fun removeUserByokProvider(id: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.deleteProvider(token, id)
            }.onSuccess {
                showToast("Provider removed")
                refreshAccountData()
            }.onFailure { err ->
                showErrorToast(err.message ?: "Failed to remove provider", "provider settings")
            }
        }
    }

    fun addFreeApiProvider(
        name: String,
        preset: String,
        baseUrl: String,
        key: String,
        modelId: String,
        contextWindow: Int,
    ) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                val nextPriority = userProviders.count { it.isFreeApi } + 1
                api.createProvider(
                    accessToken = token,
                    name = name.trim(),
                    preset = preset,
                    baseUrlStr = baseUrl.trim(),
                    providerApiKey = key.trim(),
                    models = listOf(modelId.trim()),
                    isFreeApi = true,
                    freeApiPriority = nextPriority,
                    freeApiModel = modelId.trim(),
                    freeApiContextWindow = contextWindow.coerceIn(4096, 10_000_000),
                )
            }.onSuccess {
                showToast("Added '${it.name}' to Free API! Pick 'Free API (Auto)' in Models.")
                refreshAccountData()
            }.onFailure { err ->
                showErrorToast(err.message ?: "Failed to add Free API provider", "provider settings")
            }
        }
    }

    fun toggleFreeApiProvider(id: String, enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.patchProvider(token, buildJsonObject {
                    put("id", id)
                    put("free_api_enabled", enabled)
                })
            }.onSuccess {
                refreshAccountData()
            }.onFailure { err ->
                showErrorToast(err.message ?: "Failed to update provider", "provider settings")
            }
        }
    }

    fun includeProviderInFreeApi(p: UserProviderInfo) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                val nextPriority = userProviders.count { it.isFreeApi } + 1
                api.patchProvider(token, buildJsonObject {
                    put("id", p.id)
                    put("is_free_api", true)
                    put("free_api_enabled", true)
                    put("free_api_priority", nextPriority)
                    val m = p.freeApiModel ?: p.models.firstOrNull()
                    if (!m.isNullOrBlank()) put("free_api_model", m)
                })
            }.onSuccess {
                showToast("Added '${p.name}' to Free API chain")
                refreshAccountData()
            }.onFailure { err ->
                showErrorToast(err.message ?: "Failed to add to Free API", "provider settings")
            }
        }
    }

    fun removeProviderFromFreeApi(id: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.patchProvider(token, buildJsonObject {
                    put("id", id)
                    put("is_free_api", false)
                })
            }.onSuccess {
                showToast("Removed from Free API chain")
                refreshAccountData()
            }.onFailure { err ->
                showErrorToast(err.message ?: "Failed to update provider", "provider settings")
            }
        }
    }

    fun clearFreeApiCooldown(id: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.patchProvider(token, buildJsonObject {
                    put("id", id)
                    put("clear_cooldown", true)
                })
            }.onSuccess {
                showToast("Cooldown cleared")
                refreshAccountData()
            }.onFailure { err ->
                showErrorToast(err.message ?: "Failed to clear cooldown", "provider settings")
            }
        }
    }

    fun moveFreeApiProvider(orderedIds: List<String>) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.reorderFreeApiProviders(token, orderedIds)
            }.onSuccess {
                refreshAccountData()
            }.onFailure { err ->
                showErrorToast(err.message ?: "Failed to reorder Free API", "provider settings")
            }
        }
    }

    // ==================== Workspace & Conversations ====================

    fun activeWorkspaceDir(ensureExists: Boolean = false): File {
        val configured = settings.value.activeWorkspacePath.trim()
        val f = if (configured.isNotBlank()) File(configured) else paths.projectsDir
        if (ensureExists && !f.exists()) f.mkdirs()
        return f
    }

    fun activeProjectName(s: AppSettings = settings.value): String {
        val dir = if (s.activeWorkspacePath.isNotBlank()) File(s.activeWorkspacePath) else paths.projectsDir
        val canon = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        val matched = s.savedProjects.firstOrNull { it.path == canon }
        if (matched != null && matched.name.isNotBlank()) return matched.name
        val projectsCanon = runCatching { paths.projectsDir.canonicalPath }.getOrDefault(paths.projectsDir.absolutePath)
        if (canon == projectsCanon) return "App Projects"
        return dir.name.ifBlank { "Projects" }
    }

    fun setWorkspaceDir(dir: File) {
        dir.mkdirs()
        val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        updateSettings { it.copy(activeWorkspacePath = canonical) }
        workspaceRefreshTick++
        val label = settings.value.savedProjects.firstOrNull { it.path == canonical }?.name
            ?: dir.name.ifBlank { "Projects" }
        showToast("Selected project: $label")
    }

    fun createProject(name: String, dir: File): SavedProject {
        dir.mkdirs()
        val cleanName = name.trim().ifBlank { dir.name.ifBlank { "Project" } }
        val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        val project = SavedProject(
            id = "proj_${System.currentTimeMillis()}",
            name = cleanName,
            path = canonical,
        )
        updateSettings { s ->
            val withoutDup = s.savedProjects.filterNot { it.path == canonical }
            s.copy(
                activeWorkspacePath = canonical,
                savedProjects = listOf(project) + withoutDup,
            )
        }
        workspaceRefreshTick++
        showToast("Project \"$cleanName\" selected")
        return project
    }

    fun renameSavedProjectPath(oldDir: File, newDir: File) {
        val oldCanon = runCatching { oldDir.canonicalPath }.getOrDefault(oldDir.absolutePath)
        val newCanon = runCatching { newDir.canonicalPath }.getOrDefault(newDir.absolutePath)
        updateSettings { s ->
            val updatedProjects = s.savedProjects.map { proj ->
                when {
                    proj.path == oldCanon -> proj.copy(
                        name = if (proj.name == oldDir.name) newDir.name else proj.name,
                        path = newCanon,
                    )
                    proj.path.startsWith("$oldCanon/") -> proj.copy(
                        path = newCanon + proj.path.removePrefix(oldCanon),
                    )
                    else -> proj
                }
            }
            val updatedActive = when {
                s.activeWorkspacePath == oldCanon -> newCanon
                s.activeWorkspacePath.startsWith("$oldCanon/") -> newCanon + s.activeWorkspacePath.removePrefix(oldCanon)
                else -> s.activeWorkspacePath
            }
            s.copy(savedProjects = updatedProjects, activeWorkspacePath = updatedActive)
        }
    }

    fun removeSavedProjectByPath(dir: File) {
        val canon = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        updateSettings { s ->
            s.copy(
                savedProjects = s.savedProjects.filterNot {
                    it.path == canon || it.path.startsWith("$canon/")
                },
            )
        }
    }

    fun removeSavedProject(id: String) {
        updateSettings { s ->
            s.copy(savedProjects = s.savedProjects.filterNot { it.id == id })
        }
        showToast("Removed from project list")
    }

    fun activeConversation(): ChatConversation =
        agentController.activeConversation(activeWorkspaceDir().absolutePath)

    fun onAppForegrounded() {
        agentController.onAppForegrounded()
        bootstrap.resumeBackgroundDevPackIfNeeded()
        val id = agentController.activeConversationId.value
        if (id.isNotBlank()) activeConversationId = id
        if (agentController.consumePendingAccountRefresh() && session.value.isSignedIn) {
            refreshAccountData()
        }
    }

    fun onAppBackgrounded() {
        agentController.onAppBackgrounded()
    }

    fun openConversationFromNotification(convId: String) {
        agentController.openConversationFromNotification(convId)
        val id = agentController.activeConversationId.value
        if (id.isNotBlank()) activeConversationId = id
        currentTab = MainTab.CHAT
        overlay = OverlayScreen.NONE
    }

    fun isModelLocked(model: ModelInfo): Boolean {
        val isUltra = credits.isUltra
        val isPaid = isUltra || credits.isPaid
        val lockedUltra = !model.isByok && model.ultraOnly && !isUltra
        val lockedPaid = !model.isByok && !model.ultraOnly && model.paidOnly && !isPaid
        return lockedUltra || lockedPaid
    }

    fun activeModelIndex(
        list: List<ModelInfo> = models,
        selectedId: String = settings.value.selectedModel,
        selectedKey: String = settings.value.selectedModelKey,
    ): Int {
        val id = selectedId.ifBlank { "openmi-default" }
        if (selectedKey.isNotBlank()) {
            val exactIdx = list.indexOfFirst { it.id == id && it.selectionKey == selectedKey }
            if (exactIdx >= 0) {
                if (!isModelLocked(list[exactIdx])) return exactIdx
                val unlockedSameId = list.indexOfFirst { it.id == id && !isModelLocked(it) }
                return if (unlockedSameId >= 0) unlockedSameId else exactIdx
            }
        }
        val unlockedIdx = list.indexOfFirst { it.id == id && !isModelLocked(it) }
        if (unlockedIdx >= 0) return unlockedIdx
        return list.indexOfFirst { it.id == id }
    }

    fun activeModelInfo(): ModelInfo? {
        return models.getOrNull(activeModelIndex())
    }

    fun isActiveModelVisionCapable(): Boolean {
        val m = activeModelInfo()
        return m?.isVisionCapable ?: isVisionModel(settings.value.selectedModel)
    }

    fun stageChatAttachmentsFromUris(uris: List<Uri>, forceImages: Boolean = false) {
        if (uris.isEmpty()) return
        val remaining = (ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE - pendingChatAttachments.size).coerceAtLeast(0)
        if (remaining <= 0) {
            haptic(H.WARNING)
            showToast("You can attach up to ${ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE} items per message.")
            return
        }
        val toProcess = uris.take(remaining)
        viewModelScope.launch {
            isPreparingAttachment = true
            val added = mutableListOf<ChatAttachment>()
            var lastError: String? = null
            for (uri in toProcess) {
                ChatAttachmentStore.prepareFromUri(app, uri, forceImage = forceImages)
                    .onSuccess { added += it }
                    .onFailure { err -> lastError = err.message }
            }
            if (added.isNotEmpty()) {
                pendingChatAttachments = (pendingChatAttachments + added).take(ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE)
                haptic(H.SUCCESS)
                val hasImages = added.any { it.isImage }
                if (hasImages && !isActiveModelVisionCapable()) {
                    showToast("Switch to a vision-capable model to send pictures.")
                }
            } else if (!lastError.isNullOrBlank()) {
                haptic(H.ERROR)
                showErrorToast(lastError, "chat response")
            }
            if (uris.size > remaining) {
                showToast("Attached $remaining item(s) (max ${ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE} per message).")
            }
            isPreparingAttachment = false
        }
    }

    fun stageChatCameraPhoto(file: File) {
        if (pendingChatAttachments.size >= ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE) {
            runCatching { file.delete() }
            haptic(H.WARNING)
            showToast("You can attach up to ${ChatAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE} items per message.")
            return
        }
        viewModelScope.launch {
            isPreparingAttachment = true
            ChatAttachmentStore.prepareFromCameraFile(app, file)
                .onSuccess { att ->
                    pendingChatAttachments = pendingChatAttachments + att
                    haptic(H.SUCCESS)
                    if (!isActiveModelVisionCapable()) {
                        showToast("Switch to a vision-capable model to send pictures.")
                    }
                }
                .onFailure { err ->
                    haptic(H.ERROR)
                    showErrorToast(err.message ?: "Could not attach photo", "chat attachments")
                }
            isPreparingAttachment = false
        }
    }

    fun removePendingChatAttachment(id: String) {
        val removed = pendingChatAttachments.firstOrNull { it.id == id }
        pendingChatAttachments = pendingChatAttachments.filterNot { it.id == id }
        if (removed != null && removed.localPath.isNotBlank()) {
            runCatching { File(removed.localPath).delete() }
        }
        haptic(H.SELECTION)
    }

    fun clearPendingChatAttachments() {
        val toDelete = pendingChatAttachments
        pendingChatAttachments = emptyList()
        toDelete.forEach { att ->
            if (att.localPath.isNotBlank()) runCatching { File(att.localPath).delete() }
        }
    }

    fun createNewConversation(): ChatConversation {
        clearPendingChatAttachments()
        val conv = agentController.createNewConversation(activeWorkspaceDir().absolutePath)
        activeConversationId = conv.id
        activeTodos = emptyList()
        return conv
    }

    fun selectConversation(id: String) {
        agentController.selectConversation(id)
        activeConversationId = id
        showHistorySheet = false
    }

    fun deleteConversation(id: String) {
        agentController.deleteConversation(id, activeWorkspaceDir().absolutePath)
        val nextId = agentController.activeConversationId.value
        if (nextId.isNotBlank()) activeConversationId = nextId
    }

    private fun updateConversation(
        convId: String,
        persist: Boolean = true,
        transform: (ChatConversation) -> ChatConversation,
    ) {
        store.updateConversations(persist = persist) { list ->
            list.map { if (it.id == convId) transform(it).copy(updatedAtMs = System.currentTimeMillis()) else it }
        }
    }

    // ==================== Autonomous AI Chat & Always Auto-Run Loop ====================

    fun stopAgent() {
        agentController.stopAgent()
        isAgentRunning = false
    }

    fun selectModel(model: ModelInfo): Boolean {
        if (model.requiresDataConsent && !model.dataConsentAccepted) {
            pendingDataConsentModel = model
            pendingDataConsentPrompt = null
            dataConsentError = null
            return false
        }
        updateSettings { it.copy(selectedModel = model.id, selectedModelKey = model.selectionKey) }
        return true
    }

    fun dismissPendingDataConsent() {
        if (dataConsentSaving) return
        val unsentPrompt = pendingDataConsentPrompt
        pendingDataConsentModel = null
        pendingDataConsentPrompt = null
        dataConsentError = null
        if (!unsentPrompt.isNullOrBlank()) {
            pendingChatDraft = if (pendingChatDraft.isBlank()) unsentPrompt else "$unsentPrompt\n\n$pendingChatDraft"
        }
    }

    fun acceptPendingDataConsent() {
        val target = pendingDataConsentModel ?: return
        if (dataConsentSaving) return
        dataConsentSaving = true
        dataConsentError = null
        val promptToSend = pendingDataConsentPrompt
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.acceptModelDataConsent(token, target.id)
            }.onSuccess {
                models = models.map {
                    if (it.id == target.id) it.copy(dataConsentAccepted = true) else it
                }
                updateSettings { it.copy(selectedModel = target.id, selectedModelKey = target.selectionKey) }
                pendingDataConsentModel = null
                pendingDataConsentPrompt = null
                dataConsentSaving = false
                dataConsentError = null
                haptic(H.SUCCESS)
                if (promptToSend != null) {
                    sendMessage(promptToSend, skipConsentCheck = true)
                } else {
                    showToast("Model: ${target.shownName}")
                }
            }.onFailure { err ->
                dataConsentSaving = false
                dataConsentError = err.message ?: "Failed to save consent. Please try again."
            }
        }
    }

    fun refreshWorkspaceExtras(reconnectMcp: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val ws = activeWorkspaceDir()
            val rules = com.minetallest.openmi.agent.ProjectRulesLoader.load(ws)
            val existingSkillNames = skillsStore.skills.value.map { it.name }.toSet()
            val discovered = SkillParser.discoverProjectSkills(ws, existingSkillNames)
            val agents = com.minetallest.openmi.agent.CustomAgentLoader.loadProjectAgents(ws)
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                loadedProjectRuleFile = rules?.fileName
                discoveredProjectSkills = discovered
                customHelperAgents = agents
            }
            if (reconnectMcp) {
                mcpManager.reloadAndConnect(ws)
            }
        }
    }

    fun restartMcpServer(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mcpManager.restartServer(name, activeWorkspaceDir())
        }
    }

    fun setSafetyMode(mode: com.minetallest.openmi.agent.SafetyMode) {
        updateSettings {
            it.copy(
                safetyMode = mode.wireName,
                autoApproveCommands = mode == com.minetallest.openmi.agent.SafetyMode.TRUSTED ||
                    mode == com.minetallest.openmi.agent.SafetyMode.FULL_ACCESS,
            )
        }
    }

    fun togglePlanMode(explicit: Boolean? = null) {
        val next = explicit ?: !settings.value.planMode
        updateSettings { it.copy(planMode = next) }
        showToast(if (next) "Plan Mode ON (read-only)" else "Plan Mode OFF (editing enabled)")
    }

    private fun maybeAutoCompact(conv: ChatConversation): com.minetallest.openmi.agent.CompactConversationResult? {
        val limit = activeModelInfo()?.contextWindow
        if (!com.minetallest.openmi.agent.ChatCompactionAndExport.shouldAutoCompact(conv, limit)) return null
        val result = com.minetallest.openmi.agent.ChatCompactionAndExport.compactForContext(
            messages = conv.messages,
            contextLimit = limit,
            lastPromptTokens = conv.lastPromptTokens,
            lastPromptChars = conv.lastPromptChars,
            autoCompacted = true,
        )
        return result.takeIf { it.changed }
    }

    private fun announceAutoCompact(result: com.minetallest.openmi.agent.CompactConversationResult) {
        val summarized = result.summarizedMessages.takeIf { it > 0 }
            ?: result.newMessages.firstOrNull()?.compactedMessageCount?.takeIf { it > 0 }
            ?: 0
        val saved = result.estimatedTokensSaved
        val msg = buildString {
            if (summarized > 0) {
                append("Context auto-compacted · $summarized messages summarized")
            } else if (result.prunedToolOutputs > 0) {
                append("Context auto-compacted · ${result.prunedToolOutputs} old tool output(s) pruned")
            } else {
                append("Context auto-compacted")
            }
            if (saved > 0) append(" · ~${formatTokens(saved.toLong())} tokens saved")
        }
        autoCompactNotice = msg
        autoCompactNoticeJob?.cancel()
        autoCompactNoticeJob = viewModelScope.launch {
            delay(6500L)
            if (autoCompactNotice == msg) autoCompactNotice = null
        }
    }

    private fun autoCompactConversationIfNeeded(
        convId: String,
        announce: Boolean = true,
    ): com.minetallest.openmi.agent.CompactConversationResult? {
        var result: com.minetallest.openmi.agent.CompactConversationResult? = null
        store.updateConversations(persist = true) { list ->
            list.map { conv ->
                if (conv.id != convId) conv else {
                    val compacted = maybeAutoCompact(conv)
                    if (compacted != null) {
                        result = compacted
                        conv.copy(
                            messages = compacted.newMessages,
                            lastPromptTokens = null,
                            lastCompletionTokens = null,
                            lastPromptChars = null,
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    } else conv
                }
            }
        }
        val compacted = result
        if (compacted != null && announce) announceAutoCompact(compacted)
        return compacted
    }

    fun compactActiveConversation(focus: String? = null) {
        val conv = activeConversation()
        val result = com.minetallest.openmi.agent.ChatCompactionAndExport.compactForContext(
            messages = conv.messages,
            contextLimit = activeModelInfo()?.contextWindow,
            lastPromptTokens = conv.lastPromptTokens,
            lastPromptChars = conv.lastPromptChars,
            focus = focus,
            autoCompacted = false,
            force = true,
            forceStage2 = true,
        )
        if (!result.changed) {
            showToast("Chat is already short; nothing to compact.")
            return
        }
        store.updateConversations(persist = true) { list ->
            list.map {
                if (it.id == conv.id) {
                    it.copy(
                        messages = result.newMessages,
                        lastPromptTokens = null,
                        lastCompletionTokens = null,
                        lastPromptChars = null,
                    )
                } else it
            }
        }
        showToast(
            "Compacted ${result.messagesBefore} → ${result.messagesAfter} active messages (~${result.estimatedTokensSaved} tokens saved).",
        )
    }

    fun rewindToTurn(turnNumber: Int, restoreChat: Boolean, restoreFiles: Boolean) {
        val snaps = turnSnapshots.value
        val idx = snaps.indexOfFirst { it.turnNumber == turnNumber }
        if (idx < 0) {
            showToast("Turn #$turnNumber not found.")
            return
        }
        val snap = snaps[idx]
        val parts = mutableListOf<String>()
        if (restoreFiles) {
            val count = checkpointManager.rewindFilesToTurn(snap.checkpointId)
            parts.add("restored $count file(s) byte-for-byte")
        }
        if (restoreChat) {
            val conv = activeConversation()
            store.updateConversations(persist = true) { list ->
                list.map { if (it.id == conv.id) it.copy(messages = snap.messages) else it }
            }
            agentController.truncateTurnSnapshots(idx)
            parts.add("restored chat to before turn #$turnNumber")
        }
        showToast("Rewind complete: ${parts.joinToString("; ")}.")
    }

    fun exportActiveChat(format: String = "md") {
        val conv = activeConversation()
        if (conv.messages.isEmpty()) {
            showToast("No messages to export yet.")
            return
        }
        val isTxt = format.equals("txt", ignoreCase = true) || format.equals("text", ignoreCase = true)
        val content = if (isTxt) {
            com.minetallest.openmi.agent.ChatCompactionAndExport.formatAsPlainText(conv)
        } else {
            com.minetallest.openmi.agent.ChatCompactionAndExport.formatAsMarkdown(conv)
        }
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = if (isTxt) "text/plain" else "text/markdown"
            putExtra(android.content.Intent.EXTRA_SUBJECT, conv.title.ifBlank { "Openmi Chat" })
            putExtra(android.content.Intent.EXTRA_TEXT, content)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = android.content.Intent.createChooser(intent, "Share chat as ${if (isTxt) "Text" else "Markdown"}").apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { app.startActivity(chooser) }
            .onFailure { showToast("Could not open share sheet: ${it.message}") }
    }

    private fun appendSystemMessageToActiveChat(text: String) {
        val conv = activeConversation()
        val msg = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "assistant",
            content = text,
        )
        store.updateConversations(persist = true) { list ->
            list.map { if (it.id == conv.id) it.copy(messages = it.messages + msg) else it }
        }
    }

    fun sendMessage(prompt: String, skipConsentCheck: Boolean = false): Boolean {
        val cleanRaw = prompt.trim()
        val staged = pendingChatAttachments
        if ((cleanRaw.isBlank() && staged.isEmpty()) || isAgentRunning) return false

        // Handle `/swarm` command (Swarm runs strictly via `/swarm <task>`)
        val isSlashSwarm = cleanRaw.equals("/swarm", ignoreCase = true) ||
            cleanRaw.startsWith("/swarm ", ignoreCase = true) ||
            cleanRaw.startsWith("/swarm\n", ignoreCase = true)
        if (cleanRaw.equals("/swarm", ignoreCase = true) && staged.isEmpty()) {
            haptic(H.SELECTION)
            if (agentController.swarmController.session.value.hasContent) {
                showSwarmSheet = true
            } else {
                showToast("Usage: /swarm <task> to launch parallel agents")
            }
            return false
        }

        // Handle built-in slash commands and enabled skills (when not `/swarm`)
        var effectivePrompt = cleanRaw
        if (!isSlashSwarm && cleanRaw.startsWith("/")) {
            when (val parsed = SlashCommands.parse(cleanRaw, skillsStore.skills.value)) {
                is ParsedSlashCommand.Plan -> {
                    val explicit = when (parsed.arg?.lowercase()) {
                        "on", "enter", "start" -> true
                        "off", "exit", "stop" -> false
                        else -> null
                    }
                    togglePlanMode(explicit)
                    return true
                }
                is ParsedSlashCommand.Undo -> {
                    val arg = parsed.arg?.trim()
                    if (arg.isNullOrEmpty()) {
                        val undone = checkpointManager.undoLastChange()
                        if (undone != null) {
                            showToast("Undid last change: $undone")
                        } else {
                            showToast("Nothing to undo.")
                        }
                    } else if (arg.equals("turn", ignoreCase = true) || arg.equals("all", ignoreCase = true)) {
                        val n = checkpointManager.undoTurn()
                        showToast(if (n > 0) "Undid $n file(s) from last turn." else "Nothing to undo.")
                    } else {
                        val undone = checkpointManager.undoFile(arg)
                        showToast(if (undone != null) "Restored $undone byte-for-byte." else "No snapshot found for '$arg'.")
                    }
                    return true
                }
                ParsedSlashCommand.Diff -> {
                    showDiffDialog = true
                    return true
                }
                is ParsedSlashCommand.Rewind -> {
                    showRewindDialog = true
                    return true
                }
                is ParsedSlashCommand.Compact -> {
                    compactActiveConversation(parsed.focus)
                    return true
                }
                ParsedSlashCommand.NewChat -> {
                    createNewConversation()
                    agentController.clearTurnSnapshots()
                    return true
                }
                ParsedSlashCommand.Resume -> {
                    showHistorySheet = true
                    return true
                }
                ParsedSlashCommand.Skills -> {
                    refreshWorkspaceExtras()
                    overlay = OverlayScreen.SKILLS
                    return true
                }
                ParsedSlashCommand.Mcp, ParsedSlashCommand.Agents -> {
                    refreshWorkspaceExtras(reconnectMcp = mcpStatuses.value.isEmpty())
                    overlay = OverlayScreen.MCP
                    return true
                }
                ParsedSlashCommand.Model -> {
                    showModelSheet = true
                    return true
                }
                is ParsedSlashCommand.Export -> {
                    exportActiveChat(parsed.format ?: "md")
                    return true
                }
                ParsedSlashCommand.Help -> {
                    appendSystemMessageToActiveChat(SlashCommands.helpText(skillsStore.skills.value))
                    return true
                }
                is ParsedSlashCommand.RunSkill -> {
                    effectivePrompt = parsed.skill.expandPrompt(parsed.args)
                }
                is ParsedSlashCommand.Unknown -> {
                    showToast("Unknown command ${parsed.rawCommand}. Try /help.")
                    return true
                }
                null -> {}
            }
        }

        val effectiveSwarm = isSlashSwarm
        val clean = if (isSlashSwarm) cleanRaw.substring(6).trim() else effectivePrompt
        if (clean.isBlank() && staged.isEmpty()) return false

        val activeModel = activeModelInfo()
        if (!skipConsentCheck && activeModel != null && activeModel.requiresDataConsent && !activeModel.dataConsentAccepted) {
            haptic(H.WARNING)
            pendingDataConsentModel = activeModel
            pendingDataConsentPrompt = cleanRaw
            dataConsentError = null
            return false
        }

        if (staged.any { it.isImage } && !isActiveModelVisionCapable()) {
            haptic(H.WARNING)
            val label = activeModelInfo()?.shownName ?: settings.value.selectedModel
            showToast("$label doesn't support images. Switch to a vision model or remove the picture.")
            showModelSheet = true
            return false
        }

        val conv = activeConversation()
        val convId = conv.id
        val userMsg = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = "user",
            content = if (isSlashSwarm) "/swarm $clean" else clean,
            attachments = staged,
        )
        pendingChatAttachments = emptyList()

        val newTitle = if (conv.messages.isEmpty()) {
            clean.ifBlank {
                val first = staged.first()
                if (first.isImage) "Image: ${first.displayName}" else "File: ${first.displayName}"
            }.take(42)
        } else {
            conv.title
        }

        var autoCompactedMessages: com.minetallest.openmi.agent.CompactConversationResult? = null
        updateConversation(convId, persist = true) { c ->
            val withUser = c.copy(title = newTitle, messages = c.messages + userMsg)
            val compacted = maybeAutoCompact(withUser)
            if (compacted != null) {
                autoCompactedMessages = compacted
                withUser.copy(
                    messages = compacted.newMessages,
                    lastPromptTokens = null,
                    lastCompletionTokens = null,
                    lastPromptChars = null,
                )
            } else {
                withUser
            }
        }
        autoCompactedMessages?.let { announceAutoCompact(it) }

        val workspaceDir = activeWorkspaceDir(ensureExists = true)
        val modelId = settings.value.selectedModel.ifBlank { "openmi-default" }
        val reasoningEffort = normalizeReasoningEffort(settings.value.reasoningEffort)
        val supportsVision = isActiveModelVisionCapable()
        val modelContextLimit = activeModelInfo()?.contextWindow
        val maxImagesInHistory = if (credits.isPaid || credits.isUltra || activeModelInfo()?.isByok == true) 10 else 5

        isAgentRunning = true
        agentController.startRun(
            convId = convId,
            workspaceDir = workspaceDir,
            modelId = modelId,
            reasoningEffort = reasoningEffort,
            supportsVision = supportsVision,
            maxImagesInHistory = maxImagesInHistory,
            swarmMode = effectiveSwarm,
            modelContextLimit = modelContextLimit,
        )
        return true
    }

    private fun applyTurnUsage(done: ChatStreamEvent.Done) {
        if (done.promptTokens != null && done.requestPromptChars != null) {
            val convId = activeConversationId.ifBlank { activeConversation().id }
            if (convId.isNotBlank()) {
                store.updateConversations(persist = true) { list ->
                    list.map { conv ->
                        if (conv.id != convId) conv else conv.copy(
                            lastPromptTokens = done.promptTokens,
                            lastCompletionTokens = done.completionTokens ?: conv.lastCompletionTokens,
                            lastPromptChars = done.requestPromptChars,
                        )
                    }
                }
            }
        }
        val hasServerBalance = done.passQuotaRemaining != null || done.quotaWallet != null || done.debtUnits != null
        if (hasServerBalance) {
            credits = credits.copy(
                passQuotaRemaining = done.passQuotaRemaining ?: credits.passQuotaRemaining,
                quotaWallet = done.quotaWallet ?: credits.quotaWallet,
                debtUnits = done.debtUnits ?: credits.debtUnits,
            )
        } else {
            refreshCreditsOnly()
        }
    }

    private fun refreshCreditsOnly() {
        if (!session.value.isSignedIn) return
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.fetchCredits(token)
            }.onSuccess { credits = it }
        }
    }

    // ==================== Admin Panel ====================

    fun unlockAdminWithPassphrase(passphrase: String) {
        viewModelScope.launch {
            adminBusy = true
            val cleanPass = passphrase.trim()
            runCatching {
                val token = validAccessToken()
                val ok = api.adminCheckAccess(token, cleanPass)
                if (ok) {
                    store.saveAdminPassphrase(cleanPass)
                    hasAdminAccess = true
                    adminBackendMissing = false
                    overlay = OverlayScreen.ADMIN
                    loadAdminAll()
                    showToast("Admin access unlocked")
                } else {
                    showToast("Admin access denied. Check passphrase or admin role.")
                }
            }.onFailure { err ->
                if (err is ApiException && err.statusCode == 404) {
                    adminBackendMissing = true
                    showToast("Deploy supabase/functions/mobile-admin first")
                } else {
                    showErrorToast(err.message ?: "Admin check failed", "admin access")
                }
            }
            adminBusy = false
        }
    }

    fun loadAdminAll(userQuery: String = "") {
        viewModelScope.launch {
            adminBusy = true
            adminBackendMissing = false
            runCatching {
                val token = validAccessToken()
                val pass = adminPassphrase.value
                coroutineScope {
                    val dashDef = async { api.adminDashboard(token, pass) }
                    val usersDef = async { api.adminSearchUsers(token, pass, userQuery) }
                    val settingsDef = async { api.adminGetSettings(token, pass) }
                    val announcementsDef = async { runCatching { api.adminListAnnouncements(token, pass) }.getOrNull() }
                    val notificationsDef = async { api.adminListNotifications(token, pass) }
                    val auditDef = async { api.adminListAuditLogs(token, pass) }

                    adminDashboard = dashDef.await()
                    adminUsers = usersDef.await()
                    adminAppSettings = settingsDef.await()
                    announcementsDef.await()?.let { adminAnnouncements = it }
                    adminNotifications = notificationsDef.await()
                    adminAuditLogs = auditDef.await()
                }
            }.onFailure { err ->
                if (err is ApiException && err.statusCode == 404) {
                    adminBackendMissing = true
                } else {
                    showErrorToast(err.message ?: "Failed to load admin panel", "admin panel")
                }
            }
            adminBusy = false
        }
    }

    fun searchAdminUsers(query: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                adminUsers = api.adminSearchUsers(token, adminPassphrase.value, query)
            }.onFailure { showErrorToast(it.message ?: "Search failed", "admin search") }
        }
    }

    fun adminToggleBan(user: AdminUserRow) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminSetBan(token, adminPassphrase.value, user.id, !user.isBanned)
            }.onSuccess {
                showToast(if (!user.isBanned) "Banned ${user.email}" else "Unbanned ${user.email}")
                loadAdminAll()
            }.onFailure { showErrorToast(it.message ?: "Ban update failed", "admin user update") }
        }
    }

    fun adminToggleAdminRole(user: AdminUserRow) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminSetUserRole(token, adminPassphrase.value, user.id, !user.isAdmin)
            }.onSuccess {
                showToast(if (!user.isAdmin) "Promoted ${user.email} to Admin" else "Removed Admin from ${user.email}")
                loadAdminAll()
            }.onFailure { showErrorToast(it.message ?: "Role update failed", "admin role update") }
        }
    }

    fun adminGrantTokens(userId: String, unitsDelta: Long, note: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminGrantQuota(token, adminPassphrase.value, userId, unitsDelta, note)
            }.onSuccess {
                showToast("Updated tokens (${if (unitsDelta >= 0) "+" else ""}${formatTokens(unitsDelta)})")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Token grant failed", "admin token grant") }
        }
    }

    fun adminAdjustUserCoins(userId: String, coinDelta: Long, note: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminAdjustCoins(token, adminPassphrase.value, userId, coinDelta, note)
            }.onSuccess {
                showToast("Updated coins (${if (coinDelta >= 0) "+" else ""}$coinDelta)")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Coin adjustment failed", "admin coin adjustment") }
        }
    }

    fun adminResetUsage(userId: String, clearDebt: Boolean = true, note: String = "Admin reset usage") {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminResetUserUsage(token, adminPassphrase.value, userId, clearDebt, note)
            }.onSuccess {
                showToast("Reset daily usage & cleared debt")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Reset failed", "admin reset") }
        }
    }

    fun loadAdminUserLedger(userId: String) {
        selectedUserLedger = emptyList()
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                selectedUserLedger = api.adminUserLedger(token, adminPassphrase.value, userId)
            }
        }
    }

    fun adminGrantSubscriptionPass(userId: String, tier: String, days: Int, bundleUnits: Long, note: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminGrantPass(token, adminPassphrase.value, userId, tier, days, bundleUnits, note)
            }.onSuccess {
                showToast(if (tier == "revoke") "Pass revoked" else "Granted $tier pass ($days days, ${formatTokens(bundleUnits)})")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Pass update failed", "admin pass update") }
        }
    }

    fun adminDecidePayment(paymentId: String, approve: Boolean) {
        adminReviewPayment(
            paymentId = paymentId,
            decision = if (approve) "approved" else "rejected",
            decisionNote = if (approve) "Approved in Openmi Android" else "Rejected in Openmi Android",
        )
    }

    fun adminReviewPayment(
        paymentId: String,
        decision: String, // approved | rejected | converted
        decisionNote: String = "",
        creditGranted: Int? = null,
        overridePlanId: String? = null,
    ) {
        if (adminBusy) return
        viewModelScope.launch {
            adminBusy = true
            runCatching {
                val token = validAccessToken()
                api.adminReviewPayment(
                    accessToken = token,
                    passphrase = adminPassphrase.value,
                    paymentId = paymentId,
                    decision = decision,
                    decisionNote = decisionNote,
                    creditGranted = creditGranted,
                    overridePlanId = overridePlanId,
                )
            }.onSuccess {
                val msg = when (decision) {
                    "approved" -> "Payment approved${overridePlanId?.let { " as $it" } ?: ""} & user notified"
                    "converted" -> "Payment converted to credits & user notified"
                    else -> "Payment rejected & user notified"
                }
                showToast(msg)
                loadAdminAll()
            }.onFailure { showErrorToast(it.message ?: "Payment decision failed", "admin payment decision") }
            adminBusy = false
        }
    }

    fun adminSimulateWebhook(
        supporterEmail: String,
        amount: Double,
        currency: String,
        message: String,
        externalId: String = "",
    ) {
        if (adminSimWebhookBusy) return
        viewModelScope.launch {
            adminSimWebhookBusy = true
            adminSimWebhookResult = null
            runCatching {
                val token = validAccessToken()
                api.adminSimulateWebhook(
                    accessToken = token,
                    passphrase = adminPassphrase.value,
                    supporterEmail = supporterEmail,
                    amount = amount,
                    currency = currency,
                    message = message,
                    externalId = externalId,
                )
            }.onSuccess { resp ->
                adminSimWebhookResult = resp.toString()
                val status = resp["result"]?.let { elem ->
                    (elem as? JsonObject)?.get("status")?.jsonPrimitive?.content
                } ?: "done"
                showToast("Webhook test: $status")
                loadAdminAll()
            }.onFailure { err ->
                adminSimWebhookResult = """{"error":"${err.message ?: "Simulation failed"}"}"""
                showErrorToast(err.message ?: "Simulation failed", "provider simulation")
            }
            adminSimWebhookBusy = false
        }
    }

    fun adminPatchAppSettings(fields: JsonObject, toastMessage: String = "Remote setting updated") {
        viewModelScope.launch {
            adminBusy = true
            runCatching {
                val token = validAccessToken()
                adminAppSettings = api.adminPatchSettings(token, adminPassphrase.value, fields)
            }.onSuccess {
                showToast(toastMessage)
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Failed to update setting", "admin settings") }
            adminBusy = false
        }
    }

    fun adminSaveAppSettings(
        updated: AdminAppSettings,
        newGlobalApiKey: String?,
        includeStepLimits: Boolean = false,
    ) {
        viewModelScope.launch {
            adminBusy = true
            runCatching {
                val token = validAccessToken()
                adminAppSettings = api.adminSaveSettings(
                    accessToken = token,
                    passphrase = adminPassphrase.value,
                    settings = updated,
                    newGlobalApiKey = newGlobalApiKey,
                    includeStepLimits = includeStepLimits,
                )
            }.onSuccess {
                showToast("Remote settings saved")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Failed to save settings", "admin settings") }
            adminBusy = false
        }
    }

    fun adminSendNotification(
        targetUserId: String?,
        targetEmail: String?,
        title: String,
        body: String,
        severity: String,
        actionUrl: String = "",
        expiresInHours: Int = 0,
    ) {
        viewModelScope.launch {
            adminBusy = true
            runCatching {
                val token = validAccessToken()
                api.adminSendNotification(
                    accessToken = token,
                    passphrase = adminPassphrase.value,
                    targetUserId = targetUserId,
                    targetEmail = targetEmail,
                    title = title,
                    body = body,
                    severity = severity,
                    actionUrl = actionUrl,
                    expiresInHours = expiresInHours,
                )
            }.onSuccess {
                val scopeLabel = if (targetUserId.isNullOrBlank() && targetEmail.isNullOrBlank()) "all users" else (targetEmail?.ifBlank { "user" } ?: "user")
                showToast("Notification sent to $scopeLabel")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Failed to send notification", "admin notifications") }
            adminBusy = false
        }
    }

    fun adminDeleteNotification(id: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminDeleteNotification(token, adminPassphrase.value, id)
            }.onSuccess {
                showToast("Notification deleted")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Delete failed", "admin delete") }
        }
    }

    fun adminPublishAnnouncement(id: String?, title: String, body: String, severity: String, isActive: Boolean) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminSaveAnnouncement(token, adminPassphrase.value, id, title, body, severity, isActive)
            }.onSuccess {
                showToast("Announcement saved")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Failed to save announcement", "admin announcements") }
        }
    }

    fun adminDeleteAnnouncement(id: String) {
        viewModelScope.launch {
            runCatching {
                val token = validAccessToken()
                api.adminDeleteAnnouncement(token, adminPassphrase.value, id)
            }.onSuccess {
                showToast("Announcement deleted")
                loadAdminAll()
                refreshAccountData()
            }.onFailure { showErrorToast(it.message ?: "Delete failed", "admin delete") }
        }
    }

    private fun defaultFallbackModels() = listOf(
        ModelInfo("openmi-default", "Openmi Default", 128_000, 1.0, 3, false),
        ModelInfo("openai/gpt-4o-mini", "GPT-4o Mini", 128_000, 1.0, 2, false),
        ModelInfo("openai/gpt-4o", "GPT-4o", 128_000, 8.0, 3, true),
        ModelInfo("anthropic/claude-3.5-sonnet", "Claude 3.5 Sonnet", 200_000, 10.0, 3, true),
    )
}
