package com.minetallest.openmi.agent

import java.io.File
import java.util.UUID

data class FileByteSnapshot(
    val relativePath: String,
    val absolutePath: String,
    val existedBefore: Boolean,
    val originalBytes: ByteArray?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FileByteSnapshot) return false
        return relativePath == other.relativePath &&
            absolutePath == other.absolutePath &&
            existedBefore == other.existedBefore &&
            originalBytes.contentEquals(other.originalBytes)
    }

    override fun hashCode(): Int {
        var result = relativePath.hashCode()
        result = 31 * result + absolutePath.hashCode()
        result = 31 * result + existedBefore.hashCode()
        result = 31 * result + (originalBytes?.contentHashCode() ?: 0)
        return result
    }
}

data class TurnFileCheckpoint(
    val id: String = UUID.randomUUID().toString(),
    val turnNumber: Int,
    val promptPreview: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val snapshots: LinkedHashMap<String, FileByteSnapshot> = linkedMapOf(),
)

data class FileDiffSummary(
    val relativePath: String,
    val absolutePath: String,
    val changeType: String, // created | modified | deleted
    val diffPreview: String,
)

/**
 * Byte-exact file checkpoint store for Android.
 * Snapshots full original bytes before every write_file, edit_file, delete_file, and move_file.
 */
class CheckpointManager {
    private val turns = mutableListOf<TurnFileCheckpoint>()

    @Synchronized
    fun beginTurn(promptPreview: String): TurnFileCheckpoint {
        val cp = TurnFileCheckpoint(
            turnNumber = turns.size + 1,
            promptPreview = promptPreview.take(80),
        )
        turns.add(cp)
        return cp
    }

    @Synchronized
    fun snapshotBeforeMutation(workspaceDir: File, targetFile: File) {
        val cp = turns.lastOrNull() ?: beginTurn("(manual edit)")
        val abs = targetFile.absolutePath
        if (cp.snapshots.containsKey(abs)) return
        val rel = runCatching { targetFile.relativeTo(workspaceDir).path.replace('\\', '/') }
            .getOrElse { targetFile.name }
        val existed = targetFile.exists()
        val bytes = if (existed && targetFile.isFile) targetFile.readBytes() else null
        cp.snapshots[abs] = FileByteSnapshot(
            relativePath = rel,
            absolutePath = abs,
            existedBefore = existed,
            originalBytes = bytes,
        )
    }

    @Synchronized
    fun allTurns(): List<TurnFileCheckpoint> = turns.toList()

    @Synchronized
    fun latestTurnWithChanges(): TurnFileCheckpoint? =
        turns.lastOrNull { it.snapshots.isNotEmpty() }

    @Synchronized
    fun undoLastChange(): String? {
        val cp = latestTurnWithChanges() ?: return null
        val lastKey = cp.snapshots.keys.lastOrNull() ?: return null
        val snap = cp.snapshots.remove(lastKey) ?: return null
        restoreSnapshot(snap)
        return snap.relativePath
    }

    @Synchronized
    fun undoFile(absoluteOrRelativePath: String): String? {
        for (cp in turns.asReversed()) {
            val match = cp.snapshots.values.firstOrNull {
                it.absolutePath == absoluteOrRelativePath ||
                    it.relativePath == absoluteOrRelativePath ||
                    it.relativePath.endsWith("/$absoluteOrRelativePath")
            }
            if (match != null) {
                restoreSnapshot(match)
                cp.snapshots.remove(match.absolutePath)
                return match.relativePath
            }
        }
        return null
    }

    @Synchronized
    fun undoTurn(turnId: String? = null): Int {
        val cp = if (turnId != null) {
            turns.firstOrNull { it.id == turnId }
        } else {
            latestTurnWithChanges()
        } ?: return 0
        var count = 0
        for (snap in cp.snapshots.values.toList().asReversed()) {
            restoreSnapshot(snap)
            count++
        }
        cp.snapshots.clear()
        return count
    }

    /**
     * Rewinds all file mutations from [turnId] and every subsequent turn in reverse order,
     * restoring files byte-for-byte to their state prior to [turnId].
     */
    @Synchronized
    fun rewindFilesToTurn(turnId: String): Int {
        val idx = turns.indexOfFirst { it.id == turnId }
        if (idx < 0) return 0
        val restoredPaths = linkedSetOf<String>()
        for (i in turns.lastIndex downTo idx) {
            val cp = turns[i]
            for (snap in cp.snapshots.values.toList().asReversed()) {
                restoreSnapshot(snap)
                restoredPaths.add(snap.absolutePath)
            }
        }
        while (turns.size > idx) {
            turns.removeAt(turns.lastIndex)
        }
        return restoredPaths.size
    }

    @Synchronized
    fun diffForTurn(turnId: String? = null): List<FileDiffSummary> {
        val cp = if (turnId != null) {
            turns.firstOrNull { it.id == turnId }
        } else {
            latestTurnWithChanges()
        } ?: return emptyList()

        return cp.snapshots.values.map { snap ->
            val file = File(snap.absolutePath)
            val nowExists = file.exists() && file.isFile
            val changeType = when {
                !snap.existedBefore && nowExists -> "created"
                snap.existedBefore && !nowExists -> "deleted"
                else -> "modified"
            }
            val beforeText = snap.originalBytes?.toString(Charsets.UTF_8).orEmpty()
            val afterText = if (nowExists) runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("") else ""
            FileDiffSummary(
                relativePath = snap.relativePath,
                absolutePath = snap.absolutePath,
                changeType = changeType,
                diffPreview = buildSimpleDiff(snap.relativePath, beforeText, afterText, changeType),
            )
        }
    }

    @Synchronized
    fun clear() {
        turns.clear()
    }

    private fun restoreSnapshot(snap: FileByteSnapshot) {
        val file = File(snap.absolutePath)
        if (snap.existedBefore && snap.originalBytes != null) {
            file.parentFile?.mkdirs()
            file.writeBytes(snap.originalBytes)
        } else if (!snap.existedBefore) {
            if (file.exists()) file.delete()
        }
    }

    private fun buildSimpleDiff(path: String, before: String, after: String, changeType: String): String {
        val beforeLines = if (before.isEmpty()) emptyList() else before.split("\n")
        val afterLines = if (after.isEmpty()) emptyList() else after.split("\n")
        val sb = StringBuilder()
        sb.appendLine("--- a/$path ($changeType)")
        sb.appendLine("+++ b/$path")
        var shown = 0
        val maxLines = 40
        val removed = beforeLines.filterNot { afterLines.contains(it) }
        val added = afterLines.filterNot { beforeLines.contains(it) }
        for (l in removed) {
            if (shown >= maxLines) break
            sb.appendLine("-${l.trimEnd('\r')}")
            shown++
        }
        for (l in added) {
            if (shown >= maxLines) break
            sb.appendLine("+${l.trimEnd('\r')}")
            shown++
        }
        if (shown == 0) sb.appendLine("(no textual line changes)")
        return sb.toString().trimEnd()
    }
}
