package com.minetallest.openmi.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.max

/**
 * Prepares, persists, and encodes chat image & file attachments so they stay lightweight
 * in conversation history while streaming OpenAI-compatible multimodal payloads to `/functions/v1/chat`.
 */
object ChatAttachmentStore {
    const val MAX_ATTACHMENTS_PER_MESSAGE = 6
    const val MAX_IMAGE_DIMENSION_PX = 1600
    const val MAX_IMAGE_BYTES = 1_500_000 // ~2.0 MB base64, safely under free-tier 2.8M char cap
    const val MAX_FILE_BYTES = 5L * 1024L * 1024L // 5 MB
    const val MAX_INLINE_TEXT_CHARS = 48_000

    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif",
    )

    private val TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "json", "jsonl", "yaml", "yml", "toml", "ini", "cfg", "conf", "env",
        "xml", "html", "htm", "css", "scss", "less", "svg", "csv", "tsv", "log", "sql", "graphql",
        "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "mjs", "cjs", "rs", "go", "c", "h",
        "cpp", "cc", "hpp", "cs", "rb", "php", "swift", "dart", "sh", "bash", "zsh", "fish",
        "ps1", "bat", "gradle", "properties", "dockerfile", "makefile", "gitignore", "editorconfig",
    )

    fun attachmentsDir(context: Context): File =
        File(context.filesDir, "chat_attachments").apply { mkdirs() }

    fun cameraCaptureDir(context: Context): File =
        File(context.cacheDir, "camera").apply { mkdirs() }

    fun createCameraCaptureFile(context: Context): File =
        File(cameraCaptureDir(context), "photo_${System.currentTimeMillis()}.jpg")

    fun isImageMimeOrName(mimeType: String?, displayName: String? = null): Boolean {
        val normMime = mimeType?.trim()?.lowercase().orEmpty()
        if (normMime.startsWith("image/")) return true
        val ext = displayName?.substringAfterLast('.', "")?.trim()?.lowercase().orEmpty()
        return ext.isNotEmpty() && ext in IMAGE_EXTENSIONS
    }

    suspend fun prepareFromUri(
        context: Context,
        uri: Uri,
        forceImage: Boolean = false,
    ): Result<ChatAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val (rawName, declaredSize) = queryDisplayNameAndSize(context, uri)
            val displayName = sanitizeFileName(rawName.ifBlank { if (forceImage) "photo.jpg" else "attachment" })
            val mime = (context.contentResolver.getType(uri) ?: inferMimeType(displayName)).lowercase()
            val isImage = forceImage || isImageMimeOrName(mime, displayName)

            if (isImage) {
                prepareImageFromUri(context, uri, displayName)
            } else {
                if (declaredSize > MAX_FILE_BYTES) {
                    error("$displayName exceeds the ${formatFileSize(MAX_FILE_BYTES)} limit.")
                }
                val bytes = readBytesWithLimit(context, uri, MAX_FILE_BYTES)
                    ?: error("Could not read $displayName")
                saveFileAttachment(context, displayName, mime, bytes)
            }
        }
    }

    suspend fun prepareFromCameraFile(
        context: Context,
        captureFile: File,
    ): Result<ChatAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            if (!captureFile.exists() || captureFile.length() <= 0L) {
                error("Captured photo is empty.")
            }
            val displayName = captureFile.name.ifBlank { "camera_photo.jpg" }
            val attachment = prepareImageFromFile(context, captureFile, displayName)
            runCatching { captureFile.delete() }
            attachment
        }
    }

    private fun prepareImageFromUri(
        context: Context,
        uri: Uri,
        displayName: String,
    ): ChatAttachment {
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                decodeWithImageDecoder(source)
            }.getOrNull()
        } else {
            null
        } ?: decodeBitmapFromStream { context.contentResolver.openInputStream(uri) }

        return saveBitmapAttachment(context, displayName, decoded)
    }

    private fun prepareImageFromFile(
        context: Context,
        file: File,
        displayName: String,
    ): ChatAttachment {
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                val source = ImageDecoder.createSource(file)
                decodeWithImageDecoder(source)
            }.getOrNull()
        } else {
            null
        } ?: decodeBitmapFromStream { file.inputStream() }

        return saveBitmapAttachment(context, displayName, decoded)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(source: ImageDecoder.Source): Bitmap {
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val srcW = info.size.width
            val srcH = info.size.height
            val curMax = max(srcW, srcH)
            if (curMax > MAX_IMAGE_DIMENSION_PX) {
                val ratio = MAX_IMAGE_DIMENSION_PX.toFloat() / curMax.toFloat()
                val targetW = (srcW * ratio).toInt().coerceAtLeast(1)
                val targetH = (srcH * ratio).toInt().coerceAtLeast(1)
                decoder.setTargetSize(targetW, targetH)
            }
        }
    }

    private fun decodeBitmapFromStream(
        openStream: () -> java.io.InputStream?,
    ): Bitmap {
        // 1. Decode bounds only to compute safe subsampling.
        // Note: BitmapFactory.decodeStream always returns null when inJustDecodeBounds = true,
        // so check that openStream() itself succeeded rather than checking the decodeStream result.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = openStream() ?: error("Could not open image.")
        boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            error("Selected file is not a valid image.")
        }

        val maxDim = max(bounds.outWidth, bounds.outHeight)
        val sampleSize = computeSampleSize(maxDim, MAX_IMAGE_DIMENSION_PX)

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decodeStream = openStream() ?: error("Could not open image.")
        return decodeStream.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
            ?: error("Could not decode image.")
    }

    internal fun computeSampleSize(maxDim: Int, targetMaxDim: Int): Int {
        var sampleSize = 1
        while (maxDim / sampleSize > targetMaxDim * 2) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun saveBitmapAttachment(
        context: Context,
        displayName: String,
        decoded: Bitmap,
    ): ChatAttachment {
        val scaled = try {
            val curMax = max(decoded.width, decoded.height)
            if (curMax > MAX_IMAGE_DIMENSION_PX) {
                val ratio = MAX_IMAGE_DIMENSION_PX.toFloat() / curMax.toFloat()
                val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
        } catch (t: Throwable) {
            decoded.recycle()
            throw t
        }

        val jpegBytes = try {
            compressBitmapToJpeg(scaled, MAX_IMAGE_BYTES)
        } finally {
            scaled.recycle()
        }

        val id = UUID.randomUUID().toString()
        val destFile = File(attachmentsDir(context), "$id.jpg")
        destFile.writeBytes(jpegBytes)

        val cleanName = if (displayName.contains('.')) {
            displayName.substringBeforeLast('.') + ".jpg"
        } else {
            "$displayName.jpg"
        }
        return ChatAttachment(
            id = id,
            kind = "image",
            displayName = cleanName,
            mimeType = "image/jpeg",
            sizeBytes = jpegBytes.size.toLong(),
            localPath = destFile.absolutePath,
        )
    }

    private fun compressBitmapToJpeg(bitmap: Bitmap, maxBytes: Int): ByteArray {
        val qualities = intArrayOf(86, 76, 65, 52, 40)
        var last = ByteArray(0)
        for (q in qualities) {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, q, out)
            last = out.toByteArray()
            if (last.size <= maxBytes) return last
        }
        return last
    }

    private fun saveFileAttachment(
        context: Context,
        displayName: String,
        mimeType: String,
        bytes: ByteArray,
    ): ChatAttachment {
        val id = UUID.randomUUID().toString()
        val ext = displayName.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(12)
        val storedName = if (ext.isNotBlank()) "$id.$ext" else id
        val destFile = File(attachmentsDir(context), storedName)
        destFile.writeBytes(bytes)

        val isText = isLikelyTextFile(displayName, mimeType, bytes)
        val fullText = if (isText) bytes.toString(Charsets.UTF_8) else ""
        val truncated = fullText.length > MAX_INLINE_TEXT_CHARS
        val preview = if (truncated) fullText.take(MAX_INLINE_TEXT_CHARS) else fullText

        return ChatAttachment(
            id = id,
            kind = "file",
            displayName = displayName,
            mimeType = mimeType,
            sizeBytes = bytes.size.toLong(),
            localPath = destFile.absolutePath,
            textPreview = preview,
            truncated = truncated,
        )
    }

    fun isLikelyTextFile(displayName: String, mimeType: String, sampleBytes: ByteArray): Boolean {
        val mime = mimeType.lowercase()
        if (mime.startsWith("text/") ||
            mime == "application/json" ||
            mime == "application/xml" ||
            mime == "application/javascript" ||
            mime == "application/x-javascript" ||
            mime == "application/typescript" ||
            mime == "application/x-sh" ||
            mime == "application/x-yaml" ||
            mime == "application/toml" ||
            mime.endsWith("+json") ||
            mime.endsWith("+xml")
        ) {
            return true
        }
        val ext = displayName.substringAfterLast('.', "").lowercase()
        if (ext in TEXT_EXTENSIONS) return true

        if (sampleBytes.isEmpty()) return true
        val checkLen = sampleBytes.size.coerceAtMost(4096)
        var nonPrintable = 0
        for (i in 0 until checkLen) {
            val b = sampleBytes[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x09 || (b in 0x0E..0x1F)) nonPrintable++
        }
        return nonPrintable.toFloat() / checkLen.toFloat() < 0.05f
    }

    /**
     * Builds the wire JSON message for a user [ChatMessage], supporting both inline
     * text/file context and OpenAI-compatible multimodal `image_url` parts when
     * [includeImages] is true.
     */
    @OptIn(ExperimentalEncodingApi::class)
    fun buildWireUserMessage(
        msg: ChatMessage,
        includeImages: Boolean,
    ): JsonObject? {
        val textParts = mutableListOf<String>()
        if (msg.content.isNotBlank()) {
            textParts += msg.content.trim()
        }

        val imageDataUrls = mutableListOf<String>()
        for (att in msg.attachments) {
            if (att.isImage) {
                if (includeImages) {
                    val dataUrl = encodeImageDataUrl(att)
                    if (dataUrl != null) {
                        imageDataUrls += dataUrl
                    } else {
                        textParts += "[Attached image: ${att.displayName} (file unavailable on disk)]"
                    }
                } else {
                    textParts += "[Attached image: ${att.displayName} — omitted because active model does not support vision]"
                }
            } else {
                val sizeLabel = formatFileSize(att.sizeBytes)
                if (att.textPreview.isNotBlank()) {
                    val truncNote = if (att.truncated) "\n... (truncated to first ${MAX_INLINE_TEXT_CHARS} chars)" else ""
                    val safeName = escapeXmlAttr(att.displayName)
                    val safeMime = escapeXmlAttr(att.mimeType)
                    textParts += buildString {
                        append("<attached_file name=\"$safeName\" mime=\"$safeMime\" size=\"$sizeLabel\">\n")
                        append(att.textPreview)
                        append(truncNote)
                        append("\n</attached_file>")
                    }
                } else {
                    val pathNote = if (att.localPath.isNotBlank()) " stored at ${att.localPath}" else ""
                    textParts += "[Attached binary file: ${att.displayName} (${att.mimeType}, $sizeLabel)$pathNote]"
                }
            }
        }

        val combinedText = textParts.joinToString("\n\n").trim()
        if (combinedText.isBlank() && imageDataUrls.isEmpty()) return null

        if (imageDataUrls.isEmpty()) {
            return buildJsonObject {
                put("role", "user")
                put("content", combinedText)
            }
        }

        return buildJsonObject {
            put("role", "user")
            putJsonArray("content") {
                if (combinedText.isNotBlank()) {
                    addJsonObject {
                        put("type", "text")
                        put("text", combinedText)
                    }
                }
                for (url in imageDataUrls) {
                    addJsonObject {
                        put("type", "image_url")
                        putJsonObject("image_url") {
                            put("url", url)
                        }
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun encodeImageDataUrl(att: ChatAttachment): String? {
        if (att.localPath.isBlank()) return null
        val file = File(att.localPath)
        if (!file.exists() || !file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val mime = att.mimeType.takeIf { it.startsWith("image/") } ?: "image/jpeg"
        val b64 = Base64.Default.encode(bytes)
        return "data:$mime;base64,$b64"
    }

    private fun queryDisplayNameAndSize(context: Context, uri: Uri): Pair<String, Long> {
        var name = ""
        var size = -1L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0) name = c.getString(nIdx).orEmpty()
                    if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
                }
            }
        }
        return name to size
    }

    private fun readBytesWithLimit(context: Context, uri: Uri, maxBytes: Long): ByteArray? {
        return context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    error("File exceeds the ${formatFileSize(maxBytes)} limit.")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }

    internal fun escapeXmlAttr(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(ch)
            }
        }
    }

    private fun sanitizeFileName(raw: String): String =
        raw.trim().replace(Regex("[/\\\\:*?\"<>|\\r\\n]+"), "_").take(120).ifBlank { "attachment" }

    private fun inferMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "pdf" -> "application/pdf"
        "json" -> "application/json"
        "md", "markdown" -> "text/markdown"
        "txt", "log" -> "text/plain"
        "csv" -> "text/csv"
        "html", "htm" -> "text/html"
        "xml" -> "application/xml"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }
}
