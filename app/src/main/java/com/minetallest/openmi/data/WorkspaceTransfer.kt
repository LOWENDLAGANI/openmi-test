package com.minetallest.openmi.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.system.Os
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Native Android Storage Access Framework (SAF) & FileProvider utilities
 * for importing files, sharing workspace files, and backing up / restoring workspaces as ZIPs.
 */
object WorkspaceTransfer {

    const val MAX_EXPORT_FILE_BYTES: Long = 64L * 1024L * 1024L
    const val MAX_RESTORE_ENTRIES: Int = 20_000
    const val MAX_RESTORE_TOTAL_BYTES: Long = 512L * 1024L * 1024L
    const val MAX_RESTORE_ENTRY_BYTES: Long = 200L * 1024L * 1024L
    private const val MAX_RESTORE_COMPRESSION_RATIO: Long = 100L
    private const val RATIO_CHECK_MIN_UNCOMPRESSED_BYTES: Long = 10L * 1024L * 1024L

    internal fun isSymlink(file: File): Boolean {
        val osResult = runCatching {
            val st = Os.lstat(file.absolutePath)
            if (st != null) (st.st_mode and 0xF000) == 0xA000 else null
        }.getOrNull()
        if (osResult != null) return osResult
        if (Build.VERSION.SDK_INT == 0 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
        }
        return false
    }

