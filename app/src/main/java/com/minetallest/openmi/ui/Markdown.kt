// Accurate, streaming-safe GFM Markdown parser and Material 3 Compose renderer
package com.minetallest.openmi.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// AST & Pure-Kotlin GFM Parser (streaming-safe, unit-testable)
// ---------------------------------------------------------------------------

internal enum class TableAlign { LEFT, CENTER, RIGHT }

internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class CodeBlock(val lang: String, val code: String, val isClosed: Boolean = true) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class BulletList(val items: List<MdListItem>) : MdBlock
    data class OrderedList(val items: List<MdListItem>) : MdBlock
    data class Table(
        val headers: List<String>,
        val alignments: List<TableAlign>,
        val rows: List<List<String>>,
    ) : MdBlock
    data object Divider : MdBlock
}

internal data class MdListItem(
    val text: String,
    val indent: Int = 0,
    val number: Int? = null,
    val checked: Boolean? = null,
)

internal sealed interface MdInline {
    data class Text(val value: String) : MdInline
    data class Code(val value: String) : MdInline
    data class Bold(val children: List<MdInline>) : MdInline
    data class Italic(val children: List<MdInline>) : MdInline
    data class BoldItalic(val children: List<MdInline>) : MdInline
    data class Strike(val children: List<MdInline>) : MdInline
    data class Link(val label: List<MdInline>, val url: String) : MdInline
}

private val FENCE_OPEN_RE = Regex("""^\s{0,3}(`{3,}|~{3,})(.*)$""")
private val HEADING_RE = Regex("""^\s{0,3}(#{1,6})(?:\s+(.*))?$""")
private val HR_RE = Regex("""^\s{0,3}(?:(\*\s*){3,}|(-\s*){3,}|(_\s*){3,})$""")
private val QUOTE_RE = Regex("""^\s{0,3}>\s?(.*)$""")
private val BULLET_RE = Regex("""^(\s*)([-*+])\s+(.*)$""")
private val ORDERED_RE = Regex("""^(\s*)(\d+)[.)]\s+(.*)$""")
private val TASK_RE = Regex("""^\[([ xX])]\s+(.*)$""")
private val TABLE_SEP_CELL_RE = Regex("""^:?-{1,}:?$""")
private val AUTOLINK_URL_RE = Regex("""^https?://[^\s<>()]+(?:\([^\s<>()]*\)[^\s<>()]*)*""")

