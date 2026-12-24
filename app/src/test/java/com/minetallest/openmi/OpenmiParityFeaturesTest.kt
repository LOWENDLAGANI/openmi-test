package com.minetallest.openmi

import com.minetallest.openmi.agent.ChatCompactionAndExport
import com.minetallest.openmi.agent.CheckpointManager
import com.minetallest.openmi.agent.CustomAgentLoader
import com.minetallest.openmi.agent.HookExecutionOutcome
import com.minetallest.openmi.agent.HookRuleConfig
import com.minetallest.openmi.agent.HookShellResult
import com.minetallest.openmi.agent.HooksEngine
import com.minetallest.openmi.agent.McpConfigHelper
import com.minetallest.openmi.agent.ProjectPermissionRules
import com.minetallest.openmi.agent.ProjectRulesLoader
import com.minetallest.openmi.agent.SafetyDecision
import com.minetallest.openmi.agent.SafetyMode
import com.minetallest.openmi.agent.SafetyPolicy
import com.minetallest.openmi.data.ChatConversation
import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.MAX_SKILL_BYTES
import com.minetallest.openmi.data.SavedSkill
import com.minetallest.openmi.data.SkillParseResult
import com.minetallest.openmi.data.SkillParser
import com.minetallest.openmi.ui.ParsedSlashCommand
import com.minetallest.openmi.ui.SlashCommands
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OpenmiParityFeaturesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun skillParserValidatesHttpsSizeFrontmatterAndArguments() {
        assertNotNull(SkillParser.validateHttpsUrl("http://example.com/a.md"))
        assertNull(SkillParser.validateHttpsUrl("https://example.com/skills/review.md"))

        val md = """
            ---
            name: review
            description: Review code changes
            allowed-tools: [read_file, grep]
            ---
            Inspect ${'$'}ARGUMENTS carefully.
        """.trimIndent()
        val parsed = SkillParser.parseMarkdown(md) as SkillParseResult.Valid
        assertEquals("review", parsed.name)
        assertEquals("Review code changes", parsed.description)
        assertEquals(listOf("read_file", "grep"), parsed.allowedTools)

        val saved = SavedSkill(name = parsed.name, description = parsed.description, body = parsed.body)
        assertEquals("[Skill: /review]\n\nInspect auth module carefully.", saved.expandPrompt("auth module"))

        val tooBig = "x".repeat(MAX_SKILL_BYTES + 1)
        assertTrue(SkillParser.parseMarkdown(tooBig) is SkillParseResult.Invalid)
    }

    @Test
    fun discoversProjectSkillsFromOpenmiAndClaudeDirs() {
        val ws = tmp.newFolder("proj-skills")
        File(ws, ".claude/commands/git").mkdirs()
        File(ws, ".claude/skills/deploy").mkdirs()
        File(ws, ".openmi/skills").mkdirs()

        File(ws, ".claude/commands/git/commit.md").writeText("Write a commit message\n")
        File(ws, ".claude/skills/deploy/SKILL.md").writeText("---\ndescription: Deploy service\n---\nDeploy now\n")
        File(ws, ".claude/skills/shared.md").writeText("---\ndescription: From claude\n---\nClaude body\n")
        File(ws, ".openmi/skills/shared.md").writeText("---\ndescription: From openmi\n---\nOpenmi body\n")

        val discovered = SkillParser.discoverProjectSkills(ws, existingNames = setOf("deploy"))
        val byName = discovered.associateBy { it.name }
        assertTrue(byName.containsKey("git:commit"))
        assertEquals("project/.claude", byName["git:commit"]?.origin)
        assertTrue(byName["deploy"]?.alreadyImported == true)
        assertEquals("project/.openmi", byName["shared"]?.origin)
        assertEquals("Openmi body", byName["shared"]?.body)
    }

    @Test
    fun projectRulesLoaderFollowsPriorityOrder() {
        val ws = tmp.newFolder("proj-rules")
        assertNull(ProjectRulesLoader.load(ws))

        File(ws, "AGENTS.md").writeText("Agent rules")
        assertEquals("AGENTS.md", ProjectRulesLoader.load(ws)?.fileName)

        File(ws, "CLAUDE.md").writeText("Claude rules")
        assertEquals("CLAUDE.md", ProjectRulesLoader.load(ws)?.fileName)

        File(ws, "OPENMI.md").writeText("Openmi rules")
        assertEquals("OPENMI.md", ProjectRulesLoader.load(ws)?.fileName)
        assertEquals("Openmi rules", ProjectRulesLoader.load(ws)?.content)
    }

    @Test
    fun checkpointUndoAndRewindRestoreExactBytesIncludingBomAndCrlf() {
        val ws = tmp.newFolder("proj-undo")
        val target = File(ws, "doc.txt")
        val v0 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hello\r\nworld\r\n".toByteArray(Charsets.UTF_8)
        val v1 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hello\r\nv1\r\n".toByteArray(Charsets.UTF_8)
        val v2 = "hello\nv2\n".toByteArray(Charsets.UTF_8)
        val created = File(ws, "new.txt")
        target.writeBytes(v0)

        val cp = CheckpointManager()
        val t1 = cp.beginTurn("first edit")
        cp.snapshotBeforeMutation(ws, target)
        target.writeBytes(v1)

        val t2 = cp.beginTurn("second edit")
        cp.snapshotBeforeMutation(ws, target)
        cp.snapshotBeforeMutation(ws, created)
        target.writeBytes(v2)
        created.writeText("temp")

        // Rewind turn 2 -> target returns to v1, created deleted
        assertEquals(2, cp.rewindFilesToTurn(t2.id))
        assertArrayEquals(v1, target.readBytes())
        assertFalse(created.exists())

        // Rewind turn 1 -> target returns to exact v0 (BOM + CRLF)
        assertEquals(1, cp.rewindFilesToTurn(t1.id))
        assertArrayEquals(v0, target.readBytes())
    }

    @Test
    fun safetyPolicyEnforcesModesPlanModeAndProjectRules() {
        val rules = ProjectPermissionRules(
            allow = listOf("run_command(cargo test*)"),
            ask = listOf("write_file(*.env)"),
            deny = listOf("run_command(rm -rf*)"),
        )

        // Plan mode blocks writes
        val planWrite = SafetyPolicy.evaluate(
            mode = SafetyMode.TRUSTED,
            planMode = true,
            toolName = "write_file",
            args = buildJsonObject { put("path", "a.txt") },
            rules = rules,
        )
        assertTrue(planWrite is SafetyDecision.Deny)

        // Plan mode allows read_file
        val planRead = SafetyPolicy.evaluate(
            mode = SafetyMode.TRUSTED,
            planMode = true,
            toolName = "read_file",
            args = buildJsonObject { put("path", "a.txt") },
            rules = rules,
        )
        assertEquals(SafetyDecision.Allow, planRead)

        // Deny rule wins even in FULL_ACCESS
        val denied = SafetyPolicy.evaluate(
            mode = SafetyMode.FULL_ACCESS,
            planMode = false,
            toolName = "run_command",
            args = buildJsonObject { put("command", "rm -rf /tmp/foo") },
            rules = rules,
        )
        assertTrue(denied is SafetyDecision.Deny)

        // Allow rule allows cargo test in ASK mode
        val allowed = SafetyPolicy.evaluate(
            mode = SafetyMode.ASK,
            planMode = false,
            toolName = "run_command",
            args = buildJsonObject { put("command", "cargo test --workspace") },
            rules = rules,
        )
        assertEquals(SafetyDecision.Allow, allowed)
    }

    @Test
    fun hooksEngineBlocksToolWhenPreToolUseFails() = runBlocking {
        val ws = tmp.newFolder("proj-hooks")
        val hooks = listOf(HookRuleConfig(matcher = "write_file|edit_file", command = "check-lint"))
        val outcome = HooksEngine.runPreToolHooks(
            hooks = hooks,
            toolName = "edit_file",
            toolInput = buildJsonObject { put("path", "Main.kt") },
            workspaceDir = ws,
        ) { _, _, _, _, _ ->
            HookShellResult(exitCode = 2, output = "lint failed on Main.kt")
        }
        assertTrue(outcome is HookExecutionOutcome.Block)
        assertTrue((outcome as HookExecutionOutcome.Block).reason.contains("lint failed"))
    }

    @Test
    fun mcpConfigHelperMergesAndDetectsMissingRuntimeHints() {
        val ws = tmp.newFolder("proj-mcp")
        val appCfg = File(tmp.root, "app_mcp.json")
        appCfg.writeText("""{"mcpServers":{"global":{"url":"https://mcp.example.com"}}}""")
        File(ws, ".mcp.json").writeText("""{"mcpServers":{"docs":{"command":"npx","args":["-y","docs"]}}}""")
        File(ws, ".openmi").mkdirs()
        File(ws, ".openmi/mcp.json").writeText("""{"mcpServers":{"docs":{"command":"node","args":["server.js"]}}}""")

        val merged = McpConfigHelper.mergeConfigs(appCfg, ws)
        assertEquals(2, merged.size)
        assertEquals("node", merged["docs"]?.first?.command)
        assertEquals("project/.openmi/mcp.json", merged["docs"]?.second)
        assertEquals("mcp__docs__search", McpConfigHelper.formatToolName("docs", "search"))

        val hint = McpConfigHelper.detectMissingRuntimeHint("npx", "sh: npx: not found", "termux")
        assertNotNull(hint)
        assertTrue(hint!!.contains("pkg install -y nodejs"))
    }

    @Test
    fun customAgentLoaderPrecedenceAndNoBuiltinShadowing() {
        val ws = tmp.newFolder("proj-agents")
        File(ws, ".claude/agents").mkdirs()
        File(ws, ".openmi/agents").mkdirs()
        File(ws, ".claude/agents/reviewer.md").writeText("---\ndescription: Claude reviewer\ntools: Read, Grep\n---\nClaude prompt\n")
        File(ws, ".openmi/agents/reviewer.md").writeText("---\ndescription: Openmi reviewer\ntools: [read_file, glob]\n---\nOpenmi prompt\n")
        File(ws, ".openmi/agents/explore.md").writeText("---\ndescription: Shadow\n---\nShould be ignored\n")

        val agents = CustomAgentLoader.loadProjectAgents(ws)
        assertEquals(1, agents.size)
        assertEquals("reviewer", agents[0].name)
        assertEquals("project/.openmi", agents[0].origin)
        assertEquals(listOf("read_file", "glob"), agents[0].allowedTools)
    }

    @Test
    fun compactAndExportAndSlashCommandsWorkEndToEnd() {
        val msgs = (1..8).map { i ->
            ChatMessage(
                id = "m$i",
                role = if (i % 2 == 1) "user" else "assistant",
                content = "Message number $i with plenty of detailed context text to compress properly.",
            )
        }
        val compacted = ChatCompactionAndExport.compact(msgs, keepRecent = 4)
        assertEquals(8, compacted.messagesBefore)
        assertEquals(5, compacted.messagesAfter)
        assertTrue(compacted.savedChars >= 0)

        val conv = ChatConversation(id = "c1", title = "Demo Chat", messages = msgs.take(2))
        assertTrue(ChatCompactionAndExport.formatAsMarkdown(conv).contains("# Demo Chat"))
        assertTrue(ChatCompactionAndExport.formatAsPlainText(conv).contains("[USER]"))

        val skill = SavedSkill(name = "review", description = "Review diff", body = "Check diff", enabled = true)
        val sugs = SlashCommands.filterSuggestions("/re", listOf(skill))
        assertTrue(sugs.any { it.command == "/resume" })
        assertTrue(sugs.any { it.command == "/review" && it.isSkill })
        val parsed = SlashCommands.parse("/review auth.kt", listOf(skill))
        assertTrue(parsed is ParsedSlashCommand.RunSkill)
        assertEquals("auth.kt", (parsed as ParsedSlashCommand.RunSkill).args)
    }
}
