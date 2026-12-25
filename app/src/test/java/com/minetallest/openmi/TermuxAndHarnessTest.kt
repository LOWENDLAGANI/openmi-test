package com.minetallest.openmi

import com.minetallest.openmi.agent.AgentHooks
import com.minetallest.openmi.agent.ChatCompactionAndExport
import com.minetallest.openmi.agent.OpenmiAgentRunner
import com.minetallest.openmi.agent.OpenmiToolExecutor
import com.minetallest.openmi.agent.RunConfig
import com.minetallest.openmi.agent.SubAgents
import com.minetallest.openmi.agent.ToolExecutionOutput
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ChatStreamEvent
import com.minetallest.openmi.data.ToolExecutionItem
import com.minetallest.openmi.termux.DevPackPackage
import com.minetallest.openmi.termux.DevPackState
import com.minetallest.openmi.termux.OpenmiBootstrapManager
import com.minetallest.openmi.termux.OpenmiShellEngine
import com.minetallest.openmi.termux.PersistedDevPackState
import com.minetallest.openmi.termux.ShellCommandResult
import com.minetallest.openmi.termux.TermuxPathPatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class TermuxAndHarnessTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class JvmPosixOps : TermuxPathPatcher.PosixOps {
        override fun isSymlink(file: File): Boolean = Files.isSymbolicLink(file.toPath())
        override fun readLink(file: File): String? = runCatching { Files.readSymbolicLink(file.toPath()).toString() }.getOrNull()
        override fun replaceSymlink(file: File, newTarget: String): Boolean = runCatching {
            file.delete()
            Files.createSymbolicLink(file.toPath(), File(newTarget).toPath())
            true
        }.getOrDefault(false)
        override fun getMode(file: File): Int? = null
        override fun setMode(file: File, mode: Int): Boolean = true
    }

    @Test
    fun termuxPathPatcherValidatesLengthAndPatchesFilesAndSymlinksInPlace() {
        // Reject wrong-length package IDs
        try {
            TermuxPathPatcher.validateTargetAppId("com.minetallest.openmi")
            fail("Expected IllegalArgumentException for 22-char app ID")
        } catch (_: IllegalArgumentException) {
        }

        val prefix = tmp.newFolder("usr")
        val binDir = File(prefix, "bin").apply { mkdirs() }
        val script = File(binDir, "tool").apply {
            writeBytes("#!/data/data/com.termux/files/usr/bin/sh\necho /data/data/com.termux/files/usr\n".toByteArray(Charsets.US_ASCII))
            setExecutable(true, false)
        }
        val origLen = script.length()

        // Symlink pointing into /data/data/com.termux
        val link = File(binDir, "tool-link")
        Files.createSymbolicLink(link.toPath(), File("/data/data/com.termux/files/usr/bin/tool").toPath())

        // Cross-chunk binary test (> 64KB with target straddling boundary)
        val crossChunk = File(prefix, "libtest.bin")
        val pad = ByteArray(64 * 1024 - 10) { 0x41 }
        val marker = "/data/data/com.termux".toByteArray(Charsets.US_ASCII)
        crossChunk.writeBytes(pad + marker + ByteArray(64) { 0x42 })
        val origBinLen = crossChunk.length()

        val ops = JvmPosixOps()
        val first = TermuxPathPatcher.patchPrefix(prefix, targetAppId = "app.openmi", ops = ops)
        assertFalse(first.skipped)
        assertEquals(2, first.filesPatched)
        assertEquals(1, first.symlinksPatched)
        assertEquals(4, first.replacements)
        assertEquals(origLen, script.length())
        assertEquals(origBinLen, crossChunk.length())
        assertTrue(script.canExecute())
        assertTrue(script.readText().contains("/data/data/app.openmi/files/usr/bin/sh"))
        assertFalse(script.readText().contains("/data/data/com.termux"))
        assertEquals("/data/data/app.openmi/files/usr/bin/tool", ops.readLink(link))

        // Marker skips subsequent startup scan
        val second = TermuxPathPatcher.patchPrefix(prefix, targetAppId = "app.openmi", ops = ops)
        assertTrue(second.skipped)
    }

    @Test
    fun shellEngineDetectsPackageInstallCommands() {
        assertTrue(OpenmiShellEngine.isPackageInstallCommand("pkg install ripgrep"))
        assertTrue(OpenmiShellEngine.isPackageInstallCommand("apt update && apt-get install -y python3"))
        assertTrue(OpenmiShellEngine.isPackageInstallCommand("dpkg -i foo.deb"))
        assertFalse(OpenmiShellEngine.isPackageInstallCommand("echo pkg install foo"))
        assertFalse(OpenmiShellEngine.isPackageInstallCommand("git status"))
    }

    @Test
    fun globToRegexMatchesRootLevelFilesAndNestedPaths() {
        val kt = OpenmiToolExecutor.globToRegex("**/*.kt")
        assertTrue(kt.matches("Main.kt"))
        assertTrue(kt.matches("src/Main.kt"))
        assertTrue(kt.matches("a/b/c/Main.kt"))
        assertFalse(kt.matches("Main.java"))

        val srcKt = OpenmiToolExecutor.globToRegex("src/**/*.kt")
        assertTrue(srcKt.matches("src/App.kt"))
        assertTrue(srcKt.matches("src/ui/Screen.kt"))
        assertFalse(srcKt.matches("app/App.kt"))
    }

    @Test
    fun applySmartEditSupportsExactCrlfTrailingWhitespaceAndDiagnostics() {
        // Exact match
        val exact = OpenmiToolExecutor.applySmartEdit("fun a() = 1\n", "a()", "b()")
        assertEquals("fun b() = 1\n", exact.updated)

        // CRLF normalization preserving CRLF
        val crlf = OpenmiToolExecutor.applySmartEdit("line1\r\nline2\r\nline3\r\n", "line2\nline3", "NEW2\nNEW3")
        assertEquals("line1\r\nNEW2\r\nNEW3\r\n", crlf.updated)
        assertEquals("CRLF-normalized", crlf.mode)

        // Trailing-whitespace tolerant unique match
        val ws = OpenmiToolExecutor.applySmartEdit("fun f() {   \n    return 1\t\n}\n", "fun f() {\n    return 1\n}", "fun f() {\n    return 2\n}")
        assertNotNull(ws.updated)
        assertTrue(ws.updated!!.contains("return 2"))
        assertEquals("whitespace-tolerant unique match", ws.mode)

        // Diagnostic on mismatch
        val miss = OpenmiToolExecutor.applySmartEdit("fun renderScreen() {\n    drawHeader()\n}\n", "fun renderScreen() {\n    drawFooter()\n}", "x")
        assertEquals(null, miss.updated)
        assertTrue(miss.error!!.contains("Closest match near line 1"))
    }

    @Test
    fun agentRunnerEmitsStructuredToolCallsTodoInjectionAndLoopNudge() = runBlocking {
        val seenRequests = mutableListOf<List<JsonObject>>()
        var turn = 0
        val runner = OpenmiAgentRunner(
            stream = { msgs, _, onEvent ->
                seenRequests += msgs.toList()
                when (turn++) {
                    0, 1, 2 -> {
                        // Emit tool call with NO text
                        onEvent(
                            ChatStreamEvent.ToolCall(
                                callId = "call_$turn",
                                toolName = "edit_file",
                                arguments = buildJsonObject {
                                    put("old_string", "missing")
                                    put("path", "App.kt")
                                },
                            ),
                        )
                        onEvent(ChatStreamEvent.Done(finishReason = "tool_calls"))
                    }
                    else -> {
                        onEvent(ChatStreamEvent.TextDelta("Changed strategy."))
                        onEvent(ChatStreamEvent.Done(finishReason = "stop"))
                    }
                }
            },
            executeTool = { _, _ -> ToolExecutionOutput("Error: old_string not found", exitCode = 1) },
            activeTodosProvider = { "## Active Todo Checklist\n- [~] Fix harness" },
        )

        val init = listOf(
            buildJsonObject { put("role", "system"); put("content", "sys") },
            buildJsonObject { put("role", "user"); put("content", "Fix bug") },
        )
        val result = runner.run(init, RunConfig(), AgentHooks.None)
        assertEquals("Changed strategy.", result.finalText)

        // Every request includes the live todo checklist exactly once
        seenRequests.forEach { req ->
            val todoCount = req.count { it["content"]?.jsonPrimitive?.content?.contains("Active Todo Checklist") == true }
            assertEquals(1, todoCount)
        }

        // Turn 2 saw structured assistant.tool_calls (with null content) and structured tool result
        val turn2 = seenRequests[1]
        val assistantMsg = turn2.first { it["role"]?.jsonPrimitive?.content == "assistant" }
        assertTrue(assistantMsg["content"] is JsonNull)
        val tc = assistantMsg["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals("call_1", tc["id"]!!.jsonPrimitive.content)
        assertEquals("edit_file", tc["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        val toolMsg = turn2.first { it["role"]?.jsonPrimitive?.content == "tool" }
        assertEquals("call_1", toolMsg["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("edit_file", toolMsg["name"]!!.jsonPrimitive.content)

        // Turn 4 (after 3 identical failing calls) received a loop-detection system nudge
        val turn4 = seenRequests[3]
        assertTrue(turn4.any {
            it["role"]?.jsonPrimitive?.content == "system" &&
                it["content"]?.jsonPrimitive?.content?.contains("failed 3 times in a row") == true
        })
    }

    @Test
    fun trimHistoryUsesCompactHeadersAndPreservesInitialPromptAndStructuredFields() {
        val wire = mutableListOf(
            buildJsonObject { put("role", "system"); put("content", "system prompt") },
            buildJsonObject { put("role", "user"); put("content", "INITIAL TASK PROMPT") },
            buildJsonObject {
                put("role", "tool")
                put("tool_call_id", "tc_1")
                put("name", "read_file")
                put("content", "File: Main.kt (lines 1..400 of 900)\n" + "x".repeat(500))
            },
            buildJsonObject { put("role", "assistant"); put("content", "A".repeat(700)) },
            buildJsonObject { put("role", "tool"); put("tool_call_id", "tc_2"); put("name", "grep"); put("content", "recent match") },
        )
        assertTrue(SubAgents.trimHistory(wire, 900))
        // Initial user prompt untouched
        assertEquals("INITIAL TASK PROMPT", wire[1]["content"]!!.jsonPrimitive.content)
        // Old read_file tool elided with compact header AND structured fields preserved
        val elided = wire[2]
        assertEquals("tc_1", elided["tool_call_id"]!!.jsonPrimitive.content)
        assertEquals("read_file", elided["name"]!!.jsonPrimitive.content)
        assertEquals("[read_file Main.kt: lines 1..400 of 900 elided]", elided["content"]!!.jsonPrimitive.content)
        // 700-char assistant message NOT sliced down to 400 chars
        assertEquals(700, wire[3]["content"]!!.jsonPrimitive.content.length)
        // Recent tool output preserved
        assertEquals("recent match", wire[4]["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun compactPreservesFullInitialTaskPrompt() {
        val initial = "Build a complete offline-first Kotlin note-taking app with Room persistence, search, tags, markdown preview, dark mode, and unit tests. ".repeat(3).trim()
        val msgs = listOf(ChatMessage(id = "m1", role = "user", content = initial)) +
            (2..8).map { i -> ChatMessage(id = "m$i", role = if (i % 2 == 1) "user" else "assistant", content = "Turn $i") }
        val res = ChatCompactionAndExport.compact(msgs, keepRecent = 4)
        assertEquals(5, res.messagesAfter)
        assertTrue(res.newMessages.first().content.contains(initial))
    }

    @Test
    fun termuxPathPatcherIncrementalModeUsesChangeTime() {
        val prefix = tmp.newFolder("usr-inc")
        val binDir = File(prefix, "bin").apply { mkdirs() }
        val unpackedDebFile = File(binDir, "deb-tool").apply {
            writeBytes("#!/data/data/com.termux/files/usr/bin/bash\n".toByteArray(Charsets.US_ASCII))
            // Simulate dpkg preserving an old archive mtime
            setLastModified(1_600_000_000_000L)
        }
        val untouched = File(binDir, "old-tool").apply {
            writeBytes("#!/data/data/com.termux/files/usr/bin/bash\n".toByteArray(Charsets.US_ASCII))
            setLastModified(1_600_000_000_000L)
        }
        val now = 2_000_000_000_000L
        val ops = object : TermuxPathPatcher.PosixOps {
            override fun isSymlink(file: File): Boolean = false
            override fun readLink(file: File): String? = null
            override fun replaceSymlink(file: File, newTarget: String): Boolean = false
            override fun getMode(file: File): Int? = null
            override fun setMode(file: File, mode: Int): Boolean = true
            override fun getChangeTimeMs(file: File): Long? =
                if (file == unpackedDebFile) now else 1_600_000_000_000L
        }
        val res = TermuxPathPatcher.patchPrefix(
            prefixDir = prefix,
            targetAppId = "app.openmi",
            force = true,
            onlyModifiedSinceMs = now - 5_000L,
            ops = ops,
        )
        assertEquals(1, res.filesScanned)
        assertEquals(1, res.filesPatched)
        assertTrue(unpackedDebFile.readText().contains("/data/data/app.openmi/files/usr/bin/bash"))
        assertTrue(untouched.readText().contains("/data/data/com.termux/files/usr/bin/bash"))
    }

    @Test
    fun canonicalizeJsonEscapesKeysAndIgnoresKeyOrder() {
        val a = buildJsonObject {
            put("b\"2", "v1")
            put("a", "v2")
        }
        val b = buildJsonObject {
            put("a", "v2")
            put("b\"2", "v1")
        }
        val ca = OpenmiAgentRunner.canonicalizeJson(a)
        assertEquals(ca, OpenmiAgentRunner.canonicalizeJson(b))
        assertTrue(ca.contains("\"b\\\"2\":\"v1\""))
    }

    @Test
    fun bootstrapExecutableDetectionCoversNonBinElfAndSecondStageScripts() {
        val elfHeader = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
        val shebangHeader = "#!/b".toByteArray(Charsets.US_ASCII)
        val textHeader = "deb ".toByteArray(Charsets.US_ASCII)

        // Bug 1: non-bin ELF binaries under lib/, lib/apt/methods/*, lib/apt/apt-helper, lib/bash/*, libexec/*
        assertTrue(OpenmiBootstrapManager.shouldBeExecutable("lib/apt/methods/https", elfHeader))
        assertTrue(OpenmiBootstrapManager.shouldBeExecutable("lib/apt/methods/http", textHeader))
        assertTrue(OpenmiBootstrapManager.shouldBeExecutable("lib/apt/apt-helper", textHeader))
        assertTrue(OpenmiBootstrapManager.shouldBeExecutable("lib/bash/sleep", textHeader))
        assertTrue(OpenmiBootstrapManager.shouldBeExecutable("libexec/coreutils/libstdbuf.so", elfHeader))
        assertTrue(OpenmiBootstrapManager.shouldBeExecutable("lib/custom/arbitrary-helper", elfHeader))

        // Bug 2: termux-bootstrap-second-stage.sh and arbitrary shebang scripts
        assertTrue(OpenmiBootstrapManager.shouldBeExecutable(OpenmiBootstrapManager.SECOND_STAGE_SCRIPT_REL, shebangHeader))
        assertTrue(OpenmiBootstrapManager.shouldBeExecutable("share/scripts/tool.sh", shebangHeader))

        // Regular config/data files remain non-executable (0644)
        assertFalse(OpenmiBootstrapManager.shouldBeExecutable("etc/apt/sources.list", textHeader))
        assertFalse(OpenmiBootstrapManager.shouldBeExecutable("share/doc/README.txt", textHeader))
    }

    @Test
    fun bootstrapGeneratesTermuxExecPreloadProfileAndDpkgRepackWrapper() {
        val prefix = "/data/data/app.openmi/files/usr"
        val profile = OpenmiBootstrapManager.buildTermuxExecProfileScript(prefix)
        assertTrue(profile.contains("LD_PRELOAD"))
        assertTrue(profile.contains("$prefix/lib/libtermux-exec-ld-preload.so"))
        assertTrue(profile.contains("$prefix/lib/libtermux-exec.so"))

        val wrapper = OpenmiBootstrapManager.buildDpkgWrapperScript(prefix, "app.openmi")
        assertTrue(wrapper.startsWith("#!$prefix/bin/bash"))
        assertTrue(wrapper.contains("OLD_PREFIX=\"/data/data/com.termux\""))
        assertTrue(wrapper.contains("NEW_PREFIX=\"/data/data/app.openmi\""))
        assertTrue(wrapper.contains("dpkg-deb"))
        assertTrue(wrapper.contains("conv=notrunc"))
        assertTrue(wrapper.contains("dir_has_debs"))
        assertTrue(wrapper.contains("repack_dir"))
        assertTrue(wrapper.contains("--recursive="))
        assertTrue(wrapper.contains("grep -arlZF"))
        assertTrue(wrapper.contains("preinst|postinst|prerm|postrm|config"))
        assertTrue(wrapper.contains("--nocheck -Znone -b"))
        assertTrue(wrapper.contains("umask 0022"))
        assertTrue(wrapper.contains("--openmi-ensure-wrapper"))
    }

    @Test
    fun chatMessageInterleavesThinkingTextAndToolCallsChronologicallyWithNoLimit() {
        var msg = ChatMessage(id = "m1", role = "assistant", isStreaming = true)
        msg = msg.withThinkingDelta("First thought. ")
            .withThinkingDelta("Checking workspace.")
            .withTextDelta("Let me inspect the files.")
            .withToolStarted(ToolExecutionItem(callId = "c1", toolName = "list_dir", summary = "List dir"))
            .withToolStarted(ToolExecutionItem(callId = "c2", toolName = "read_file", summary = "Read file"))
            .withTurnBoundary()
            .withThinkingDelta("Found the bug in line 42.")
            .withTextDelta("Fixing it now.")
            .withToolStarted(ToolExecutionItem(callId = "c3", toolName = "edit_file", summary = "Edit file"))
            .withTurnBoundary()
            .withThinkingDelta("All done.")
            .withTextDelta("Fixed!")

        assertEquals(
            listOf(
                ChatMessage.SEGMENT_THINKING,
                ChatMessage.SEGMENT_TEXT,
                ChatMessage.SEGMENT_TOOL,
                ChatMessage.SEGMENT_TOOL,
                ChatMessage.SEGMENT_THINKING,
                ChatMessage.SEGMENT_TEXT,
                ChatMessage.SEGMENT_TOOL,
                ChatMessage.SEGMENT_THINKING,
                ChatMessage.SEGMENT_TEXT,
            ),
            msg.segments.map { it.kind },
        )
        assertEquals("First thought. Checking workspace.", msg.segments[0].text)
        assertEquals("Let me inspect the files.", msg.segments[1].text)
        assertEquals("c1", msg.segments[2].toolCallId)
        assertEquals("c2", msg.segments[3].toolCallId)
        assertEquals("Found the bug in line 42.", msg.segments[4].text)
        assertEquals("Fixing it now.", msg.segments[5].text)
        assertEquals("c3", msg.segments[6].toolCallId)
        assertEquals("All done.", msg.segments[7].text)
        assertEquals("Fixed!", msg.segments[8].text)
        assertEquals(3, msg.tools.size)

        // Verify no artificial cap on tool calls
        var manyTools = ChatMessage(id = "m2", role = "assistant")
        for (i in 1..150) {
            manyTools = manyTools.withToolStarted(ToolExecutionItem(callId = "tc_$i", toolName = "run_command", summary = "Run $i"))
        }
        assertEquals(150, manyTools.tools.size)
        assertEquals(150, manyTools.segments.count { it.kind == ChatMessage.SEGMENT_TOOL })
    }

    @Test
    fun devPackQueueInstallsHealthyPackagesAndIgnoresPersistentlyFailingPackage() = runBlocking {
        val binDir = tmp.newFolder("devpack-bin-1")
        val packages = listOf(
            DevPackPackage("git", listOf("git")),
            DevPackPackage("brokenpkg", listOf("broken")),
            DevPackPackage("curl", listOf("curl")),
            DevPackPackage("nano", listOf("nano")),
        )
        val attemptedInstalls = mutableListOf<String>()
        var persisted = PersistedDevPackState()
        val progressStates = mutableListOf<DevPackState>()

        val outcome = OpenmiBootstrapManager.runDevPackQueue(
            packages = packages,
            initialState = persisted,
            binDir = binDir,
            maxFailuresPerPackage = 3,
            runShell = { cmd, _, _ ->
                val installedPkg = packages.map { it.pkgName }.firstOrNull { cmd.endsWith(" $it") }
                if (installedPkg != null) {
                    attemptedInstalls += installedPkg
                    if (installedPkg == "brokenpkg") {
                        ShellCommandResult(exitCode = 100, output = "E: Unable to locate package brokenpkg")
                    } else {
                        ShellCommandResult(exitCode = 0, output = "Setting up $installedPkg")
                    }
                } else {
                    ShellCommandResult(exitCode = 0, output = "")
                }
            },
            onStatePersisted = { persisted = it },
            onProgress = { progressStates += it },
            onDelay = {},
        )

        assertTrue(outcome.completed)
        assertEquals(setOf("git", "curl", "nano"), outcome.finalState.installed)
        assertEquals(setOf("brokenpkg"), outcome.finalState.ignored)
        // Healthy packages installed before brokenpkg exhausted all 3 retries
        assertEquals(listOf("git", "brokenpkg", "curl", "nano", "brokenpkg", "brokenpkg"), attemptedInstalls)
        assertTrue(progressStates.last() is DevPackState.Complete)

        // Subsequent launch with persisted state should skip everything (including ignored brokenpkg)
        var secondRunShellCalls = 0
        val secondOutcome = OpenmiBootstrapManager.runDevPackQueue(
            packages = packages,
            initialState = persisted,
            binDir = binDir,
            maxFailuresPerPackage = 3,
            runShell = { _, _, _ ->
                secondRunShellCalls++
                ShellCommandResult(exitCode = 0, output = "")
            },
            onStatePersisted = { persisted = it },
            onProgress = {},
            onDelay = {},
        )
        assertTrue(secondOutcome.completed)
        assertEquals(0, secondRunShellCalls)
    }

    @Test
    fun devPackQueueResumesUnfinishedPackagesAfterEarlyCloseAndDpkgQuery() = runBlocking {
        val binDir = tmp.newFolder("devpack-bin-2")
        val packages = listOf(
            DevPackPackage("git", listOf("git")),
            DevPackPackage("curl", listOf("curl")),
            DevPackPackage("jq", listOf("jq")),
            DevPackPackage("python", listOf("python")),
            DevPackPackage("nano", listOf("nano")),
        )
        var persisted = PersistedDevPackState()

        // Run 1: git & curl install, then app closes early while jq is installing
        val cancelled = runCatching {
            OpenmiBootstrapManager.runDevPackQueue(
                packages = packages,
                initialState = persisted,
                binDir = binDir,
                runShell = { cmd, _, _ ->
                    when {
                        cmd.endsWith(" git") || cmd.endsWith(" curl") -> ShellCommandResult(exitCode = 0, output = "ok")
                        cmd.endsWith(" jq") -> throw CancellationException("App closed early")
                        else -> ShellCommandResult(exitCode = 0, output = "")
                    }
                },
                onStatePersisted = { persisted = it },
                onProgress = {},
                onDelay = {},
            )
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(setOf("git", "curl"), persisted.installed)
        assertTrue(persisted.ignored.isEmpty())
        assertTrue(persisted.failureCounts.isEmpty())

        // Run 2: dpkg-query reports jq already finished before kill; only python & nano should install
        val run2Installed = mutableListOf<String>()
        val run2Outcome = OpenmiBootstrapManager.runDevPackQueue(
            packages = packages,
            initialState = persisted,
            binDir = binDir,
            runShell = { cmd, _, _ ->
                when {
                    cmd.startsWith("dpkg-query") -> ShellCommandResult(
                        exitCode = 0,
                        output = "git\tinstall ok installed\ncurl\tinstall ok installed\njq\tinstall ok installed\npython\tdeinstall ok config-files\n",
                    )
                    else -> {
                        val pkg = packages.map { it.pkgName }.firstOrNull { cmd.endsWith(" $it") }
                        if (pkg != null) run2Installed += pkg
                        ShellCommandResult(exitCode = 0, output = "ok")
                    }
                }
            },
            onStatePersisted = { persisted = it },
            onProgress = {},
            onDelay = {},
        )

        assertTrue(run2Outcome.completed)
        assertEquals(listOf("python", "nano"), run2Installed)
        assertEquals(setOf("git", "curl", "jq", "python", "nano"), run2Outcome.finalState.installed)
    }

    @Test
    fun devPackQueuePausesOfflineWithoutBurningFailureStrikes() = runBlocking {
        val binDir = tmp.newFolder("devpack-bin-3")
        val packages = listOf(
            DevPackPackage("git", listOf("git")),
            DevPackPackage("curl", listOf("curl")),
        )
        var persisted = PersistedDevPackState()
        val states = mutableListOf<DevPackState>()

        val outcome = OpenmiBootstrapManager.runDevPackQueue(
            packages = packages,
            initialState = persisted,
            binDir = binDir,
            hasCachedAptLists = { false },
            runShell = { cmd, _, _ ->
                if (cmd == OpenmiBootstrapManager.TERMUX_APT_UPDATE_COMMAND) {
                    ShellCommandResult(exitCode = 100, output = "Err:1 Temporary failure resolving 'packages-cf.termux.dev'")
                } else {
                    ShellCommandResult(exitCode = 0, output = "")
                }
            },
            onStatePersisted = { persisted = it },
            onProgress = { states += it },
            onDelay = {},
        )

        assertFalse(outcome.completed)
        assertTrue(states.last() is DevPackState.Paused)
        assertTrue(outcome.finalState.ignored.isEmpty())
        assertTrue(outcome.finalState.failureCounts.isEmpty())
    }

    @Test
    fun devPackParsersHandleDpkgStatusNetworkAndLockErrors() {
        val parsed = OpenmiBootstrapManager.parseDpkgInstalledPackages(
            """
            git	install ok installed
            curl	install ok half-configured
            jq	deinstall ok config-files
            python	install ok installed
            """.trimIndent(),
        )
        assertEquals(setOf("git", "python"), parsed)
        assertTrue(OpenmiBootstrapManager.isNetworkUnavailableError("Temporary failure resolving 'packages.termux.dev'"))
        assertFalse(OpenmiBootstrapManager.isNetworkUnavailableError("E: Unable to locate package foo"))
        assertTrue(OpenmiBootstrapManager.isDpkgLockError("E: Could not get lock /data/data/app.openmi/files/usr/var/lib/dpkg/lock-frontend"))
    }
}
