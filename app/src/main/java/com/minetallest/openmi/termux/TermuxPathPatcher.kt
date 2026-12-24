package com.minetallest.openmi.termux

import android.system.Os
import com.minetallest.openmi.BuildConfig
import java.io.File
import java.io.RandomAccessFile

/**
 * In-place binary, script, config, and symlink patcher for native Termux prefixes.
 *
 * Replaces exact ASCII byte sequences `/data/data/com.termux` (21 bytes) with
 * `/data/data/<10-char-id>` (21 bytes) without shifting byte offsets in ELF binaries
 * or shared libraries. Preserves POSIX permissions and rewrites symlink targets.
 *
 * Uses a versioned marker file inside `files/usr` so already-patched prefixes skip
 * scanning on subsequent startups.
 */
object TermuxPathPatcher {

    const val TERMUX_PACKAGE: String = "com.termux"
    const val TERMUX_DATA_PREFIX: String = "/data/data/$TERMUX_PACKAGE"
    const val PATCHER_VERSION: Int = 1
    const val MARKER_FILE_NAME: String = ".openmi_termux_patch"

    private const val CHUNK_SIZE: Int = 64 * 1024
    private const val S_IFMT: Int = 0xF000
    private const val S_IFLNK: Int = 0xA000
    private const val S_IWUSR: Int = 0b010_000_000
    private const val MODE_MASK: Int = 0b111_111_111

    data class PatchResult(
        val skipped: Boolean,
        val filesScanned: Int = 0,
        val filesPatched: Int = 0,
        val symlinksPatched: Int = 0,
        val replacements: Int = 0,
        val errors: Int = 0,
    )

    /** Injectable POSIX operations so patching logic is testable on JVM unit tests (API 24+ safe). */
    interface PosixOps {
        fun isSymlink(file: File): Boolean
        fun readLink(file: File): String?
        fun replaceSymlink(file: File, newTarget: String): Boolean
        fun getMode(file: File): Int?
        fun setMode(file: File, mode: Int): Boolean
        /** Inode change time (ms since epoch), used to detect freshly unpacked `.deb` files whose mtime may be old. */
        fun getChangeTimeMs(file: File): Long? = null
    }

    object AndroidPosixOps : PosixOps {
        override fun isSymlink(file: File): Boolean = runCatching {
            (Os.lstat(file.absolutePath).st_mode and S_IFMT) == S_IFLNK
        }.getOrDefault(false)

        override fun readLink(file: File): String? = runCatching {
            Os.readlink(file.absolutePath)
        }.getOrNull()

        override fun replaceSymlink(file: File, newTarget: String): Boolean = runCatching {
            file.delete()
            Os.symlink(newTarget, file.absolutePath)
            true
        }.getOrDefault(false)

        override fun getMode(file: File): Int? = runCatching {
            Os.lstat(file.absolutePath).st_mode and MODE_MASK
        }.getOrNull()

        override fun setMode(file: File, mode: Int): Boolean = runCatching {
            Os.chmod(file.absolutePath, mode and MODE_MASK)
            true
        }.getOrDefault(false)

        override fun getChangeTimeMs(file: File): Long? = runCatching {
            Os.lstat(file.absolutePath).st_ctime * 1000L
        }.getOrNull()
    }

    /**
     * Asserts that [targetAppId] is exactly 10 printable ASCII characters matching the length
     * of `com.termux`, ensuring `/data/data/com.termux` and `/data/data/<targetAppId>` have
     * identical byte lengths.
     */
    fun validateTargetAppId(targetAppId: String): Pair<ByteArray, ByteArray> {
        require(targetAppId.length == TERMUX_PACKAGE.length) {
            "Target app ID must be exactly ${TERMUX_PACKAGE.length} characters (got '${targetAppId}', length=${targetAppId.length})."
        }
        require(targetAppId.all { it.code in 0x21..0x7E && it != '/' }) {
            "Target app ID must contain only printable non-slash ASCII characters (got '$targetAppId')."
        }
        val oldBytes = TERMUX_DATA_PREFIX.toByteArray(Charsets.US_ASCII)
        val newPrefix = "/data/data/$targetAppId"
        val newBytes = newPrefix.toByteArray(Charsets.US_ASCII)
        require(oldBytes.size == newBytes.size) {
            "Prefix byte length mismatch: '$TERMUX_DATA_PREFIX' (${oldBytes.size}) vs '$newPrefix' (${newBytes.size})."
        }
        return oldBytes to newBytes
    }

