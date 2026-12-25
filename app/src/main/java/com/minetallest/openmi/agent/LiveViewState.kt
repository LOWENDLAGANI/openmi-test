package com.minetallest.openmi.agent

import com.minetallest.openmi.data.ChatConversation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID

enum class LiveFileStatus(val badge: String) {
    VIEWED("V"),
    READING("R"),
    EDITING("M"),
    CREATED("A"),
    DELETED("D"),
}

enum class LiveCursorAction(val label: String) {
    THINKING("Thinking"),
    CLICKING("Opening"),
    READING("Reading"),
    TYPING("Typing"),
    SEARCHING("Searching"),
    RUNNING("Running"),
    BROWSING("Browsing"),
    IDLE("Idle"),
}

enum class DiffLineKind {
    UNCHANGED,
    ADDED,
    REMOVED,
}

data class LiveDiffLine(
    val kind: DiffLineKind,
    val oldLineNumber: Int?,
    val newLineNumber: Int?,
    val text: String,
)

data class LiveFileSnapshot(
    val path: String,
    val relativePath: String,
    val fileName: String,
    val language: String,
    val lines: List<String>,
    val diffLines: List<LiveDiffLine> = emptyList(),
    val addedCount: Int = 0,
    val removedCount: Int = 0,
    val status: LiveFileStatus = LiveFileStatus.VIEWED,
    val lastModifiedBy: String = "agent",
    val lastModifiedColorArgb: Long = SwarmSpec.colorForIndex(0),
    val focusLine: Int = 1,
    val changedLineRange: IntRange? = null,
    val editSequence: Long = 0L,
    val lastUpdatedMs: Long = System.currentTimeMillis(),
)