    suspend fun importUrisIntoDir(
        context: Context,
        uris: List<Uri>,
        targetDir: File,
    ): List<File> = withContext(Dispatchers.IO) {
        targetDir.mkdirs()
        val imported = mutableListOf<File>()
        for (uri in uris) {
            runCatching {
                val rawName = queryDisplayName(context, uri)
                    ?: "imported_${System.currentTimeMillis()}"
                val safeName = rawName.replace(Regex("[/\\\\:*?\"<>|]"), "_")
                val dest = uniqueFile(targetDir, safeName)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                }
                if (dest.exists()) imported += dest
            }
        }
        imported
    }

    suspend fun exportDirToZip(
        context: Context,
        sourceDir: File,
        destUri: Uri,
    ): Int = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(destUri)?.use { rawOut ->
            exportDirToZipStream(sourceDir, rawOut)
        } ?: 0
    }

    internal fun exportDirToZipStream(
        sourceDir: File,
        rawOut: OutputStream,
    ): Int {
        var count = 0
        val canonicalBase = sourceDir.canonicalFile
        val basePath = canonicalBase.toPath()
        val canonicalBasePrefix = canonicalBase.path.trimEnd(File.separatorChar) + File.separatorChar
        ZipOutputStream(BufferedOutputStream(rawOut)).use { zos ->
            sourceDir.walkTopDown()
                .onEnter { dir ->
                    if (dir == sourceDir) return@onEnter true
                    if (isSymlink(dir)) return@onEnter false
                    if (dir.name == ".git" || dir.name == "node_modules" || dir.name == "build") return@onEnter false
                    val canonicalDir = runCatching { dir.canonicalFile.path }.getOrNull() ?: return@onEnter false
                    canonicalDir.startsWith(canonicalBasePrefix)
                }
                .filter { file -> !isSymlink(file) && file.isFile && file.length() <= MAX_EXPORT_FILE_BYTES }
                .forEach { file ->
                    val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return@forEach
                    if (!canonicalFile.path.startsWith(canonicalBasePrefix)) return@forEach
                    val rel = runCatching { basePath.relativize(canonicalFile.toPath()).toString() }
                        .getOrNull() ?: return@forEach
                    if (rel.startsWith(".git/") || rel.contains("/node_modules/") || rel.startsWith("node_modules/")) {
                        return@forEach
                    }
                    zos.putNextEntry(ZipEntry(rel.replace('\\', '/')))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                    count++
                }
        }
        return count
    }

    suspend fun restoreZipIntoDir(
        context: Context,
        zipUri: Uri,
        targetDir: File,
    ): Int = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(zipUri)?.use { rawIn ->
            restoreZipStreamIntoDir(rawIn, targetDir)
        } ?: 0
    }

    internal fun restoreZipStreamIntoDir(
        rawIn: InputStream,
        targetDir: File,
        maxEntries: Int = MAX_RESTORE_ENTRIES,
        maxTotalBytes: Long = MAX_RESTORE_TOTAL_BYTES,
        maxEntryBytes: Long = MAX_RESTORE_ENTRY_BYTES,
    ): Int {
        targetDir.mkdirs()
        val canonicalTarget = targetDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        var entryCount = 0
        var fileCount = 0
        var totalBytes = 0L
        val buffer = ByteArray(8192)
        ZipInputStream(BufferedInputStream(rawIn)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > maxEntries) {
                    throw IllegalArgumentException("ZIP archive exceeds maximum entry limit ($maxEntries).")
                }
                val rawName = entry.name
                if (rawName.isBlank() || rawName.contains('\u0000')) {
                    zis.closeEntry()
                    continue
                }
                val outFile = File(targetDir, rawName)
                val canonicalOut = outFile.canonicalPath
                // Zip-slip guard
                if (!canonicalOut.startsWith(canonicalTarget)) {
                    zis.closeEntry()
                    continue
                }
                if (entry.size > maxEntryBytes) {
                    throw IllegalArgumentException(
                        "ZIP entry '$rawName' exceeds maximum single-file size (${maxEntryBytes / (1024 * 1024)} MB).",
                    )
                }
                if (entry.size > 0L && totalBytes + entry.size > maxTotalBytes) {
                    throw IllegalArgumentException(
                        "ZIP archive exceeds maximum uncompressed size (${maxTotalBytes / (1024 * 1024)} MB).",
                    )
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    var entryBytes = 0L
                    var failed = false
                    try {
                        outFile.outputStream().use { out ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                entryBytes += read
                                totalBytes += read
                                if (entryBytes > maxEntryBytes) {
                                    throw IllegalArgumentException(
                                        "ZIP entry '$rawName' exceeds maximum single-file size (${maxEntryBytes / (1024 * 1024)} MB).",
                                    )
                                }
                                if (totalBytes > maxTotalBytes) {
                                    throw IllegalArgumentException(
                                        "ZIP archive exceeds maximum uncompressed size (${maxTotalBytes / (1024 * 1024)} MB).",
                                    )
                                }
                                if (entry.compressedSize > 0L &&
                                    entryBytes > RATIO_CHECK_MIN_UNCOMPRESSED_BYTES &&
                                    entryBytes / entry.compressedSize > MAX_RESTORE_COMPRESSION_RATIO
                                ) {
                                    throw IllegalArgumentException(
                                        "ZIP entry '$rawName' exceeds safe compression ratio.",
                                    )
                                }
                                out.write(buffer, 0, read)
                            }
                        }
                    } catch (t: Throwable) {
                        failed = true
                        throw t
                    } finally {
                        if (failed) runCatching { outFile.delete() }
                    }
                    fileCount++
                }
                zis.closeEntry()
            }
        }
        return fileCount
    }

    fun buildShareFileIntent(context: Context, file: File): Intent {
        val shareableFile = ensureShareableFile(context, file)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            shareableFile,
        )
        val ext = file.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val share = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(share, "Share ${file.name}")
    }

    internal fun isUnderConfiguredFileProviderRoot(context: Context, file: File): Boolean {
        val canon = runCatching { file.canonicalFile }.getOrElse { file.absoluteFile }
        val configuredRoots = listOf(
            File(context.cacheDir, "updates"),
            File(context.cacheDir, "exports"),
            File(context.cacheDir, "camera"),
            File(context.filesDir, "home"),
        )
        return configuredRoots.any { root ->
            val rootCanon = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
            canon.path == rootCanon || canon.path.startsWith("$rootCanon${File.separator}")
        }
    }

    private fun ensureShareableFile(context: Context, file: File): File {
        if (isUnderConfiguredFileProviderRoot(context, file)) return file
        val shareDir = File(context.cacheDir, "exports/shared").apply { mkdirs() }
        // Keep the share staging cache small by clearing previous staged files
        shareDir.listFiles()?.forEach { runCatching { it.delete() } }
        val safeName = file.name
            .replace('/', '_')
            .replace('\\', '_')
            .replace("\u0000", "")
            .takeIf { it.isNotBlank() && it != "." && it != ".." }
            ?: "shared_file"
        val dest = uniqueFile(shareDir, safeName)
        file.copyTo(dest, overwrite = true)
        return dest
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun uniqueFile(dir: File, name: String): File {
        val candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val next = File(dir, "${base}_$i$ext")
            if (!next.exists()) return next
            i++
        }
    }
}