internal fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    if (raw.isBlank()) return emptyList()
    val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = mutableListOf<MdBlock>()
    var i = 0

    while (i < lines.size) {
        val line = lines[i]
        if (line.isBlank()) {
            i++
            continue
        }

        // 1. Fenced code block (streaming-safe: supports unclosed fences)
        val fenceMatch = FENCE_OPEN_RE.matchEntire(line)
        if (fenceMatch != null) {
            val fence = fenceMatch.groupValues[1]
            val fenceChar = fence[0]
            val fenceLen = fence.length
            val lang = fenceMatch.groupValues[2].trim().substringBefore(' ').trim()
            val codeLines = mutableListOf<String>()
            var closed = false
            i++
            while (i < lines.size) {
                val cur = lines[i]
                val trimmed = cur.trimStart()
                val leadingSpaces = cur.length - trimmed.length
                if (leadingSpaces <= 3 &&
                    trimmed.length >= fenceLen &&
                    trimmed.all { it == fenceChar || it == ' ' || it == '\t' } &&
                    trimmed.trimEnd().let { it.length >= fenceLen && it.all { ch -> ch == fenceChar } }
                ) {
                    closed = true
                    i++
                    break
                }
                codeLines += cur
                i++
            }
            blocks += MdBlock.CodeBlock(
                lang = lang,
                code = codeLines.joinToString("\n").trimEnd(),
                isClosed = closed,
            )
            continue
        }

        // 2. ATX Heading (# .. ######)
        val headingMatch = HEADING_RE.matchEntire(line)
        if (headingMatch != null) {
            val level = headingMatch.groupValues[1].length
            val content = headingMatch.groupValues[2]
                .trim()
                .replace(Regex("""\s+#+\s*$"""), "")
                .trim()
            blocks += MdBlock.Heading(level, content)
            i++
            continue
        }

        // 3. GFM Table (header + separator row + optional body rows)
        if (i + 1 < lines.size && isTableHeaderAndSep(lines[i], lines[i + 1])) {
            val headers = splitTableRow(lines[i])
            val alignments = parseTableAlignments(lines[i + 1], headers.size)
            val rows = mutableListOf<List<String>>()
            i += 2
            while (i < lines.size) {
                val rowLine = lines[i]
                if (rowLine.isBlank() ||
                    !rowLine.contains('|') ||
                    FENCE_OPEN_RE.matches(rowLine) ||
                    HEADING_RE.matches(rowLine) ||
                    HR_RE.matches(rowLine)
                ) {
                    break
                }
                val rawCells = splitTableRow(rowLine)
                val normalized = List(headers.size) { idx -> rawCells.getOrElse(idx) { "" } }
                rows += normalized
                i++
            }
            blocks += MdBlock.Table(headers, alignments, rows)
            continue
        }

        // 4. Horizontal Rule
        if (HR_RE.matches(line)) {
            blocks += MdBlock.Divider
            i++
            continue
        }

        // 5. Blockquote
        if (QUOTE_RE.matches(line)) {
            val quoteLines = mutableListOf<String>()
            while (i < lines.size) {
                val qm = QUOTE_RE.matchEntire(lines[i]) ?: break
                quoteLines += qm.groupValues[1]
                i++
            }
            blocks += MdBlock.Quote(parseMarkdownBlocks(quoteLines.joinToString("\n")))
            continue
        }

        // 6. Unordered / Task List
        if (BULLET_RE.matches(line)) {
            val items = mutableListOf<MdListItem>()
            while (i < lines.size) {
                val bm = BULLET_RE.matchEntire(lines[i])
                if (bm != null) {
                    val indent = (bm.groupValues[1].replace("\t", "  ").length / 2).coerceIn(0, 4)
                    val body = bm.groupValues[3]
                    val taskMatch = TASK_RE.matchEntire(body)
                    if (taskMatch != null) {
                        val isChecked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
                        items += MdListItem(
                            text = taskMatch.groupValues[2].trim(),
                            indent = indent,
                            checked = isChecked,
                        )
                    } else {
                        items += MdListItem(text = body.trim(), indent = indent)
                    }
                    i++
                } else if (lines[i].startsWith("  ") && lines[i].isNotBlank() &&
                    !ORDERED_RE.matches(lines[i]) &&
                    !FENCE_OPEN_RE.matches(lines[i]) &&
                    items.isNotEmpty()
                ) {
                    val last = items.removeAt(items.lastIndex)
                    items += last.copy(text = "${last.text}\n${lines[i].trim()}")
                    i++
                } else {
                    break
                }
            }
            blocks += MdBlock.BulletList(items)
            continue
        }

        // 7. Ordered List
        if (ORDERED_RE.matches(line)) {
            val items = mutableListOf<MdListItem>()
            while (i < lines.size) {
                val om = ORDERED_RE.matchEntire(lines[i])
                if (om != null) {
                    val indent = (om.groupValues[1].replace("\t", "  ").length / 2).coerceIn(0, 4)
                    val num = om.groupValues[2].toIntOrNull() ?: (items.size + 1)
                    items += MdListItem(text = om.groupValues[3].trim(), indent = indent, number = num)
                    i++
                } else if (lines[i].startsWith("  ") && lines[i].isNotBlank() &&
                    !BULLET_RE.matches(lines[i]) &&
                    !FENCE_OPEN_RE.matches(lines[i]) &&
                    items.isNotEmpty()
                ) {
                    val last = items.removeAt(items.lastIndex)
                    items += last.copy(text = "${last.text}\n${lines[i].trim()}")
                    i++
                } else {
                    break
                }
            }
            blocks += MdBlock.OrderedList(items)
            continue
        }

        // 8. Paragraph (collect until blank line or next block opener)
        val paraLines = mutableListOf<String>()
        while (i < lines.size) {
            val cur = lines[i]
            if (cur.isBlank()) break
            if (paraLines.isNotEmpty()) {
                if (FENCE_OPEN_RE.matches(cur) ||
                    HEADING_RE.matches(cur) ||
                    HR_RE.matches(cur) ||
                    QUOTE_RE.matches(cur) ||
                    BULLET_RE.matches(cur) ||
                    ORDERED_RE.matches(cur) ||
                    (i + 1 < lines.size && isTableHeaderAndSep(cur, lines[i + 1]))
                ) {
                    break
                }
            }
            paraLines += cur.trimEnd()
            i++
        }
        if (paraLines.isNotEmpty()) {
            blocks += MdBlock.Paragraph(paraLines.joinToString("\n"))
        }
    }

    return blocks
}

private fun isTableHeaderAndSep(headerLine: String, sepLine: String): Boolean {
    if (!headerLine.contains('|') || !sepLine.contains('-')) return false
    val sepCells = splitTableRow(sepLine)
    if (sepCells.isEmpty()) return false
    if (!sepCells.all { TABLE_SEP_CELL_RE.matches(it) }) return false
    val headerCells = splitTableRow(headerLine)
    return headerCells.isNotEmpty()
}

