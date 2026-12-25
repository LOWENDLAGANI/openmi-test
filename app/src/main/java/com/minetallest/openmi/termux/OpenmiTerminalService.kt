package com.minetallest.openmi.termux

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.minetallest.openmi.OpenmiActivity
import com.minetallest.openmi.OpenmiApp
import com.minetallest.openmi.data.OpenmiNotifications
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Foreground service hosting live interactive Termux PTY sessions (`TerminalSession`)
 * and keeping the process + wake lock active while the autonomous AI agent runs in the background.
 */
class OpenmiTerminalService : Service() {

    inner class LocalBinder : Binder() {
        val service: OpenmiTerminalService get() = this@OpenmiTerminalService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var paths: OpenmiPaths
    private var wakeLock: PowerManager.WakeLock? = null
    private var userKeepAwake: Boolean = false
    private var agentRunning: Boolean = false
    private var agentStatusText: String = ""
    private var agentNeedsApproval: Boolean = false
    private var agentNeedsAnswer: Boolean = false
    private var agentConversationId: String? = null
    private var devPackInstalling: Boolean = false
    private var devPackStatusText: String = ""

    private val _sessions = MutableStateFlow<List<TerminalSession>>(emptyList())
    val sessions: StateFlow<List<TerminalSession>> = _sessions.asStateFlow()

    private val _activeSessionIndex = MutableStateFlow(0)
    val activeSessionIndex: StateFlow<Int> = _activeSessionIndex.asStateFlow()

    private val _sessionVersion = MutableStateFlow(0L)
    val sessionVersion: StateFlow<Long> = _sessionVersion.asStateFlow()

    var onSessionChangedCallback: ((TerminalSession) -> Unit)? = null

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            onSessionChangedCallback?.invoke(changedSession)
        }

        override fun onTitleChanged(changedSession: TerminalSession) {
            _sessionVersion.value++
        }