data class LiveAgentCursor(
    val agentName: String,
    val role: SwarmRole = SwarmRole.COORDINATOR,
    val colorArgb: Long = SwarmSpec.colorForIndex(0),
    val targetFile: String = "",
    val targetLine: Int = 1,
    val targetColumn: Int = 0,
    val actionKind: LiveCursorAction = LiveCursorAction.IDLE,
    val actionLabel: String = "",
    val clickPulseId: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class LiveTerminalEntry(
    val id: String = UUID.randomUUID().toString(),
    val callId: String = "",
    val agentName: String = "agent",
    val agentColorArgb: Long = SwarmSpec.colorForIndex(0),
    val kind: String = "tool", // tool | command | thought | diff | swarm
    val title: String,
    val detail: String = "",
    val output: String = "",
    val isRunning: Boolean = false,
    val exitCode: Int? = null,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class LiveViewState(
    val isLive: Boolean = false,
    val workspaceRoot: String = "",
    val activeFilePath: String = "",
    val files: Map<String, LiveFileSnapshot> = emptyMap(),
    val cursors: Map<String, LiveAgentCursor> = emptyMap(),
    val entries: List<LiveTerminalEntry> = emptyList(),
    val latestThought: String = "",
    val totalEdits: Int = 0,
    val totalReads: Int = 0,
    val totalCommands: Int = 0,
    val lastEventMs: Long = 0L,
) {
    val activeFile: LiveFileSnapshot? get() = files[activeFilePath] ?: sortedFiles.firstOrNull()
    val sortedFiles: List<LiveFileSnapshot>
        get() = files.values.sortedWith(
            compareByDescending<LiveFileSnapshot> { it.status == LiveFileStatus.EDITING || it.status == LiveFileStatus.CREATED }
                .thenByDescending { it.lastUpdatedMs },
        )
}

/**
 * Computes a clean line-by-line unified diff between [beforeLines] and [afterLines].
 * Uses Myers/LCS dynamic programming for normal file sizes and falls back to prefix/suffix
 * diffing for very large files so Live View stays 60fps on Android devices.
 */
object LiveDiffEngine {
    private const val MAX_LCS_CELLS = 160_000

    data class DiffResult(
        val lines: List<LiveDiffLine>,
        val addedCount: Int,
        val removedCount: Int,
        val firstChangedNewLine: Int,
        val changedRange: IntRange?,
    )

    fun compute(beforeText: String?, afterText: String): DiffResult {
        val after = if (afterText.isEmpty()) emptyList() else afterText.split("\n")
        if (beforeText == null) {
            val diffLines = after.mapIndexed { idx, line ->
                LiveDiffLine(DiffLineKind.ADDED, oldLineNumber = null, newLineNumber = idx + 1, text = line)
            }
            return DiffResult(
                lines = diffLines,
                addedCount = after.size,
                removedCount = 0,
                firstChangedNewLine = 1,
                changedRange = if (after.isNotEmpty()) 1..after.size else null,
            )
        }
        val before = if (beforeText.isEmpty()) emptyList() else beforeText.split("\n")

        // Trim common prefix and suffix first for speed and minimal diff hunks
        var prefix = 0
        val minLen = minOf(before.size, after.size)
        while (prefix < minLen && before[prefix] == after[prefix]) prefix++

        var suffix = 0
        while (suffix < (minLen - prefix) &&
            before[before.size - 1 - suffix] == after[after.size - 1 - suffix]
        ) {
            suffix++
        }

        val midBefore = before.subList(prefix, before.size - suffix)
        val midAfter = after.subList(prefix, after.size - suffix)

        val result = ArrayList<LiveDiffLine>(after.size + midBefore.size)
        for (i in 0 until prefix) {
            result.add(LiveDiffLine(DiffLineKind.UNCHANGED, i + 1, i + 1, before[i]))
        }

        var added = 0
        var removed = 0
        var firstChanged = -1
        var lastChanged = -1

        fun markChanged(newLine: Int) {
            if (firstChanged == -1) firstChanged = newLine
            lastChanged = newLine
        }

        if (midBefore.isEmpty() && midAfter.isEmpty()) {
            // Identical content
        } else if (midBefore.size.toLong() * midAfter.size.toLong() <= MAX_LCS_CELLS) {
            val n = midBefore.size
            val m = midAfter.size
            val dp = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) {
                for (j in m - 1 downTo 0) {
                    dp[i][j] = if (midBefore[i] == midAfter[j]) {
                        dp[i + 1][j + 1] + 1
                    } else {
                        maxOf(dp[i + 1][j], dp[i][j + 1])
                    }
                }
            }
            var i = 0
            var j = 0
            while (i < n || j < m) {
                if (i < n && j < m && midBefore[i] == midAfter[j]) {
                    result.add(LiveDiffLine(DiffLineKind.UNCHANGED, prefix + i + 1, prefix + j + 1, midAfter[j]))
                    i++
                    j++
                } else if (j < m && (i == n || dp[i][j + 1] >= dp[i + 1][j])) {
                    val newNo = prefix + j + 1
                    result.add(LiveDiffLine(DiffLineKind.ADDED, null, newNo, midAfter[j]))
                    added++
                    markChanged(newNo)
                    j++
                } else {
                    result.add(LiveDiffLine(DiffLineKind.REMOVED, prefix + i + 1, null, midBefore[i]))
                    removed++
                    if (firstChanged == -1) firstChanged = (prefix + j + 1).coerceAtMost(after.size.coerceAtLeast(1))
                    i++
                }
            }
        } else {
            // Large-file fast fallback: show middle removed then middle added
            midBefore.forEachIndexed { idx, line ->
                result.add(LiveDiffLine(DiffLineKind.REMOVED, prefix + idx + 1, null, line))
                removed++
            }
            midAfter.forEachIndexed { idx, line ->
                val newNo = prefix + idx + 1
                result.add(LiveDiffLine(DiffLineKind.ADDED, null, newNo, line))
                added++
                markChanged(newNo)
            }
        }

        val beforeTailStart = before.size - suffix
        val afterTailStart = after.size - suffix
        for (k in 0 until suffix) {
            result.add(
                LiveDiffLine(
                    DiffLineKind.UNCHANGED,
                    beforeTailStart + k + 1,
                    afterTailStart + k + 1,
                    after[afterTailStart + k],
                ),
            )
        }

        val resolvedFirst = if (firstChanged > 0) firstChanged else 1
        val range = if (firstChanged > 0 && lastChanged >= firstChanged) firstChanged..lastChanged else null
        return DiffResult(
            lines = result,
            addedCount = added,
            removedCount = removed,
            firstChangedNewLine = resolvedFirst,
            changedRange = range,
        )
    }

    fun detectLanguage(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "kt", "kts" -> "kotlin"
            "java" -> "java"
            "ts", "tsx" -> "typescript"
            "js", "jsx", "mjs", "cjs" -> "javascript"
            "py" -> "python"
            "rs" -> "rust"
            "go" -> "go"
            "c", "h", "cpp", "hpp", "cc" -> "cpp"
            "json" -> "json"
            "xml", "html", "htm", "svg" -> "xml"
            "css", "scss" -> "css"
            "sh", "bash", "zsh" -> "bash"
            "md", "markdown" -> "markdown"
            "yml", "yaml", "toml" -> "yaml"
            "sql" -> "sql"
            else -> "text"
        }
    }
}