internal fun splitTableRow(line: String): List<String> {
    var s = line.trim()
    if (s.startsWith("|")) s = s.substring(1)
    if (s.endsWith("|") && !s.endsWith("\\|")) s = s.dropLast(1)

    val cells = mutableListOf<String>()
    val cur = StringBuilder()
    var inCode = false
    var codeTicks = 0
    var i = 0
    while (i < s.length) {
        val ch = s[i]
        if (ch == '\\' && i + 1 < s.length && s[i + 1] == '|') {
            cur.append('|')
            i += 2
            continue
        }
        if (ch == '`') {
            var count = 0
            while (i + count < s.length && s[i + count] == '`') count++
            repeat(count) { cur.append('`') }
            if (!inCode) {
                inCode = true
                codeTicks = count
            } else if (count == codeTicks) {
                inCode = false
                codeTicks = 0
            }
            i += count
            continue
        }
        if (ch == '|' && !inCode) {
            cells += cur.toString().trim()
            cur.clear()
            i++
            continue
        }
        cur.append(ch)
        i++
    }
    cells += cur.toString().trim()
    return cells
}

private fun parseTableAlignments(sepLine: String, count: Int): List<TableAlign> {
    val cells = splitTableRow(sepLine)
    return List(count) { idx ->
        val c = cells.getOrElse(idx) { "---" }
        val left = c.startsWith(":")
        val right = c.endsWith(":")
        when {
            left && right -> TableAlign.CENTER
            right -> TableAlign.RIGHT
            else -> TableAlign.LEFT
        }
    }
}

// ---------------------------------------------------------------------------
// Inline Markdown Parser
// ---------------------------------------------------------------------------

internal fun parseInline(raw: String): List<MdInline> {
    val out = mutableListOf<MdInline>()
    val buf = StringBuilder()

    fun flushText() {
        if (buf.isNotEmpty()) {
            out += MdInline.Text(buf.toString())
            buf.clear()
        }
    }

    var i = 0
    val n = raw.length
    while (i < n) {
        val ch = raw[i]

        // 1. Backslash escape
        if (ch == '\\' && i + 1 < n && raw[i + 1] in "\\`*_{}[]()#+-.!|~>") {
            buf.append(raw[i + 1])
            i += 2
            continue
        }

        // 2. Inline code span (`...` or ``...``)
        if (ch == '`') {
            var ticks = 0
            while (i + ticks < n && raw[i + ticks] == '`') ticks++
            val closing = findClosingBackticks(raw, i + ticks, ticks)
            if (closing != -1) {
                flushText()
                var code = raw.substring(i + ticks, closing)
                if (code.length >= 2 && code.startsWith(' ') && code.endsWith(' ') && code.isNotBlank()) {
                    code = code.substring(1, code.length - 1)
                }
                out += MdInline.Code(code)
                i = closing + ticks
                continue
            } else {
                repeat(ticks) { buf.append('`') }
                i += ticks
                continue
            }
        }

        // 3. Image ![alt](url) -> graceful link / alt label
        if (ch == '!' && i + 1 < n && raw[i + 1] == '[') {
            val linkEnd = parseBracketLink(raw, i + 1)
            if (linkEnd != null) {
                flushText()
                val label = linkEnd.label.ifBlank { "Image" }
                if (linkEnd.url.isNotBlank()) {
                    out += MdInline.Link(listOf(MdInline.Text(label)), linkEnd.url)
                } else {
                    out += MdInline.Text(label)
                }
                i = linkEnd.nextIndex
                continue
            }
        }

        // 4. Link [label](url)
        if (ch == '[') {
            val linkEnd = parseBracketLink(raw, i)
            if (linkEnd != null && linkEnd.url.isNotBlank()) {
                flushText()
                out += MdInline.Link(parseInline(linkEnd.label), linkEnd.url)
                i = linkEnd.nextIndex
                continue
            }
        }

        // 5. Angle-bracket autolink <https://...>
        if (ch == '<' && (raw.startsWith("<http://", i) || raw.startsWith("<https://", i))) {
            val close = raw.indexOf('>', i + 1)
            if (close != -1) {
                val url = raw.substring(i + 1, close)
                if (!url.any { it.isWhitespace() }) {
                    flushText()
                    out += MdInline.Link(listOf(MdInline.Text(url)), url)
                    i = close + 1
                    continue
                }
            }
        }

        // 6. Bare URL autolink https://...
        if ((ch == 'h') && (raw.startsWith("https://", i) || raw.startsWith("http://", i)) &&
            (i == 0 || !raw[i - 1].isLetterOrDigit())
        ) {
            val m = AUTOLINK_URL_RE.find(raw.substring(i))
            if (m != null) {
                var url = m.value
                while (url.isNotEmpty() && url.last() in ".,;:!?") {
                    url = url.dropLast(1)
                }
                if (url.length > 8) {
                    flushText()
                    out += MdInline.Link(listOf(MdInline.Text(url)), url)
                    i += url.length
                    continue
                }
            }
        }

        // 7. Bold + Italic (*** or ___)
        if ((ch == '*' || ch == '_') && i + 2 < n && raw[i + 1] == ch && raw[i + 2] == ch) {
            val delim = "$ch$ch$ch"
            val wordBoundary = ch == '_'
            if (!wordBoundary || isLeftBoundary(raw, i)) {
                val close = findClosingDelim(raw, i + 3, delim, wordBoundary)
                if (close != -1 && close > i + 3) {
                    flushText()
                    out += MdInline.BoldItalic(parseInline(raw.substring(i + 3, close)))
                    i = close + 3
                    continue
                }
            }
        }

        // 8. Bold (** or __)
        if ((ch == '*' || ch == '_') && i + 1 < n && raw[i + 1] == ch) {
            val delim = "$ch$ch"
            val wordBoundary = ch == '_'
            if (!wordBoundary || isLeftBoundary(raw, i)) {
                val close = findClosingDelim(raw, i + 2, delim, wordBoundary)
                if (close != -1 && close > i + 2) {
                    flushText()
                    out += MdInline.Bold(parseInline(raw.substring(i + 2, close)))
                    i = close + 2
                    continue
                }
            }
        }

        // 9. Strikethrough (~~)
        if (ch == '~' && i + 1 < n && raw[i + 1] == '~') {
            val close = findClosingDelim(raw, i + 2, "~~", requireWordBoundary = false)
            if (close != -1 && close > i + 2) {
                flushText()
                out += MdInline.Strike(parseInline(raw.substring(i + 2, close)))
                i = close + 2
                continue
            }
        }

        // 10. Italic (* or _)
        if (ch == '*' || ch == '_') {
            val wordBoundary = ch == '_'
            val canOpen = (i + 1 < n && !raw[i + 1].isWhitespace() && raw[i + 1] != ch) &&
                (!wordBoundary || isLeftBoundary(raw, i))
            if (canOpen) {
                val close = findClosingSingleDelim(raw, i + 1, ch, wordBoundary)
                if (close != -1 && close > i + 1) {
                    flushText()
                    out += MdInline.Italic(parseInline(raw.substring(i + 1, close)))
                    i = close + 1
                    continue
                }
            }
        }

        buf.append(ch)
        i++
    }

    flushText()
    return out
}

