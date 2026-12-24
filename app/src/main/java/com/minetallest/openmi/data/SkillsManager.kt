package com.minetallest.openmi.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

const val MAX_SKILL_BYTES = 64 * 1024
const val MAX_SKILL_DESCRIPTION_CHARS = 200

@Serializable
data class SavedSkill(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String,
    val body: String,
    val allowedTools: List<String> = emptyList(),
    val enabled: Boolean = true,
    val origin: String = "pasted", // file | https | pasted | project/.openmi | project/.claude
    val sourceLabel: String = "",
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    fun expandPrompt(userArgs: String?): String {
        val trimmedArgs = userArgs?.trim()?.takeIf { it.isNotEmpty() }
        val trimmedBody = body.trim()
        if (trimmedBody.contains("\$ARGUMENTS")) {
            val replaced = trimmedBody.replace("\$ARGUMENTS", trimmedArgs.orEmpty()).trim()
            return "[Skill: /$name]\n\n$replaced"
        }
        return if (trimmedArgs != null) {
            "[Skill: /$name]\n\n$trimmedBody\n\nUser request / arguments:\n$trimmedArgs"
        } else {
            "[Skill: /$name]\n\n$trimmedBody"
        }
    }
}

data class DiscoveredProjectSkill(
    val name: String,
    val description: String,
    val body: String,
    val allowedTools: List<String>,
    val relativePath: String,
    val origin: String, // project/.openmi | project/.claude
    val alreadyImported: Boolean,
)

sealed class SkillParseResult {
    data class Valid(
        val name: String,
        val description: String,
        val body: String,
        val allowedTools: List<String>,
    ) : SkillParseResult()

    data class Invalid(val message: String) : SkillParseResult()
}

