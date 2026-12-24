package com.minetallest.openmi.update

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.minetallest.openmi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
data class GitHubReleaseAsset(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = 0L,
    val digest: String? = null,
)

@Serializable
data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String = "",
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    val assets: List<GitHubReleaseAsset> = emptyList(),
)

data class AppReleaseInfo(
    val versionTag: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val apkName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val sha256: String?,
    val publishedAt: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val checkedVersion: String) : UpdateState
    data class Available(val release: AppReleaseInfo) : UpdateState
    data class Downloading(
        val release: AppReleaseInfo,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : UpdateState
    data class ReadyToInstall(val release: AppReleaseInfo, val apkFile: File) : UpdateState
    data class Error(val message: String) : UpdateState
}

/**
 * In-app GitHub Releases auto-updater for Openmi Android.
 * Supports automatic startup check, background Wi-Fi download, SHA-256 verification,
 * and native Android PackageInstaller handoff via FileProvider.
 */
class OpenmiUpdater(private val context: Context) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    val hasActionableUpdate: Boolean
        get() = _state.value is UpdateState.Available ||
            _state.value is UpdateState.ReadyToInstall ||
            _state.value is UpdateState.Downloading

    private val updatesDir: File
        get() = File(context.cacheDir, "updates").apply { mkdirs() }

    suspend fun checkForUpdates(
        autoDownloadOnWifi: Boolean = false,
        silent: Boolean = false,
    ): AppReleaseInfo? = withContext(Dispatchers.IO) {
        val currentState = _state.value
        if (currentState is UpdateState.Downloading) return@withContext currentState.release
        if (!silent) _state.value = UpdateState.Checking

        runCatching {
            val url = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Openmi-Android/${BuildConfig.VERSION_NAME}")
                .build()

            val dto = http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("GitHub API ${resp.code}")
                }
                val body = resp.body.string()
                json.decodeFromString(GitHubReleaseDto.serializer(), body)
            }

            if (dto.draft || dto.tagName.isBlank()) {
                if (!silent) _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME)
                return@runCatching null
            }

            if (!isNewerVersion(dto.tagName, BuildConfig.VERSION_NAME)) {
                if (!silent) _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME)
                return@runCatching null
            }

            val asset = pickReleaseApk(dto.assets)
                ?: throw IllegalStateException("Release ${dto.tagName} has no APK asset")

            if (!asset.browserDownloadUrl.startsWith("https://", ignoreCase = true)) {
                throw IllegalStateException("Refusing non-HTTPS APK download URL")
            }

            val expectedSha = resolveExpectedSha256(asset, dto)
                ?: throw IllegalStateException("Release ${dto.tagName} is missing a SHA-256 digest; refusing unverified update")

            val info = AppReleaseInfo(
                versionTag = dto.tagName,
                title = dto.name.ifBlank { "Openmi ${dto.tagName}" },
                notes = dto.body.trim(),
                htmlUrl = dto.htmlUrl.ifBlank { "https://github.com/${BuildConfig.GITHUB_REPO}/releases/tag/${dto.tagName}" },
                apkName = asset.name,
                apkUrl = asset.browserDownloadUrl,
                apkSizeBytes = asset.size,
                sha256 = expectedSha,
                publishedAt = dto.publishedAt,
            )

            // If already downloaded & verified on disk, jump straight to ReadyToInstall
            val cachedApk = apkFileFor(info)
            if (cachedApk.exists() && cachedApk.length() > 100_000L && verifySha256(cachedApk, info.sha256)) {
                _state.value = UpdateState.ReadyToInstall(info, cachedApk)
                return@runCatching info
            }

            _state.value = UpdateState.Available(info)
            if (autoDownloadOnWifi && isOnUnmeteredWifi()) {
                downloadRelease(info)
            }
            info
        }.getOrElse { err ->
            if (!silent) {
                _state.value = UpdateState.Error(err.message ?: "Update check failed")
            }
            null
        }
    }

    suspend fun downloadRelease(release: AppReleaseInfo): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (!release.apkUrl.startsWith("https://", ignoreCase = true)) {
                throw IllegalStateException("Refusing non-HTTPS APK download URL")
            }
            val expectedSha = normalizeSha256Hex(release.sha256)
                ?: throw IllegalStateException("Release ${release.versionTag} is missing a SHA-256 digest; refusing unverified update")

            val target = apkFileFor(release)
            if (target.exists() && target.length() > 100_000L && verifySha256(target, expectedSha)) {
                _state.value = UpdateState.ReadyToInstall(release, target)
                return@runCatching target
            }

            // Clean older cached APKs to save storage
            updatesDir.listFiles()?.forEach { f ->
                if (f.name != target.name) runCatching { f.delete() }
            }

            val tmp = File(updatesDir, "${target.name}.part")
            _state.value = UpdateState.Downloading(release, 0f, 0L, release.apkSizeBytes)

            val req = Request.Builder()
                .url(release.apkUrl)
                .header("User-Agent", "Openmi-Android/${BuildConfig.VERSION_NAME}")
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Download failed (HTTP ${resp.code})")
                }
                val body = resp.body
                val total = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                var downloaded = 0L
                var lastEmit = 0L

                body.byteStream().use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L || (total > 0 && downloaded >= total)) {
                                lastEmit = now
                                val prog = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                _state.value = UpdateState.Downloading(release, prog, downloaded, total)
                            }
                        }
                    }
                }
            }

            if (!verifySha256(tmp, expectedSha)) {
                tmp.delete()
                throw IllegalStateException("Downloaded APK failed SHA-256 integrity check")
            }

            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }

            _state.value = UpdateState.ReadyToInstall(release, target)
            target
        }.onFailure { err ->
            _state.value = UpdateState.Error(err.message ?: "APK download failed")
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildUnknownSourcesSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildInstallIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun apkFileFor(release: AppReleaseInfo): File {
        val safeTag = release.versionTag.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(updatesDir, "openmi-$safeTag.apk")
    }

    private fun isOnUnmeteredWifi(): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(false)
    }

    private fun resolveExpectedSha256(asset: GitHubReleaseAsset, release: GitHubReleaseDto): String? {
        // 1. Native GitHub Releases API digest field (`sha256:<64-hex>`)
        normalizeSha256Hex(asset.digest)?.let { return it }

        // 2. Companion checksum asset (e.g., `app-release.apk.sha256` or `SHA256SUMS`)
        val shaAsset = release.assets.firstOrNull { candidate ->
            val n = candidate.name.lowercase()
            candidate.browserDownloadUrl.startsWith("https://", ignoreCase = true) &&
                (n == "${asset.name.lowercase()}.sha256" || n.endsWith(".sha256") || n == "sha256sums" || n == "sha256sums.txt")
        }
        if (shaAsset != null) {
            val fetched = runCatching {
                val req = Request.Builder()
                    .url(shaAsset.browserDownloadUrl)
                    .header("User-Agent", "Openmi-Android/${BuildConfig.VERSION_NAME}")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) null else resp.body.string()
                }
            }.getOrNull()
            extractSha256FromText(fetched, asset.name)?.let { return it }
        }

        // 3. Explicit `sha256:<64-hex>` digest published in the release body
        return extractSha256FromReleaseBody(release.body)
    }

    private fun verifySha256(file: File, expectedHex: String?): Boolean {
        val normalized = normalizeSha256Hex(expectedHex) ?: return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(normalized, ignoreCase = true)
    }

    companion object {
        private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val BODY_SHA256_REGEX = Regex("sha256:([0-9a-fA-F]{64})", RegexOption.IGNORE_CASE)
        private val SUMFILE_LINE_REGEX = Regex("^([0-9a-fA-F]{64})(?:\\s+\\*?(.+))?$")

        internal fun normalizeSha256Hex(raw: String?): String? {
            val clean = raw?.trim()?.removePrefix("sha256:")?.removePrefix("SHA256:")?.trim() ?: return null
            return clean.lowercase().takeIf { SHA256_HEX_REGEX.matches(it) }
        }

        internal fun extractSha256FromReleaseBody(body: String?): String? {
            if (body.isNullOrBlank()) return null
            val match = BODY_SHA256_REGEX.find(body) ?: return null
            return normalizeSha256Hex(match.groupValues[1])
        }

        internal fun extractSha256FromText(text: String?, apkName: String): String? {
            if (text.isNullOrBlank()) return null
            var fallback: String? = null
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val m = SUMFILE_LINE_REGEX.matchEntire(line) ?: continue
                val hex = m.groupValues[1].lowercase()
                val fileRef = m.groupValues[2].trim().substringAfterLast('/')
                if (fileRef.equals(apkName, ignoreCase = true)) return hex
                if (fallback == null) fallback = hex
            }
            return fallback
        }

        /** Compares semantic versions like "v1.2.0" vs "1.1.0". Returns true if remote > current. */
        fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
            val r = parseSemver(remoteTag)
            val c = parseSemver(currentVersion)
            for (i in 0 until maxOf(r.size, c.size)) {
                val rv = r.getOrElse(i) { 0 }
                val cv = c.getOrElse(i) { 0 }
                if (rv != cv) return rv > cv
            }
            return false
        }

        private fun parseSemver(raw: String): List<Int> {
            return raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore('-')
                .substringBefore('+')
                .split('.')
                .mapNotNull { it.toIntOrNull() }
        }

        fun pickReleaseApk(assets: List<GitHubReleaseAsset>): GitHubReleaseAsset? {
            val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank() }
            if (apks.isEmpty()) return null
            return apks.firstOrNull { it.name.equals("app-release.apk", ignoreCase = true) }
                ?: apks.firstOrNull { !it.name.contains("debug", ignoreCase = true) }
                ?: apks.first()
        }
    }
}