/**
 * Application-scoped Live View telemetry controller.
 * Receives real-time file read/write/edit, search, command, thinking, and multi-agent cursor events
 * from [OpenmiAgentController] and [OpenmiToolExecutor] so the Android Live View theater screen
 * can render animated AI cursors, syntax-highlighted live code, inline +/- diffs, file tree highlights,
 * and streaming terminal/tool activity.
 */
class LiveViewController {
    private val _state = MutableStateFlow(LiveViewState())
    val state: StateFlow<LiveViewState> = _state.asStateFlow()

    @Volatile
    private var seqCounter = 0L

    fun onRunStarted(workspaceDir: File, agentName: String = "coordinator", colorArgb: Long = SwarmSpec.colorForIndex(0)) {
        val now = System.currentTimeMillis()
        _state.update { cur ->
            val cursor = LiveAgentCursor(
                agentName = agentName,
                role = SwarmRole.COORDINATOR,
                colorArgb = colorArgb,
                targetFile = cur.activeFilePath,
                actionKind = LiveCursorAction.THINKING,
                actionLabel = "Thinking…",
                updatedAtMs = now,
            )
            cur.copy(
                isLive = true,
                workspaceRoot = workspaceDir.absolutePath,
                cursors = mapOf(agentName to cursor),
                latestThought = "",
                lastEventMs = now,
            )
        }
    }

    fun onRunFinished() {
        val now = System.currentTimeMillis()
        _state.update { cur ->
            cur.copy(
                isLive = false,
                cursors = cur.cursors.mapValues { (_, c) ->
                    c.copy(actionKind = LiveCursorAction.IDLE, actionLabel = "Done", updatedAtMs = now)
                },
                lastEventMs = now,
            )
        }
    }

    fun onThinking(agentName: String, role: SwarmRole, colorArgb: Long, text: String) {
        val snippet = text.trim()
        if (snippet.isEmpty()) return
        val now = System.currentTimeMillis()
        _state.update { cur ->
            val combined = (cur.latestThought + text).takeLast(320)
            val prev = cur.cursors[agentName]
            val cursor = (prev ?: LiveAgentCursor(agentName = agentName, role = role, colorArgb = colorArgb)).copy(
                actionKind = LiveCursorAction.THINKING,
                actionLabel = "Thinking…",
                updatedAtMs = now,
            )
            cur.copy(
                latestThought = combined,
                cursors = cur.cursors + (agentName to cursor),
                lastEventMs = now,
            )
        }
    }