private data class ParsedBracketLink(val label: String, val url: String, val nextIndex: Int)

private fun parseBracketLink(s: String, start: Int): ParsedBracketLink? {
    if (start >= s.length || s[start] != '[') return null
    var depth = 0
    var i = start
    var labelEnd = -1
    while (i < s.length) {
        when (s[i]) {
            '\\' -> i += 2
            '`' -> {
                var ticks = 0
                while (i + ticks < s.length && s[i + ticks] == '`') ticks++
                val close = findClosingBackticks(s, i + ticks, ticks)
                i = if (close != -1) close + ticks else i + ticks
            }
            '[' -> { depth++; i++ }
            ']' -> {
                depth--
                if (depth == 0) {
                    labelEnd = i
                    break
                }
                i++
            }
            else -> i++
        }
    }
    if (labelEnd == -1 || labelEnd + 1 >= s.length || s[labelEnd + 1] != '(') return null

    var pDepth = 0
    var j = labelEnd + 1
    var urlEnd = -1
    while (j < s.length) {
        when (s[j]) {
            '\\' -> j += 2
            '(' -> { pDepth++; j++ }
            ')' -> {
                pDepth--
                if (pDepth == 0) {
                    urlEnd = j
                    break
                }
                j++
            }
            '\n' -> return null
            else -> j++
        }
    }
    if (urlEnd == -1) return null
    val label = s.substring(start + 1, labelEnd)
    val urlRaw = s.substring(labelEnd + 2, urlEnd).trim()
    // Strip optional title in quotes: (https://example.com "title")
    val url = urlRaw.substringBefore(' ').trim().removePrefix("<").removeSuffix(">")
    return ParsedBracketLink(label, url, urlEnd + 1)
}

private fun findClosingBackticks(s: String, start: Int, count: Int): Int {
    var i = start
    while (i < s.length) {
        if (s[i] == '`') {
            var run = 0
            while (i + run < s.length && s[i + run] == '`') run++
            if (run == count) return i
            i += run
        } else {
            i++
        }
    }
    return -1
}

private fun isLeftBoundary(s: String, index: Int): Boolean =
    index == 0 || !s[index - 1].isLetterOrDigit()

private fun isRightBoundary(s: String, endExclusive: Int): Boolean =
    endExclusive >= s.length || !s[endExclusive].isLetterOrDigit()

private fun findClosingDelim(
    s: String,
    start: Int,
    delim: String,
    requireWordBoundary: Boolean,
): Int {
    var i = start
    while (i <= s.length - delim.length) {
        when (s[i]) {
            '\\' -> { i += 2; continue }
            '`' -> {
                var ticks = 0
                while (i + ticks < s.length && s[i + ticks] == '`') ticks++
                val close = findClosingBackticks(s, i + ticks, ticks)
                i = if (close != -1) close + ticks else i + ticks
                continue
            }
        }
        if (s.startsWith(delim, i)) {
            val prevChar = if (i > start) s[i - 1] else ' '
            val validRight = !requireWordBoundary || isRightBoundary(s, i + delim.length)
            if (!prevChar.isWhitespace() && validRight) {
                return i
            }
        }
        i++
    }
    return -1
}