object SkillParser {
    private val NAME_REGEX = Regex("^[a-z0-9][a-z0-9_:-]{0,47}$")
    private val STRICT_NAME_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,47}$")

    fun isValidSkillName(name: String, allowColon: Boolean = true): Boolean {
        val regex = if (allowColon) NAME_REGEX else STRICT_NAME_REGEX
        return regex.matches(name)
    }

    fun validateHttpsUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            return "Only HTTPS links (https://...) are allowed."
        }
        if (trimmed.length <= "https://".length || trimmed.any { it.isWhitespace() }) {
            return "Invalid HTTPS URL."
        }
        return null
    }

    fun parseMarkdown(
        raw: String,
        fallbackName: String? = null,
        requireExplicitDescription: Boolean = true,
        allowColonInName: Boolean = true,
    ): SkillParseResult {
        val bytes = raw.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_SKILL_BYTES) {
            return SkillParseResult.Invalid("Skill exceeds maximum size of 64 KiB (${bytes.size} bytes).")
        }

        val normalized = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
        var name = fallbackName?.trim()?.lowercase()?.removePrefix("/").orEmpty()
        var description = ""
        val allowedTools = mutableListOf<String>()
        var body = normalized

        if (normalized.startsWith("---\n")) {
            val rest = normalized.substring(4)
            val endIdx = rest.indexOf("\n---\n").takeIf { it >= 0 } ?: rest.indexOf("\n---")
            if (endIdx >= 0) {
                val fm = rest.substring(0, endIdx)
                val after = rest.substring(endIdx + 4)
                body = after.removePrefix("\n")

                var inList = false
                for (line in fm.lines()) {
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                    if (inList) {
                        if (trimmed.startsWith("- ")) {
                            val item = unquote(trimmed.removePrefix("- ").trim())
                            if (item.isNotEmpty()) allowedTools.add(item)
                            continue
                        } else {
                            inList = false
                        }
                    }
                    val colon = trimmed.indexOf(':')
                    if (colon > 0) {
                        val key = trimmed.substring(0, colon).trim().lowercase()
                        val value = trimmed.substring(colon + 1).trim()
                        when (key) {
                            "name" -> {
                                val cleaned = unquote(value).removePrefix("/").lowercase()
                                if (cleaned.isNotEmpty()) name = cleaned
                            }
                            "description" -> description = unquote(value)
                            "allowed_tools", "allowed-tools", "tools" -> {
                                if (value.isEmpty()) {
                                    inList = true
                                } else {
                                    val inner = if (value.startsWith("[") && value.endsWith("]")) {
                                        value.substring(1, value.length - 1)
                                    } else {
                                        value
                                    }
                                    inner.split(',')
                                        .map { unquote(it.trim()) }
                                        .filter { it.isNotEmpty() }
                                        .forEach { allowedTools.add(it) }
                                }
                            }
                        }
                    }
                }
            }
        }

        val trimmedBody = body.trim()
        if (trimmedBody.isEmpty()) {
            return SkillParseResult.Invalid("Skill instructions body cannot be empty.")
        }
        if (!isValidSkillName(name, allowColon = allowColonInName)) {
            return SkillParseResult.Invalid(
                "Invalid skill name '$name'. Use 1-48 lowercase letters, digits, '-' or '_'."
            )
        }
        val explicitDesc = description.trim()
        if (requireExplicitDescription && explicitDesc.isEmpty()) {
            return SkillParseResult.Invalid("Skill must include a non-empty description.")
        }
        val finalDesc = if (explicitDesc.isNotEmpty()) {
            explicitDesc
        } else {
            firstMeaningfulLine(trimmedBody) ?: "Run skill /$name"
        }
        if (finalDesc.length > MAX_SKILL_DESCRIPTION_CHARS) {
            return SkillParseResult.Invalid("Description must be at most $MAX_SKILL_DESCRIPTION_CHARS characters.")
        }
        return SkillParseResult.Valid(
            name = name,
            description = finalDesc,
            body = trimmedBody,
            allowedTools = allowedTools.distinct(),
        )
    }

    fun discoverProjectSkills(
        workspaceDir: File,
        existingNames: Set<String>,
    ): List<DiscoveredProjectSkill> {
        if (!workspaceDir.isDirectory) return emptyList()
        val byName = linkedMapOf<String, DiscoveredProjectSkill>()
        val existingLower = existingNames.map { it.lowercase() }.toSet()

        // 1. .claude/commands/**/*.md
        val claudeCommands = File(workspaceDir, ".claude/commands")
        if (claudeCommands.isDirectory) {
            collectMarkdownFiles(claudeCommands).forEach { file ->
                if (file.length() > MAX_SKILL_BYTES) return@forEach
                val rel = file.relativeTo(claudeCommands).path.replace('\\', '/')
                val derivedName = rel.removeSuffix(".md").removeSuffix(".MD")
                    .split('/')
                    .filter { it.isNotBlank() }
                    .joinToString(":") { it.lowercase() }
                val raw = runCatching { file.readText() }.getOrNull() ?: return@forEach
                val parsed = parseMarkdown(raw, fallbackName = derivedName, requireExplicitDescription = false)
                if (parsed is SkillParseResult.Valid) {
                    byName[parsed.name.lowercase()] = DiscoveredProjectSkill(
                        name = parsed.name,
                        description = parsed.description,
                        body = parsed.body,
                        allowedTools = parsed.allowedTools,
                        relativePath = file.relativeTo(workspaceDir).path.replace('\\', '/'),
                        origin = "project/.claude",
                        alreadyImported = existingLower.contains(parsed.name.lowercase()),
                    )
                }
            }
        }

        // 2. .claude/skills/*.md and .claude/skills/<name>/SKILL.md
        val claudeSkills = File(workspaceDir, ".claude/skills")
        if (claudeSkills.isDirectory) {
            claudeSkills.listFiles()?.sortedBy { it.name }?.forEach { entry ->
                val (file, fallback) = when {
                    entry.isFile && entry.extension.equals("md", ignoreCase = true) -> entry to entry.nameWithoutExtension
                    entry.isDirectory && File(entry, "SKILL.md").isFile -> File(entry, "SKILL.md") to entry.name
                    else -> return@forEach
                }
                if (file.length() > MAX_SKILL_BYTES) return@forEach
                val raw = runCatching { file.readText() }.getOrNull() ?: return@forEach
                val parsed = parseMarkdown(raw, fallbackName = fallback, requireExplicitDescription = false)
                if (parsed is SkillParseResult.Valid) {
                    byName[parsed.name.lowercase()] = DiscoveredProjectSkill(
                        name = parsed.name,
                        description = parsed.description,
                        body = parsed.body,
                        allowedTools = parsed.allowedTools,
                        relativePath = file.relativeTo(workspaceDir).path.replace('\\', '/'),
                        origin = "project/.claude",
                        alreadyImported = existingLower.contains(parsed.name.lowercase()),
                    )
                }
            }
        }

        // 3. .openmi/skills/*.md (highest project priority)
        val openmiSkills = File(workspaceDir, ".openmi/skills")
        if (openmiSkills.isDirectory) {
            openmiSkills.listFiles()?.sortedBy { it.name }?.forEach { file ->
                if (!file.isFile || !file.extension.equals("md", ignoreCase = true)) return@forEach
                if (file.length() > MAX_SKILL_BYTES) return@forEach
                val raw = runCatching { file.readText() }.getOrNull() ?: return@forEach
                val parsed = parseMarkdown(raw, fallbackName = file.nameWithoutExtension, requireExplicitDescription = false)
                if (parsed is SkillParseResult.Valid) {
                    byName[parsed.name.lowercase()] = DiscoveredProjectSkill(
                        name = parsed.name,
                        description = parsed.description,
                        body = parsed.body,
                        allowedTools = parsed.allowedTools,
                        relativePath = file.relativeTo(workspaceDir).path.replace('\\', '/'),
                        origin = "project/.openmi",
                        alreadyImported = existingLower.contains(parsed.name.lowercase()),
                    )
                }
            }
        }

        return byName.values.sortedBy { it.name }
    }

    private fun collectMarkdownFiles(dir: File): List<File> {
        val out = mutableListOf<File>()
        fun walk(cur: File) {
            cur.listFiles()?.sortedBy { it.name }?.forEach { child ->
                when {
                    child.isDirectory -> walk(child)
                    child.isFile && child.extension.equals("md", ignoreCase = true) -> out.add(child)
                }
            }
        }
        walk(dir)
        return out
    }

    private fun firstMeaningfulLine(body: String): String? =
        body.lines()
            .map { it.trim().trimStart('#').trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.take(120)

    private fun unquote(s: String): String {
        val t = s.trim()
        return if ((t.startsWith("\"") && t.endsWith("\"") && t.length >= 2) ||
            (t.startsWith("'") && t.endsWith("'") && t.length >= 2)
        ) {
            t.substring(1, t.length - 1)
        } else {
            t
        }
    }
}