    fun onFileRead(
        agentName: String,
        role: SwarmRole,
        colorArgb: Long,
        file: File,
        workspaceDir: File,
        offsetLine: Int = 1,
    ) {
        val content = runCatching { file.takeIf { it.exists() && it.isFile && it.length() < 512_000 }?.readText() }.getOrNull() ?: return
        val rel = file.relativeToOrSelf(workspaceDir).path.replace('\\', '/')
        val lines = content.split("\n")
        val focus = offsetLine.coerceIn(1, lines.size.coerceAtLeast(1))
        val now = System.currentTimeMillis()
        val seq = ++seqCounter
        _state.update { cur ->
            val existing = cur.files[file.absolutePath]
            val snap = LiveFileSnapshot(
                path = file.absolutePath,
                relativePath = rel,
                fileName = file.name,
                language = LiveDiffEngine.detectLanguage(file.name),
                lines = lines,
                diffLines = existing?.diffLines.orEmpty(),
                addedCount = existing?.addedCount ?: 0,
                removedCount = existing?.removedCount ?: 0,
                status = if (existing?.status == LiveFileStatus.EDITING || existing?.status == LiveFileStatus.CREATED) {
                    existing.status
                } else {
                    LiveFileStatus.READING
                },
                lastModifiedBy = agentName,
                lastModifiedColorArgb = colorArgb,
                focusLine = focus,
                changedLineRange = existing?.changedLineRange,
                editSequence = existing?.editSequence ?: seq,
                lastUpdatedMs = now,
            )
            val cursor = LiveAgentCursor(
                agentName = agentName,
                role = role,
                colorArgb = colorArgb,
                targetFile = file.absolutePath,
                targetLine = focus,
                targetColumn = 4,
                actionKind = LiveCursorAction.READING,
                actionLabel = "Reading ${file.name}:$focus",
                clickPulseId = seq,
                updatedAtMs = now,
            )
            cur.copy(
                workspaceRoot = workspaceDir.absolutePath,
                activeFilePath = file.absolutePath,
                files = cur.files + (file.absolutePath to snap),
                cursors = cur.cursors + (agentName to cursor),
                totalReads = cur.totalReads + 1,
                lastEventMs = now,
            )
        }
    }

    fun onFileWriteOrEdit(
        agentName: String,
        role: SwarmRole,
        colorArgb: Long,
        file: File,
        workspaceDir: File,
        beforeText: String?,
        afterText: String,
        isNewFile: Boolean,
    ) {
        val rel = file.relativeToOrSelf(workspaceDir).path.replace('\\', '/')
        val lines = if (afterText.isEmpty()) emptyList() else afterText.split("\n")
        val hasDiffBase = isNewFile || beforeText != null
        val diff = if (hasDiffBase) LiveDiffEngine.compute(beforeText, afterText) else null
        val focus = (diff?.firstChangedNewLine ?: 1).coerceIn(1, lines.size.coerceAtLeast(1))
        val targetCol = lines.getOrNull(focus - 1)?.length?.coerceAtMost(64) ?: 0
        val now = System.currentTimeMillis()
        val seq = ++seqCounter
        _state.update { cur ->
            val snap = LiveFileSnapshot(
                path = file.absolutePath,
                relativePath = rel,
                fileName = file.name,
                language = LiveDiffEngine.detectLanguage(file.name),
                lines = lines,
                diffLines = diff?.lines.orEmpty(),
                addedCount = diff?.addedCount ?: 0,
                removedCount = diff?.removedCount ?: 0,
                status = if (isNewFile) LiveFileStatus.CREATED else LiveFileStatus.EDITING,
                lastModifiedBy = agentName,
                lastModifiedColorArgb = colorArgb,
                focusLine = focus,
                changedLineRange = diff?.changedRange,
                editSequence = seq,
                lastUpdatedMs = now,
            )
            val actionSuffix = if (diff != null) " (+${diff.addedCount}/-${diff.removedCount})" else ""
            val cursor = LiveAgentCursor(
                agentName = agentName,
                role = role,
                colorArgb = colorArgb,
                targetFile = file.absolutePath,
                targetLine = focus,
                targetColumn = targetCol,
                actionKind = LiveCursorAction.TYPING,
                actionLabel = if (isNewFile) "Writing ${file.name}" else "Editing ${file.name}:$focus$actionSuffix",
                clickPulseId = seq,
                updatedAtMs = now,
            )
            val entry = LiveTerminalEntry(
                agentName = agentName,
                agentColorArgb = colorArgb,
                kind = "diff",
                title = if (isNewFile) "Created $rel" else "Edited $rel",
                detail = if (diff != null) "+${diff.addedCount} / -${diff.removedCount} lines" else "${lines.size} lines updated",
                isRunning = false,
                exitCode = 0,
                timestampMs = now,
            )
            cur.copy(
                workspaceRoot = workspaceDir.absolutePath,
                activeFilePath = file.absolutePath,
                files = cur.files + (file.absolutePath to snap),
                cursors = cur.cursors + (agentName to cursor),
                entries = (cur.entries + entry).takeLast(160),
                totalEdits = cur.totalEdits + 1,
                lastEventMs = now,
            )
        }
    }

