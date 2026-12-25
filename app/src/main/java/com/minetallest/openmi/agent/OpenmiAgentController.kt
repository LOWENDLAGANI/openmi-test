package com.minetallest.openmi.agent

import com.minetallest.openmi.browser.BrowserController
import com.minetallest.openmi.browser.BrowserTool
import com.minetallest.openmi.data.ApiException
import com.minetallest.openmi.data.ChatAttachmentStore
import com.minetallest.openmi.data.ChatConversation
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ChatStreamEvent
import com.minetallest.openmi.data.OpenmiApi
import com.minetallest.openmi.data.SettingsStore
import com.minetallest.openmi.data.TodoItem
import com.minetallest.openmi.data.ToolExecutionItem
import com.minetallest.openmi.termux.OpenmiPaths
import com.minetallest.openmi.termux.OpenmiShellEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

data class PendingCommandApproval(
    val command: String,
    val reason: String,
    val workspacePath: String,
    val deferred: CompletableDeferred<Boolean>,
)

data class PendingUserQuestion(
    val conversationId: String,
    val question: String,
    val options: List<String>,
    val allowCustom: Boolean,
    val deferred: CompletableDeferred<String?>,
)

data class AgentRunFinishedEvent(
    val conversationId: String,
    val wasCancelled: Boolean,
    val error: String?,
)

/**
 * Application-scoped controller that hosts the autonomous AI agent loop, active conversation ID,
 * todos, command approval, and user question state so background runs survive Activity destruction,
 * Back presses, app switching, and Recents dismissal while the foreground service keeps the process alive.
 */