class SkillsStore(private val storageFile: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val _skills = MutableStateFlow(loadFromDisk())
    val skills: StateFlow<List<SavedSkill>> = _skills.asStateFlow()

    private fun loadFromDisk(): List<SavedSkill> {
        if (!storageFile.isFile) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(SavedSkill.serializer()), storageFile.readText())
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<SavedSkill>) {
        val sorted = list.sortedBy { it.name.lowercase() }
        _skills.value = sorted
        runCatching {
            storageFile.parentFile?.mkdirs()
            val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
            tmp.writeText(json.encodeToString(ListSerializer(SavedSkill.serializer()), sorted))
            if (!tmp.renameTo(storageFile)) {
                storageFile.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    fun upsertSkill(skill: SavedSkill) {
        val current = _skills.value.toMutableList()
        val idx = current.indexOfFirst { it.id == skill.id || it.name.equals(skill.name, ignoreCase = true) }
        val updated = skill.copy(updatedAtMs = System.currentTimeMillis())
        if (idx >= 0) current[idx] = updated else current.add(updated)
        persist(current)
    }

    fun setEnabled(id: String, enabled: Boolean) {
        persist(_skills.value.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun deleteSkill(id: String) {
        persist(_skills.value.filterNot { it.id == id })
    }

    fun importDiscovered(items: List<DiscoveredProjectSkill>): Int {
        if (items.isEmpty()) return 0
        val current = _skills.value.toMutableList()
        var count = 0
        for (item in items) {
            val saved = SavedSkill(
                name = item.name,
                description = item.description,
                body = item.body,
                allowedTools = item.allowedTools,
                enabled = true,
                origin = item.origin,
                sourceLabel = item.relativePath,
            )
            val idx = current.indexOfFirst { it.name.equals(item.name, ignoreCase = true) }
            if (idx >= 0) current[idx] = saved.copy(id = current[idx].id) else current.add(saved)
            count++
        }
        persist(current)
        return count
    }

    suspend fun fetchFromHttps(url: String): Result<SavedSkill> = withContext(Dispatchers.IO) {
        SkillParser.validateHttpsUrl(url)?.let { return@withContext Result.failure(IllegalArgumentException(it)) }
        runCatching {
            var currentUrl = url.trim()
            var redirects = 0
            while (true) {
                val req = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", "Openmi-Android/1.7.0")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isRedirect) {
                        val loc = resp.header("Location")
                            ?: error("Redirect missing Location header")
                        if (!loc.startsWith("https://", ignoreCase = true)) {
                            error("Blocked redirect to non-HTTPS URL: $loc")
                        }
                        redirects++
                        if (redirects > 5) error("Too many redirects")
                        currentUrl = loc
                        return@use
                    }
                    if (!resp.isSuccessful) error("HTTP ${resp.code} fetching skill")
                    val bodyStream = resp.body?.byteStream() ?: error("Empty response body")
                    val buf = ByteArray(MAX_SKILL_BYTES + 1)
                    var total = 0
                    while (total < buf.size) {
                        val n = bodyStream.read(buf, total, buf.size - total)
                        if (n <= 0) break
                        total += n
                    }
                    if (total > MAX_SKILL_BYTES) {
                        error("Skill file exceeds 64 KiB limit.")
                    }
                    val raw = String(buf, 0, total, Charsets.UTF_8)
                    val urlSegment = currentUrl.substringBefore('?').substringAfterLast('/')
                    val fallback = if (urlSegment.endsWith(".md", ignoreCase = true)) {
                        urlSegment.dropLast(3)
                    } else null
                    when (val parsed = SkillParser.parseMarkdown(raw, fallbackName = fallback, requireExplicitDescription = true)) {
                        is SkillParseResult.Invalid -> error(parsed.message)
                        is SkillParseResult.Valid -> return@runCatching SavedSkill(
                            name = parsed.name,
                            description = parsed.description,
                            body = parsed.body,
                            allowedTools = parsed.allowedTools,
                            enabled = true,
                            origin = "https",
                            sourceLabel = currentUrl,
                        )
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unexpected fetch exit")
        }
    }
}