        override fun onSessionFinished(finishedSession: TerminalSession) {
            _sessionVersion.value++
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
            if (!text.isNullOrEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Openmi Terminal", text))
            }
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@OpenmiTerminalService)?.toString()
            if (!clip.isNullOrEmpty()) {
                session?.emulator?.paste(clip)
            }
        }

        override fun onBell(session: TerminalSession) = Unit
        override fun onColorsChanged(session: TerminalSession) {
            onSessionChangedCallback?.invoke(session)
        }

        override fun onTerminalCursorStateChange(state: Boolean) = Unit
        override fun setTerminalShellPid(session: TerminalSession, pid: Int) = Unit
        override fun getTerminalCursorStyle(): Int = 0
        override fun logError(tag: String?, message: String?) { Log.e(tag ?: TAG, message.orEmpty()) }
        override fun logWarn(tag: String?, message: String?) { Log.w(tag ?: TAG, message.orEmpty()) }
        override fun logInfo(tag: String?, message: String?) { Log.i(tag ?: TAG, message.orEmpty()) }
        override fun logDebug(tag: String?, message: String?) { Log.d(tag ?: TAG, message.orEmpty()) }
        override fun logVerbose(tag: String?, message: String?) { Log.v(tag ?: TAG, message.orEmpty()) }
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            Log.e(tag ?: TAG, message.orEmpty(), e)
        }

        override fun logStackTrace(tag: String?, e: Exception?) {
            Log.e(tag ?: TAG, "stacktrace", e)
        }
    }

    override fun onCreate() {
        super.onCreate()
        paths = OpenmiPaths(this)
        paths.ensureBaseDirs()
        createNotificationChannel()
        val app = application as? OpenmiApp
        if (app != null) {
            userKeepAwake = app.settingsStore.settings.value.terminalKeepAwake
            agentRunning = app.agentController.isRunning.value
            agentStatusText = app.agentController.statusText.value
            agentNeedsApproval = app.agentController.pendingCommandApproval.value != null
            agentNeedsAnswer = app.agentController.pendingUserQuestion.value != null
            agentConversationId = app.agentController.runningConversationId.value
            val initialDevPack = app.bootstrapManager.devPackState.value
            devPackInstalling = initialDevPack is DevPackState.Installing
            devPackStatusText = if (initialDevPack is DevPackState.Installing) {
                "Installing AI Dev Pack (${initialDevPack.completedCount}/${initialDevPack.totalCount})"
            } else {
                ""
            }
        }
        val notification = buildNotification(0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        syncWakeLock()
        if (app != null) {
            serviceScope.launch {
                combine(
                    app.agentController.isRunning,
                    app.agentController.statusText,
                    app.agentController.pendingCommandApproval,
                    app.agentController.pendingUserQuestion,
                    app.agentController.runningConversationId,
                ) { running, status, approval, question, convId ->
                    AgentNotifState(running, status, approval != null, question != null, convId)
                }.collect { st ->
                    agentRunning = st.running
                    agentStatusText = st.statusText
                    agentNeedsApproval = st.needsApproval
                    agentNeedsAnswer = st.needsAnswer
                    agentConversationId = st.convId
                    syncWakeLock()
                    updateNotification()
                }
            }
            serviceScope.launch {
                app.bootstrapManager.devPackState.collect { st ->
                    devPackInstalling = st is DevPackState.Installing
                    devPackStatusText = if (st is DevPackState.Installing) {
                        val pkgSuffix = st.currentPackage?.let { " · $it" }.orEmpty()
                        "Installing AI Dev Pack (${st.completedCount}/${st.totalCount})$pkgSuffix"
                    } else {
                        ""
                    }
                    syncWakeLock()
                    updateNotification()
                }
            }
        }
    }

    private data class AgentNotifState(
        val running: Boolean,
        val statusText: String,
        val needsApproval: Boolean,
        val needsAnswer: Boolean,
        val convId: String?,
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                (application as? OpenmiApp)?.agentController?.stopAgent()
                closeAllSessions()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP_AGENT -> {
                (application as? OpenmiApp)?.agentController?.stopAgent()
            }
            ACTION_NEW_SHELL -> {
                createSession()
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        serviceScope.cancel()
        releaseWakeLock()
        closeAllSessions()
        super.onDestroy()
    }

    fun ensureDefaultSession(): TerminalSession {
        val current = _sessions.value
        if (current.isNotEmpty()) {
            return current[_activeSessionIndex.value.coerceIn(0, current.lastIndex)]
        }
        return createSession(cwd = paths.projectsDir.absolutePath)
    }

    fun createSession(cwd: String? = null, initialCommand: String? = null): TerminalSession {
        paths.ensureBaseDirs()
        val workDirFile = cwd?.let { java.io.File(it) }?.takeIf { it.isDirectory } ?: paths.projectsDir
        val workDir = workDirFile.absolutePath
        val env = paths.buildEnvironmentArray()
        val (executable, args) = when (paths.activeShellMode) {
            ShellMode.NATIVE_TERMUX -> {
                val shell = paths.interactiveShellPath
                val shellArgs = if (shell.endsWith("/bash")) arrayOf("-l") else emptyArray()
                shell to shellArgs
            }
            ShellMode.ANDROID_SH -> "/system/bin/sh" to emptyArray()
        }
        val session = TerminalSession(executable, workDir, args, env, 2000, sessionClient)
        session.mSessionName = "Shell ${_sessions.value.size + 1}"
        val updated = _sessions.value + session
        _sessions.value = updated
        _activeSessionIndex.value = updated.lastIndex
        updateNotification()
        if (!initialCommand.isNullOrBlank()) {
            session.write("$initialCommand\n")
        }
        return session
    }

    fun selectSession(index: Int) {
        val list = _sessions.value
        if (list.isEmpty()) return
        _activeSessionIndex.value = index.coerceIn(0, list.lastIndex)
    }

    fun closeSession(index: Int) {
        val list = _sessions.value.toMutableList()
        if (index !in list.indices) return
        val removed = list.removeAt(index)
        runCatching { removed.finishIfRunning() }
        _sessions.value = list
        if (list.isEmpty()) {
            createSession()
        } else {
            _activeSessionIndex.value = index.coerceAtMost(list.lastIndex)
        }
        updateNotification()
    }

    fun closeAllSessions() {
        _sessions.value.forEach { runCatching { it.finishIfRunning() } }
        _sessions.value = emptyList()
    }

    fun setWakeLock(enabled: Boolean) {
        userKeepAwake = enabled
        syncWakeLock()
    }

    private fun syncWakeLock() {
        if (userKeepAwake || agentRunning || devPackInstalling) acquireWakeLock() else releaseWakeLock()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Openmi::TerminalWakeLock").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(_sessions.value.size))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Openmi Background Engine",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps on-device Linux shell sessions and autonomous AI runs active in the background"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(sessionCount: Int): Notification {
        val openIntent = Intent(this, OpenmiActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            agentConversationId?.takeIf { it.isNotBlank() }?.let { convId ->
                putExtra(OpenmiNotifications.EXTRA_CONVERSATION_ID, convId)
            }
        }
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val openPi = PendingIntent.getActivity(this, 0, openIntent, piFlags)
        val stopIntent = Intent(this, OpenmiTerminalService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(this, 1, stopIntent, piFlags)
        val newShellIntent = Intent(this, OpenmiTerminalService::class.java).apply { action = ACTION_NEW_SHELL }
        val newShellPi = PendingIntent.getService(this, 2, newShellIntent, piFlags)
        val stopAgentIntent = Intent(this, OpenmiTerminalService::class.java).apply { action = ACTION_STOP_AGENT }
        val stopAgentPi = PendingIntent.getService(this, 3, stopAgentIntent, piFlags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val title = when {
            agentNeedsApproval -> "Openmi AI · Approval Needed"
            agentNeedsAnswer -> "Openmi AI · Question"
            agentRunning -> "Openmi AI · Running"
            else -> "Openmi Linux"
        }
        val shellText = if (sessionCount <= 1) "1 active shell session" else "$sessionCount active shell sessions"
        val body = when {
            agentRunning -> {
                val status = agentStatusText.ifBlank { "Working in background…" }
                if (sessionCount > 0) "$status · $shellText" else status
            }
            devPackInstalling -> devPackStatusText.ifBlank { "Installing AI Dev Pack in background…" }
            else -> shellText
        }
        builder
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(com.minetallest.openmi.R.drawable.ic_notification_openmi)
            .setContentIntent(openPi)
            .setOngoing(true)
        if (agentRunning) {
            builder.addAction(Notification.Action.Builder(null, "Stop AI", stopAgentPi).build())
        } else {
            builder.addAction(Notification.Action.Builder(null, "New Shell", newShellPi).build())
        }
        builder.addAction(Notification.Action.Builder(null, "Exit", stopPi).build())
        return builder.build()
    }

    companion object {
        private const val TAG = "OpenmiTerminalService"
        private const val CHANNEL_ID = "openmi_terminal_channel"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_STOP = "com.minetallest.openmi.action.STOP_TERMINAL"
        private const val ACTION_STOP_AGENT = "com.minetallest.openmi.action.STOP_AGENT"
        private const val ACTION_NEW_SHELL = "com.minetallest.openmi.action.NEW_SHELL"

        fun ensureStarted(context: Context) {
            val svcIntent = Intent(context, OpenmiTerminalService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(svcIntent)
                } else {
                    context.startService(svcIntent)
                }
            }
        }
    }
}