    fun onFileDeleted(
        agentName: String,
        role: SwarmRole,
        colorArgb: Long,
        file: File,
        workspaceDir: File,
    ) {
        val rel = file.relativeToOrSelf(workspaceDir).path.replace('\\', '/')
        val now = System.currentTimeMillis()
        val seq = ++seqCounter
        _state.update { cur ->
            val existing = cur.files[file.absolutePath]
            val snap = (existing ?: LiveFileSnapshot(
                path = file.absolutePath,
                relativePath = rel,
                fileName = file.name,
                language = LiveDiffEngine.detectLanguage(file.name),
                lines = emptyList(),
            )).copy(
                status = LiveFileStatus.DELETED,
                lastModifiedBy = agentName,
                lastModifiedColorArgb = colorArgb,
                editSequence = seq,
                lastUpdatedMs = now,
            )
            val cursor = LiveAgentCursor(
                agentName = agentName,
                role = role,
                colorArgb = colorArgb,
                targetFile = file.absolutePath,
                actionKind = LiveCursorAction.CLICKING,
                actionLabel = "Deleted ${file.name}",
                clickPulseId = seq,
                updatedAtMs = now,
            )
            cur.copy(
                files = cur.files + (file.absolutePath to snap),
                cursors = cur.cursors + (agentName to cursor),
                lastEventMs = now,
            )
        }
    }

    fun onToolStarted(
        callId: String,
        agentName: String,
        role: SwarmRole,
        colorArgb: Long,
        toolName: String,
        summary: String,
        preview: String,
    ) {
        val now = System.currentTimeMillis()
        val seq = ++seqCounter
        val canonicalToolName = SwarmSpec.canonicalToolName(toolName)
        val kind = when {
            canonicalToolName == "run_command" -> "command"
            canonicalToolName.startsWith("mcp__swarm__") -> "swarm"
            else -> "tool"
        }
        val cursorKind = when (toolName) {
            "run_command" -> LiveCursorAction.RUNNING
            "grep", "glob", "list_dir" -> LiveCursorAction.SEARCHING
            "write_file", "edit_file" -> LiveCursorAction.TYPING
            "read_file" -> LiveCursorAction.READING
            "mcp__openmi__browser", "browser" -> LiveCursorAction.BROWSING
            else -> LiveCursorAction.CLICKING
        }
        val entry = LiveTerminalEntry(
            callId = callId,
            agentName = agentName,
            agentColorArgb = colorArgb,
            kind = kind,
            title = summary,
            detail = preview.take(160),
            isRunning = true,
            timestampMs = now,
        )
        _state.update { cur ->
            val prev = cur.cursors[agentName]
            val cursor = (prev ?: LiveAgentCursor(agentName = agentName, role = role, colorArgb = colorArgb)).copy(
                actionKind = cursorKind,
                actionLabel = "$summary ${preview.take(40)}".trim(),
                clickPulseId = seq,
                updatedAtMs = now,
            )
            cur.copy(
                cursors = cur.cursors + (agentName to cursor),
                entries = (cur.entries + entry).takeLast(160),
                totalCommands = if (toolName == "run_command") cur.totalCommands + 1 else cur.totalCommands,
                lastEventMs = now,
            )
        }
    }

