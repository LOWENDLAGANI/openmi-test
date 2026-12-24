package com.minetallest.openmi.termux

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class ShellCommandResult(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean = false,
    val durationMs: Long = 0L,
)

data class BackgroundTaskInfo(
    val taskId: String,
    val command: String,
    val process: Process,
    val logBuffer: StringBuffer,
    val startedAtMs: Long,
    val maxDurationMs: Long = OpenmiShellEngine.DEFAULT_BG_TIMEOUT_MS,
    @Volatile var finished: Boolean = false,
    @Volatile var finishedAtMs: Long = 0L,
    @Volatile var timedOut: Boolean = false,
    @Volatile var exitCode: Int? = null,
)

/**
 * Direct command execution engine for Openmi's autonomous AI agent.
 *
 * Executes commands directly against the native patched Termux prefix (`files/usr`),
 * falling back to Android `/system/bin/sh` only when native Termux is not yet installed.
 *
 * Supports live streaming callbacks, head+tail 16 KB output capping, timeout enforcement,
 * thread-safe cancellation of parallel foreground processes, and background task tracking.
 */
class OpenmiShellEngine(private val paths: OpenmiPaths) {

    private val backgroundTasks = ConcurrentHashMap<String, BackgroundTaskInfo>()
    private val activeForegroundProcesses = ConcurrentHashMap<String, Process>()

    fun cancelActiveCommand() {
        val snapshot = activeForegroundProcesses.values.toList()
        activeForegroundProcesses.clear()
        for (proc in snapshot) {
            terminateProcess(proc)
        }
    }

    val activeForegroundCount: Int
        get() = activeForegroundProcesses.size