class OpenmiAgentController(
    private val store: SettingsStore,
    private val api: OpenmiApi,
    private val toolExecutor: OpenmiToolExecutor,
    private val shellEngine: OpenmiShellEngine,
    private val paths: OpenmiPaths,
    private val browserController: BrowserController? = null,
    val checkpointManager: CheckpointManager = CheckpointManager(),
    val mcpManager: McpManager? = null,
    private val ensureForegroundService: () -> Unit = {},
    private val notifyBackgroundComplete: (convId: String, title: String, preview: String, isError: Boolean) -> Unit = { _, _, _, _ -> },
    private val notifyApprovalNeeded: (convId: String, command: String, reason: String) -> Unit = { _, _, _ -> },
    private val notifyQuestionNeeded: (convId: String, question: String, options: List<String>) -> Unit = { _, _, _ -> },
    private val cancelQuestionNotification: () -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    init {
        browserController?.setOnStopAgentCallback { stopAgent() }
    }
    private val _turnSnapshots = MutableStateFlow<List<TurnChatSnapshot>>(emptyList())
    val turnSnapshots: StateFlow<List<TurnChatSnapshot>> = _turnSnapshots.asStateFlow()

    fun clearTurnSnapshots() {
        _turnSnapshots.value = emptyList()
        checkpointManager.clear()
    }

    fun truncateTurnSnapshots(keepCount: Int) {
        _turnSnapshots.value = _turnSnapshots.value.take(keepCount)
    }

    private val _activeConversationId = MutableStateFlow("")
    val activeConversationId: StateFlow<String> = _activeConversationId.asStateFlow()

    private val _runningConversationId = MutableStateFlow<String?>(null)
    val runningConversationId: StateFlow<String?> = _runningConversationId.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _statusText = MutableStateFlow("")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _activeTodos = MutableStateFlow<List<TodoItem>>(emptyList())
    val activeTodos: StateFlow<List<TodoItem>> = _activeTodos.asStateFlow()

    private val _pendingCommandApproval = MutableStateFlow<PendingCommandApproval?>(null)
    val pendingCommandApproval: StateFlow<PendingCommandApproval?> = _pendingCommandApproval.asStateFlow()

    private val _pendingUserQuestion = MutableStateFlow<PendingUserQuestion?>(null)
    val pendingUserQuestion: StateFlow<PendingUserQuestion?> = _pendingUserQuestion.asStateFlow()

    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private val _turnUsageEvents = MutableSharedFlow<ChatStreamEvent.Done>(extraBufferCapacity = 32)
    val turnUsageEvents: SharedFlow<ChatStreamEvent.Done> = _turnUsageEvents.asSharedFlow()

    private val _runFinishedEvents = MutableSharedFlow<AgentRunFinishedEvent>(extraBufferCapacity = 8)
    val runFinishedEvents: SharedFlow<AgentRunFinishedEvent> = _runFinishedEvents.asSharedFlow()

    val swarmController = SwarmController()
    val liveViewController = LiveViewController()

    @Volatile
    var hasPendingAccountRefresh: Boolean = false
        private set

    @Volatile
    private var unseenBackgroundConvId: String? = null

    @Volatile
    private var agentJob: Job? = null

    private val commandApprovalMutex = Mutex()
    private val userQuestionMutex = Mutex()
    private val tokenRefreshMutex = Mutex()

    fun consumePendingAccountRefresh(): Boolean {
        val pending = hasPendingAccountRefresh
        hasPendingAccountRefresh = false
        return pending
    }

    fun onAppForegrounded() {
        _isAppInForeground.value = true
        val runningId = _runningConversationId.value
        val unseenId = unseenBackgroundConvId
        val list = store.conversations.value
        when {
            runningId != null && list.any { it.id == runningId } -> {
                _activeConversationId.value = runningId
            }
            unseenId != null && list.any { it.id == unseenId } -> {
                _activeConversationId.value = unseenId
                unseenBackgroundConvId = null
            }
        }
    }

    fun onAppBackgrounded() {
        _isAppInForeground.value = false
    }

    /**
     * Ensures there is an active conversation without ever clobbering an in-progress run,
     * an unseen background completion, or an already-active conversation from this live process.
     * Only starts a fresh empty chat on a true cold process launch.
     */
    fun ensureActiveConversation(workspacePath: String = defaultWorkspacePath()): ChatConversation {
        val list = store.conversations.value
        val runningId = _runningConversationId.value
        if (runningId != null) {
            list.firstOrNull { it.id == runningId }?.let {
                _activeConversationId.value = it.id
                return it
            }
        }
        val unseenId = unseenBackgroundConvId
        if (unseenId != null) {
            list.firstOrNull { it.id == unseenId }?.let {
                _activeConversationId.value = it.id
                if (_isAppInForeground.value) unseenBackgroundConvId = null
                return it
            }
        }
        val currentId = _activeConversationId.value
        if (currentId.isNotBlank()) {
            list.firstOrNull { it.id == currentId }?.let { return it }
        }
        val top = list.firstOrNull()
        return if (top != null && top.messages.isEmpty()) {
            _activeConversationId.value = top.id
            top
        } else {
            createNewConversation(workspacePath)
        }
    }

    fun activeConversation(workspacePath: String = defaultWorkspacePath()): ChatConversation {
        val list = store.conversations.value
        return list.firstOrNull { it.id == _activeConversationId.value }
            ?: list.firstOrNull()
            ?: createNewConversation(workspacePath)
    }

    fun createNewConversation(workspacePath: String = defaultWorkspacePath()): ChatConversation {
        stopAgent()
        unseenBackgroundConvId = null
        val conv = ChatConversation(
            id = UUID.randomUUID().toString(),
            title = "New Chat",
            modelId = store.settings.value.selectedModel,
            workspacePath = workspacePath,
        )
        store.saveConversations(listOf(conv) + store.conversations.value)
        _activeConversationId.value = conv.id
        _activeTodos.value = emptyList()
        return conv
    }

    fun selectConversation(id: String) {
        if (id == _activeConversationId.value) return
        if (_isRunning.value && id != _runningConversationId.value) {
            stopAgent()
        }
        if (unseenBackgroundConvId == id) unseenBackgroundConvId = null
        _activeConversationId.value = id
    }

    /** Opens a conversation from a notification tap without cancelling an active background run. */
    fun openConversationFromNotification(convId: String) {
        if (convId.isBlank()) return
        if (store.conversations.value.any { it.id == convId }) {
            _activeConversationId.value = convId
            if (unseenBackgroundConvId == convId) unseenBackgroundConvId = null
        }
    }

    fun deleteConversation(id: String, workspacePath: String = defaultWorkspacePath()) {
        if (_runningConversationId.value == id) {
            stopAgent()
        }
        if (unseenBackgroundConvId == id) unseenBackgroundConvId = null
        val remaining = store.conversations.value.filterNot { it.id == id }
        store.saveConversations(remaining)
        if (_activeConversationId.value == id) {
            if (remaining.isNotEmpty()) _activeConversationId.value = remaining.first().id
            else createNewConversation(workspacePath)
        }
    }

    fun clearTodos() {
        _activeTodos.value = emptyList()
    }

    suspend fun requestCommandApproval(
        convId: String,
        command: String,
        reason: String,
        workspaceDir: File,
    ): Boolean = commandApprovalMutex.withLock {
        if (store.settings.value.autoApproveCommands) {
            return@withLock true
        }
        val deferred = CompletableDeferred<Boolean>()
        val request = PendingCommandApproval(
            command = command,
            reason = reason,
            workspacePath = workspaceDir.absolutePath,
            deferred = deferred,
        )
        _pendingCommandApproval.value = request
        val prevStatus = _statusText.value
        _statusText.value = "Waiting for command approval"
        if (!_isAppInForeground.value) {
            notifyApprovalNeeded(convId, command, reason)
        }
        try {
            deferred.await()
        } finally {
            if (_pendingCommandApproval.value === request) {
                _pendingCommandApproval.value = null
            }
            if (_isRunning.value && _statusText.value == "Waiting for command approval") {
                _statusText.value = prevStatus.ifBlank { "Working…" }
            }
        }
    }

    fun resolveCommandApproval(approved: Boolean) {
        val current = _pendingCommandApproval.value ?: return
        _pendingCommandApproval.value = null
        current.deferred.complete(approved)
    }

    suspend fun requestUserQuestion(
        convId: String,
        question: String,
        options: List<String>,
        allowCustom: Boolean,
    ): String? = userQuestionMutex.withLock {
        val deferred = CompletableDeferred<String?>()
        val request = PendingUserQuestion(
            conversationId = convId,
            question = question,
            options = options,
            allowCustom = allowCustom,
            deferred = deferred,
        )
        _pendingUserQuestion.value = request
        val prevStatus = _statusText.value
        _statusText.value = "Waiting for your answer"
        if (!_isAppInForeground.value) {
            notifyQuestionNeeded(convId, question, options)
        }
        try {
            deferred.await()
        } finally {
            if (_pendingUserQuestion.value === request) {
                _pendingUserQuestion.value = null
            }
            cancelQuestionNotification()
            if (_isRunning.value && _statusText.value == "Waiting for your answer") {
                _statusText.value = prevStatus.ifBlank { "Working…" }
            }
        }
    }

    fun resolveUserQuestion(answer: String?) {
        val current = _pendingUserQuestion.value ?: return
        _pendingUserQuestion.value = null
        cancelQuestionNotification()
        current.deferred.complete(answer?.trim()?.takeIf { it.isNotEmpty() })
    }

    fun stopAgent() {
        val targetConvId = _runningConversationId.value ?: _activeConversationId.value
        val jobToCancel = agentJob
        agentJob = null
        jobToCancel?.cancel()
        _pendingCommandApproval.value?.let { pending ->
            _pendingCommandApproval.value = null
            pending.deferred.complete(false)
        }
        _pendingUserQuestion.value?.let { pending ->
            _pendingUserQuestion.value = null
            cancelQuestionNotification()
            pending.deferred.complete(null)
        }
        shellEngine.cancelActiveCommand()
        swarmController.finishSwarm(wasCancelled = true)
        liveViewController.onRunFinished()
        _runningConversationId.value = null
        _isRunning.value = false
        _statusText.value = ""
        if (targetConvId.isBlank()) return
        val conv = store.conversations.value.firstOrNull { it.id == targetConvId } ?: return
        updateConversation(conv.id, persist = true) { c ->
            c.copy(
                messages = c.messages.map { m ->
                    val hasRunningTools = m.tools.any { it.isRunning }
                    if (m.isStreaming || hasRunningTools) {
                        m.copy(
                            isStreaming = false,
                            tools = m.tools.map { t -> if (t.isRunning) t.copy(isRunning = false, exitCode = -1) else t },
                        )
                    } else m
                },
            )
        }
    }

    fun startRun(
        convId: String,
        workspaceDir: File,
        modelId: String,
        reasoningEffort: String,
        supportsVision: Boolean,
        maxImagesInHistory: Int,
        swarmMode: Boolean = false,
        modelContextLimit: Int? = null,
    ) {
        if (_isRunning.value) return
        ensureForegroundService()
        unseenBackgroundConvId = null
        _activeConversationId.value = convId
        _runningConversationId.value = convId
        _isRunning.value = true
        _statusText.value = if (swarmMode) "Initializing Swarm…" else "Thinking…"

        lateinit var launchedJob: Job
        launchedJob = scope.launch {
            var wasCancelled = false
            var runError: String? = null
            try {
                runError = runAgentLoop(
                    convId = convId,
                    workspaceDir = workspaceDir,
                    modelId = modelId,
                    reasoningEffort = reasoningEffort,
                    supportsVision = supportsVision,
                    maxImagesInHistory = maxImagesInHistory,
                    swarmMode = swarmMode,
                    modelContextLimit = modelContextLimit,
                )
            } catch (e: CancellationException) {
                wasCancelled = true
                throw e
            } catch (e: Exception) {
                runError = e.message ?: "Request failed"
                val errMsg = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    role = "assistant",
                    error = runError,
                )
                updateConversation(convId, persist = true) { c -> c.copy(messages = c.messages + errMsg) }
            } finally {
                if (swarmMode) swarmController.finishSwarm(wasCancelled = wasCancelled)
                liveViewController.onRunFinished()
                if (agentJob === launchedJob) {
                    agentJob = null
                    _runningConversationId.value = null
                    _isRunning.value = false
                    _statusText.value = ""
                }
                hasPendingAccountRefresh = true
                _runFinishedEvents.tryEmit(AgentRunFinishedEvent(convId, wasCancelled, runError))
                if (!wasCancelled && !_isAppInForeground.value) {
                    unseenBackgroundConvId = convId
                    val finishedConv = store.conversations.value.firstOrNull { it.id == convId }
                    val title = finishedConv?.title?.ifBlank { "Openmi" } ?: "Openmi"
                    val lastAssistant = finishedConv?.messages?.lastOrNull { it.role == "assistant" }
                    val preview = when {
                        !runError.isNullOrBlank() -> runError
                        !lastAssistant?.content.isNullOrBlank() -> lastAssistant.content.trim().take(180)
                        else -> "Background task completed."
                    }
                    notifyBackgroundComplete(convId, title, preview, !runError.isNullOrBlank())
                }
            }
        }
        agentJob = launchedJob
    }

    suspend fun validAccessToken(): String = tokenRefreshMutex.withLock {
        val current = store.session.value
        if (!current.isSignedIn) throw ApiException(401, "unauthorized", "Please sign in first.")
        val nowSec = System.currentTimeMillis() / 1000L
        if (current.expiresAtEpochSec > 0L && nowSec > current.expiresAtEpochSec - 90L && current.refreshToken.isNotBlank()) {
            val refreshed = runCatching { api.refreshSession(current.refreshToken) }.getOrNull()
            if (refreshed != null && refreshed.isSignedIn) {
                store.saveSession(refreshed)
                return@withLock refreshed.accessToken
            }
        }
        current.accessToken
    }

    private suspend fun runAgentLoop(
        convId: String,
        workspaceDir: File,
        modelId: String,
        reasoningEffort: String,
        supportsVision: Boolean,
        maxImagesInHistory: Int,
        swarmMode: Boolean = false,
        modelContextLimit: Int? = null,
    ): String? {
        val currentConv = store.conversations.value.firstOrNull { it.id == convId } ?: return null
        val browserEnabled = store.settings.value.browserEnabled
        browserController?.onAgentRunStarted(store.settings.value.browserMaxActionsPerRun)
        val leadName = if (swarmMode) "coordinator" else "openmi"
        val leadColor = SwarmSpec.colorForIndex(0)
        liveViewController.onRunStarted(workspaceDir, agentName = leadName, colorArgb = leadColor)
        if (swarmMode) {
            swarmController.startSwarm(
                title = currentConv.title.ifBlank { "Agent Swarm" },
                modelId = modelId,
            )
        }

        val wireMessages = mutableListOf<JsonObject>()
        val settings = store.settings.value
        val sysPrompt = SystemPrompt.joinSections(
            SystemPrompt.buildCore(workspaceDir, paths, settings),
            SystemPrompt.buildProjectContext(workspaceDir, paths),
            BrowserTool.SYSTEM_PROMPT_HINT.takeIf { browserEnabled },
            SwarmSpec.coordinatorSystemPrompt().takeIf { swarmMode },
            SafetyPolicy.PLAN_MODE_SYSTEM_PROMPT.takeIf { settings.planMode },
        )
        wireMessages += buildJsonObject {
            put("role", "system")
            put("content", sysPrompt)
        }
        // Archived/pre-compaction messages stay in the UI scrollback but are never sent to the model.
        val selectedMsgs = currentConv.messages.filterNot { it.compacted }

        // Prioritize keeping full base64 images on the newest user messages within the plan image cap
        val imageEnabledMsgIds = mutableSetOf<String>()
        if (supportsVision) {
            var remainingImages = maxImagesInHistory
            for (msg in selectedMsgs.asReversed()) {
                if (msg.role != "user") continue
                val imgCount = msg.attachments.count { it.isImage }
                if (imgCount > 0 && imgCount <= remainingImages) {
                    imageEnabledMsgIds += msg.id
                    remainingImages -= imgCount
                }
            }
        }

        // Give recent prior-turn assistant tool outputs a much higher budget than older turns
        val assistantIndicesWithTools = selectedMsgs.mapIndexedNotNull { idx, m ->
            if (m.role == "assistant" && m.tools.isNotEmpty()) idx else null
        }
        val recentToolMsgIndices = assistantIndicesWithTools.takeLast(4).toSet()

        selectedMsgs.forEachIndexed { idx, msg ->
            if (msg.role == "user") {
                val wireMsg = ChatAttachmentStore.buildWireUserMessage(
                    msg = msg,
                    includeImages = supportsVision && msg.id in imageEnabledMsgIds,
                )
                if (wireMsg != null) wireMessages += wireMsg
            } else if (msg.role == "assistant") {
                val perToolBudget = if (idx in recentToolMsgIndices) RECENT_PRIOR_TOOL_BUDGET else OLDER_PRIOR_TOOL_BUDGET
                val combined = buildString {
                    if (msg.content.isNotBlank()) append(msg.content)
                    if (msg.tools.isNotEmpty()) {
                        msg.tools.forEach { t ->
                            val rawOut = t.output
                            val rendered = if (rawOut.length <= perToolBudget) {
                                rawOut
                            } else {
                                rawOut.take(perToolBudget) + "\n…(${rawOut.length - perToolBudget} chars elided)"
                            }
                            append("\n[Tool ${t.toolName}: ${t.inputPreview}]\n$rendered")
                        }
                    }
                }.trim()
                if (combined.isNotBlank()) {
                    wireMessages += buildJsonObject {
                        put("role", msg.role)
                        put("content", combined)
                    }
                }
            }
        }

        // Record pre-turn checkpoint and chat snapshot for /undo, /diff, and /rewind
        val preTurnMessages = store.conversations.value.firstOrNull { it.id == convId }?.messages.orEmpty()
        val lastUserPrompt = preTurnMessages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val turnCp = checkpointManager.beginTurn(lastUserPrompt)
        _turnSnapshots.value = _turnSnapshots.value + TurnChatSnapshot(
            turnNumber = turnCp.turnNumber,
            checkpointId = turnCp.id,
            promptPreview = lastUserPrompt.take(70),
            messages = preTurnMessages.dropLast(if (preTurnMessages.lastOrNull()?.role == "user") 1 else 0),
        )

        val assistantMsgId = UUID.randomUUID().toString()
        updateConversation(convId, persist = true) { c ->
            c.copy(
                messages = c.messages + ChatMessage(
                    id = assistantMsgId,
                    role = "assistant",
                    isStreaming = true,
                ),
            )
        }

        val coordinatorExtraTools = buildList {
            if (swarmMode) addAll(SwarmSpec.coordinatorToolSchemas())
            if (browserEnabled) add(BrowserTool.toolSchema())
            mcpManager?.discoveredToolSpecs()?.forEach { add(it.toOpenAiToolJson()) }
        }
        val parallelSet = if (swarmMode) {
            READ_ONLY_PARALLEL_TOOLS + setOf("spawn_agent", SwarmSpec.TOOL_SPAWN_WORKER)
        } else {
            READ_ONLY_PARALLEL_TOOLS + setOf("spawn_agent")
        }

        var lastRequestPromptChars: Int? = null
        val llmSummarizer: suspend (List<JsonObject>) -> String? = { older ->
            val transcript = ChatCompactionAndExport.formatWireForSummary(older)
            val summaryMessages = listOf(
                buildJsonObject {
                    put("role", "system")
                    put("content", "You are a precise coding-agent handoff summarizer. Output only the requested Markdown checkpoint.")
                },
                buildJsonObject {
                    put("role", "user")
                    put("content", ChatCompactionAndExport.buildSummaryPrompt(transcript))
                },
            )
            val out = StringBuilder()
            var summaryError: String? = null
            runCatching {
                api.streamChat(
                    accessToken = validAccessToken(),
                    model = modelId,
                    messages = summaryMessages,
                    reasoningEffort = "auto",
                    allowedTools = emptyList(),
                    extraTools = emptyList(),
                    onEvent = { ev ->
                        when (ev) {
                            is ChatStreamEvent.TextDelta -> out.append(ev.text)
                            is ChatStreamEvent.Error -> summaryError = ev.message
                            else -> Unit
                        }
                    },
                )
            }.onFailure { if (it is CancellationException) throw it else summaryError = it.message }
            if (summaryError != null) null else out.toString().trim().takeIf { it.isNotEmpty() }
        }
        val runner = OpenmiAgentRunner(
            stream = { msgs, allowed, onEvent ->
                lastRequestPromptChars = ChatCompactionAndExport.activeChars(
                    store.conversations.value.firstOrNull { it.id == convId }?.messages.orEmpty(),
                )
                api.streamChat(
                    accessToken = validAccessToken(),
                    model = modelId,
                    messages = msgs,
                    reasoningEffort = reasoningEffort,
                    allowedTools = allowed,
                    extraTools = coordinatorExtraTools,
                    onEvent = onEvent,
                )
            },
            executeTool = { tc, onLive ->
                when (SwarmSpec.canonicalToolName(tc.toolName)) {
                    "spawn_agent" -> {
                        runExploreSubAgent(convId, tc.arguments, workspaceDir, modelId, reasoningEffort) { line ->
                            updateAssistantMessage(convId, assistantMsgId, persist = false) { m ->
                                m.copy(
                                    tools = m.tools.map { t ->
                                        if (t.callId == tc.callId) t.copy(progressLog = (t.progressLog + line + "\n").takeLast(6000)) else t
                                    },
                                )
                            }
                        }
                    }
                    SwarmSpec.TOOL_SET_TITLE -> {
                        val title = tc.arguments["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                        swarmController.setTitle(title)
                        ToolExecutionOutput("Swarm title set to: $title", exitCode = 0)
                    }
                    SwarmSpec.TOOL_POST_BOARD -> {
                        val msg = tc.arguments["message"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                        val kind = when (tc.arguments["kind"]?.jsonPrimitive?.contentOrNull?.lowercase()) {
                            "brief" -> SwarmPostKind.BRIEF
                            "finding" -> SwarmPostKind.FINDING
                            "verdict" -> SwarmPostKind.VERDICT
                            else -> SwarmPostKind.UPDATE
                        }
                        if (msg.isBlank()) {
                            ToolExecutionOutput("Error: message is required.", exitCode = 1)
                        } else {
                            swarmController.postToBoard(author = "coordinator", content = msg, kind = kind)
                            ToolExecutionOutput("Posted to Swarm Board.", exitCode = 0)
                        }
                    }
                    SwarmSpec.TOOL_READ_BOARD -> {
                        val limit = tc.arguments["limit"]?.jsonPrimitive?.intOrNull ?: 20
                        ToolExecutionOutput(swarmController.formatBoardForAgent(limit), exitCode = 0)
                    }
                    SwarmSpec.TOOL_STATUS -> {
                        ToolExecutionOutput(swarmController.formatStatusForAgent(), exitCode = 0)
                    }
                    SwarmSpec.TOOL_SPAWN_WORKER -> {
                        runSwarmWorker(
                            convId = convId,
                            args = tc.arguments,
                            workspaceDir = workspaceDir,
                            modelId = modelId,
                            reasoningEffort = reasoningEffort,
                        ) { line ->
                            updateAssistantMessage(convId, assistantMsgId, persist = false) { m ->
                                m.copy(
                                    tools = m.tools.map { t ->
                                        if (t.callId == tc.callId) t.copy(progressLog = (t.progressLog + line + "\n").takeLast(6000)) else t
                                    },
                                )
                            }
                        }
                    }
                    else -> {
                        toolExecutor.execute(
                            toolName = tc.toolName,
                            args = tc.arguments,
                            workspaceDir = workspaceDir,
                            onLiveOutput = onLive,
                            confirmCommand = { cmd, reason -> requestCommandApproval(convId, cmd, reason, workspaceDir) },
                            askUser = { question, options, allowCustom ->
                                requestUserQuestion(convId, question, options, allowCustom)
                            },
                            accessTokenProvider = { validAccessToken() },
                            liveView = liveViewController,
                            agentName = leadName,
                            agentRole = SwarmRole.COORDINATOR,
                            agentColorArgb = leadColor,
                            supportsVision = supportsVision,
                        )
                    }
                }
            },
            summarize = { n, a -> toolExecutor.summarizeCall(n, a) },
            parallelTools = parallelSet,
            maxParallel = if (swarmMode) SwarmSpec.MAX_PARALLEL_WORKERS else SubAgents.MAX_PARALLEL,
            activeTodosProvider = { formatActiveTodosForPrompt() },
            summarizeHistory = llmSummarizer,
        )
        val liveBufs = mutableMapOf<String, StringBuilder>()
        val hooks = object : AgentHooks {
            override fun onThinking(text: String) {
                if (_statusText.value != "Thinking…") _statusText.value = if (swarmMode) "Swarm coordinating…" else "Thinking…"
                liveViewController.onThinking(leadName, SwarmRole.COORDINATOR, leadColor, text)
                if (swarmMode) swarmController.updateMember("coordinator", currentAction = "Coordinating…")
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m -> m.withThinkingDelta(text) }
            }

            override fun onText(text: String) {
                if (_statusText.value != "Responding…") _statusText.value = "Responding…"
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m -> m.withTextDelta(text) }
            }

            override fun onFailover(message: String) {
                _statusText.value = "Switched backup AI…"
                updateAssistantMessage(convId, assistantMsgId, persist = true) { m -> m.copy(failoverNote = message) }
            }

            override fun onQueueStatus(status: String, position: Int, estimatedWaitSec: Int, tier: String, pool: String) {
                if (status == "waiting") {
                    val note = when {
                        tier.equals("cooldown", ignoreCase = true) ->
                            "Rate limit cooldown · auto-retrying in ~${estimatedWaitSec}s…"
                        tier.equals("retrying", ignoreCase = true) ->
                            "Slow provider · auto-retrying ($position/3) in ~${estimatedWaitSec}s…"
                        else -> {
                            val tierLabel = when (tier.lowercase()) {
                                "ultra" -> "Ultra"
                                "paid" -> "Paid"
                                else -> "Free"
                            }
                            "Queued (#$position) · Est. ~${estimatedWaitSec}s · Priority: $tierLabel"
                        }
                    }
                    _statusText.value = note
                    updateAssistantMessage(convId, assistantMsgId, persist = false) { m -> m.copy(queueNote = note) }
                } else {
                    _statusText.value = "Thinking…"
                    updateAssistantMessage(convId, assistantMsgId, persist = false) { m -> m.copy(queueNote = "") }
                }
            }

            override fun onToolStart(call: ChatStreamEvent.ToolCall, summary: String, preview: String) {
                _statusText.value = "Running $summary…"
                liveViewController.onToolStarted(call.callId, leadName, SwarmRole.COORDINATOR, leadColor, call.toolName, summary, preview)
                if (swarmMode) {
                    val activePath = call.arguments["path"]?.jsonPrimitive?.contentOrNull
                    swarmController.updateMember(
                        name = "coordinator",
                        currentAction = "$summary ${preview.take(40)}".trim(),
                        activeFile = activePath,
                        incrementTools = true,
                    )
                }
                val cmdTimeoutSec = if (call.toolName == "run_command") {
                    val reqMs = call.arguments["timeout_ms"]?.jsonPrimitive?.longOrNull
                    (OpenmiShellEngine.resolveCommandTimeoutMs(reqMs) / 1000L).toInt()
                } else 0
                val item = ToolExecutionItem(
                    callId = call.callId,
                    toolName = call.toolName,
                    summary = summary,
                    inputPreview = preview,
                    isRunning = true,
                    timeoutSec = cmdTimeoutSec,
                )
                updateAssistantMessage(convId, assistantMsgId, persist = true) { m -> m.withToolStarted(item) }
            }

            override fun onToolLive(callId: String, chunk: String) {
                liveViewController.onToolLiveOutput(callId, chunk)
                val buf = liveBufs.getOrPut(callId) { StringBuilder() }
                buf.append(chunk)
                val snapshot = buf.toString().takeLast(6000)
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m ->
                    m.copy(tools = m.tools.map { t -> if (t.callId == callId) t.copy(output = snapshot) else t })
                }
            }

            override fun onToolDone(call: ChatStreamEvent.ToolCall, output: ToolExecutionOutput, durationMs: Long) {
                output.updatedTodos?.let { _activeTodos.value = it }
                liveViewController.onToolFinished(call.callId, output.resultText, output.exitCode)
                _statusText.value = if (swarmMode) "Swarm coordinating…" else "Thinking…"
                updateAssistantMessage(convId, assistantMsgId, persist = true) { m ->
                    m.copy(
                        tools = m.tools.map { t ->
                            if (t.callId == call.callId) {
                                t.copy(
                                    output = output.resultText,
                                    exitCode = output.exitCode,
                                    isRunning = false,
                                    durationMs = durationMs,
                                    timedOut = output.timedOut,
                                    subRequests = output.subAgentRequests,
                                )
                            } else t
                        },
                    )
                }
            }

            override fun onTurnEnd() {
                // Add spacing if assistant starts writing again on the next turn
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m -> m.withTurnBoundary() }
            }

            override fun onTurnUsage(done: ChatStreamEvent.Done) {
                _turnUsageEvents.tryEmit(done.copy(requestPromptChars = lastRequestPromptChars))
            }

            override fun onContextTrimmed() {
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m ->
                    if (m.contextNote.isNotBlank()) m
                    else m.copy(contextNote = "Context auto-compacted · older tool outputs trimmed")
                }
            }

            override fun onContextCompacted(summary: String, summarizedMessages: Int, prunedToolOutputs: Int) {
                store.updateConversations(persist = true) { list ->
                    list.map { conv ->
                        if (conv.id != convId) conv else {
                            val res = ChatCompactionAndExport.compactForContext(
                                messages = conv.messages,
                                contextLimit = modelContextLimit,
                                summaryOverride = summary,
                                autoCompacted = true,
                                force = true,
                                forceStage2 = true,
                            )
                            conv.copy(
                                messages = if (res.changed) res.newMessages else conv.messages,
                                lastPromptTokens = null,
                                lastCompletionTokens = null,
                                lastPromptChars = null,
                                updatedAtMs = System.currentTimeMillis(),
                            )
                        }
                    }
                }
                updateAssistantMessage(convId, assistantMsgId, persist = false) { m ->
                    if (m.contextNote.isNotBlank()) m
                    else m.copy(contextNote = "Context auto-compacted · checkpoint saved")
                }
            }
        }

        var finalError: String? = null
        try {
            val isPlanMode = store.settings.value.planMode
            val mainCfg = RunConfig(
                allowedTools = if (isPlanMode) SafetyPolicy.READ_ONLY_TOOLS.toList() else null,
                toolResultCap = 16_000,
                maxHistoryChars = 220_000,
                modelContextLimit = modelContextLimit,
                initialPromptTokens = currentConv.lastPromptTokens,
                initialPromptChars = currentConv.lastPromptChars,
            )
            val result = runner.run(wireMessages, mainCfg, hooks)
            result.error?.let { err ->
                finalError = err
                updateAssistantMessage(convId, assistantMsgId, persist = true) { m ->
                    m.copy(
                        error = err,
                        isStreaming = false,
                        tools = m.tools.map { t -> if (t.isRunning) t.copy(isRunning = false, exitCode = -1) else t },
                    )
                }
            }
            runCatching {
                toolExecutor.runStopHooks(workspaceDir, if (finalError == null) "completed" else "error")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finalError = e.message ?: "Request failed"
            updateAssistantMessage(convId, assistantMsgId, persist = true) { m ->
                m.copy(
                    error = finalError,
                    isStreaming = false,
                    tools = m.tools.map { t -> if (t.isRunning) t.copy(isRunning = false, exitCode = -1) else t },
                )
            }
        } finally {
            updateAssistantMessage(convId, assistantMsgId, persist = true) { m ->
                m.copy(
                    isStreaming = false,
                    tools = m.tools.map { t -> if (t.isRunning) t.copy(isRunning = false, exitCode = -1) else t },
                )
            }
        }
        return finalError
    }

    private suspend fun runSwarmWorker(
        convId: String,
        args: JsonObject,
        workspaceDir: File,
        modelId: String,
        reasoningEffort: String,
        onProgress: (String) -> Unit,
    ): ToolExecutionOutput {
        val rawName = args["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val brief = args["brief"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        if (brief.isBlank()) return ToolExecutionOutput("Error: brief is required for spawn_worker.", exitCode = 1)
        val role = SwarmRole.fromWire(args["role"]?.jsonPrimitive?.contentOrNull)
        val ownedFiles = SwarmSpec.parseFilesArg(args)
        val member = swarmController.registerMember(
            rawName = rawName,
            role = role,
            ownedFiles = ownedFiles,
            modelId = modelId,
            brief = brief,
        )
        val allowedTools = if (role == SwarmRole.RESEARCHER) SwarmSpec.RESEARCHER_TOOLS else SwarmSpec.WORKER_TOOLS
        val workerExtraTools = SwarmSpec.workerToolSchemas()

        val child = OpenmiAgentRunner(
            stream = { msgs, allowed, onEvent ->
                api.streamChat(
                    accessToken = validAccessToken(),
                    model = modelId,
                    messages = msgs,
                    reasoningEffort = reasoningEffort,
                    allowedTools = allowed,
                    extraTools = workerExtraTools,
                    onEvent = onEvent,
                )
            },
            executeTool = { tc, onLive ->
                when (SwarmSpec.canonicalToolName(tc.toolName)) {
                    SwarmSpec.TOOL_POST_BOARD -> {
                        val msg = tc.arguments["message"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                        val kind = when (tc.arguments["kind"]?.jsonPrimitive?.contentOrNull?.lowercase()) {
                            "finding" -> SwarmPostKind.FINDING
                            "verdict" -> SwarmPostKind.VERDICT
                            else -> SwarmPostKind.UPDATE
                        }
                        if (msg.isBlank()) {
                            ToolExecutionOutput("Error: message is required.", exitCode = 1)
                        } else {
                            swarmController.postToBoard(author = member.name, content = msg, kind = kind)
                            ToolExecutionOutput("Posted to Swarm Board as @${member.name}.", exitCode = 0)
                        }
                    }
                    SwarmSpec.TOOL_READ_BOARD -> {
                        val limit = tc.arguments["limit"]?.jsonPrimitive?.intOrNull ?: 15
                        ToolExecutionOutput(swarmController.formatBoardForAgent(limit), exitCode = 0)
                    }
                    else -> {
                        toolExecutor.execute(
                            toolName = tc.toolName,
                            args = tc.arguments,
                            workspaceDir = workspaceDir,
                            onLiveOutput = onLive,
                            confirmCommand = { cmd, reason -> requestCommandApproval(convId, cmd, reason, workspaceDir) },
                            accessTokenProvider = { validAccessToken() },
                            liveView = liveViewController,
                            agentName = member.name,
                            agentRole = role,
                            agentColorArgb = member.colorArgb,
                        )
                    }
                }
            },
            summarize = { n, a -> toolExecutor.summarizeCall(n, a) },
            parallelTools = READ_ONLY_PARALLEL_TOOLS,
        )

        val swarmTitle = swarmController.session.value.title
        val boardContext = swarmController.formatBoardForAgent(12)
        val workerSettings = store.settings.value
        val workerPrompt = SystemPrompt.joinSections(
            SystemPrompt.buildCore(workspaceDir, paths, workerSettings),
            SystemPrompt.buildProjectContext(workspaceDir, paths),
            SwarmSpec.workerSystemPrompt(member.name, role, ownedFiles, swarmTitle),
            SafetyPolicy.PLAN_MODE_SYSTEM_PROMPT.takeIf { workerSettings.planMode },
        )
        val messages = listOf(
            buildJsonObject {
                put("role", "system")
                put("content", workerPrompt)
            },
            buildJsonObject {
                put("role", "user")
                put(
                    "content",
                    "Recent Swarm Board:\n$boardContext\n\nYour Assignment (@${member.name}):\n$brief",
                )
            },
        )
        val cfg = RunConfig(
            allowedTools = allowedTools,
            maxIterations = SwarmSpec.MAX_WORKER_ITERATIONS,
            toolResultCap = SwarmSpec.MAX_WORKER_TOOL_RESULT_CHARS,
            maxHistoryChars = SwarmSpec.MAX_WORKER_HISTORY_CHARS,
            finalizeOnFailure = true,
        )
        val hooks = object : AgentHooks {
            override fun onThinking(text: String) {
                liveViewController.onThinking(member.name, role, member.colorArgb, text)
            }

            override fun onToolStart(call: ChatStreamEvent.ToolCall, summary: String, preview: String) {
                val activePath = call.arguments["path"]?.jsonPrimitive?.contentOrNull
                swarmController.updateMember(
                    name = member.name,
                    status = SwarmMemberStatus.WORKING,
                    currentAction = "$summary ${preview.take(40)}".trim(),
                    activeFile = activePath,
                    incrementTools = true,
                )
                liveViewController.onToolStarted(
                    callId = "${member.name}:${call.callId}",
                    agentName = member.name,
                    role = role,
                    colorArgb = member.colorArgb,
                    toolName = call.toolName,
                    summary = summary,
                    preview = preview,
                )
                onProgress("[@${member.name}] → $summary ${preview.take(90)}")
            }

            override fun onToolLive(callId: String, chunk: String) {
                liveViewController.onToolLiveOutput("${member.name}:$callId", chunk)
            }

            override fun onToolDone(call: ChatStreamEvent.ToolCall, output: ToolExecutionOutput, durationMs: Long) {
                liveViewController.onToolFinished("${member.name}:${call.callId}", output.resultText, output.exitCode)
            }

            override fun onTurnUsage(done: ChatStreamEvent.Done) {
                _turnUsageEvents.tryEmit(done)
            }
        }

        val result = child.run(messages, cfg, hooks)
        val summaryText = result.finalText.trim().ifBlank { "(completed with no text summary)" }
        val finalStatus = if (result.error != null && result.finalText.isBlank()) SwarmMemberStatus.ERROR else SwarmMemberStatus.DONE
        swarmController.updateMember(
            name = member.name,
            status = finalStatus,
            currentAction = if (finalStatus == SwarmMemberStatus.ERROR) "Error: ${result.error?.take(60)}" else "Done",
            requests = result.requests,
            summary = summaryText.take(600),
        )
        // Auto-post concise completion update if worker didn't already post a verdict/update recently
        val postedRecently = swarmController.session.value.board.takeLast(6).any { it.author == member.name }
        if (!postedRecently) {
            swarmController.postToBoard(
                author = member.name,
                content = summaryText.take(500),
                kind = if (role == SwarmRole.VERIFIER) SwarmPostKind.VERDICT else SwarmPostKind.UPDATE,
            )
        }
        val capped = if (summaryText.length > SwarmSpec.MAX_WORKER_SUMMARY_CHARS) {
            summaryText.take(SwarmSpec.MAX_WORKER_SUMMARY_CHARS) + "\n…(truncated)"
        } else summaryText
        val out = buildString {
            appendLine("[swarm:@${member.name} (${role.displayLabel}) result]")
            append(capped)
            if (result.error != null) append("\n\n(stopped early: ${result.error})")
        }
        return ToolExecutionOutput(
            resultText = out,
            exitCode = if (finalStatus == SwarmMemberStatus.ERROR) 1 else 0,
            subAgentRequests = result.requests,
        )
    }

    private suspend fun runExploreSubAgent(
        convId: String,
        args: JsonObject,
        workspaceDir: File,
        modelId: String,
        reasoningEffort: String,
        onProgress: (String) -> Unit,
    ): ToolExecutionOutput {
        val customAgents = CustomAgentLoader.loadProjectAgents(workspaceDir)
        val customMap = customAgents.associateBy { it.name.lowercase() }
        val req = SubAgents.parseSpawn(args, depth = 0, customAgentNames = customMap.keys)
        val ok = when (req) {
            is SubAgents.SpawnRequest.Refused -> return ToolExecutionOutput(req.message, exitCode = 1)
            is SubAgents.SpawnRequest.Ok -> req
        }
        val customAgent = customMap[ok.type.lowercase()]
        val isResearcher = ok.type == "researcher"
        val allowResearcherBrowser = isResearcher && store.settings.value.browserEnabled
        val subAgentName = ok.type
        val subAgentColor = SwarmSpec.colorForIndex(if (isResearcher) 5 else if (customAgent != null) 3 else 2)
        val effectiveModel = customAgent?.model ?: modelId
        val childExtraTools = if (allowResearcherBrowser) listOf(BrowserTool.toolSchema()) else emptyList()
        val child = OpenmiAgentRunner(
            stream = { msgs, allowed, onEvent ->
                api.streamChat(validAccessToken(), effectiveModel, msgs, reasoningEffort, allowed, childExtraTools, onEvent)
            },
            executeTool = { tc, onLive ->
                toolExecutor.execute(
                    toolName = tc.toolName,
                    args = tc.arguments,
                    workspaceDir = workspaceDir,
                    onLiveOutput = onLive,
                    confirmCommand = { cmd, reason -> requestCommandApproval(convId, cmd, reason, workspaceDir) },
                    accessTokenProvider = { validAccessToken() },
                    liveView = liveViewController,
                    agentName = subAgentName,
                    agentRole = SwarmRole.RESEARCHER,
                    agentColorArgb = subAgentColor,
                    supportsVision = false,
                )
            },
            summarize = { n, a -> toolExecutor.summarizeCall(n, a) },
            parallelTools = READ_ONLY_PARALLEL_TOOLS,
        )
        val agentPrompt = when {
            customAgent != null -> customAgent.instructions
            isResearcher -> SubAgents.RESEARCHER_SYSTEM_PROMPT
            else -> SubAgents.EXPLORE_SYSTEM_PROMPT
        }
        val subSettings = store.settings.value
        val subSystemPrompt = SystemPrompt.joinSections(
            SystemPrompt.buildCore(workspaceDir, paths, subSettings),
            SystemPrompt.buildProjectContext(workspaceDir, paths),
            BrowserTool.SYSTEM_PROMPT_HINT.takeIf { allowResearcherBrowser },
            agentPrompt,
            SafetyPolicy.PLAN_MODE_SYSTEM_PROMPT.takeIf { subSettings.planMode },
        )
        val messages = listOf(
            buildJsonObject {
                put("role", "system")
                put("content", subSystemPrompt)
            },
            buildJsonObject {
                put("role", "user")
                put("content", SubAgents.buildChildPrompt(ok.prompt, ok.context))
            },
        )
        val allowed = when {
            customAgent != null -> customAgent.allowedTools ?: SubAgents.EXPLORE_TOOLS
            isResearcher -> if (allowResearcherBrowser) SubAgents.RESEARCHER_TOOLS else SubAgents.RESEARCHER_TOOLS.filter { it != BrowserTool.TOOL_NAME }
            else -> SubAgents.EXPLORE_TOOLS
        }
        val cfg = RunConfig(
            allowedTools = allowed,
            maxIterations = if (isResearcher) SubAgents.MAX_RESEARCHER_ITERATIONS else SubAgents.MAX_SUBAGENT_ITERATIONS,
            toolResultCap = SubAgents.MAX_TOOL_RESULT_CHARS,
            maxHistoryChars = SubAgents.MAX_HISTORY_CHARS,
            finalizeOnFailure = true,
        )
        val progressHooks = object : AgentHooks {
            override fun onToolStart(call: ChatStreamEvent.ToolCall, summary: String, preview: String) {
                liveViewController.onToolStarted("$subAgentName:${call.callId}", subAgentName, SwarmRole.RESEARCHER, subAgentColor, call.toolName, summary, preview)
                onProgress("→ $summary ${preview.take(100)}")
            }

            override fun onToolDone(call: ChatStreamEvent.ToolCall, output: ToolExecutionOutput, durationMs: Long) {
                liveViewController.onToolFinished("$subAgentName:${call.callId}", output.resultText, output.exitCode)
            }

            override fun onTurnUsage(done: ChatStreamEvent.Done) {
                _turnUsageEvents.tryEmit(done)
            }
        }
        val result = child.run(messages, cfg, progressHooks)
        val summary = SubAgents.formatSummary(result.finalText, ok.type)
        val text = if (result.error != null) "$summary\n\n(sub-agent stopped early: ${result.error})" else summary
        return ToolExecutionOutput(
            text,
            exitCode = if (result.error != null && result.finalText.isBlank()) 1 else 0,
            subAgentRequests = result.requests,
        )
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

    private fun updateAssistantMessage(
        convId: String,
        msgId: String,
        persist: Boolean = true,
        transform: (ChatMessage) -> ChatMessage,
    ) {
        updateConversation(convId, persist = persist) { c ->
            c.copy(messages = c.messages.map { if (it.id == msgId) transform(it) else it })
        }
    }

    private fun formatActiveTodosForPrompt(): String? {
        val todos = _activeTodos.value
        if (todos.isEmpty()) return null
        return buildString {
            appendLine("## Active Todo Checklist (keep updated with `todo_write`)")
            todos.forEach { item ->
                val marker = when (item.status.lowercase()) {
                    "completed", "done" -> "[x]"
                    "in_progress", "active" -> "[~]"
                    else -> "[ ]"
                }
                appendLine("- $marker ${item.content}")
            }
        }.trim()
    }

    private fun defaultWorkspacePath(): String {
        val configured = store.settings.value.activeWorkspacePath.trim()
        return configured.ifBlank { paths.projectsDir.absolutePath }
    }

    companion object {
        val READ_ONLY_PARALLEL_TOOLS: Set<String> = setOf(
            "read_file",
            "grep",
            "glob",
            "list_dir",
            "web_fetch",
        )
        const val RECENT_PRIOR_TOOL_BUDGET = 8_000
        const val OLDER_PRIOR_TOOL_BUDGET = 1_500
    }
}