    fun onToolLiveOutput(callId: String, chunk: String) {
        if (chunk.isEmpty()) return
        _state.update { cur ->
            cur.copy(
                entries = cur.entries.map { e ->
                    if (e.callId == callId) e.copy(output = (e.output + chunk).takeLast(6000)) else e
                },
                lastEventMs = System.currentTimeMillis(),
            )
        }
    }

    fun onToolFinished(callId: String, outputText: String, exitCode: Int?) {
        _state.update { cur ->
            cur.copy(
                entries = cur.entries.map { e ->
                    if (e.callId == callId) {
                        e.copy(
                            output = outputText.take(6000),
                            isRunning = false,
                            exitCode = exitCode,
                        )
                    } else e
                },
                lastEventMs = System.currentTimeMillis(),
            )
        }
    }

    /** Lets the user manually open any workspace file inside Live View without waiting for the AI. */
    fun openFileManually(file: File, workspaceDir: File) {
        val content = runCatching { file.takeIf { it.exists() && it.isFile && it.length() < 512_000 }?.readText() }.getOrNull() ?: return
        val rel = file.relativeToOrSelf(workspaceDir).path.replace('\\', '/')
        val lines = content.split("\n")
        _state.update { cur ->
            val existing = cur.files[file.absolutePath]
            val snap = existing?.copy(lines = lines) ?: LiveFileSnapshot(
                path = file.absolutePath,
                relativePath = rel,
                fileName = file.name,
                language = LiveDiffEngine.detectLanguage(file.name),
                lines = lines,
                status = LiveFileStatus.VIEWED,
                lastModifiedBy = "you",
            )
            cur.copy(
                workspaceRoot = workspaceDir.absolutePath,
                activeFilePath = file.absolutePath,
                files = cur.files + (file.absolutePath to snap),
            )
        }
    }