    suspend fun runCommand(
        command: String,
        cwd: File? = null,
        timeoutMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
        onOutputChunk: ((String) -> Unit)? = null,
    ): ShellCommandResult = withContext(Dispatchers.IO) {
        paths.ensureBaseDirs()
        val workDir = (cwd?.takeIf { it.isDirectory } ?: paths.projectsDir).apply { mkdirs() }
        val started = System.currentTimeMillis()
        val mode = paths.activeShellMode
        val pb = buildShellProcessBuilder(command, workDir).apply {
            redirectErrorStream(true)
        }

        val runId = UUID.randomUUID().toString()
        val proc = pb.start()
        activeForegroundProcesses[runId] = proc
        // Close stdin immediately so non-interactive AI commands waiting for input receive EOF instead of hanging
        runCatching { proc.outputStream.close() }

        val outputBuilder = StringBuilder()
        val readerThread = thread(start = true, isDaemon = true) {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    val buf = CharArray(2048)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1) {
                        val chunk = String(buf, 0, n)
                        synchronized(outputBuilder) {
                            if (outputBuilder.length < MAX_BUFFER_CHARS) {
                                outputBuilder.append(chunk)
                            }
                        }
                        onOutputChunk?.invoke(chunk)
                    }
                }
            }
        }

        val clampedTimeout = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val exited = proc.waitFor(clampedTimeout, TimeUnit.MILLISECONDS)
        if (!exited) {
            terminateProcess(proc)
            onOutputChunk?.invoke("\n[Command timed out after ${clampedTimeout / 1000}s]")
        }
        readerThread.join(1500)
        activeForegroundProcesses.remove(runId)

        val exitCode = if (exited) proc.exitValue() else EXIT_CODE_TIMEOUT
        if (exited && exitCode == 0 && mode == ShellMode.NATIVE_TERMUX && isPackageInstallCommand(command)) {
            runCatching {
                TermuxPathPatcher.patchPrefix(
                    prefixDir = paths.prefixDir,
                    targetAppId = paths.termuxPrefixAppId,
                    force = true,
                    onlyModifiedSinceMs = (started - 2_000L).coerceAtLeast(1L),
                )
            }
        }
        val raw = synchronized(outputBuilder) { outputBuilder.toString() }
        val capped = capOutput(raw, MAX_OUTPUT_BYTES)
        val timeoutNotice = "[Command timed out after ${clampedTimeout / 1000}s]"
        ShellCommandResult(
            exitCode = exitCode,
            output = if (!exited) {
                if (capped.isBlank()) timeoutNotice else "$capped\n$timeoutNotice"
            } else {
                capped
            },
            timedOut = !exited,
            durationMs = System.currentTimeMillis() - started,
        )
    }

    fun startBackgroundCommand(
        command: String,
        cwd: File? = null,
        maxDurationMs: Long = DEFAULT_BG_TIMEOUT_MS,
    ): String {
        pruneFinishedBackgroundTasks()
        paths.ensureBaseDirs()
        val workDir = (cwd?.takeIf { it.isDirectory } ?: paths.projectsDir).apply { mkdirs() }
        val pb = buildShellProcessBuilder(command, workDir).apply {
            redirectErrorStream(true)
        }
        val proc = pb.start()
        runCatching { proc.outputStream.close() }
        val taskId = "bg_${UUID.randomUUID().toString().take(8)}"
        val buffer = StringBuffer()
        val clampedMaxMs = maxDurationMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val info = BackgroundTaskInfo(
            taskId = taskId,
            command = command,
            process = proc,
            logBuffer = buffer,
            startedAtMs = System.currentTimeMillis(),
            maxDurationMs = clampedMaxMs,
        )
        backgroundTasks[taskId] = info

        val readerThread = thread(start = true, isDaemon = true) {
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    val buf = CharArray(2048)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1) {
                        if (buffer.length < MAX_BUFFER_CHARS) {
                            buffer.append(buf, 0, n)
                        }
                    }
                }
            }
        }

        thread(start = true, isDaemon = true) {
            runCatching {
                val exited = proc.waitFor(clampedMaxMs, TimeUnit.MILLISECONDS)
                if (!exited) {
                    info.timedOut = true
                    terminateProcess(proc)
                    buffer.append("\n[Background task timed out after ${clampedMaxMs / 1000}s]")
                    info.exitCode = EXIT_CODE_TIMEOUT
                } else {
                    info.exitCode = proc.exitValue()
                }
                readerThread.join(1000)
            }.onFailure {
                info.exitCode = -1
            }
            info.finishedAtMs = System.currentTimeMillis()
            info.finished = true
        }
        return taskId
    }

    private fun pruneFinishedBackgroundTasks() {
        val now = System.currentTimeMillis()
        val finished = backgroundTasks.values.filter { it.finished }
        finished.filter { it.finishedAtMs > 0L && now - it.finishedAtMs > FINISHED_TASK_TTL_MS }
            .forEach { backgroundTasks.remove(it.taskId) }
        val remainingFinished = backgroundTasks.values.filter { it.finished }
        if (remainingFinished.size > MAX_FINISHED_TASKS) {
            remainingFinished
                .sortedBy { it.finishedAtMs }
                .take(remainingFinished.size - MAX_FINISHED_TASKS)
                .forEach { backgroundTasks.remove(it.taskId) }
        }
    }

    fun readBackgroundTask(taskId: String): String {
        val info = backgroundTasks[taskId] ?: return "Error: No background task found with id '$taskId'."
        val status = when {
            info.timedOut -> "timed out after ${info.maxDurationMs / 1000}s (code ${info.exitCode ?: EXIT_CODE_TIMEOUT})"
            info.finished -> "exited (code ${info.exitCode})"
            else -> "running (timeout ${info.maxDurationMs / 1000}s)"
        }
        val elapsedSec = (System.currentTimeMillis() - info.startedAtMs) / 1000L
        val log = capOutput(info.logBuffer.toString(), MAX_OUTPUT_BYTES)
        return buildString {
            appendLine("task_id: $taskId")
            appendLine("status: $status (${elapsedSec}s)")
            appendLine("command: ${info.command}")
            appendLine("--- output ---")
            append(log.ifBlank { "(no output yet)" })
        }
    }

    private fun terminateProcess(proc: Process) {
        val pid = extractProcessPid(proc)
        if (pid != null && pid > 0) {
            // Signal both the process group (-pid) and direct pid so child processes exit cleanly.
            runCatching { android.os.Process.sendSignal(-pid, 15) } // SIGTERM group
            runCatching { android.os.Process.sendSignal(pid, 15) }  // SIGTERM
            runCatching {
                ProcessBuilder("/system/bin/sh", "-c", "pkill -TERM -P $pid 2>/dev/null; kill -TERM -$pid 2>/dev/null || true")
                    .start()
                    .waitFor(200, TimeUnit.MILLISECONDS)
            }
        }
        runCatching { proc.destroy() }
        val stopped = runCatching { proc.waitFor(150, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!stopped && pid != null && pid > 0) {
            runCatching { android.os.Process.sendSignal(-pid, 9) } // SIGKILL group
            runCatching { android.os.Process.sendSignal(pid, 9) }  // SIGKILL
            runCatching {
                ProcessBuilder("/system/bin/sh", "-c", "pkill -KILL -P $pid 2>/dev/null; kill -KILL -$pid 2>/dev/null || true")
                    .start()
                    .waitFor(200, TimeUnit.MILLISECONDS)
            }
        }
        runCatching { proc.destroyForcibly() }
        runCatching { proc.outputStream.close() }
        runCatching { proc.inputStream.close() }
        runCatching { proc.errorStream.close() }
    }

    private fun extractProcessPid(proc: Process): Int? = runCatching {
        val pidField = proc.javaClass.getDeclaredField("pid").apply { isAccessible = true }
        (pidField.get(proc) as? Number)?.toInt()
    }.getOrNull()

    private fun buildShellProcessBuilder(command: String, workDir: File): ProcessBuilder {
        return when (paths.activeShellMode) {
            ShellMode.NATIVE_TERMUX -> ProcessBuilder(paths.nativeTermuxShellPath, "-c", command).apply {
                directory(workDir)
                val env = environment()
                env.clear()
                env.putAll(paths.buildNativeTermuxEnvMap())
            }
            ShellMode.ANDROID_SH -> ProcessBuilder("/system/bin/sh", "-c", command).apply {
                directory(workDir)
                environment().putAll(paths.buildEnvironmentMap())
            }
        }
    }

    companion object {
        private const val MAX_BUFFER_CHARS = 128 * 1024
        private const val FINISHED_TASK_TTL_MS = 15 * 60_000L
        private const val MAX_FINISHED_TASKS = 32
        const val MAX_OUTPUT_BYTES = 16 * 1024
        const val MIN_TIMEOUT_MS = 2_000L
        const val MAX_TIMEOUT_MS = 600_000L
        const val DEFAULT_COMMAND_TIMEOUT_MS = 30_000L
        const val DEFAULT_BG_TIMEOUT_MS = 300_000L
        const val EXIT_CODE_TIMEOUT = 124

        private val PKG_INSTALL_REGEX = Regex(
            """(?i)(^|[;&|]\s*)(pkg|apt|apt-get|dpkg)\s+(install|upgrade|dist-upgrade|full-upgrade|reinstall|i|-i)\b""",
        )

        /** Returns true when a shell command installs/upgrades Termux packages that may need path patching. */
        fun isPackageInstallCommand(command: String): Boolean = PKG_INSTALL_REGEX.containsMatchIn(command)

        /**
         * Resolves the effective timeout for an AI device command:
         * honors the AI's requested timeout_ms clamped to safe engine bounds (2s..600s),
         * falling back to [defaultMs] (30s) when omitted.
         */
        fun resolveCommandTimeoutMs(
            requestedMs: Long?,
            defaultMs: Long = DEFAULT_COMMAND_TIMEOUT_MS,
        ): Long {
            val base = if (requestedMs != null && requestedMs > 0L) requestedMs else defaultMs
            return base.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        }

        /** Keeps head + tail when output exceeds [maxChars], matching Openmi-cli's 16 KB cap. */
        fun capOutput(text: String, maxChars: Int = MAX_OUTPUT_BYTES): String {
            if (text.length <= maxChars) return text
            val headLen = (maxChars * 0.45).toInt()
            val tailLen = (maxChars * 0.45).toInt()
            val omitted = text.length - headLen - tailLen
            return text.take(headLen) +
                "\n\n... [$omitted characters truncated] ...\n\n" +
                text.takeLast(tailLen)
        }
    }
}
