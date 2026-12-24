package com.minetallest.openmi

import com.minetallest.openmi.ui.MdBlock
import com.minetallest.openmi.ui.MdInline
import com.minetallest.openmi.ui.TableAlign
import com.minetallest.openmi.ui.parseInline
import com.minetallest.openmi.ui.parseMarkdownBlocks
import com.minetallest.openmi.ui.splitTableRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun parsesScreenshotMessageAccurately() {
        val sample = """
            I'm **Openmi** — the agent, not the app. Worth separating the three layers, since they share a name:

            | Layer | What it is |
            |---|---|
            | **The app** (`com.minetallest.openmi`) | The Android container you installed. Ships a PRoot Ubuntu 24.04 guest, a terminal, and this chat interface. |
            | **Me** | The agent running inside that guest. I'm the one calling `run_command`, reading files, fetching pages. |
            | **The model** | The underlying LLM doing the reasoning. |
        """.trimIndent()

        val blocks = parseMarkdownBlocks(sample)
        assertEquals(2, blocks.size)

        val para = blocks[0] as MdBlock.Paragraph
        val paraTokens = parseInline(para.text)
        assertEquals(
            listOf(
                MdInline.Text("I'm "),
                MdInline.Bold(listOf(MdInline.Text("Openmi"))),
                MdInline.Text(" — the agent, not the app. Worth separating the three layers, since they share a name:"),
            ),
            paraTokens,
        )

        val table = blocks[1] as MdBlock.Table
        assertEquals(listOf("Layer", "What it is"), table.headers)
        assertEquals(listOf(TableAlign.LEFT, TableAlign.LEFT), table.alignments)
        assertEquals(3, table.rows.size)
        assertEquals("**The app** (`com.minetallest.openmi`)", table.rows[0][0])

        val cellTokens = parseInline(table.rows[0][0])
        assertEquals(
            listOf(
                MdInline.Bold(listOf(MdInline.Text("The app"))),
                MdInline.Text(" ("),
                MdInline.Code("com.minetallest.openmi"),
                MdInline.Text(")"),
            ),
            cellTokens,
        )

        val meCellTokens = parseInline(table.rows[1][1])
        assertTrue(meCellTokens.contains(MdInline.Code("run_command")))
        assertFalse(meCellTokens.any { it is MdInline.Italic })
    }

    @Test
    fun parsesTableAlignmentsAndPipesInsideInlineCode() {
        val md = """
            | Left | Center | Right |
            |:---|:---:|---:|
            | `a | b` | escaped \| pipe | 42 |
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertEquals(1, blocks.size)
        val table = blocks[0] as MdBlock.Table
        assertEquals(listOf(TableAlign.LEFT, TableAlign.CENTER, TableAlign.RIGHT), table.alignments)
        assertEquals(listOf("`a | b`", "escaped | pipe", "42"), table.rows[0])
    }

    @Test
    fun parsesStreamingUnclosedCodeFence() {
        val md = """
            Here is a script:

            ```bash
            echo "hello"
            ls -la
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertEquals(2, blocks.size)
        val code = blocks[1] as MdBlock.CodeBlock
        assertEquals("bash", code.lang)
        assertEquals("echo \"hello\"\nls -la", code.code)
        assertFalse(code.isClosed)
    }

    @Test
    fun parsesHeadingsListsQuotesAndDividers() {
        val md = """
            # Title 1
            ## Subtitle 2 ##

            > Quoted line
            > - Nested bullet

            - First item
              - Indented item
            - [x] Completed task
            - [ ] Pending task

            1. Step one
            2. Step two

            ---
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertEquals(MdBlock.Heading(1, "Title 1"), blocks[0])
        assertEquals(MdBlock.Heading(2, "Subtitle 2"), blocks[1])
        assertTrue(blocks[2] is MdBlock.Quote)
        val quote = blocks[2] as MdBlock.Quote
        assertEquals(2, quote.blocks.size)

        val bullets = blocks[3] as MdBlock.BulletList
        assertEquals(4, bullets.items.size)
        assertEquals(0, bullets.items[0].indent)
        assertEquals(1, bullets.items[1].indent)
        assertEquals(true, bullets.items[2].checked)
        assertEquals(false, bullets.items[3].checked)

        val ordered = blocks[4] as MdBlock.OrderedList
        assertEquals(2, ordered.items.size)
        assertEquals(1, ordered.items[0].number)
        assertEquals(2, ordered.items[1].number)

        assertEquals(MdBlock.Divider, blocks[5])
    }

    @Test
    fun preservesSnakeCaseUnderscoresAndParsesNestedInline() {
        val tokens = parseInline("Call run_command_now with **bold and *italic* and `code`** or ~~old~~ [Docs](https://openmi.space/docs_(v1))")
        assertTrue(tokens.first() is MdInline.Text)
        assertEquals("Call run_command_now with ", (tokens.first() as MdInline.Text).value)
        assertTrue(tokens.any { it is MdInline.Bold })
        assertTrue(tokens.any { it is MdInline.Strike })
        val link = tokens.filterIsInstance<MdInline.Link>().single()
        assertEquals("https://openmi.space/docs_(v1)", link.url)
    }

    @Test
    fun splitTableRowHandlesEdgeCases() {
        assertEquals(listOf("A", "B", "C"), splitTableRow("| A | B | C |"))
        assertEquals(listOf("A", "B"), splitTableRow("A | B"))
    }
}