    /**
     * Automatically loads files the AI already edited (from conversation tool history or recently
     * modified files in [workspaceDir]) when Live View has no active file for this workspace.
     * Safe to call on a background dispatcher; avoids clobbering live in-memory diffs.
     */
    fun hydrateFromHistoryOrWorkspace(
        workspaceDir: File,
        conversation: ChatConversation? = null,
    ) {
        val workspaceCanon = runCatching { workspaceDir.canonicalFile }.getOrDefault(workspaceDir)
        val workspacePrefix = workspaceCanon.path + File.separator
        val cur = _state.value

        fun belongsToWorkspace(path: String): Boolean {
            val canon = runCatching { File(path).canonicalPath }.getOrDefault(path)
            return canon == workspaceCanon.path || canon.startsWith(workspacePrefix)
        }

        val matchingExisting = cur.files.values.filter { belongsToWorkspace(it.path) }
        if (matchingExisting.isNotEmpty()) {
            val currentActive = cur.files[cur.activeFilePath]
            if (currentActive == null || !belongsToWorkspace(currentActive.path)) {
                val best = matchingExisting.sortedWith(
                    compareByDescending<LiveFileSnapshot> {
                        it.status == LiveFileStatus.EDITING || it.status == LiveFileStatus.CREATED
                    }.thenByDescending { it.lastUpdatedMs },
                ).first()
                _state.update { it.copy(workspaceRoot = workspaceCanon.absolutePath, activeFilePath = best.path) }
            }
            return
        }

        // If an agent run is actively live in another workspace, don't wipe its state
        if (cur.isLive && cur.files.isNotEmpty()) return

        val now = System.currentTimeMillis()
        val settledTsCap = (now - 15_000L).coerceAtLeast(1L)
        val hydrated = LinkedHashMap<String, LiveFileSnapshot>()
        var bestEditPath: String? = null
        var bestReadPath: String? = null
        var editCount = 0
        var readCount = 0

        if (conversation != null) {
            for (msg in conversation.messages) {
                for (tool in msg.tools) {
                    val toolName = tool.toolName
                    if (toolName !in FILE_HISTORY_TOOLS) continue
                    val rawPath = when (toolName) {
                        "move_file" -> tool.inputPreview.substringAfter(" -> ", "").trim()
                        else -> tool.inputPreview.trim()
                    }
                    if (rawPath.isBlank()) continue
                    val file = resolveWorkspaceHistoryFile(workspaceCanon, rawPath) ?: continue
                    val content = readSmallTextFile(file) ?: continue
                    val key = file.absolutePath
                    val prev = hydrated[key]
                    val newStatus = when (toolName) {
                        "edit_file" -> LiveFileStatus.EDITING
                        "write_file", "move_file" -> LiveFileStatus.CREATED
                        else -> if (prev?.status == LiveFileStatus.EDITING || prev?.status == LiveFileStatus.CREATED) {
                            prev.status
                        } else {
                            LiveFileStatus.READING
                        }
                    }
                    val lines = if (content.isEmpty()) emptyList() else content.split("\n")
                    val rel = file.relativeToOrSelf(workspaceCanon).path.replace('\\', '/')
                    val ts = file.lastModified().takeIf { it > 0L }?.coerceAtMost(settledTsCap) ?: settledTsCap
                    hydrated[key] = LiveFileSnapshot(
                        path = key,
                        relativePath = rel,
                        fileName = file.name,
                        language = LiveDiffEngine.detectLanguage(file.name),
                        lines = lines,
                        status = newStatus,
                        lastModifiedBy = "openmi",
                        lastModifiedColorArgb = SwarmSpec.colorForIndex(0),
                        focusLine = 1,
                        editSequence = 0L,
                        lastUpdatedMs = ts,
                    )
                    if (toolName == "read_file") {
                        bestReadPath = key
                        readCount++
                    } else {
                        bestEditPath = key
                        editCount++
                    }
                }
            }
        }

        // Fallback: if no tool history matched (e.g. AI edited via shell or app restarted on an existing workspace),
        // auto-open the most recently modified readable text files in the workspace.
        if (hydrated.isEmpty() && workspaceCanon.exists() && workspaceCanon.isDirectory) {
            val recentFiles = findRecentWorkspaceTextFiles(workspaceCanon, limit = 8)
            for (file in recentFiles) {
                val content = readSmallTextFile(file) ?: continue
                val key = file.absolutePath
                val lines = if (content.isEmpty()) emptyList() else content.split("\n")
                val rel = file.relativeToOrSelf(workspaceCanon).path.replace('\\', '/')
                val ts = file.lastModified().takeIf { it > 0L }?.coerceAtMost(settledTsCap) ?: settledTsCap
                hydrated[key] = LiveFileSnapshot(
                    path = key,
                    relativePath = rel,
                    fileName = file.name,
                    language = LiveDiffEngine.detectLanguage(file.name),
                    lines = lines,
                    status = LiveFileStatus.VIEWED,
                    lastModifiedBy = "openmi",
                    lastModifiedColorArgb = SwarmSpec.colorForIndex(0),
                    focusLine = 1,
                    editSequence = 0L,
                    lastUpdatedMs = ts,
                )
                if (bestEditPath == null) bestEditPath = key
            }
        }

        val chosenActive = bestEditPath ?: bestReadPath ?: hydrated.keys.firstOrNull().orEmpty()
        if (hydrated.isEmpty()) {
            if (cur.workspaceRoot != workspaceCanon.absolutePath) {
                _state.update {
                    it.copy(
                        workspaceRoot = workspaceCanon.absolutePath,
                        activeFilePath = "",
                        files = emptyMap(),
                    )
                }
            }
            return
        }

        _state.update { current ->
            // Re-check inside update in case a live agent write landed concurrently
            if (current.files.values.any { belongsToWorkspace(it.path) }) return@update current
            current.copy(
                workspaceRoot = workspaceCanon.absolutePath,
                activeFilePath = chosenActive,
                files = hydrated,
                totalEdits = maxOf(current.totalEdits, editCount),
                totalReads = maxOf(current.totalReads, readCount),
                lastEventMs = maxOf(current.lastEventMs, now),
            )
        }
    }