private fun findClosingSingleDelim(
    s: String,
    start: Int,
    ch: Char,
    requireWordBoundary: Boolean,
): Int {
    var i = start
    while (i < s.length) {
        when (s[i]) {
            '\\' -> { i += 2; continue }
            '`' -> {
                var ticks = 0
                while (i + ticks < s.length && s[i + ticks] == '`') ticks++
                val close = findClosingBackticks(s, i + ticks, ticks)
                i = if (close != -1) close + ticks else i + ticks
                continue
            }
        }
        if (s[i] == ch) {
            // Skip double delimiters (e.g. ** inside *...*)
            if (i + 1 < s.length && s[i + 1] == ch) {
                i += 2
                continue
            }
            val prevChar = if (i > start) s[i - 1] else ' '
            val validRight = !requireWordBoundary || isRightBoundary(s, i + 1)
            if (!prevChar.isWhitespace() && validRight) {
                return i
            }
        }
        i++
    }
    return -1
}

// ---------------------------------------------------------------------------
// Compose AnnotatedString Builder (Inline Styling + Links + Code Highlight)
// ---------------------------------------------------------------------------

private data class InlineStylePalette(
    val codeBg: Color,
    val codeFg: Color,
    val linkColor: Color,
)

private fun buildInlineAnnotatedString(
    raw: String,
    palette: InlineStylePalette,
): AnnotatedString {
    val tokens = parseInline(raw)
    return buildAnnotatedString {
        appendInlineTokens(tokens, palette)
    }
}

private fun AnnotatedString.Builder.appendInlineTokens(
    tokens: List<MdInline>,
    palette: InlineStylePalette,
) {
    for (token in tokens) {
        when (token) {
            is MdInline.Text -> append(token.value)
            is MdInline.Code -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 0.88.em,
                        color = palette.codeFg,
                        background = palette.codeBg,
                    ),
                ) {
                    append("\u2009${token.value}\u2009")
                }
            }
            is MdInline.Bold -> {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                    appendInlineTokens(token.children, palette)
                }
            }
            is MdInline.Italic -> {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendInlineTokens(token.children, palette)
                }
            }
            is MdInline.BoldItalic -> {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic)) {
                    appendInlineTokens(token.children, palette)
                }
            }
            is MdInline.Strike -> {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    appendInlineTokens(token.children, palette)
                }
            }
            is MdInline.Link -> {
                val linkStyle = TextLinkStyles(
                    style = SpanStyle(
                        color = palette.linkColor,
                        textDecoration = TextDecoration.Underline,
                        fontWeight = FontWeight.Medium,
                    ),
                )
                withLink(LinkAnnotation.Url(url = token.url, styles = linkStyle)) {
                    appendInlineTokens(token.label, palette)
                }
            }
        }
    }
}

private val Double.em get() = androidx.compose.ui.unit.TextUnit(this.toFloat(), androidx.compose.ui.unit.TextUnitType.Em)

// ---------------------------------------------------------------------------
// Lightweight Theme-Aware Syntax Highlighter for Code Blocks
// ---------------------------------------------------------------------------

private val CODE_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "sealed", "data", "enum", "override",
    "private", "public", "internal", "protected", "return", "if", "else", "when", "for", "while",
    "do", "try", "catch", "finally", "throw", "import", "package", "suspend", "inline", "null",
    "true", "false", "this", "super", "new", "const", "let", "function", "async", "await",
    "export", "default", "from", "def", "elif", "lambda", "with", "as", "pass", "yield", "None",
    "True", "False", "and", "or", "not", "in", "is", "struct", "impl", "fn", "mut", "pub", "use",
    "match", "mod", "crate", "type", "static", "void", "int", "long", "float", "double", "bool",
    "boolean", "string", "char", "auto", "select", "where", "insert", "update", "delete", "create",
    "table", "echo", "export", "fi", "then", "done", "esac", "case", "local", "sudo", "apt",
)

private val CODE_TOKEN_RE = Regex(
    """(//[^\n]*|#[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b\d+(?:\.\d+)?\b|\b[A-Za-z_][A-Za-z0-9_]*\b)""",
)

