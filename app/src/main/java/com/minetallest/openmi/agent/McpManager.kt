package com.minetallest.openmi.agent

import com.minetallest.openmi.termux.OpenmiPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@Serializable
data class McpServerConfigEntry(
    val command: String = "",
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val url: String? = null,
    val headers: Map<String, String> = emptyMap(),
    @SerialName("auth_token") val authToken: String? = null,
    val allowlist: List<String> = emptyList(),
) {
    val isHttp: Boolean get() = !url.isNullOrBlank()
    val displayTarget: String get() = url?.takeIf { it.isNotBlank() } ?: command
}

@Serializable
data class McpConfigFileDto(
    val mcpServers: Map<String, McpServerConfigEntry> = emptyMap(),
)

data class McpToolSpec(
    val serverName: String,
    val remoteName: String,
    val fullName: String,
    val description: String,
    val inputSchema: JsonObject,
) {
    fun toOpenAiToolJson(): JsonObject = buildJsonObject {
        put("type", "function")
        put(
            "function",
            buildJsonObject {
                put("name", fullName)
                put("description", description.ifBlank { "MCP tool $remoteName from $serverName" })
                put("parameters", inputSchema)
            },
        )
    }
}

data class McpServerRuntimeStatus(
    val name: String,
    val target: String,
    val transport: String, // stdio | http
    val source: String, // app | project/.mcp.json | project/.openmi/mcp.json
    val connected: Boolean,
    val tools: List<McpToolSpec>,
    val error: String? = null,
    val installHint: String? = null,
)

object McpConfigHelper {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        prettyPrint = true
    }

    fun formatToolName(serverName: String, remoteName: String): String {
        val cleanServer = serverName.lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        val cleanTool = remoteName.lowercase().replace(Regex("[^a-z0-9_-]"), "_")
        return "mcp__${cleanServer}__${cleanTool}"
    }

    fun parseConfigFile(file: File): McpConfigFileDto {
        if (!file.isFile) return McpConfigFileDto()
        return runCatching {
            json.decodeFromString(McpConfigFileDto.serializer(), file.readText(Charsets.UTF_8))
        }.getOrDefault(McpConfigFileDto())
    }

    fun writeConfigFile(file: File, config: McpConfigFileDto) {
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(McpConfigFileDto.serializer(), config), Charsets.UTF_8)
    }

    fun mergeConfigs(
        appConfigFile: File,
        workspaceDir: File?,
    ): LinkedHashMap<String, Pair<McpServerConfigEntry, String>> {
        val merged = linkedMapOf<String, Pair<McpServerConfigEntry, String>>()
        parseConfigFile(appConfigFile).mcpServers.forEach { (k, v) ->
            merged[k] = v to "app"
        }
        if (workspaceDir != null && workspaceDir.isDirectory) {
            parseConfigFile(File(workspaceDir, ".mcp.json")).mcpServers.forEach { (k, v) ->
                merged[k] = v to "project/.mcp.json"
            }
            parseConfigFile(File(workspaceDir, ".openmi/mcp.json")).mcpServers.forEach { (k, v) ->
                merged[k] = v to "project/.openmi/mcp.json"
            }
        }
        return merged
    }

    fun detectMissingRuntimeHint(command: String, errorText: String, distroId: String): String? {
        val cmdBase = command.trim().substringAfterLast('/').lowercase()
        val errLower = errorText.lowercase()
        val missing = errLower.contains("not found") ||
            errLower.contains("no such file") ||
            errLower.contains("cannot run program") ||
            errLower.contains("127")
        if (!missing) return null

        return when (cmdBase) {
            "node", "npm", "npx" ->
                "Node.js is not installed in Termux. Open Terminal and run: pkg install -y nodejs"
            "python", "python3", "pip", "uv", "uvx" ->
                "Python is not installed in Termux. Open Terminal and run: pkg install -y python"
            else -> "Command `$cmdBase` was not found in the on-device Termux environment. Install it in Terminal and tap Restart."
        }
    }
}

