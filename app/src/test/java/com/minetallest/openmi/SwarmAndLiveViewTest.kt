package com.minetallest.openmi

import com.minetallest.openmi.agent.DiffLineKind
import com.minetallest.openmi.agent.LiveCursorAction
import com.minetallest.openmi.agent.LiveDiffEngine
import com.minetallest.openmi.agent.LiveFileStatus
import com.minetallest.openmi.agent.LiveViewController
import com.minetallest.openmi.agent.OpenmiToolExecutor
import com.minetallest.openmi.agent.SwarmController
import com.minetallest.openmi.agent.SwarmMemberStatus
import com.minetallest.openmi.agent.SwarmPostKind
import com.minetallest.openmi.agent.SwarmRole
import com.minetallest.openmi.agent.SwarmSpec
import com.minetallest.openmi.data.ChatConversation
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.ToolExecutionItem
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class SwarmAndLiveViewTest {

    @Test
    fun swarmToolSchemasMatchBackendMcpRegex() {
        val backendRegex = Regex("""^mcp__[A-Za-z0-9_-]+__[A-Za-z0-9_-]+$""")
        val allSchemas = SwarmSpec.coordinatorToolSchemas() + SwarmSpec.workerToolSchemas()
        assertTrue(allSchemas.isNotEmpty())
        allSchemas.forEach { schema ->
            val name = schema["function"]!!.jsonObject["name"]!!.jsonPrimitive.content
            assertTrue("Tool name $name must match backend mcp__ regex", backendRegex.matches(name))
        }
    }

    @Test
    fun swarmControllerTracksMembersMentionsAndLifecycle() {
        val ctrl = SwarmController()
        ctrl.startSwarm("Build Auth Flow", "openmi-default")
        assertTrue(ctrl.session.value.isActive)
        assertEquals(1, ctrl.session.value.members.size)

        val w1 = ctrl.registerMember("UI Worker!", SwarmRole.WORKER, listOf("src/ui"), "openmi-default", "Build login UI")
        val w2 = ctrl.registerMember("ui-worker", SwarmRole.WORKER, listOf("src/api"), "openmi-default", "Build API")
        val v1 = ctrl.registerMember("verifier", SwarmRole.VERIFIER, emptyList(), "openmi-default", "Verify changes")

        assertEquals("ui-worker", w1.name)
        assertEquals("ui-worker-2", w2.name)
        assertEquals("verifier", v1.name)
        assertEquals(4, ctrl.session.value.members.size)

        val post = ctrl.postToBoard(w1.name, "Finished login screen, @verifier please check @coordinator", SwarmPostKind.UPDATE)
        assertEquals(listOf("verifier", "coordinator"), post.mentions)

        ctrl.updateMember(w1.name, status = SwarmMemberStatus.DONE, activeFile = "Login.kt", incrementTools = true)
        val statusText = ctrl.formatStatusForAgent()
        assertTrue(statusText.contains("@ui-worker"))
        assertTrue(statusText.contains("Login.kt"))

        ctrl.finishSwarm(wasCancelled = false)
        assertFalse(ctrl.session.value.isActive)
        assertTrue(ctrl.session.value.members.all { it.status == SwarmMemberStatus.DONE })
    }

    @Test
    fun liveDiffEngineComputesAccurateLineDiffs() {
        val before = "line1\nline2\nline3\nline4"
        val after = "line1\nline2-edited\nline2b\nline3\nline4"
        val diff = LiveDiffEngine.compute(before, after)

        assertEquals(2, diff.addedCount)
        assertEquals(1, diff.removedCount)
        assertEquals(2, diff.firstChangedNewLine)
        assertTrue(diff.lines.any { it.kind == DiffLineKind.REMOVED && it.text == "line2" })
        assertTrue(diff.lines.any { it.kind == DiffLineKind.ADDED && it.text == "line2-edited" })
        assertTrue(diff.lines.any { it.kind == DiffLineKind.ADDED && it.text == "line2b" })
    }

    @Test
    fun liveViewControllerTracksMultiAgentCursorsAndEdits() {
        val dir = createTempDirectory("openmi-live-test").toFile()
        try {
            val file = File(dir, "Main.kt")
            file.writeText("fun main() {\n    println(\"hi\")\n}\n")

            val live = LiveViewController()
            live.onRunStarted(dir, agentName = "coordinator", colorArgb = SwarmSpec.colorForIndex(0))
            assertTrue(live.state.value.isLive)

            live.onFileWriteOrEdit(
                agentName = "ui-worker",
                role = SwarmRole.WORKER,
                colorArgb = SwarmSpec.colorForIndex(1),
                file = file,
                workspaceDir = dir,
                beforeText = "fun main() {\n    println(\"hi\")\n}\n",
                afterText = "fun main() {\n    println(\"hello swarm\")\n}\n",
                isNewFile = false,
            )

            val st = live.state.value
            assertEquals(1, st.totalEdits)
            assertEquals(file.absolutePath, st.activeFilePath)
            val snap = st.activeFile!!
            assertEquals(LiveFileStatus.EDITING, snap.status)
            assertEquals(1, snap.addedCount)
            assertEquals(1, snap.removedCount)
            assertEquals(LiveCursorAction.TYPING, st.cursors["ui-worker"]?.actionKind)

            live.onToolStarted("c1", "verifier", SwarmRole.VERIFIER, SwarmSpec.colorForIndex(2), "run_command", "Run", "./gradlew test")
            live.onToolLiveOutput("c1", "Running tests...\n")
            live.onToolFinished("c1", "BUILD SUCCESSFUL", 0)
            assertEquals(1, live.state.value.totalCommands)
            assertEquals(0, live.state.value.entries.last().exitCode)

            live.onRunFinished()
            assertFalse(live.state.value.isLive)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun liveViewHydratesAlreadyEditedFileFromConversationHistory() {
        val dir = createTempDirectory("openmi-live-hydrate-history").toFile()
        try {
            val edited = File(dir, "App.kt").apply { writeText("fun main() = println(\"edited\")\n") }
            File(dir, "README.md").apply { writeText("# Readme\n") }
            val conv = ChatConversation(
                id = "c1",
                messages = listOf(
                    ChatMessage(
                        id = "m1",
                        role = "assistant",
                        tools = listOf(
                            ToolExecutionItem(callId = "t1", toolName = "edit_file", summary = "Edit", inputPreview = "App.kt", isRunning = false),
                            ToolExecutionItem(callId = "t2", toolName = "read_file", summary = "Read", inputPreview = "README.md", isRunning = false),
                        ),
                    ),
                ),
            )

            val live = LiveViewController()
            live.hydrateFromHistoryOrWorkspace(dir, conv)

            val active = live.state.value.activeFile
            assertNotNull(active)
            assertEquals(edited.canonicalPath, active!!.path)
            assertEquals(LiveFileStatus.EDITING, active.status)
            assertTrue(active.lines.first().contains("edited"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun liveViewHydratesMostRecentWorkspaceFileWhenNoHistory() {
        val dir = createTempDirectory("openmi-live-hydrate-ws").toFile()
        try {
            val older = File(dir, "old.txt").apply {
                writeText("old content")
                setLastModified(System.currentTimeMillis() - 60_000L)
            }
            val newer = File(dir, "index.html").apply {
                writeText("<h1>Hello</h1>")
                setLastModified(System.currentTimeMillis() - 5_000L)
            }
            assertTrue(older.exists() && newer.exists())

            val live = LiveViewController()
            live.hydrateFromHistoryOrWorkspace(dir, null)

            val active = live.state.value.activeFile
            assertNotNull(active)
            assertEquals(newer.canonicalPath, active!!.path)
            assertEquals("index.html", active.fileName)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun shellCommandFileChangesAreReportedToLiveView() {
        val dir = createTempDirectory("openmi-live-shell-diff").toFile()
        try {
            val live = LiveViewController()
            val before1 = OpenmiToolExecutor.snapshotWorkspaceFiles(dir)

            val script = File(dir, "script.py").apply { writeText("print('v1')\n") }
            OpenmiToolExecutor.reportShellFileChanges(
                beforeSnapshot = before1,
                workspaceDir = dir,
                liveView = live,
                agentName = "openmi",
                agentRole = SwarmRole.COORDINATOR,
                agentColorArgb = SwarmSpec.colorForIndex(0),
            )

            val createdSnap = live.state.value.activeFile
            assertNotNull(createdSnap)
            assertEquals(script.canonicalPath, createdSnap!!.path)
            assertEquals(LiveFileStatus.CREATED, createdSnap.status)

            val before2 = OpenmiToolExecutor.snapshotWorkspaceFiles(dir)
            script.writeText("print('v1')\nprint('v2')\n")
            script.setLastModified(System.currentTimeMillis() + 2_000L)

            OpenmiToolExecutor.reportShellFileChanges(
                beforeSnapshot = before2,
                workspaceDir = dir,
                liveView = live,
                agentName = "openmi",
                agentRole = SwarmRole.COORDINATOR,
                agentColorArgb = SwarmSpec.colorForIndex(0),
            )

            val editedSnap = live.state.value.activeFile
            assertNotNull(editedSnap)
            assertEquals(LiveFileStatus.EDITING, editedSnap!!.status)
            assertEquals(1, editedSnap.addedCount)
            assertTrue(editedSnap.diffLines.any { it.kind == DiffLineKind.ADDED && it.text == "print('v2')" })
        } finally {
            dir.deleteRecursively()
        }
    }
}