private fun highlightCode(code: String, lang: String, isLight: Boolean, baseColor: Color): AnnotatedString {
    val normLang = lang.lowercase()
    val commentColor = if (isLight) Color(0xFF6A737D) else Color(0xFF8B949E)
    val stringColor = if (isLight) Color(0xFF0A7E3E) else Color(0xFF7EE787)
    val keywordColor = if (isLight) Color(0xFF7C3AED) else Color(0xFFD2A8FF)
    val numberColor = if (isLight) Color(0xFFB45309) else Color(0xFF79C0FF)
    val diffAddColor = if (isLight) Color(0xFF15803D) else Color(0xFF7EE787)
    val diffDelColor = if (isLight) Color(0xFFB91C1C) else Color(0xFFFFA198)

    if (normLang == "diff" || normLang == "patch") {
        return buildAnnotatedString {
            val lines = code.split('\n')
            lines.forEachIndexed { idx, line ->
                val color = when {
                    line.startsWith("+") && !line.startsWith("+++") -> diffAddColor
                    line.startsWith("-") && !line.startsWith("---") -> diffDelColor
                    line.startsWith("@@") -> keywordColor
                    else -> baseColor
                }
                withStyle(SpanStyle(color = color)) { append(line) }
                if (idx < lines.lastIndex) append('\n')
            }
        }
    }

    val hashComments = normLang in setOf("py", "python", "sh", "bash", "shell", "zsh", "yaml", "yml", "toml", "rb", "ruby", "r", "")
    return buildAnnotatedString {
        var last = 0
        for (m in CODE_TOKEN_RE.findAll(code)) {
            if (m.range.first > last) {
                append(code.substring(last, m.range.first))
            }
            val tok = m.value
            val color = when {
                tok.startsWith("//") || tok.startsWith("/*") -> commentColor
                tok.startsWith("#") -> if (hashComments) commentColor else null
                tok.startsWith("\"") || tok.startsWith("'") -> stringColor
                tok[0].isDigit() -> numberColor
                tok in CODE_KEYWORDS -> keywordColor
                else -> null
            }
            if (color != null) {
                withStyle(SpanStyle(color = color)) { append(tok) }
            } else {
                append(tok)
            }
            last = m.range.last + 1
        }
        if (last < code.length) {
            append(code.substring(last))
        }
    }
}

// ---------------------------------------------------------------------------
// Compose Rich Markdown Renderer
// ---------------------------------------------------------------------------

@Composable
fun RichMarkdownContent(
    content: String,
    onRunInTerminal: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val blocks = remember(content) { parseMarkdownBlocks(content) }
    val palette = remember(cs) {
        InlineStylePalette(
            codeBg = cs.surfaceContainerHighest.copy(alpha = if (cs.isLight) 0.9f else 0.85f),
            codeFg = cs.primary,
            linkColor = cs.primary,
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        blocks.forEach { block ->
            MarkdownBlockView(
                block = block,
                palette = palette,
                onRunInTerminal = onRunInTerminal,
            )
        }
    }
}

@Composable
private fun MarkdownBlockView(
    block: MdBlock,
    palette: InlineStylePalette,
    onRunInTerminal: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val fontScale = LocalFontScale.current
    val bodyStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = (15.5f * fontScale).sp,
        lineHeight = (23.5f * fontScale).sp,
    )

    when (block) {
        is MdBlock.Heading -> {
            val (sizeSp, lineSp, topPad) = when (block.level) {
                1 -> Triple(21f, 28f, 6.dp)
                2 -> Triple(18.5f, 25f, 6.dp)
                3 -> Triple(16.5f, 23f, 4.dp)
                else -> Triple(15.5f, 22f, 2.dp)
            }
            val annotated = remember(block.text, palette) {
                buildInlineAnnotatedString(block.text, palette)
            }
            SelectionContainer {
                Text(
                    text = annotated,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = (sizeSp * fontScale).sp,
                        lineHeight = (lineSp * fontScale).sp,
                        fontWeight = if (block.level <= 2) FontWeight.Bold else FontWeight.SemiBold,
                    ),
                    color = cs.onSurface,
                    modifier = Modifier.padding(top = topPad),
                )
            }
        }

        is MdBlock.Paragraph -> {
            val annotated = remember(block.text, palette) {
                buildInlineAnnotatedString(block.text, palette)
            }
            SelectionContainer {
                Text(
                    text = annotated,
                    style = bodyStyle,
                    color = cs.onSurface,
                )
            }
        }

        is MdBlock.Divider -> {
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                thickness = 1.dp,
                color = cs.outlineVariant.copy(alpha = 0.55f),
            )
        }

        is MdBlock.Quote -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp, topStart = 4.dp, bottomStart = 4.dp))
                    .background(cs.surfaceContainerLow.copy(alpha = 0.85f))
                    .drawBehind {
                        drawRect(
                            color = cs.primary.copy(alpha = 0.7f),
                            topLeft = Offset.Zero,
                            size = Size(3.dp.toPx(), size.height),
                        )
                    }
                    .padding(start = 14.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    block.blocks.forEach { inner ->
                        MarkdownBlockView(inner, palette, onRunInTerminal)
                    }
                }
            }
        }

        is MdBlock.BulletList -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                block.items.forEach { item ->
                    val annotated = remember(item.text, palette) {
                        buildInlineAnnotatedString(item.text, palette)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (item.indent * 14).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        if (item.checked != null) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 4.dp, end = 8.dp)
                                    .size(16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (item.checked) {
                                    Icon(
                                        Sym.CheckCircleFilled,
                                        contentDescription = "Done",
                                        tint = Safe,
                                        modifier = Modifier.size(16.dp),
                                    )
                                } else {
                                    Box(
                                        Modifier
                                            .size(14.dp)
                                            .border(1.5.dp, cs.onSurfaceVariant.copy(alpha = 0.6f), CircleShape),
                                    )
                                }
                            }
                        } else {
                            val marker = when (item.indent % 3) {
                                0 -> "•"
                                1 -> "◦"
                                else -> "▪"
                            }
                            Text(
                                text = marker,
                                style = bodyStyle.copy(fontWeight = FontWeight.Bold),
                                color = cs.primary.copy(alpha = 0.85f),
                                modifier = Modifier.width(18.dp),
                            )
                        }
                        SelectionContainer(Modifier.weight(1f)) {
                            Text(
                                text = annotated,
                                style = bodyStyle.copy(
                                    textDecoration = if (item.checked == true) TextDecoration.LineThrough else null,
                                ),
                                color = if (item.checked == true) cs.onSurfaceVariant else cs.onSurface,
                            )
                        }
                    }
                }
            }
        }

        is MdBlock.OrderedList -> {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                block.items.forEachIndexed { idx, item ->
                    val annotated = remember(item.text, palette) {
                        buildInlineAnnotatedString(item.text, palette)
                    }
                    val numLabel = "${item.number ?: (idx + 1)}."
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (item.indent * 14).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = numLabel,
                            style = bodyStyle.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.primary.copy(alpha = 0.9f),
                            modifier = Modifier.widthIn(min = 24.dp).padding(end = 6.dp),
                        )
                        SelectionContainer(Modifier.weight(1f)) {
                            Text(
                                text = annotated,
                                style = bodyStyle,
                                color = cs.onSurface,
                            )
                        }
                    }
                }
            }
        }

        is MdBlock.Table -> {
            MarkdownTableCard(table = block, palette = palette)
        }

        is MdBlock.CodeBlock -> {
            MarkdownCodeCard(block = block, onRunInTerminal = onRunInTerminal)
        }
    }
}

