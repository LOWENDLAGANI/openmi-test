package com.minetallest.openmi.termux

import android.content.Context
import android.system.Os
import com.minetallest.openmi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

sealed interface BootstrapState {
    data object Checking : BootstrapState
    data object NotInstalled : BootstrapState
    data class Downloading(val progress: Float, val message: String) : BootstrapState
    data class Extracting(val progress: Float, val message: String) : BootstrapState
    data class Configuring(val message: String) : BootstrapState
    data object Ready : BootstrapState
    data class ReadyWithWarning(val message: String) : BootstrapState
    data object FallbackShell : BootstrapState
    data class Error(val message: String) : BootstrapState
}

/**
 * Downloads, verifies, extracts, and configures Openmi's native Termux Linux bootstrap
 * (`files/usr`) in-place under `TERMUX_PREFIX_APP_ID` (`app.openmi`) with zero PRoot overhead.
 */
class OpenmiBootstrapManager(
    private val context: Context,
    val paths: OpenmiPaths,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<BootstrapState>(BootstrapState.Checking)
    val state: StateFlow<BootstrapState> = _state.asStateFlow()

    fun checkStatus(): BootstrapState {
        paths.ensureBaseDirs()
        if (paths.isTermuxPrefixPresent && !TermuxPathPatcher.isPatched(paths.prefixDir, paths.termuxPrefixAppId)) {
            runCatching {
                TermuxPathPatcher.patchPrefix(paths.prefixDir, paths.termuxPrefixAppId)
            }
        }
        val next = if (paths.isBootstrapInstalled) BootstrapState.Ready else BootstrapState.NotInstalled
        _state.value = next
        return next
    }

    fun dismissWarning() {
        if (_state.value is BootstrapState.ReadyWithWarning) {
            _state.value = BootstrapState.Ready
        }
    }

    fun useFallbackShell() {
        paths.ensureBaseDirs()
        _state.value = BootstrapState.FallbackShell
    }

    fun hasBundledBootstrap(): Boolean = false

    /**
     * Downloads the architecture-matching Termux bootstrap zip from the configured GitHub release
     * (or [customUrl]), verifies its SHA-256 checksum when available, extracts and patches it into
     * `files/usr`, and optionally installs the AI Dev Pack via `pkg`.
     */
    suspend fun installBootstrap(
        customUrl: String? = null,
        installDevPack: Boolean = true,
        shellEngine: OpenmiShellEngine? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            paths.ensureBaseDirs()
            val arch = paths.termuxArch
            val trimmedCustom = customUrl?.trim()?.takeIf { it.isNotBlank() }

            _state.value = BootstrapState.Downloading(0f, "Resolving Termux bootstrap ($arch)…")
            val resolved = if (trimmedCustom != null) {
                ResolvedBootstrapArchive(
                    url = validateBootstrapUrl(trimmedCustom),
                    expectedSha256 = null,
                )
            } else {
                resolveDefaultBootstrapArchive(arch)
            }

            val label = "Termux bootstrap ($arch)"
            _state.value = BootstrapState.Downloading(0.02f, "Downloading $label…")
            val tmpZip = File(context.cacheDir, "openmi-termux-bootstrap-$arch.zip")
            try {
                downloadToFile(resolved.url, tmpZip, label)
                if (resolved.expectedSha256 != null) {
                    _state.value = BootstrapState.Downloading(1f, "Verifying SHA-256 checksum…")
                    verifySha256(tmpZip, resolved.expectedSha256, label)
                }
                extractAndPatchTermuxZip(tmpZip)
            } finally {
                tmpZip.delete()
            }

            var devPackWarning: String? = null
            if (installDevPack && shellEngine != null) {
                _state.value = BootstrapState.Configuring("Installing AI dev tools (git, curl, jq, python, node, ripgrep)…")
                val res = shellEngine.runCommand(
                    command = TERMUX_DEV_PACK_COMMAND,
                    cwd = paths.projectsDir,
                    timeoutMs = 300_000L,
                    onOutputChunk = { chunk ->
                        val lastLine = chunk.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                        if (!lastLine.isNullOrBlank()) {
                            _state.value = BootstrapState.Configuring(lastLine.take(96))
                        }
                    },
                )
                if (res.exitCode != 0) {
                    devPackWarning = "Termux base ready, but AI dev pack partially failed (exit ${res.exitCode})."
                }
            }

            _state.value = if (devPackWarning != null) {
                BootstrapState.ReadyWithWarning(devPackWarning)
            } else {
                BootstrapState.Ready
            }
        }.onFailure { err ->
            _state.value = BootstrapState.Error(err.message ?: "Failed to install Termux bootstrap")
        }
    }

    /**
     * Extracts a local Termux bootstrap zip archive into `files/usr` (handling `SYMLINKS.txt` and
     * executable modes) and runs [TermuxPathPatcher.patchPrefix] in-place so the prefix runs
     * natively under `TERMUX_PREFIX_APP_ID`.
     */
    suspend fun installTermuxBootstrapZip(bootstrapZip: File): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            paths.ensureBaseDirs()
            if (!bootstrapZip.isFile) {
                throw IllegalArgumentException("Termux bootstrap zip not found: ${bootstrapZip.absolutePath}")
            }
            extractAndPatchTermuxZip(bootstrapZip)
            _state.value = BootstrapState.Ready
        }.onFailure { err ->
            _state.value = BootstrapState.Error(err.message ?: "Failed to install Termux bootstrap")
        }
    }

    suspend fun installAiDevPack(shellEngine: OpenmiShellEngine): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!paths.isNativeTermuxInstalled) {
                throw IllegalStateException("Install Termux first before installing AI dev tools.")
            }
            _state.value = BootstrapState.Configuring("Installing AI dev tools via pkg…")
            val res = shellEngine.runCommand(
                command = TERMUX_DEV_PACK_COMMAND,
                cwd = paths.projectsDir,
                timeoutMs = 300_000L,
                onOutputChunk = { chunk ->
                    val lastLine = chunk.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                    if (!lastLine.isNullOrBlank()) {
                        _state.value = BootstrapState.Configuring(lastLine.take(96))
                    }
                },
            )
            if (res.exitCode != 0) {
                throw IllegalStateException("Package install exited with code ${res.exitCode}")
            }
            _state.value = BootstrapState.Ready
        }.onFailure { err ->
            val msg = err.message ?: "Failed to install AI dev tools"
            _state.value = if (paths.isNativeTermuxInstalled) {
                BootstrapState.ReadyWithWarning(msg)
            } else {
                BootstrapState.Error(msg)
            }
        }
    }

    suspend fun resetBootstrap(): Unit = withContext(Dispatchers.IO) {
        paths.stagingPrefixDir.deleteRecursively()
        paths.prefixDir.deleteRecursively()
        // Clean up any legacy PRoot rootfs dirs left over from older app versions
        File(paths.filesDir, "rootfs").deleteRecursively()
        File(paths.filesDir, "rootfs-staging").deleteRecursively()
        paths.ensureBaseDirs()
        _state.value = BootstrapState.NotInstalled
    }

    private data class ResolvedBootstrapArchive(
        val url: String,
        val expectedSha256: String?,
    )

    private fun resolveDefaultBootstrapArchive(arch: String): ResolvedBootstrapArchive {
        val repo = BuildConfig.BOOTSTRAP_REPO.trim().trim('/')
        val tag = BuildConfig.BOOTSTRAP_TAG.trim()
        if (tag.isBlank() || tag.equals("latest", ignoreCase = true)) {
            val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
            val fromApi = runCatching {
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "Openmi-Android")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    parseGitHubReleaseAsset(resp.body.string(), arch)
                }
            }.getOrNull()
            if (fromApi != null) {
                return ResolvedBootstrapArchive(
                    url = validateBootstrapUrl(fromApi.first),
                    expectedSha256 = fromApi.second,
                )
            }
            // Fallback direct latest download URL (bypasses GitHub API rate limits)
            return ResolvedBootstrapArchive(
                url = validateBootstrapUrl("https://github.com/$repo/releases/latest/download/bootstrap-$arch.zip"),
                expectedSha256 = null,
            )
        }
        val baseUrl = "https://github.com/$repo/releases/download/$tag"
        val archiveUrl = "$baseUrl/bootstrap-$arch.zip"
        val sumsUrl = "$baseUrl/SHA256SUMS.txt"
        val expectedSha = runCatching {
            val req = Request.Builder().url(sumsUrl).get().build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                parseBootstrapSha256Sums(resp.body.string(), arch)?.second
            }
        }.getOrNull()
        return ResolvedBootstrapArchive(
            url = validateBootstrapUrl(archiveUrl),
            expectedSha256 = expectedSha,
        )
    }

    private fun downloadToFile(url: String, dest: File, label: String) {
        validateBootstrapUrl(url)
        val req = Request.Builder().url(url).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Download failed for $label (HTTP ${resp.code}). Check your internet connection.")
            }
            val finalUrl = resp.request.url
            if (!finalUrl.isHttps || finalUrl.host.lowercase() !in ALLOWED_BOOTSTRAP_HOSTS) {
                throw SecurityException("Blocked redirect to untrusted bootstrap host: ${finalUrl.host}")
            }
            val body = resp.body
            val total = body.contentLength()
            if (total > MAX_BOOTSTRAP_DOWNLOAD_BYTES) {
                throw SecurityException(
                    "Bootstrap archive exceeds maximum allowed size (${MAX_BOOTSTRAP_DOWNLOAD_BYTES / (1024 * 1024)} MB).",
                )
            }
            var readTotal = 0L
            val buf = ByteArray(16 * 1024)
            body.byteStream().use { input ->
                FileOutputStream(dest).use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        readTotal += n
                        if (readTotal > MAX_BOOTSTRAP_DOWNLOAD_BYTES) {
                            throw SecurityException(
                                "Bootstrap download exceeded maximum allowed size (${MAX_BOOTSTRAP_DOWNLOAD_BYTES / (1024 * 1024)} MB).",
                            )
                        }
                        out.write(buf, 0, n)
                        val frac = if (total > 0) (readTotal.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.35f
                        val mb = readTotal / (1024.0 * 1024.0)
                        val totalMb = if (total > 0) " / %.1f MB".format(total / (1024.0 * 1024.0)) else ""
                        _state.value = BootstrapState.Downloading(frac, "Downloading $label (%.1f MB%s)…".format(mb, totalMb))
                    }
                }
            }
        }
    }

    private fun extractAndPatchTermuxZip(bootstrapZip: File) {
        val staging = paths.stagingPrefixDir
        if (staging.exists()) staging.deleteRecursively()
        staging.mkdirs()

        _state.value = BootstrapState.Extracting(0.05f, "Extracting native Termux bootstrap…")
        val stagingCanon = staging.canonicalPath
        val symlinks = mutableListOf<Pair<String, String>>() // target -> linkPath
        val buffer = ByteArray(16 * 1024)
        var entryCount = 0
        var extractedBytes = 0L

        ZipInputStream(BufferedInputStream(bootstrapZip.inputStream(), 32 * 1024)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val rawName = entry.name.trimStart('/').removePrefix("./")
                if (rawName.isNotBlank() && rawName != ".") {
                    if (entryCount >= MAX_ARCHIVE_ENTRIES) {
                        throw SecurityException("Blocked Termux bootstrap zip with too many entries (>$MAX_ARCHIVE_ENTRIES).")
                    }
                    if (rawName == "SYMLINKS.txt") {
                        val text = zis.bufferedReader(Charsets.UTF_8).readText()
                        text.lineSequence().forEach { line ->
                            val parts = line.split("←")
                            if (parts.size == 2) {
                                symlinks += parts[0].trim() to parts[1].trim().removePrefix("./")
                            }
                        }
                    } else {
                        val outFile = File(staging, rawName)
                        val outCanon = outFile.canonicalPath
                        if (outCanon != stagingCanon && !outCanon.startsWith("$stagingCanon/")) {
                            throw SecurityException("Blocked unsafe bootstrap zip entry: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            if (outFile.exists()) outFile.delete()
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val n = zis.read(buffer)
                                    if (n <= 0) break
                                    extractedBytes += n
                                    if (extractedBytes > MAX_BOOTSTRAP_EXTRACTED_BYTES) {
                                        throw SecurityException(
                                            "Bootstrap archive exceeded maximum extracted size (${MAX_BOOTSTRAP_EXTRACTED_BYTES / (1024 * 1024)} MB).",
                                        )
                                    }
                                    fos.write(buffer, 0, n)
                                }
                            }
                            val isExec = rawName.startsWith("bin/") ||
                                rawName.startsWith("libexec/") ||
                                rawName.endsWith(".so") ||
                                rawName.contains(".so.")
                            applyMode(outFile, if (isExec) 0b111_101_101 else 0b110_100_100, isDir = false)
                        }
                    }
                    entryCount++
                    if (entryCount % 120 == 0) {
                        val p = (0.1f + (entryCount.toFloat() / 4000f) * 0.65f).coerceAtMost(0.75f)
                        _state.value = BootstrapState.Extracting(p, "Unpacking Termux ($entryCount files)…")
                    }
                }
                zis.closeEntry()
            }
        }

        _state.value = BootstrapState.Extracting(0.8f, "Creating symlinks (${symlinks.size})…")
        for ((target, relLink) in symlinks) {
            val linkFile = File(staging, relLink)
            val linkCanon = linkFile.parentFile?.canonicalPath.orEmpty()
            if (linkCanon != stagingCanon && !linkCanon.startsWith("$stagingCanon/")) continue
            runCatching {
                linkFile.parentFile?.mkdirs()
                if (linkFile.exists() || isSymlink(linkFile)) linkFile.delete()
                Os.symlink(target, linkFile.absolutePath)
            }
        }

        _state.value = BootstrapState.Configuring("Patching Termux prefix paths for ${paths.termuxPrefixAppId}…")
        TermuxPathPatcher.patchPrefix(
            prefixDir = staging,
            targetAppId = paths.termuxPrefixAppId,
            force = true,
        )

        File(staging, "tmp").mkdirs()
        if (paths.prefixDir.exists()) paths.prefixDir.deleteRecursively()
        if (!staging.renameTo(paths.prefixDir)) {
            throw IllegalStateException("Failed to move staged Termux prefix into ${paths.prefixDir}")
        }
    }

    private fun applyMode(file: File, mode: Int, isDir: Boolean) {
        val safeMode = if (isDir) (mode and 0b111_111_111) or 0b111_000_000 else (mode and 0b111_111_111) or 0b110_000_000
        runCatching { Os.chmod(file.absolutePath, safeMode) }
    }

    private fun isSymlink(file: File): Boolean = runCatching {
        val st = Os.lstat(file.absolutePath)
        (st.st_mode and 0xF000) == 0xA000
    }.getOrDefault(false)

    companion object {
        const val MAX_BOOTSTRAP_DOWNLOAD_BYTES: Long = 250L * 1024L * 1024L
        const val MAX_BOOTSTRAP_EXTRACTED_BYTES: Long = 1024L * 1024L * 1024L
        const val MAX_ARCHIVE_ENTRIES: Int = 100_000

        const val TERMUX_DEV_PACK_COMMAND: String =
            "pkg update -y && pkg install -y git curl jq python nodejs ripgrep zip unzip openssh nano"

        val ALLOWED_BOOTSTRAP_HOSTS: Set<String> = setOf(
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "packages.termux.dev",
            "packages-cf.termux.dev",
        )

        private val BLOCKED_SYMLINK_TOP_DIRS: Set<String> = setOf(
            "data", "storage", "sdcard", "system", "vendor", "apex", "product", "mnt", "odm", "oem",
        )

        fun validateBootstrapUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            val uri = runCatching { URI(trimmed) }.getOrNull()
                ?: throw SecurityException("Invalid bootstrap URL.")
            if (!uri.scheme.equals("https", ignoreCase = true)) {
                throw SecurityException("Bootstrap URL must use HTTPS.")
            }
            val host = uri.host?.lowercase().orEmpty()
            if (host.isBlank() || host !in ALLOWED_BOOTSTRAP_HOSTS) {
                throw SecurityException(
                    "Untrusted bootstrap host '$host'. Allowed hosts: ${ALLOWED_BOOTSTRAP_HOSTS.sorted().joinToString(", ")}.",
                )
            }
            if (!uri.userInfo.isNullOrBlank()) {
                throw SecurityException("Bootstrap URL must not contain credentials.")
            }
            return trimmed
        }

        /**
         * Parses a GitHub Release API JSON payload (e.g. `termux/termux-packages/releases/latest`)
         * and returns `(browserDownloadUrl, sha256Hex?)` for `bootstrap-<arch>.zip`.
         */
        fun parseGitHubReleaseAsset(jsonBody: String, arch: String): Pair<String, String?>? = runCatching {
            val targetName = "bootstrap-$arch.zip"
            val root = Json.parseToJsonElement(jsonBody).jsonObject
            val assets = root["assets"]?.jsonArray ?: return@runCatching null
            for (elem in assets) {
                val obj = elem.jsonObject
                if (obj["name"]?.jsonPrimitive?.contentOrNull != targetName) continue
                val url = obj["browser_download_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: continue
                val digest = obj["digest"]?.jsonPrimitive?.contentOrNull
                    ?.removePrefix("sha256:")
                    ?.trim()
                    ?.lowercase()
                    ?.takeIf { Regex("""^[0-9a-f]{64}$""").matches(it) }
                return@runCatching url to digest
            }
            null
        }.getOrNull()

        /**
         * Parses `SHA256SUMS.txt` from a Termux bootstrap release and returns `(fileName, sha256Hex)`
         * for `bootstrap-<arch>.zip`.
         */
        fun parseBootstrapSha256Sums(body: String, arch: String): Pair<String, String>? {
            val regex = Regex(
                """^([0-9a-fA-F]{64})\s+\*?(bootstrap-${Regex.escape(arch)}\.zip)\s*$""",
                RegexOption.MULTILINE,
            )
            val match = regex.findAll(body).lastOrNull() ?: return null
            val sha = match.groupValues[1].lowercase()
            val fileName = match.groupValues[2]
            return fileName to sha
        }

        fun computeSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun verifySha256(file: File, expectedHex: String, label: String = file.name) {
            val expected = expectedHex.trim().lowercase()
            if (!Regex("""^[0-9a-f]{64}$""").matches(expected)) {
                throw SecurityException("Invalid expected SHA-256 digest for $label.")
            }
            val actual = computeSha256(file)
            if (actual != expected) {
                file.delete()
                throw SecurityException(
                    "SHA-256 checksum mismatch for $label (expected ${expected.take(16)}…, got ${actual.take(16)}…).",
                )
            }
        }

        /**
         * Validates that a symlink target cannot escape [stagingDir] or point to Android host/app paths.
         */
        fun validateSymlinkTarget(stagingDir: File, linkFile: File, target: String) {
            if (target.isBlank() || target.contains('\u0000')) {
                throw SecurityException("Blocked invalid symlink target in bootstrap archive.")
            }
            val stagingCanon = stagingDir.canonicalPath
            if (target.startsWith("/")) {
                val normalized = ArrayDeque<String>()
                for (part in target.split('/')) {
                    when (part) {
                        "", "." -> Unit
                        ".." -> {
                            if (normalized.isEmpty()) {
                                throw SecurityException("Blocked symlink escaping staging prefix: $target")
                            }
                            normalized.removeLast()
                        }
                        else -> normalized.addLast(part)
                    }
                }
                val topDir = normalized.firstOrNull()?.lowercase().orEmpty()
                if (topDir in BLOCKED_SYMLINK_TOP_DIRS || target.startsWith(stagingCanon)) {
                    throw SecurityException("Blocked symlink targeting Android host path: $target")
                }
            } else {
                val linkParent = linkFile.parentFile ?: stagingDir
                val resolved = File(linkParent, target).canonicalPath
                if (resolved != stagingCanon && !resolved.startsWith("$stagingCanon${File.separator}")) {
                    throw SecurityException("Blocked relative symlink escaping staging prefix: $target")
                }
            }
        }
    }
}