    fun clear() {
        _state.value = LiveViewState()
    }

    companion object {
        private val FILE_HISTORY_TOOLS = setOf("edit_file", "write_file", "move_file", "read_file")
        internal val SKIP_DIRS = setOf(
            ".git", "node_modules", "build", ".gradle", "dist", "target",
            "__pycache__", ".idea", ".venv", "venv", ".next", ".cache",
        )
        private const val MAX_PREVIEW_BYTES = 512_000L

        internal fun resolveWorkspaceHistoryFile(workspaceCanon: File, rawPath: String): File? {
            val cleaned = rawPath.trim().removeSurrounding("\"").removeSurrounding("'")
            if (cleaned.isBlank()) return null
            val candidate = if (cleaned.startsWith("/")) {
                val abs = File(cleaned)
                if (abs.exists()) {
                    abs
                } else {
                    val guestStripped = when {
                        cleaned == "/workspace" -> ""
                        cleaned.startsWith("/workspace/") -> cleaned.removePrefix("/workspace/")
                        cleaned.startsWith("/home/openmi/projects/") -> cleaned.removePrefix("/home/openmi/projects/")
                        cleaned.startsWith("/home/openmi/") -> cleaned.removePrefix("/home/openmi/")
                        cleaned.startsWith("/root/") -> cleaned.removePrefix("/root/")
                        else -> cleaned.trimStart('/')
                    }
                    if (guestStripped.isBlank()) workspaceCanon else File(workspaceCanon, guestStripped)
                }
            } else {
                File(workspaceCanon, cleaned)
            }
            val canon = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
            val wsPrefix = workspaceCanon.path + File.separator
            if (canon.path != workspaceCanon.path && !canon.path.startsWith(wsPrefix)) return null
            return canon.takeIf { it.exists() && it.isFile }
        }

        private fun readSmallTextFile(file: File): String? {
            if (!file.exists() || !file.isFile || file.length() > MAX_PREVIEW_BYTES) return null
            if (isLikelyBinaryFile(file)) return null
            return runCatching { file.readText() }.getOrNull()
        }

        internal fun isLikelyBinaryFile(file: File): Boolean = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(1024)
                val n = input.read(buf)
                if (n <= 0) return false
                for (i in 0 until n) {
                    if (buf[i].toInt() == 0) return true
                }
                false
            }
        }.getOrDefault(false)

        private fun findRecentWorkspaceTextFiles(workspaceCanon: File, limit: Int): List<File> {
            val found = ArrayList<File>(64)
            var visited = 0
            fun walk(dir: File, depth: Int) {
                if (depth > 6 || visited >= 1500) return
                val children = runCatching { dir.listFiles() }.getOrNull() ?: return
                for (child in children) {
                    if (visited >= 1500) return
                    val name = child.name
                    if (child.isDirectory) {
                        if (name in SKIP_DIRS || name.startsWith(".")) continue
                        walk(child, depth + 1)
                    } else if (child.isFile) {
                        visited++
                        if (name.startsWith(".") || child.length() > MAX_PREVIEW_BYTES) continue
                        found.add(child)
                    }
                }
            }
            walk(workspaceCanon, 0)
            return found
                .sortedByDescending { it.lastModified() }
                .asSequence()
                .filter { !isLikelyBinaryFile(it) }
                .take(limit)
                .map { runCatching { it.canonicalFile }.getOrDefault(it) }
                .toList()
        }
    }
}