private class TableGeometry {
    var colWidths: IntArray = IntArray(0)
    var rowHeights: IntArray = IntArray(0)
    var dividerPx: Int = 1
}

@Composable
private fun MarkdownTableCard(
    table: MdBlock.Table,
    palette: InlineStylePalette,
) {
    val cs = MaterialTheme.colorScheme
    val fontScale = LocalFontScale.current
    val numCols = table.headers.size
    if (numCols == 0) return

    val headerBg = cs.surfaceContainerHigh
    val stripeBg = cs.surfaceContainerLowest.copy(alpha = 0.5f)
    val dividerColor = cs.outlineVariant.copy(alpha = 0.45f)
    val colDividerColor = cs.outlineVariant.copy(alpha = 0.25f)
    val headerStyle = MaterialTheme.typography.labelLarge.copy(
        fontSize = (13.5f * fontScale).sp,
        lineHeight = (19f * fontScale).sp,
        fontWeight = FontWeight.SemiBold,
    )
    val cellStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = (13.5f * fontScale).sp,
        lineHeight = (20f * fontScale).sp,
    )

    val totalRows = 1 + table.rows.size
    val geom = remember(table) { TableGeometry() }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, dividerColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val viewportWidthPx = constraints.maxWidth
            Box(Modifier.horizontalScroll(rememberScrollState())) {
                Layout(
                    content = {
                        // Header cells
                        table.headers.forEachIndexed { colIdx, text ->
                            val align = table.alignments.getOrElse(colIdx) { TableAlign.LEFT }
                            val annotated = remember(text, palette) {
                                buildInlineAnnotatedString(text, palette)
                            }
                            SelectionContainer {
                                Text(
                                    text = annotated,
                                    style = headerStyle,
                                    color = cs.onSurface,
                                    textAlign = align.toTextAlign(),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                )
                            }
                        }
                        // Body cells
                        table.rows.forEach { row ->
                            row.forEachIndexed { colIdx, text ->
                                val align = table.alignments.getOrElse(colIdx) { TableAlign.LEFT }
                                val annotated = remember(text, palette) {
                                    buildInlineAnnotatedString(text, palette)
                                }
                                SelectionContainer {
                                    Text(
                                        text = annotated,
                                        style = cellStyle,
                                        color = cs.onSurface.copy(alpha = 0.94f),
                                        textAlign = align.toTextAlign(),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    )
                                }
                            }
                        }
                    },
                    modifier = Modifier.drawBehind {
                        val rows = geom.rowHeights
                        val cols = geom.colWidths
                        val div = geom.dividerPx.toFloat()
                        if (rows.isEmpty() || cols.isEmpty()) return@drawBehind

                        var y = 0f
                        for (r in rows.indices) {
                            val h = rows[r].toFloat()
                            if (r == 0) {
                                drawRect(headerBg, Offset(0f, y), Size(size.width, h))
                            } else if (r % 2 == 0) {
                                drawRect(stripeBg, Offset(0f, y), Size(size.width, h))
                            }
                            y += h
                            if (r < rows.lastIndex) {
                                drawRect(dividerColor, Offset(0f, y), Size(size.width, div))
                                y += div
                            }
                        }

                        var x = 0f
                        for (c in 0 until cols.lastIndex) {
                            x += cols[c].toFloat()
                            drawRect(colDividerColor, Offset(x, 0f), Size(div, size.height))
                        }
                    },
                ) { measurables, _ ->
                    val minColPx = 72.dp.roundToPx()
                    val maxColPx = 240.dp.roundToPx()
                    val dividerPx = 1.dp.roundToPx().coerceAtLeast(1)

                    // 1. Compute natural width per column via maxIntrinsicWidth
                    val colWidths = IntArray(numCols) { minColPx }
                    for (r in 0 until totalRows) {
                        for (c in 0 until numCols) {
                            val idx = r * numCols + c
                            if (idx < measurables.size) {
                                val natural = measurables[idx].maxIntrinsicWidth(Constraints.Infinity)
                                colWidths[c] = max(colWidths[c], natural.coerceIn(minColPx, maxColPx))
                            }
                        }
                    }

                    // 2. If table is narrower than viewport, expand columns proportionally to fill cleanly
                    val rawTotalW = colWidths.sum()
                    if (viewportWidthPx in 1..100_000 && rawTotalW < viewportWidthPx && rawTotalW > 0) {
                        val extra = viewportWidthPx - rawTotalW
                        var distributed = 0
                        for (c in 0 until numCols) {
                            val share = if (c == numCols - 1) {
                                extra - distributed
                            } else {
                                ((colWidths[c].toFloat() / rawTotalW) * extra).roundToInt()
                            }
                            colWidths[c] += share
                            distributed += share
                        }
                    }

                    // 3. Measure every cell ONCE with its exact column width
                    val placeables = Array(totalRows) { r ->
                        Array(numCols) { c ->
                            val idx = r * numCols + c
                            val w = colWidths[c]
                            measurables[idx].measure(Constraints(minWidth = w, maxWidth = w))
                        }
                    }

                    // 4. Compute row heights & total table size
                    val rowHeights = IntArray(totalRows) { r ->
                        var h = 0
                        for (c in 0 until numCols) {
                            h = max(h, placeables[r][c].height)
                        }
                        h
                    }
                    geom.colWidths = colWidths
                    geom.rowHeights = rowHeights
                    geom.dividerPx = dividerPx

                    val totalW = colWidths.sum()
                    val totalH = rowHeights.sum() + (totalRows - 1).coerceAtLeast(0) * dividerPx

                    layout(totalW, totalH) {
                        var y = 0
                        for (r in 0 until totalRows) {
                            var x = 0
                            for (c in 0 until numCols) {
                                placeables[r][c].placeRelative(x, y)
                                x += colWidths[c]
                            }
                            y += rowHeights[r] + dividerPx
                        }
                    }
                }
            }
        }
    }
}