    fun isPatched(
        prefixDir: File,
        targetAppId: String = BuildConfig.TERMUX_PREFIX_APP_ID,
    ): Boolean {
        val marker = File(prefixDir, MARKER_FILE_NAME)
        if (!marker.isFile) return false
        val firstLine = runCatching { marker.useLines { it.firstOrNull() } }.getOrNull()?.trim().orEmpty()
        return firstLine == markerHeader(targetAppId)
    }

    fun readLastPatchedAtMs(prefixDir: File): Long {
        val marker = File(prefixDir, MARKER_FILE_NAME)
        if (!marker.isFile) return 0L
        return runCatching {
            marker.readLines().getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
        }.getOrDefault(0L)
    }

    private fun markerHeader(targetAppId: String): String = "v$PATCHER_VERSION:$targetAppId"

    private fun writeMarker(prefixDir: File, targetAppId: String, timestampMs: Long) {
        runCatching {
            File(prefixDir, MARKER_FILE_NAME).writeText("${markerHeader(targetAppId)}\n$timestampMs\n")
        }
    }

    /**
     * Scans `prefixDir` (typically `files/usr`) and patches exact ASCII occurrences of
     * `/data/data/com.termux` to `/data/data/<targetAppId>` in-place across regular files
     * (ELF binaries, `.so`, scripts, configs) and symlink targets.
     *
     * @param force re-run even if the version marker matches (e.g., after `pkg`/`apt` installs).
     * @param onlyModifiedSinceMs if > 0, skips regular files whose mtime is older than this stamp
     *   (useful for fast incremental patching right after package installation).
     */
    fun patchPrefix(
        prefixDir: File,
        targetAppId: String = BuildConfig.TERMUX_PREFIX_APP_ID,
        force: Boolean = false,
        onlyModifiedSinceMs: Long = 0L,
        ops: PosixOps = AndroidPosixOps,
    ): PatchResult {
        val (oldBytes, newBytes) = validateTargetAppId(targetAppId)
        if (!prefixDir.exists() || !prefixDir.isDirectory) {
            return PatchResult(skipped = true)
        }
        if (!force && isPatched(prefixDir, targetAppId)) {
            return PatchResult(skipped = true)
        }
        if (targetAppId == TERMUX_PACKAGE) {
            writeMarker(prefixDir, targetAppId, System.currentTimeMillis())
            return PatchResult(skipped = true)
        }

        val newPrefixStr = String(newBytes, Charsets.US_ASCII)
        var filesScanned = 0
        var filesPatched = 0
        var symlinksPatched = 0
        var replacements = 0
        var errors = 0
        val nowMs = System.currentTimeMillis()

        val stack = ArrayDeque<File>()
        stack.addLast(prefixDir)

        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.name == MARKER_FILE_NAME && current == prefixDir) continue
                try {
                    if (ops.isSymlink(child)) {
                        val target = ops.readLink(child)
                        if (target != null && target.contains(TERMUX_DATA_PREFIX)) {
                            val updatedTarget = target.replace(TERMUX_DATA_PREFIX, newPrefixStr)
                            if (ops.replaceSymlink(child, updatedTarget)) {
                                symlinksPatched++
                                replacements++
                            } else {
                                errors++
                            }
                        }
                        continue
                    }
                    if (child.isDirectory) {
                        stack.addLast(child)
                        continue
                    }
                    if (!child.isFile) continue
                    if (onlyModifiedSinceMs > 0L) {
                        val changedAtMs = ops.getChangeTimeMs(child) ?: child.lastModified()
                        if (changedAtMs < onlyModifiedSinceMs) continue
                    }
                    filesScanned++
                    val count = patchFileInPlace(child, oldBytes, newBytes, ops)
                    if (count > 0) {
                        filesPatched++
                        replacements += count
                    }
                } catch (_: Throwable) {
                    errors++
                }
            }
        }

        if (errors == 0) {
            writeMarker(prefixDir, targetAppId, nowMs)
        }
        return PatchResult(
            skipped = false,
            filesScanned = filesScanned,
            filesPatched = filesPatched,
            symlinksPatched = symlinksPatched,
            replacements = replacements,
            errors = errors,
        )
    }

    /**
     * Patches exact occurrences of [oldBytes] with [newBytes] in-place inside [file] using a
     * streaming sliding-window scan (bounded memory) and [RandomAccessFile] writes at exact
     * byte offsets, preserving original inode and POSIX executable permissions.
     */
    fun patchFileInPlace(
        file: File,
        oldBytes: ByteArray,
        newBytes: ByteArray,
        ops: PosixOps = AndroidPosixOps,
    ): Int {
        require(oldBytes.size == newBytes.size && oldBytes.isNotEmpty()) {
            "In-place patch requires equal non-empty byte lengths."
        }
        val fileLen = file.length()
        if (fileLen < oldBytes.size) return 0

        val offsets = findMatchOffsets(file, oldBytes)
        if (offsets.isEmpty()) return 0

        val origMode = ops.getMode(file)
        val wasExec = file.canExecute()
        val addedOwnerWrite = origMode != null && (origMode and S_IWUSR) == 0
        if (addedOwnerWrite) {
            ops.setMode(file, origMode!! or S_IWUSR)
        }
        try {
            RandomAccessFile(file, "rw").use { raf ->
                for (offset in offsets) {
                    raf.seek(offset)
                    raf.write(newBytes)
                }
            }
        } finally {
            if (origMode != null) {
                ops.setMode(file, origMode)
            } else if (wasExec) {
                file.setExecutable(true, false)
            }
        }
        return offsets.size
    }

    /** Scans [file] in fixed-size chunks with overlap to find all exact non-overlapping offsets. */
    fun findMatchOffsets(file: File, needle: ByteArray): List<Long> {
        val offsets = mutableListOf<Long>()
        val overlap = needle.size - 1
        val buffer = ByteArray(CHUNK_SIZE + overlap)
        var validLen = 0
        var filePos = 0L
        var lastMatchEnd = 0L
        val firstByte = needle[0]

        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer, validLen, CHUNK_SIZE)
                if (read <= 0) break
                val total = validLen + read
                val searchLimit = total - needle.size
                val baseOffset = filePos - validLen
                var i = 0
                while (i <= searchLimit) {
                    val absPos = baseOffset + i
                    if (absPos >= lastMatchEnd && buffer[i] == firstByte && matchesAt(buffer, i, needle)) {
                        offsets += absPos
                        lastMatchEnd = absPos + needle.size
                        i += needle.size
                    } else {
                        i++
                    }
                }
                filePos += read
                if (total >= overlap && overlap > 0) {
                    System.arraycopy(buffer, total - overlap, buffer, 0, overlap)
                    validLen = overlap
                } else {
                    validLen = 0
                }
            }
        }
        return offsets
    }

    private fun matchesAt(buf: ByteArray, offset: Int, needle: ByteArray): Boolean {
        for (j in 1 until needle.size) {
            if (buf[offset + j] != needle[j]) return false
        }
        return true
    }

    /** Pure in-memory helper useful for tests and small scripts. */
    fun patchBytesInPlace(data: ByteArray, targetAppId: String): Int {
        val (oldBytes, newBytes) = validateTargetAppId(targetAppId)
        val firstByte = oldBytes[0]
        var count = 0
        var i = 0
        val limit = data.size - oldBytes.size
        while (i <= limit) {
            if (data[i] == firstByte && matchesAt(data, i, oldBytes)) {
                System.arraycopy(newBytes, 0, data, i, newBytes.size)
                count++
                i += oldBytes.size
            } else {
                i++
            }
        }
        return count
    }
}