private class StdioMcpConnection(
    private val process: Process,
    private val writer: BufferedWriter,
    private val reader: BufferedReader,
) {
    private val lock = Mutex()
    private val nextId = AtomicLong(1)
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun request(method: String, params: JsonObject): JsonObject = lock.withLock {
        withContext(Dispatchers.IO) {
            val id = nextId.getAndIncrement()
            val payload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }.toString()
            writer.write(payload)
            writer.newLine()
            writer.flush()

            while (true) {
                val line = reader.readLine() ?: error("MCP stdio server closed stdout unexpectedly")
                val trimmed = line.trim()
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
                val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: continue
                if (obj["id"]?.jsonPrimitive?.contentOrNull != id.toString()) continue
                obj["error"]?.let { errEl ->
                    val msg = errEl.jsonObject["message"]?.jsonPrimitive?.contentOrNull ?: errEl.toString()
                    error("MCP error: $msg")
                }
                return@withContext obj["result"]?.jsonObject ?: buildJsonObject {}
            }
            @Suppress("UNREACHABLE_CODE")
            buildJsonObject {}
        }
    }

    fun close() {
        runCatching { writer.close() }
        runCatching { reader.close() }
        runCatching { process.destroy() }
    }
}

class McpManager(
    private val appConfigFile: File,
    private val approvalsFile: File,
    private val paths: OpenmiPaths,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val connections = linkedMapOf<String, StdioMcpConnection>()
    private val configs = linkedMapOf<String, Pair<McpServerConfigEntry, String>>()
    private val toolMap = linkedMapOf<String, McpToolSpec>()
    private val httpSessions = linkedMapOf<String, String>()
    private val nextHttpId = AtomicLong(1)

    private val _statuses = MutableStateFlow<List<McpServerRuntimeStatus>>(emptyList())
    val statuses: StateFlow<List<McpServerRuntimeStatus>> = _statuses.asStateFlow()

    private val _allowedTools = MutableStateFlow(loadApprovals())
    val allowedTools: StateFlow<Set<String>> = _allowedTools.asStateFlow()

    fun isToolAllowed(fullName: String): Boolean =
        _allowedTools.value.contains(fullName) ||
            toolMap[fullName]?.let { spec ->
                val cfg = configs[spec.serverName]?.first
                cfg?.allowlist?.any { it == "*" || it == spec.remoteName || it == fullName } == true
            } == true

    fun allowToolPermanently(fullName: String) {
        val next = _allowedTools.value + fullName
        _allowedTools.value = next
        runCatching {
            approvalsFile.parentFile?.mkdirs()
            approvalsFile.writeText(json.encodeToString(SetSerializer(String.serializer()), next))
        }
    }

    fun appServers(): Map<String, McpServerConfigEntry> =
        McpConfigHelper.parseConfigFile(appConfigFile).mcpServers

    fun saveAppServer(name: String, entry: McpServerConfigEntry) {
        val current = McpConfigHelper.parseConfigFile(appConfigFile).mcpServers.toMutableMap()
        current[name.trim()] = entry
        McpConfigHelper.writeConfigFile(appConfigFile, McpConfigFileDto(current))
    }

    fun removeAppServer(name: String) {
        val current = McpConfigHelper.parseConfigFile(appConfigFile).mcpServers.toMutableMap()
        current.remove(name.trim())
        McpConfigHelper.writeConfigFile(appConfigFile, McpConfigFileDto(current))
    }

    fun discoveredToolSpecs(): List<McpToolSpec> = toolMap.values.toList()

    fun hasTool(fullName: String): Boolean = toolMap.containsKey(fullName)

    suspend fun reloadAndConnect(workspaceDir: File?) = withContext(Dispatchers.IO) {
        shutdownAll()
        configs.clear()
        toolMap.clear()
        configs.putAll(McpConfigHelper.mergeConfigs(appConfigFile, workspaceDir))

        val statusList = mutableListOf<McpServerRuntimeStatus>()
        for ((name, pair) in configs) {
            val (entry, source) = pair
            statusList.add(connectOne(name, entry, source, workspaceDir))
        }
        _statuses.value = statusList
    }

    suspend fun restartServer(name: String, workspaceDir: File?) = withContext(Dispatchers.IO) {
        connections.remove(name)?.close()
        toolMap.entries.removeAll { it.value.serverName == name }
        val pair = configs[name] ?: return@withContext
        val updated = connectOne(name, pair.first, pair.second, workspaceDir)
        _statuses.value = _statuses.value.map { if (it.name == name) updated else it }
    }

    suspend fun callTool(fullName: String, arguments: JsonObject): Result<String> = withContext(Dispatchers.IO) {
        val spec = toolMap[fullName]
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown MCP tool: $fullName"))
        val entry = configs[spec.serverName]?.first
            ?: return@withContext Result.failure(IllegalStateException("MCP server `${spec.serverName}` is not configured"))

        runCatching {
            val params = buildJsonObject {
                put("name", spec.remoteName)
                put("arguments", arguments)
            }
            val resultObj = if (entry.isHttp) {
                httpJsonRpc(spec.serverName, entry, "tools/call", params)
            } else {
                val conn = connections[spec.serverName]
                    ?: error("MCP server `${spec.serverName}` is not running")
                conn.request("tools/call", params)
            }
            val isError = resultObj["isError"]?.jsonPrimitive?.contentOrNull == "true"
            val text = extractContentText(resultObj)
            if (isError) error(text.ifBlank { "MCP tool `${spec.remoteName}` returned an error" })
            text
        }
    }

    fun shutdownAll() {
        connections.values.forEach { it.close() }
        connections.clear()
    }

    private suspend fun connectOne(
        name: String,
        entry: McpServerConfigEntry,
        source: String,
        workspaceDir: File?,
    ): McpServerRuntimeStatus {
        return if (entry.isHttp) {
            runCatching {
                val initParams = buildJsonObject {
                    put("protocolVersion", "2024-11-05")
                    put("capabilities", buildJsonObject {})
                    put("clientInfo", buildJsonObject { put("name", "openmi-android"); put("version", "1.7.0") })
                }
                httpJsonRpc(name, entry, "initialize", initParams)
                val listRes = httpJsonRpc(name, entry, "tools/list", buildJsonObject {})
                val specs = parseToolsList(name, listRes)
                specs.forEach { toolMap[it.fullName] = it }
                McpServerRuntimeStatus(
                    name = name,
                    target = entry.displayTarget,
                    transport = "http",
                    source = source,
                    connected = true,
                    tools = specs,
                )
            }.getOrElse { err ->
                McpServerRuntimeStatus(
                    name = name,
                    target = entry.displayTarget,
                    transport = "http",
                    source = source,
                    connected = false,
                    tools = emptyList(),
                    error = err.message ?: "HTTP connection failed",
                )
            }
        } else {
            runCatching {
                val conn = spawnStdioInLinux(entry, workspaceDir)
                val initParams = buildJsonObject {
                    put("protocolVersion", "2024-11-05")
                    put("capabilities", buildJsonObject {})
                    put("clientInfo", buildJsonObject { put("name", "openmi-android"); put("version", "1.7.0") })
                }
                conn.request("initialize", initParams)
                val listRes = conn.request("tools/list", buildJsonObject {})
                val specs = parseToolsList(name, listRes)
                connections[name] = conn
                specs.forEach { toolMap[it.fullName] = it }
                McpServerRuntimeStatus(
                    name = name,
                    target = entry.displayTarget,
                    transport = "stdio",
                    source = source,
                    connected = true,
                    tools = specs,
                )
            }.getOrElse { err ->
                val errMsg = err.message ?: "Failed to start stdio MCP server"
                McpServerRuntimeStatus(
                    name = name,
                    target = entry.displayTarget,
                    transport = "stdio",
                    source = source,
                    connected = false,
                    tools = emptyList(),
                    error = errMsg,
                    installHint = McpConfigHelper.detectMissingRuntimeHint(
                        entry.command,
                        errMsg,
                        paths.installedDistroId,
                    ),
                )
            }
        }
    }

    private fun spawnStdioInLinux(entry: McpServerConfigEntry, workspaceDir: File?): StdioMcpConnection {
        if (entry.command.isBlank()) error("MCP stdio server is missing `command`")
        val workDir = workspaceDir?.takeIf { it.isDirectory } ?: paths.homeDir
        val mode = paths.activeShellMode
        val pb = when (mode) {
            com.minetallest.openmi.termux.ShellMode.NATIVE_TERMUX -> {
                val cmdLine = (listOf(entry.command) + entry.args).joinToString(" ") { shellQuote(it) }
                ProcessBuilder(paths.nativeTermuxShellPath, "-lc", cmdLine).directory(workDir)
            }
            com.minetallest.openmi.termux.ShellMode.ANDROID_SH -> {
                ProcessBuilder(listOf(entry.command) + entry.args).directory(workDir)
            }
        }
        val env = pb.environment()
        if (mode == com.minetallest.openmi.termux.ShellMode.NATIVE_TERMUX) {
            env.clear()
            env.putAll(paths.buildNativeTermuxEnvMap())
        } else {
            env["HOME"] = paths.homeDir.absolutePath
            env["TMPDIR"] = paths.tmpDir.absolutePath
        }
        entry.env.forEach { (k, v) -> env[k] = v }

        val proc = pb.start()
        return StdioMcpConnection(
            process = proc,
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8)),
            reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)),
        )
    }

    private fun httpJsonRpc(
        serverName: String,
        entry: McpServerConfigEntry,
        method: String,
        params: JsonObject,
    ): JsonObject {
        val url = entry.url?.trim().orEmpty()
        if (url.isEmpty()) error("Missing MCP server URL")
        val id = nextHttpId.getAndIncrement()
        val bodyStr = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }.toString()

        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))

        entry.headers.forEach { (k, v) -> builder.header(k, v) }
        val token = entry.authToken?.trim().orEmpty()
        if (token.isNotEmpty() && entry.headers.keys.none { it.equals("authorization", ignoreCase = true) }) {
            builder.header("Authorization", "Bearer $token")
        }
        httpSessions[serverName]?.let { builder.header("Mcp-Session-Id", it) }

        httpClient.newCall(builder.build()).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                error("Authentication required (HTTP ${resp.code}). Add a bearer token in MCP settings.")
            }
            if (!resp.isSuccessful) error("HTTP ${resp.code} from $url")
            resp.header("Mcp-Session-Id")?.let { httpSessions[serverName] = it }
            val text = resp.body?.string().orEmpty()
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val msgObj = if (contentType.contains("text/event-stream") || text.trimStart().startsWith("data:")) {
                var last: JsonObject? = null
                text.lines().forEach { line ->
                    val data = line.trim().removePrefix("data:").trim()
                    if (line.trim().startsWith("data:") && data.isNotEmpty() && data != "[DONE]") {
                        runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()?.let { last = it }
                    }
                }
                last ?: error("SSE stream returned no JSON-RPC payload")
            } else {
                json.parseToJsonElement(text).jsonObject
            }
            msgObj["error"]?.let { err ->
                val msg = err.jsonObject["message"]?.jsonPrimitive?.contentOrNull ?: err.toString()
                error(msg)
            }
            return msgObj["result"]?.jsonObject ?: buildJsonObject {}
        }
    }

    private fun parseToolsList(serverName: String, result: JsonObject): List<McpToolSpec> {
        val arr = result["tools"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val remoteName = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val schema = (obj["inputSchema"] as? JsonObject) ?: buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            }
            McpToolSpec(
                serverName = serverName,
                remoteName = remoteName,
                fullName = McpConfigHelper.formatToolName(serverName, remoteName),
                description = desc,
                inputSchema = schema,
            )
        }
    }

    private fun extractContentText(result: JsonObject): String {
        val content = result["content"] as? JsonArray
        if (content != null && content.isNotEmpty()) {
            return content.mapNotNull { item ->
                (item as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull ?: item.toString()
            }.joinToString("\n")
        }
        return result.toString()
    }

    private fun loadApprovals(): Set<String> {
        if (!approvalsFile.isFile) return emptySet()
        return runCatching {
            json.decodeFromString(SetSerializer(String.serializer()), approvalsFile.readText())
        }.getOrDefault(emptySet())
    }

    private fun shellQuote(s: String): String = "'${s.replace("'", "'\\''")}'"
}