private fun TableAlign.toTextAlign(): TextAlign = when (this) {
    TableAlign.LEFT -> TextAlign.Start
    TableAlign.CENTER -> TextAlign.Center
    TableAlign.RIGHT -> TextAlign.End
}

@Composable
private fun MarkdownCodeCard(
    block: MdBlock.CodeBlock,
    onRunInTerminal: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val vm = LocalVm.current
    val clipboard = LocalClipboardManager.current
    var copied by remember(block.code) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }

    val highlighted = remember(block.code, block.lang, cs.isLight, cs.onSurface) {
        highlightCode(block.code, block.lang, cs.isLight, cs.onSurface)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cs.surfaceContainerLowest,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(cs.surfaceContainer)
                    .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = block.lang.ifBlank { "code" },
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (block.lang.lowercase() in setOf("sh", "bash", "shell", "zsh", "")) {
                    TextButton(
                        onClick = { onRunInTerminal(block.code) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp),
                    ) {
                        Icon(Sym.PlayArrow, null, Modifier.size(14.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Run", style = MaterialTheme.typography.labelSmall)
                    }
                }
                TextButton(
                    onClick = {
                        vm?.haptic(H.SELECTION)
                        clipboard.setText(AnnotatedString(block.code))
                        copied = true
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(28.dp),
                ) {
                    Icon(
                        if (copied) Sym.Check else Sym.ContentCopy,
                        null,
                        Modifier.size(14.dp),
                        tint = if (copied) Safe else cs.primary,
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        if (copied) "Copied" else "Copy",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (copied) Safe else cs.primary,
                    )
                }
            }
            SelectionContainer {
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                    ),
                    color = cs.onSurface,
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(12.dp),
                )
            }
        }
    }
}
