package com.minetallest.openmi.termux

import android.content.Context
import android.system.Os
import com.minetallest.openmi.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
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

data class DevPackPackage(
    val pkgName: String,
    val binaries: List<String>,
)

@Serializable
data class PersistedDevPackState(
    val installed: Set<String> = emptySet(),
    val failureCounts: Map<String, Int> = emptyMap(),
    val ignored: Set<String> = emptySet(),
    val updatedAtMs: Long = 0L,
)

sealed interface DevPackState {
    data object Idle : DevPackState
    data class Installing(
        val currentPackage: String?,
        val completedCount: Int,
        val totalCount: Int,
        val installedPackages: Set<String>,
        val ignoredPackages: Set<String>,
        val statusMessage: String,
    ) : DevPackState
    data class Complete(
        val installedPackages: Set<String>,
        val ignoredPackages: Set<String>,
    ) : DevPackState
    data class Paused(
        val installedPackages: Set<String>,
        val pendingPackages: List<String>,
        val ignoredPackages: Set<String>,
        val reason: String,
    ) : DevPackState
}

data class DevPackQueueOutcome(
    val finalState: PersistedDevPackState,
    val completed: Boolean,
    val pauseReason: String? = null,
)

/**
 * Downloads, verifies, extracts, and configures Openmi's native Termux Linux bootstrap
 * (`files/usr`) in-place under `TERMUX_PREFIX_APP_ID` (`app.openmi`) with zero PRoot overhead.
 *
 * Core Termux setup completes first on the setup screen so users can enter the app right away,
 * while the AI Dev Pack installs package-by-package in the background (resuming unfinished
 * packages on future launches and ignoring individual packages that repeatedly fail).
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

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val devPackShellEngine = OpenmiShellEngine(paths)
    private val devPackLock = Any()
    @Volatile
    private var devPackJob: Job? = null

    private val _state = MutableStateFlow<BootstrapState>(BootstrapState.Checking)
    val state: StateFlow<BootstrapState> = _state.asStateFlow()

    private val _devPackState = MutableStateFlow<DevPackState>(DevPackState.Idle)
    val devPackState: StateFlow<DevPackState> = _devPackState.asStateFlow()

    fun checkStatus(): BootstrapState {
        paths.ensureBaseDirs()
        if (paths.isTermuxPrefixPresent) {
            if (!TermuxPathPatcher.isPatched(paths.prefixDir, paths.termuxPrefixAppId)) {
                runCatching {
                    TermuxPathPatcher.patchPrefix(paths.prefixDir, paths.termuxPrefixAppId)
                }
            }
            runCatching { repairRuntimeConfiguration(paths.prefixDir) }
        }
        val next = if (paths.isNativeTermuxInstalled) BootstrapState.Ready else BootstrapState.NotInstalled
        _state.value = next
        if (!paths.isNativeTermuxInstalled) {
            _devPackState.value = DevPackState.Idle
        } else if (devPackJob?.isActive != true) {
            refreshDevPackStateSnapshot()
        }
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
     * `files/usr`, and runs second-stage bootstrap so core Linux is ready right away.
     *
     * When [installDevPack] is true, the AI Dev Pack starts installing package-by-package in the
     * background immediately after core setup completes so users can start using the app right away.
     */
    suspend fun installBootstrap(
        customUrl: String? = null,
        installDevPack: Boolean = true,
        @Suppress("UNUSED_PARAMETER") shellEngine: OpenmiShellEngine? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            paths.ensureBaseDirs()
            val arch = paths.termuxArch
            val trimmedCustom = customUrl?.trim()?.takeIf { it.isNotBlank() }

            val needsBaseInstall = trimmedCustom != null || !paths.isNativeTermuxInstalled
            if (needsBaseInstall) {
                cancelBackgroundDevPackInstall()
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
            } else {
                _state.value = BootstrapState.Configuring("Verifying Termux runtime configuration…")
                repairRuntimeConfiguration(paths.prefixDir, forcePermissions = true)
            }

            _state.value = BootstrapState.Configuring("Running Termux second-stage setup…")
            runBootstrapSecondStageIfNeeded()

            _state.value = BootstrapState.Ready
            if (installDevPack) {
                startBackgroundDevPackInstall(forceRetryIgnored = false)
            } else {
                refreshDevPackStateSnapshot()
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
            cancelBackgroundDevPackInstall()
            extractAndPatchTermuxZip(bootstrapZip)
            runBootstrapSecondStageIfNeeded()
            _state.value = if (paths.isNativeTermuxInstalled) BootstrapState.Ready else BootstrapState.NotInstalled
            if (paths.isNativeTermuxInstalled) {
                startBackgroundDevPackInstall(forceRetryIgnored = false)
            }
        }.onFailure { err ->
            _state.value = BootstrapState.Error(err.message ?: "Failed to install Termux bootstrap")
        }
    }

    /**
     * Resumes installing any AI Dev Pack packages that weren't finished yet (for example if the
     * user closed the app early or was temporarily offline). No-ops immediately when all packages
     * are already installed or settled.
     */
    fun resumeBackgroundDevPackIfNeeded() {
        if (!paths.isNativeTermuxInstalled) return
        startBackgroundDevPackInstall(forceRetryIgnored = false)
    }

    /**
     * Starts (or resumes) background installation of the AI Dev Pack package-by-package.
     * Safe to call repeatedly; concurrent calls are deduplicated unless [forceRetryIgnored] is true.
     */
    fun startBackgroundDevPackInstall(forceRetryIgnored: Boolean = false) {
        if (!paths.isNativeTermuxInstalled) return
        synchronized(devPackLock) {
            if (devPackJob?.isActive == true) {
                if (!forceRetryIgnored) return
                devPackJob?.cancel()
                devPackShellEngine.cancelActiveCommand()
            }

            if (forceRetryIgnored) {
                val cleared = readPersistedDevPackState().copy(
                    failureCounts = emptyMap(),
                    ignored = emptySet(),
                    updatedAtMs = System.currentTimeMillis(),
                )
                writePersistedDevPackState(cleared)
                runCatching { paths.devPackMarkerFile.delete() }
            }

            val currentPersisted = readPersistedDevPackState()
            val resolved = resolveInitialDevPackState(
                packages = AI_DEV_PACK_PACKAGES,
                initialState = currentPersisted,
                binDir = paths.binDir,
                hasLegacyMarker = paths.devPackMarkerFile.isFile,
            )
            if (resolved.pending.isEmpty()) {
                if (resolved.state != currentPersisted) {
                    writePersistedDevPackState(resolved.state)
                }
                writeDevPackMarker()
                _devPackState.value = DevPackState.Complete(
                    installedPackages = resolved.state.installed,
                    ignoredPackages = resolved.state.ignored,
                )
                return
            }

            devPackJob = backgroundScope.launch {
                try {
                    runCatching { repairRuntimeConfiguration(paths.prefixDir) }
                    runBootstrapSecondStageIfNeeded()
                    val outcome = runDevPackQueue(
                        packages = AI_DEV_PACK_PACKAGES,
                        initialState = readPersistedDevPackState(),
                        binDir = paths.binDir,
                        hasLegacyMarker = paths.devPackMarkerFile.isFile,
                        hasCachedAptLists = { hasAptPackageLists(paths.prefixDir) },
                        runShell = { command, timeoutMs, onOutput ->
                            devPackShellEngine.runCommand(
                                command = command,
                                cwd = paths.projectsDir,
                                timeoutMs = timeoutMs,
                                onOutputChunk = onOutput,
                            )
                        },
                        onStatePersisted = { updated ->
                            writePersistedDevPackState(updated)
                        },
                        onProgress = { progress ->
                            _devPackState.value = progress
                        },
                    )
                    if (outcome.completed) {
                        writeDevPackMarker()
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    val snapshot = readPersistedDevPackState()
                    val pending = AI_DEV_PACK_PACKAGES
                        .map { it.pkgName }
                        .filter { it !in snapshot.installed && it !in snapshot.ignored }
                    _devPackState.value = if (pending.isEmpty()) {
                        writeDevPackMarker()
                        DevPackState.Complete(snapshot.installed, snapshot.ignored)
                    } else {
                        DevPackState.Paused(
                            installedPackages = snapshot.installed,
                            pendingPackages = pending,
                            ignoredPackages = snapshot.ignored,
                            reason = err.message ?: "Paused — will retry unfinished packages automatically",
                        )
                    }
                }
            }
        }
    }

    fun cancelBackgroundDevPackInstall() {
        synchronized(devPackLock) {
            devPackJob?.cancel()
            devPackJob = null
            devPackShellEngine.cancelActiveCommand()
        }
    }

    suspend fun installAiDevPack(@Suppress("UNUSED_PARAMETER") shellEngine: OpenmiShellEngine): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!paths.isNativeTermuxInstalled) {
                throw IllegalStateException("Install Termux first before installing AI dev tools.")
            }
            startBackgroundDevPackInstall(forceRetryIgnored = true)
            _state.value = BootstrapState.Ready
        }.onFailure { err ->
            val msg = err.message ?: "Failed to install AI dev tools"
            _state.value = BootstrapState.Error(msg)
        }
    }

    suspend fun resetBootstrap(): Unit = withContext(Dispatchers.IO) {
        cancelBackgroundDevPackInstall()
        paths.stagingPrefixDir.deleteRecursively()
        paths.prefixDir.deleteRecursively()
        // Clean up any legacy PRoot rootfs dirs left over from older app versions
        File(paths.filesDir, "rootfs").deleteRecursively()
        File(paths.filesDir, "rootfs-staging").deleteRecursively()
        paths.ensureBaseDirs()
        _devPackState.value = DevPackState.Idle
        _state.value = BootstrapState.NotInstalled
    }

    private fun refreshDevPackStateSnapshot() {
        if (!paths.isNativeTermuxInstalled) {
            _devPackState.value = DevPackState.Idle
            return
        }
        val persisted = readPersistedDevPackState()
        val resolved = resolveInitialDevPackState(
            packages = AI_DEV_PACK_PACKAGES,
            initialState = persisted,
            binDir = paths.binDir,
            hasLegacyMarker = paths.devPackMarkerFile.isFile,
        )
        _devPackState.value = if (resolved.pending.isEmpty()) {
            DevPackState.Complete(
                installedPackages = resolved.state.installed,
                ignoredPackages = resolved.state.ignored,
            )
        } else {
            DevPackState.Idle
        }
    }

    private fun readPersistedDevPackState(): PersistedDevPackState {
        val file = paths.devPackStateFile
        if (!file.isFile) return PersistedDevPackState()
        return runCatching {
            devPackJson.decodeFromString(PersistedDevPackState.serializer(), file.readText())
        }.getOrDefault(PersistedDevPackState())
    }

    private fun writePersistedDevPackState(state: PersistedDevPackState) {
        runCatching {
            val file = paths.devPackStateFile
            file.parentFile?.mkdirs()
            val tmpFile = File(file.parentFile, "${file.name}.tmp")
            tmpFile.writeText(devPackJson.encodeToString(state))
            if (!tmpFile.renameTo(file)) {
                file.writeText(devPackJson.encodeToString(state))
                tmpFile.delete()
            }
        }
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
                            val header = ByteArray(4)
                            var headerLen = 0
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val n = zis.read(buffer)
                                    if (n <= 0) break
                                    if (headerLen < header.size) {
                                        val take = minOf(header.size - headerLen, n)
                                        System.arraycopy(buffer, 0, header, headerLen, take)
                                        headerLen += take
                                    }
                                    extractedBytes += n
                                    if (extractedBytes > MAX_BOOTSTRAP_EXTRACTED_BYTES) {
                                        throw SecurityException(
                                            "Bootstrap archive exceeded maximum extracted size (${MAX_BOOTSTRAP_EXTRACTED_BYTES / (1024 * 1024)} MB).",
                                        )
                                    }
                                    fos.write(buffer, 0, n)
                                }
                            }
                            val isExec = shouldBeExecutable(rawName, header, headerLen)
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
        installTermuxExecProfileScript(staging, paths.prefixDir.absolutePath)
        installDpkgRepackWrapper(staging, paths.prefixDir.absolutePath, paths.termuxPrefixAppId)
        runCatching { File(staging, EXEC_PERMS_MARKER).writeText("v1\n") }

        if (paths.prefixDir.exists()) paths.prefixDir.deleteRecursively()
        if (!staging.renameTo(paths.prefixDir)) {
            throw IllegalStateException("Failed to move staged Termux prefix into ${paths.prefixDir}")
        }
    }

    /**
     * Repairs executable bits, `LD_PRELOAD` profile hook, and the `dpkg` `.deb` repacking wrapper
     * on an already-extracted prefix so existing installations self-heal without re-downloading.
     */
    private fun repairRuntimeConfiguration(prefixDir: File, forcePermissions: Boolean = false) {
        if (!prefixDir.isDirectory) return
        val permsMarker = File(prefixDir, EXEC_PERMS_MARKER)
        if (forcePermissions || !permsMarker.isFile) {
            repairPrefixPermissions(prefixDir)
            runCatching { permsMarker.writeText("v1\n") }
        }
        installTermuxExecProfileScript(prefixDir, prefixDir.absolutePath)
        installDpkgRepackWrapper(prefixDir, prefixDir.absolutePath, paths.termuxPrefixAppId)
    }

    /**
     * Walks [prefixDir] (skipping symlinks) and ensures every ELF binary and `#!` script
     * (including `lib/apt/methods/`, `lib/apt/apt-helper`, `lib/bash/`, `libexec/`, and
     * `etc/termux/bootstrap/termux-bootstrap-second-stage.sh`) has `0755` execute permissions.
     */
    private fun repairPrefixPermissions(prefixDir: File) {
        val rootPath = prefixDir.absolutePath.trimEnd('/')
        val header = ByteArray(4)
        val stack = ArrayDeque<File>()
        stack.addLast(prefixDir)
        while (stack.isNotEmpty()) {
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                if (isSymlink(child)) continue
                if (child.isDirectory) {
                    stack.addLast(child)
                    continue
                }
                if (!child.isFile) continue
                val rel = child.absolutePath.removePrefix(rootPath).trimStart('/')
                val readLen = runCatching {
                    child.inputStream().use { it.read(header) }.coerceAtLeast(0)
                }.getOrDefault(0)
                if (shouldBeExecutable(rel, header, readLen) && !child.canExecute()) {
                    applyMode(child, 0b111_101_101, isDir = false)
                }
            }
        }
    }

    /**
     * Runs Termux's `termux-bootstrap-second-stage.sh` once if present and not yet locked,
     * completing `dpkg --configure -a` and maintainer scripts with the full native environment.
     */
    private fun runBootstrapSecondStageIfNeeded() {
        val script = File(paths.prefixDir, SECOND_STAGE_SCRIPT_REL)
        val lockFile = File(paths.prefixDir, SECOND_STAGE_LOCK_REL)
        if (!script.isFile || lockFile.exists()) return
        applyMode(script, 0b111_101_101, isDir = false)
        runCatching {
            val pb = ProcessBuilder(script.absolutePath).apply {
                directory(paths.homeDir.apply { mkdirs() })
                redirectErrorStream(true)
                val env = environment()
                env.clear()
                env.putAll(paths.buildNativeTermuxEnvMap())
            }
            val proc = pb.start()
            runCatching { proc.outputStream.close() }
            val drainThread = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(1024)
                        while (r.read(buf) != -1) {
                            // drain output so pipe never blocks
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = proc.waitFor(120, TimeUnit.SECONDS)
            if (!finished) {
                runCatching { proc.destroyForcibly() }
            }
            drainThread.join(1000)
        }
    }

    /**
     * Installs `$PREFIX/etc/profile.d/00-openmi-termux-exec.sh` so even `bash -lc` and login
     * shells always export `LD_PRELOAD` pointing to `libtermux-exec*.so`.
     */
    private fun installTermuxExecProfileScript(prefixDir: File, runtimePrefixPath: String) {
        val profileD = File(prefixDir, "etc/profile.d").apply { mkdirs() }
        val scriptFile = File(profileD, "00-openmi-termux-exec.sh")
        val content = buildTermuxExecProfileScript(runtimePrefixPath)
        runCatching {
            scriptFile.writeText(content)
            applyMode(scriptFile, 0b110_100_100, isDir = false)
        }
    }

    /**
     * Wraps `$PREFIX/bin/dpkg` (moving the real ELF binary to `dpkg.real`) with a repacking
     * wrapper that rewrites downloaded upstream `.deb` packages from `/data/data/com.termux`
     * to `/data/data/<targetAppId>` before `dpkg.real` unpacks them. Also installs an
     * `apt.conf.d` `DPkg::Post-Invoke` hook so `dpkg` self-upgrades preserve the wrapper.
     */
    private fun installDpkgRepackWrapper(
        prefixDir: File,
        runtimePrefixPath: String,
        targetAppId: String,
    ) {
        if (targetAppId == TermuxPathPatcher.TERMUX_PACKAGE) return
        val binDir = File(prefixDir, "bin")
        val dpkgBin = File(binDir, "dpkg")
        val dpkgReal = File(binDir, "dpkg.real")
        val libexecDir = File(prefixDir, "libexec").apply { mkdirs() }
        val wrapperSrc = File(libexecDir, "openmi-dpkg-wrapper.sh")

        val scriptContent = buildDpkgWrapperScript(runtimePrefixPath, targetAppId)
        runCatching {
            wrapperSrc.writeText(scriptContent)
            applyMode(wrapperSrc, 0b111_101_101, isDir = false)
        }

        if (dpkgBin.isFile && isFileElf(dpkgBin)) {
            if (dpkgReal.exists()) dpkgReal.delete()
            if (dpkgBin.renameTo(dpkgReal)) {
                applyMode(dpkgReal, 0b111_101_101, isDir = false)
            }
        }
        if (dpkgReal.isFile) {
            runCatching {
                dpkgBin.writeText(scriptContent)
                applyMode(dpkgBin, 0b111_101_101, isDir = false)
            }
        }

        val aptConfD = File(prefixDir, "etc/apt/apt.conf.d").apply { mkdirs() }
        val aptHook = File(aptConfD, "99-openmi-dpkg-wrapper.conf")
        runCatching {
            aptHook.writeText(
                "DPkg::Post-Invoke { \"$runtimePrefixPath/libexec/openmi-dpkg-wrapper.sh --openmi-ensure-wrapper || true\"; };\n",
            )
            applyMode(aptHook, 0b110_100_100, isDir = false)
        }
    }

    private fun isFileElf(file: File): Boolean {
        val header = ByteArray(4)
        val n = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(0)
        return isElfHeader(header, n)
    }

    private fun writeDevPackMarker() {
        runCatching {
            paths.devPackMarkerFile.writeText("v1:${System.currentTimeMillis()}\n")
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
        const val MAX_DEV_PACK_PACKAGE_FAILURES: Int = 3
        private const val EXEC_PERMS_MARKER = ".openmi_exec_perms_v1"
        const val SECOND_STAGE_SCRIPT_REL = "etc/termux/bootstrap/termux-bootstrap-second-stage.sh"
        const val SECOND_STAGE_LOCK_REL = "etc/termux/bootstrap/termux-bootstrap-second-stage.sh.lock"

        private val devPackJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        val AI_DEV_PACK_PACKAGES: List<DevPackPackage> = listOf(
            DevPackPackage("git", listOf("git")),
            DevPackPackage("curl", listOf("curl")),
            DevPackPackage("jq", listOf("jq")),
            DevPackPackage("python", listOf("python", "python3")),
            DevPackPackage("nodejs", listOf("node")),
            DevPackPackage("ripgrep", listOf("rg")),
            DevPackPackage("zip", listOf("zip")),
            DevPackPackage("unzip", listOf("unzip")),
            DevPackPackage("openssh", listOf("ssh")),
            DevPackPackage("nano", listOf("nano")),
        )

        const val TERMUX_DPKG_REPAIR_COMMAND: String =
            "export DEBIAN_FRONTEND=noninteractive && (dpkg --configure -a || true) && " +
                "(apt-get -f install -y -o DPkg::Lock::Timeout=60 -o Dpkg::Options::=\"--force-confdef\" -o Dpkg::Options::=\"--force-confold\" || true)"

        const val TERMUX_APT_UPDATE_COMMAND: String =
            "export DEBIAN_FRONTEND=noninteractive && (pkg update -y || apt-get update -y)"

        const val TERMUX_DEV_PACK_COMMAND: String =
            "export DEBIAN_FRONTEND=noninteractive && (dpkg --configure -a || true) && " +
                "pkg update -y && " +
                "apt-get install -y -o Dpkg::Options::=\"--force-confdef\" -o Dpkg::Options::=\"--force-confold\" " +
                "git curl jq python nodejs ripgrep zip unzip openssh nano"

        fun buildDpkgQueryCommand(packageNames: List<String>): String =
            "dpkg-query -W -f='\${Package}\\t\${Status}\\n' ${packageNames.joinToString(" ")} 2>/dev/null || true"

        fun buildSinglePackageInstallCommand(pkgName: String): String =
            "export DEBIAN_FRONTEND=noninteractive && " +
                "apt-get install -y -o DPkg::Lock::Timeout=60 " +
                "-o Dpkg::Options::=\"--force-confdef\" -o Dpkg::Options::=\"--force-confold\" $pkgName"

        internal data class ResolvedDevPack(
            val state: PersistedDevPackState,
            val pending: List<String>,
        )

        internal fun isPackageBinaryPresent(binDir: File, pkg: DevPackPackage): Boolean =
            pkg.binaries.any { bin ->
                val f = File(binDir, bin)
                f.exists() && f.canExecute()
            }

        internal fun resolveInitialDevPackState(
            packages: List<DevPackPackage> = AI_DEV_PACK_PACKAGES,
            initialState: PersistedDevPackState,
            binDir: File,
            hasLegacyMarker: Boolean,
            maxFailuresPerPackage: Int = MAX_DEV_PACK_PACKAGE_FAILURES,
        ): ResolvedDevPack {
            val validNames = packages.map { it.pkgName }.toSet()
            val installed = initialState.installed.filterTo(LinkedHashSet()) { it in validNames }
            val failureCounts = initialState.failureCounts
                .filterKeys { it in validNames }
                .toMutableMap()
            val ignored = initialState.ignored.filterTo(LinkedHashSet()) { it in validNames }

            for (pkg in packages) {
                if (isPackageBinaryPresent(binDir, pkg)) {
                    installed += pkg.pkgName
                    failureCounts.remove(pkg.pkgName)
                    ignored -= pkg.pkgName
                } else if ((failureCounts[pkg.pkgName] ?: 0) >= maxFailuresPerPackage && pkg.pkgName !in installed) {
                    ignored += pkg.pkgName
                }
            }

            // Preserve zero-overhead upgrade for users who already completed legacy full setup.
            if (hasLegacyMarker && initialState.updatedAtMs == 0L) {
                val allCoreBinsPresent = OpenmiPaths.REQUIRED_DEV_PACK_BINS.all { bin ->
                    val f = File(binDir, bin)
                    f.exists() && f.canExecute()
                }
                if (allCoreBinsPresent) {
                    packages.forEach { installed += it.pkgName }
                    failureCounts.clear()
                    ignored.clear()
                }
            }

            val pending = packages
                .map { it.pkgName }
                .filter { it !in installed && it !in ignored }

            val normalized = PersistedDevPackState(
                installed = installed,
                failureCounts = failureCounts,
                ignored = ignored,
                updatedAtMs = if (installed != initialState.installed ||
                    failureCounts != initialState.failureCounts ||
                    ignored != initialState.ignored
                ) {
                    System.currentTimeMillis()
                } else {
                    initialState.updatedAtMs
                },
            )
            return ResolvedDevPack(state = normalized, pending = pending)
        }

        fun parseDpkgInstalledPackages(output: String): Set<String> {
            val installed = LinkedHashSet<String>()
            for (rawLine in output.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                val tabIdx = line.indexOf('\t')
                if (tabIdx <= 0) continue
                val pkg = line.substring(0, tabIdx).trim()
                val status = line.substring(tabIdx + 1).trim()
                if (pkg.isNotEmpty() && status.equals("install ok installed", ignoreCase = true)) {
                    installed += pkg
                }
            }
            return installed
        }

        fun isNetworkUnavailableError(output: String): Boolean {
            val lower = output.lowercase()
            return lower.contains("temporary failure resolving") ||
                lower.contains("could not resolve") ||
                lower.contains("network is unreachable") ||
                lower.contains("no address associated with hostname") ||
                lower.contains("failed to fetch") && (
                    lower.contains("could not connect") ||
                        lower.contains("connection timed out") ||
                        lower.contains("network is unreachable") ||
                        lower.contains("temporary failure resolving") ||
                        lower.contains("could not resolve")
                    )
        }

        fun isDpkgLockError(output: String): Boolean {
            val lower = output.lowercase()
            return lower.contains("could not get lock") ||
                lower.contains("unable to acquire the dpkg frontend lock") ||
                lower.contains("is another process using it")
        }

        fun hasAptPackageLists(prefixDir: File): Boolean {
            val listsDir = File(prefixDir, "var/lib/apt/lists")
            val files = listsDir.listFiles() ?: return false
            return files.any { f ->
                f.isFile && f.length() > 0L && (
                    f.name.endsWith("_Packages") ||
                        f.name.endsWith("_Packages.lz4") ||
                        f.name.endsWith("_Packages.gz") ||
                        f.name.endsWith("_InRelease")
                    )
            }
        }

        /**
         * Installs pending AI Dev Pack packages one-by-one in the background:
         * - Skips packages already installed (persisted state, binaries on disk, or `dpkg-query`).
         * - Persists state immediately after each package so early app closes resume cleanly.
         * - Moves a failing package to the back of the queue so healthy packages install first.
         * - Ignores any single package that keeps failing ([maxFailuresPerPackage] attempts)
         *   instead of failing setup or retrying it forever.
         * - Pauses cleanly without burning failure strikes when offline / network is unreachable.
         */
        suspend fun runDevPackQueue(
            packages: List<DevPackPackage> = AI_DEV_PACK_PACKAGES,
            initialState: PersistedDevPackState,
            binDir: File,
            hasLegacyMarker: Boolean = false,
            hasCachedAptLists: () -> Boolean = { true },
            maxFailuresPerPackage: Int = MAX_DEV_PACK_PACKAGE_FAILURES,
            runShell: suspend (command: String, timeoutMs: Long, onOutput: ((String) -> Unit)?) -> ShellCommandResult,
            onStatePersisted: (PersistedDevPackState) -> Unit,
            onProgress: (DevPackState) -> Unit,
            onDelay: suspend (Long) -> Unit = { delay(it) },
        ): DevPackQueueOutcome {
            val initialResolved = resolveInitialDevPackState(
                packages = packages,
                initialState = initialState,
                binDir = binDir,
                hasLegacyMarker = hasLegacyMarker,
                maxFailuresPerPackage = maxFailuresPerPackage,
            )
            val installed = initialResolved.state.installed.toMutableSet()
            val failureCounts = initialResolved.state.failureCounts.toMutableMap()
            val ignored = initialResolved.state.ignored.toMutableSet()
            val totalCount = packages.size

            fun snapshot(): PersistedDevPackState = PersistedDevPackState(
                installed = installed.toSet(),
                failureCounts = failureCounts.toMap(),
                ignored = ignored.toSet(),
                updatedAtMs = System.currentTimeMillis(),
            )

            fun persist(): PersistedDevPackState {
                val snap = snapshot()
                onStatePersisted(snap)
                return snap
            }

            if (initialResolved.pending.isEmpty()) {
                val snap = if (initialResolved.state != initialState) persist() else initialResolved.state
                onProgress(DevPackState.Complete(installed.toSet(), ignored.toSet()))
                return DevPackQueueOutcome(finalState = snap, completed = true)
            }

            currentCoroutineContext().ensureActive()
            onProgress(
                DevPackState.Installing(
                    currentPackage = null,
                    completedCount = installed.size,
                    totalCount = totalCount,
                    installedPackages = installed.toSet(),
                    ignoredPackages = ignored.toSet(),
                    statusMessage = "Preparing package manager…",
                ),
            )
            runShell(TERMUX_DPKG_REPAIR_COMMAND, 180_000L, null)

            currentCoroutineContext().ensureActive()
            val queryRes = runShell(buildDpkgQueryCommand(packages.map { it.pkgName }), 30_000L, null)
            val dpkgInstalled = parseDpkgInstalledPackages(queryRes.output)
            var discoveredAny = false
            for (pkg in packages) {
                if (pkg.pkgName in dpkgInstalled && pkg.pkgName !in installed) {
                    installed += pkg.pkgName
                    failureCounts.remove(pkg.pkgName)
                    ignored -= pkg.pkgName
                    discoveredAny = true
                }
            }
            if (discoveredAny) {
                persist()
            }

            val pendingAfterQuery = packages
                .map { it.pkgName }
                .filter { it !in installed && it !in ignored }
            if (pendingAfterQuery.isEmpty()) {
                val snap = persist()
                onProgress(DevPackState.Complete(installed.toSet(), ignored.toSet()))
                return DevPackQueueOutcome(finalState = snap, completed = true)
            }

            currentCoroutineContext().ensureActive()
            onProgress(
                DevPackState.Installing(
                    currentPackage = null,
                    completedCount = installed.size,
                    totalCount = totalCount,
                    installedPackages = installed.toSet(),
                    ignoredPackages = ignored.toSet(),
                    statusMessage = "Updating Termux package lists…",
                ),
            )
            val updateRes = runShell(TERMUX_APT_UPDATE_COMMAND, 180_000L, null)
            if (updateRes.exitCode != 0 && (isNetworkUnavailableError(updateRes.output) || !hasCachedAptLists())) {
                val reason = "Waiting for internet connection to install AI Dev Pack"
                onProgress(
                    DevPackState.Paused(
                        installedPackages = installed.toSet(),
                        pendingPackages = pendingAfterQuery,
                        ignoredPackages = ignored.toSet(),
                        reason = reason,
                    ),
                )
                return DevPackQueueOutcome(finalState = snapshot(), completed = false, pauseReason = reason)
            }

            val queue = ArrayDeque(pendingAfterQuery)
            var lockRetriesInRun = 0
            while (queue.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val pkgName = queue.removeFirst()
                if (pkgName in installed || pkgName in ignored) continue

                val stepNum = (installed.size + 1).coerceAtMost(totalCount)
                onProgress(
                    DevPackState.Installing(
                        currentPackage = pkgName,
                        completedCount = installed.size,
                        totalCount = totalCount,
                        installedPackages = installed.toSet(),
                        ignoredPackages = ignored.toSet(),
                        statusMessage = "Installing $pkgName ($stepNum/$totalCount)…",
                    ),
                )

                val res = runShell(
                    buildSinglePackageInstallCommand(pkgName),
                    180_000L,
                ) { chunk ->
                    val lastLine = chunk.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                    if (!lastLine.isNullOrBlank()) {
                        onProgress(
                            DevPackState.Installing(
                                currentPackage = pkgName,
                                completedCount = installed.size,
                                totalCount = totalCount,
                                installedPackages = installed.toSet(),
                                ignoredPackages = ignored.toSet(),
                                statusMessage = "$pkgName: ${lastLine.take(72)}",
                            ),
                        )
                    }
                }
                currentCoroutineContext().ensureActive()

                if (res.exitCode == 0) {
                    installed += pkgName
                    failureCounts.remove(pkgName)
                    ignored -= pkgName
                    lockRetriesInRun = 0
                    persist()
                } else if (isNetworkUnavailableError(res.output)) {
                    val remaining = listOf(pkgName) + queue.toList()
                    val reason = "Waiting for internet connection to finish AI Dev Pack"
                    onProgress(
                        DevPackState.Paused(
                            installedPackages = installed.toSet(),
                            pendingPackages = remaining,
                            ignoredPackages = ignored.toSet(),
                            reason = reason,
                        ),
                    )
                    return DevPackQueueOutcome(finalState = snapshot(), completed = false, pauseReason = reason)
                } else if (isDpkgLockError(res.output) && lockRetriesInRun < 3) {
                    lockRetriesInRun++
                    queue.addLast(pkgName)
                    onDelay(3_000L)
                } else {
                    // Repair dpkg/apt after a single package failure so it never blocks subsequent packages.
                    runShell(TERMUX_DPKG_REPAIR_COMMAND, 120_000L, null)
                    val nextFailures = (failureCounts[pkgName] ?: 0) + 1
                    failureCounts[pkgName] = nextFailures
                    if (nextFailures >= maxFailuresPerPackage) {
                        ignored += pkgName
                        persist()
                    } else {
                        persist()
                        queue.addLast(pkgName)
                        if (queue.size == 1) {
                            onDelay(1_500L)
                        }
                    }
                }
            }

            val finalSnap = persist()
            onProgress(DevPackState.Complete(installed.toSet(), ignored.toSet()))
            return DevPackQueueOutcome(finalState = finalSnap, completed = true)
        }

        fun isElfHeader(header: ByteArray, length: Int = header.size): Boolean =
            length >= 4 &&
                header[0] == 0x7F.toByte() &&
                header[1] == 'E'.code.toByte() &&
                header[2] == 'L'.code.toByte() &&
                header[3] == 'F'.code.toByte()

        fun isShebangHeader(header: ByteArray, length: Int = header.size): Boolean =
            length >= 2 &&
                header[0] == '#'.code.toByte() &&
                header[1] == '!'.code.toByte()

        /**
         * Determines whether a file extracted from a Termux bootstrap zip should receive
         * `0755` execute permissions. Covers both path-based executables (`bin/`, `libexec/`,
         * `lib/apt/methods/`, `lib/apt/apt-helper`, `lib/bash/`, `etc/termux/bootstrap/`, `.so`)
         * AND any ELF binary (`\x7FELF`) or `#!` script anywhere in the prefix.
         */
        fun shouldBeExecutable(
            relativePath: String,
            header: ByteArray = ByteArray(0),
            headerLen: Int = header.size,
        ): Boolean {
            val clean = relativePath.trimStart('/').removePrefix("./")
            if (clean.startsWith("bin/") ||
                clean.startsWith("libexec/") ||
                clean.startsWith("lib/apt/methods/") ||
                clean == "lib/apt/apt-helper" ||
                clean.startsWith("lib/bash/") ||
                clean.startsWith("etc/termux/bootstrap/") ||
                clean.endsWith(".so") ||
                clean.contains(".so.")
            ) {
                return true
            }
            return isElfHeader(header, headerLen) || isShebangHeader(header, headerLen)
        }

        fun buildTermuxExecProfileScript(runtimePrefixPath: String): String = buildString {
            appendLine("# Export libtermux-exec preload for login shells (bash -lc / login)")
            appendLine("if [ -z \"\${LD_PRELOAD:-}\" ]; then")
            appendLine("  if [ -e \"$runtimePrefixPath/lib/libtermux-exec-ld-preload.so\" ]; then")
            appendLine("    export LD_PRELOAD=\"$runtimePrefixPath/lib/libtermux-exec-ld-preload.so\"")
            appendLine("  elif [ -e \"$runtimePrefixPath/lib/libtermux-exec.so\" ]; then")
            appendLine("    export LD_PRELOAD=\"$runtimePrefixPath/lib/libtermux-exec.so\"")
            appendLine("  fi")
            appendLine("fi")
        }

        fun buildDpkgWrapperScript(
            runtimePrefixPath: String,
            targetAppId: String,
        ): String {
            val oldPrefix = TermuxPathPatcher.TERMUX_DATA_PREFIX
            val newPrefix = "/data/data/$targetAppId"
            return """
                |#!$runtimePrefixPath/bin/bash
                |set -u
                |umask 0022
                |
                |PREFIX="$runtimePrefixPath"
                |export PATH="${'$'}PREFIX/bin:${'$'}{PATH:-}"
                |OLD_PREFIX="$oldPrefix"
                |NEW_PREFIX="$newPrefix"
                |REAL_DPKG="${'$'}PREFIX/bin/dpkg.real"
                |WRAPPER_SRC="${'$'}PREFIX/libexec/openmi-dpkg-wrapper.sh"
                |
                |ensure_wrapper() {
                |    if [ -f "${'$'}PREFIX/bin/dpkg" ] && LC_ALL=C head -c 4 "${'$'}PREFIX/bin/dpkg" 2>/dev/null | LC_ALL=C grep -q ${'$'}'\x7fELF'; then
                |        mv -f "${'$'}PREFIX/bin/dpkg" "${'$'}REAL_DPKG"
                |        cp -f "${'$'}WRAPPER_SRC" "${'$'}PREFIX/bin/dpkg"
                |        chmod 0755 "${'$'}PREFIX/bin/dpkg" "${'$'}REAL_DPKG"
                |    fi
                |}
                |
                |if [ "${'$'}{1:-}" = "--openmi-ensure-wrapper" ]; then
                |    ensure_wrapper
                |    exit 0
                |fi
                |
                |if [ "${'$'}OLD_PREFIX" = "${'$'}NEW_PREFIX" ] || [ ! -x "${'$'}REAL_DPKG" ]; then
                |    exec "${'$'}REAL_DPKG" "${'$'}@"
                |fi
                |
                |dir_has_debs() {
                |    local d="${'$'}1"
                |    [ -d "${'$'}d" ] || return 1
                |    local hit
                |    hit="${'$'}(find "${'$'}d" -maxdepth 1 \( -type f -o -type l \) -name '*.deb' -print -quit 2>/dev/null || true)"
                |    [ -n "${'$'}hit" ]
                |}
                |
                |needs_repack=0
                |for arg in "${'$'}@"; do
                |    case "${'$'}arg" in
                |        *.deb)
                |            if [ -f "${'$'}arg" ]; then
                |                needs_repack=1
                |                break
                |            fi
                |            ;;
                |        --recursive=*)
                |            if dir_has_debs "${'$'}{arg#--recursive=}"; then
                |                needs_repack=1
                |                break
                |            fi
                |            ;;
                |        *)
                |            if [ -d "${'$'}arg" ] && dir_has_debs "${'$'}arg"; then
                |                needs_repack=1
                |                break
                |            fi
                |            ;;
                |    esac
                |done
                |
                |if [ "${'$'}needs_repack" -eq 0 ]; then
                |    exec "${'$'}REAL_DPKG" "${'$'}@"
                |fi
                |
                |WORK_DIR="${'$'}(mktemp -d "${'$'}{TMPDIR:-${'$'}PREFIX/tmp}/openmi-deb.XXXXXX")" || exit 1
                |trap 'rm -rf "${'$'}WORK_DIR"' EXIT
                |
                |patch_file() {
                |    local f="${'$'}1"
                |    [ -f "${'$'}f" ] && [ ! -L "${'$'}f" ] || return 0
                |    local orig_mode=""
                |    if [ ! -w "${'$'}f" ]; then
                |        orig_mode="${'$'}(stat -c '%a' "${'$'}f" 2>/dev/null || true)"
                |        chmod u+w "${'$'}f" 2>/dev/null || true
                |    fi
                |    local off
                |    while IFS=: read -r off _; do
                |        [ -n "${'$'}off" ] || continue
                |        printf '%s' "${'$'}NEW_PREFIX" | dd of="${'$'}f" bs=1 seek="${'$'}off" conv=notrunc 2>/dev/null
                |    done < <(LC_ALL=C grep -aobF "${'$'}OLD_PREFIX" "${'$'}f" 2>/dev/null)
                |    if [ -n "${'$'}orig_mode" ]; then
                |        chmod "${'$'}orig_mode" "${'$'}f" 2>/dev/null || true
                |    fi
                |}
                |
                |repack_deb() {
                |    local src="${'$'}1"
                |    local out_deb="${'$'}2"
                |    local pkgdir="${'$'}(mktemp -d "${'$'}WORK_DIR/pkg.XXXXXX")" || return 1
                |    "${'$'}PREFIX/bin/dpkg-deb" -R "${'$'}src" "${'$'}pkgdir" >&2 || return 1
                |
                |    if [ -d "${'$'}pkgdir${'$'}OLD_PREFIX" ]; then
                |        mkdir -p "${'$'}(dirname "${'$'}pkgdir${'$'}NEW_PREFIX")"
                |        if [ -d "${'$'}pkgdir${'$'}NEW_PREFIX" ]; then
                |            cp -a "${'$'}pkgdir${'$'}OLD_PREFIX/." "${'$'}pkgdir${'$'}NEW_PREFIX/"
                |            rm -rf "${'$'}pkgdir${'$'}OLD_PREFIX"
                |        else
                |            mv "${'$'}pkgdir${'$'}OLD_PREFIX" "${'$'}pkgdir${'$'}NEW_PREFIX"
                |        fi
                |    fi
                |
                |    local link target new_target
                |    while IFS= read -r -d '' link; do
                |        target="${'$'}(readlink "${'$'}link" 2>/dev/null || true)"
                |        case "${'$'}target" in
                |            *"${'$'}OLD_PREFIX"*)
                |                new_target="${'$'}{target//"${'$'}OLD_PREFIX"/"${'$'}NEW_PREFIX"}"
                |                ln -sfn "${'$'}new_target" "${'$'}link"
                |                ;;
                |        esac
                |    done < <(find "${'$'}pkgdir" -type l -print0 2>/dev/null)
                |
                |    local f
                |    while IFS= read -r -d '' f; do
                |        patch_file "${'$'}f"
                |    done < <(LC_ALL=C grep -arlZF "${'$'}OLD_PREFIX" "${'$'}pkgdir" 2>/dev/null)
                |
                |    rm -f "${'$'}pkgdir/DEBIAN/md5sums"
                |    if [ -d "${'$'}pkgdir/DEBIAN" ]; then
                |        chmod 0755 "${'$'}pkgdir/DEBIAN" 2>/dev/null || true
                |        local mf
                |        for mf in "${'$'}pkgdir/DEBIAN"/*; do
                |            [ -f "${'$'}mf" ] || continue
                |            case "${'$'}(basename "${'$'}mf")" in
                |                preinst|postinst|prerm|postrm|config)
                |                    chmod 0755 "${'$'}mf" 2>/dev/null || true
                |                    ;;
                |                *)
                |                    chmod 0644 "${'$'}mf" 2>/dev/null || true
                |                    ;;
                |            esac
                |        done
                |    fi
                |    "${'$'}PREFIX/bin/dpkg-deb" --nocheck -Znone -b "${'$'}pkgdir" "${'$'}out_deb" >/dev/null || return 1
                |    rm -rf "${'$'}pkgdir"
                |}
                |
                |repack_dir() {
                |    local src_dir="${'$'}1"
                |    local out_dir="${'$'}2"
                |    mkdir -p "${'$'}out_dir"
                |    local entry base
                |    while IFS= read -r -d '' entry; do
                |        [ -f "${'$'}entry" ] || continue
                |        base="${'$'}(basename "${'$'}entry")"
                |        repack_deb "${'$'}entry" "${'$'}out_dir/${'$'}base" || return 1
                |    done < <(find "${'$'}src_dir" -maxdepth 1 \( -type f -o -type l \) -name '*.deb' -print0 2>/dev/null)
                |}
                |
                |NEW_ARGS=()
                |idx=0
                |for arg in "${'$'}@"; do
                |    case "${'$'}arg" in
                |        *.deb)
                |            if [ -f "${'$'}arg" ]; then
                |                idx=${'$'}((idx + 1))
                |                out_deb="${'$'}WORK_DIR/out_${'$'}idx.deb"
                |                repack_deb "${'$'}arg" "${'$'}out_deb" || exit 1
                |                NEW_ARGS+=("${'$'}out_deb")
                |            else
                |                NEW_ARGS+=("${'$'}arg")
                |            fi
                |            ;;
                |        --recursive=*)
                |            dir_arg="${'$'}{arg#--recursive=}"
                |            if dir_has_debs "${'$'}dir_arg"; then
                |                idx=${'$'}((idx + 1))
                |                out_dir="${'$'}WORK_DIR/dir_${'$'}idx"
                |                repack_dir "${'$'}dir_arg" "${'$'}out_dir" || exit 1
                |                NEW_ARGS+=("--recursive=${'$'}out_dir")
                |            else
                |                NEW_ARGS+=("${'$'}arg")
                |            fi
                |            ;;
                |        *)
                |            if [ -d "${'$'}arg" ] && dir_has_debs "${'$'}arg"; then
                |                idx=${'$'}((idx + 1))
                |                out_dir="${'$'}WORK_DIR/dir_${'$'}idx"
                |                repack_dir "${'$'}arg" "${'$'}out_dir" || exit 1
                |                NEW_ARGS+=("${'$'}out_dir")
                |            else
                |                NEW_ARGS+=("${'$'}arg")
                |            fi
                |            ;;
                |    esac
                |done
                |
                |"${'$'}REAL_DPKG" "${'$'}{NEW_ARGS[@]}"
                |rc=${'$'}?
                |ensure_wrapper
                |exit "${'$'}rc"
                |
            """.trimMargin()
        }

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
