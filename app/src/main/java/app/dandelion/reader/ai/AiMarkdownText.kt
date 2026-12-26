package app.dandelion.reader.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.i18n.t
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.LocalAppPalette
import app.dandelion.reader.ui.Symbols
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class TableAlign { START, CENTER, END }

internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class MathBlock(val latex: String) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class ListItem(val marker: String, val text: String, val indentLevel: Int = 0, val checked: Boolean? = null) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Table(val headers: List<String>, val alignments: List<TableAlign>, val rows: List<List<String>>) : MdBlock
    data object Divider : MdBlock
}

internal fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    if (raw.isBlank()) return emptyList()
    val blocks = ArrayList<MdBlock>()
    val lines = raw.replace("\r\n", "\n").split('\n')
    var i = 0
    val para = StringBuilder()

    fun flushPara() {
        val text = para.toString().trim()
        if (text.isNotEmpty()) blocks += MdBlock.Paragraph(text)
        para.clear()
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // Fenced code block ```lang ... ``` or ~~~lang ... ~~~
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            flushPara()
            val fence = if (trimmed.startsWith("```")) "```" else "~~~"
            val lang = trimmed.removePrefix(fence).trim()
            val codeBuf = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                codeBuf.append(lines[i])
                i++
            }
            if (lang.equals("math", ignoreCase = true)) {
                blocks += MdBlock.MathBlock(codeBuf.toString().trim())
            } else {
                blocks += MdBlock.CodeBlock(lang, codeBuf.toString())
            }
            if (i < lines.size) i++
            continue
        }

        // Display LaTeX block $$...$$ (single-line or multi-line)
        if (trimmed.startsWith("$$")) {
            flushPara()
            val afterOpen = trimmed.removePrefix("$$")
            val closingSameLine = afterOpen.indexOf("$$")
            if (closingSameLine >= 0 && afterOpen.substring(closingSameLine + 2).isBlank()) {
                val expr = afterOpen.substring(0, closingSameLine).trim()
                if (expr.isNotEmpty()) blocks += MdBlock.MathBlock(expr)
                i++
                continue
            }
            val mathBuf = StringBuilder()
            if (afterOpen.isNotBlank()) mathBuf.append(afterOpen)
            i++
            while (i < lines.size) {
                val cur = lines[i]
                val closeIdx = cur.indexOf("$$")
                if (closeIdx >= 0) {
                    val before = cur.substring(0, closeIdx)
                    if (before.isNotBlank()) {
                        if (mathBuf.isNotEmpty()) mathBuf.append('\n')
                        mathBuf.append(before)
                    }
                    i++
                    break
                } else {
                    if (mathBuf.isNotEmpty()) mathBuf.append('\n')
                    mathBuf.append(cur)
                    i++
                }
            }
            val expr = mathBuf.toString().trim()
            if (expr.isNotEmpty()) blocks += MdBlock.MathBlock(expr)
            continue
        }

        // Display LaTeX block \[...\] (single-line or multi-line)
        if (trimmed.startsWith("\\[")) {
            flushPara()
            val afterOpen = trimmed.removePrefix("\\[")
            val closingSameLine = afterOpen.indexOf("\\]")
            if (closingSameLine >= 0 && afterOpen.substring(closingSameLine + 2).isBlank()) {
                val expr = afterOpen.substring(0, closingSameLine).trim()
                if (expr.isNotEmpty()) blocks += MdBlock.MathBlock(expr)
                i++
                continue
            }
            val mathBuf = StringBuilder()
            if (afterOpen.isNotBlank()) mathBuf.append(afterOpen)
            i++
            while (i < lines.size) {
                val cur = lines[i]
                val closeIdx = cur.indexOf("\\]")
                if (closeIdx >= 0) {
                    val before = cur.substring(0, closeIdx)
                    if (before.isNotBlank()) {
                        if (mathBuf.isNotEmpty()) mathBuf.append('\n')
                        mathBuf.append(before)
                    }
                    i++
                    break
                } else {
                    if (mathBuf.isNotEmpty()) mathBuf.append('\n')
                    mathBuf.append(cur)
                    i++
                }
            }
            val expr = mathBuf.toString().trim()
            if (expr.isNotEmpty()) blocks += MdBlock.MathBlock(expr)
            continue
        }

        if (trimmed.isEmpty()) {
            flushPara()
            i++
            continue
        }

        if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
            flushPara()
            blocks += MdBlock.Divider
            i++
            continue
        }

        // Headings #..######
        val headingMatch = Regex("^(#{1,6})\\s+(.+)$").matchEntire(trimmed)
        if (headingMatch != null) {
            flushPara()
            blocks += MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2].trim())
            i++
            continue
        }

        // Markdown table: header row followed by |---| alignment row
        if ('|' in trimmed && i + 1 < lines.size && isTableSeparatorLine(lines[i + 1])) {
            flushPara()
            val headers = splitTableRow(trimmed)
            val alignments = parseTableAlignments(lines[i + 1], headers.size)
            val rows = ArrayList<List<String>>()
            i += 2
            while (i < lines.size) {
                val rowTrim = lines[i].trim()
                if (rowTrim.isEmpty() || '|' !in rowTrim) break
                rows += splitTableRow(rowTrim)
                i++
            }
            blocks += MdBlock.Table(headers, alignments, rows)
            continue
        }

        // Blockquotes > ...
        if (trimmed.startsWith(">")) {
            flushPara()
            val quoteBuf = StringBuilder()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                if (quoteBuf.isNotEmpty()) quoteBuf.append('\n')
                quoteBuf.append(lines[i].trim().removePrefix(">").trimStart())
                i++
            }
            blocks += MdBlock.Quote(quoteBuf.toString())
            continue
        }

        // Task list item - [x] / - [ ]
        val indentSpaces = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val indentLevel = (indentSpaces / 2).coerceAtMost(3)
        val taskMatch = Regex("^[-*+]\\s+\\[([ xX])]\\s+(.+)$").matchEntire(trimmed)
        if (taskMatch != null) {
            flushPara()
            val checked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
            blocks += MdBlock.ListItem(
                marker = if (checked) "✓" else "○",
                text = taskMatch.groupValues[2],
                indentLevel = indentLevel,
                checked = checked,
            )
            i++
            continue
        }

        // Bullet list item
        val bulletMatch = Regex("^[-*+•]\\s+(.+)$").matchEntire(trimmed)
        if (bulletMatch != null) {
            flushPara()
            blocks += MdBlock.ListItem(
                marker = if (indentLevel > 0) "◦" else "•",
                text = bulletMatch.groupValues[1],
                indentLevel = indentLevel,
            )
            i++
            continue
        }

        // Ordered list item
        val orderedMatch = Regex("^(\\d+\\.)\\s+(.+)$").matchEntire(trimmed)
        if (orderedMatch != null) {
            flushPara()
            blocks += MdBlock.ListItem(
                marker = orderedMatch.groupValues[1],
                text = orderedMatch.groupValues[2],
                indentLevel = indentLevel,
            )
            i++
            continue
        }

        if (para.isNotEmpty()) para.append('\n')
        para.append(line)
        i++
    }
    flushPara()
    return blocks
}

private fun isTableSeparatorLine(line: String): Boolean {
    val trimmed = line.trim()
    if ('|' !in trimmed && '-' !in trimmed) return false
    val cells = splitTableRow(trimmed)
    return cells.isNotEmpty() && cells.all { Regex("^:?-{2,}:?$").matches(it) }
}

private fun splitTableRow(line: String): List<String> {
    var s = line.trim()
    if (s.startsWith("|")) s = s.substring(1)
    if (s.endsWith("|") && !s.endsWith("\\|")) s = s.dropLast(1)
    val cells = ArrayList<String>()
    val cur = StringBuilder()
    var i = 0
    while (i < s.length) {
        if (s[i] == '\\' && i + 1 < s.length && s[i + 1] == '|') {
            cur.append('|')
            i += 2
        } else if (s[i] == '|') {
            cells += cur.toString().trim()
            cur.clear()
            i++
        } else {
            cur.append(s[i])
            i++
        }
    }
    cells += cur.toString().trim()
    return cells
}

private fun parseTableAlignments(sepLine: String, count: Int): List<TableAlign> {
    val cells = splitTableRow(sepLine)
    return List(count) { idx ->
        val c = cells.getOrNull(idx).orEmpty()
        when {
            c.startsWith(":") && c.endsWith(":") -> TableAlign.CENTER
            c.endsWith(":") -> TableAlign.END
            else -> TableAlign.START
        }
    }
}

internal data class RichInlineText(
    val text: AnnotatedString,
    val inlineContent: Map<String, InlineTextContent>,
)

/**
 * Finds the matching closing `$` for an inline math expression starting at [openIdx].
 * Rejects financial prose like `$5 and $10` by forbidding leading/trailing space and
 * forbidding a closing `$` immediately followed by a digit.
 */
internal fun findInlineDollarClose(text: String, openIdx: Int): Int {
    val n = text.length
    if (openIdx + 1 >= n) return -1
    if (text[openIdx + 1].isWhitespace() || text[openIdx + 1] == '$') return -1
    var i = openIdx + 1
    while (i < n) {
        val c = text[i]
        if (c == '\\') {
            i += 2
            continue
        }
        if (c == '$') {
            val prev = text[i - 1]
            val next = if (i + 1 < n) text[i + 1] else null
            if (!prev.isWhitespace() && (next == null || !next.isDigit())) {
                return i
            }
            return -1
        }
        if (c == '\n') return -1
        i++
    }
    return -1
}

private fun buildRichInlineMarkdown(
    text: String,
    accent: Color,
    codeBg: Color,
    textColor: Color,
    baseFontSize: TextUnit,
): RichInlineText {
    val inlineContents = LinkedHashMap<String, InlineTextContent>()
    val annotated = buildAnnotatedString {
        appendInlineFormatted(
            text = text,
            accent = accent,
            codeBg = codeBg,
            textColor = textColor,
            baseFontSize = baseFontSize,
            inlineContents = inlineContents,
        )
    }
    return RichInlineText(annotated, inlineContents)
}

private fun AnnotatedString.Builder.appendInlineFormatted(
    text: String,
    accent: Color,
    codeBg: Color,
    textColor: Color,
    baseFontSize: TextUnit,
    inlineContents: MutableMap<String, InlineTextContent>,
) {
    var i = 0
    val n = text.length
    while (i < n) {
        // Escaped dollar or punctuation
        if (text[i] == '\\' && i + 1 < n && text[i + 1] in setOf('$', '*', '_', '`', '~')) {
            append(text[i + 1])
            i += 2
            continue
        }
        // Inline code `...`
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBg,
                        fontSize = (baseFontSize.value * 0.89f).sp,
                    ),
                )
                append(" ")
                append(text.substring(i + 1, end))
                append(" ")
                pop()
                i = end + 1
                continue
            }
        }
        // Inline LaTeX \( ... \)
        if (text[i] == '\\' && i + 1 < n && text[i + 1] == '(') {
            val end = text.indexOf("\\)", i + 2)
            if (end > i + 2) {
                appendInlineLatex(text.substring(i + 2, end), baseFontSize, textColor, inlineContents)
                i = end + 2
                continue
            }
        }
        // Inline display-ish $$...$$ embedded within a paragraph line
        if (text[i] == '$' && i + 1 < n && text[i + 1] == '$') {
            val end = text.indexOf("$$", i + 2)
            if (end > i + 2) {
                appendInlineLatex(text.substring(i + 2, end), baseFontSize, textColor, inlineContents)
                i = end + 2
                continue
            }
        }
        // Inline LaTeX $...$
        if (text[i] == '$') {
            val end = findInlineDollarClose(text, i)
            if (end > i + 1) {
                appendInlineLatex(text.substring(i + 1, end), baseFontSize, textColor, inlineContents)
                i = end + 1
                continue
            }
        }
        // Bold + Italic ***...***
        if (i + 2 < n && text[i] == '*' && text[i + 1] == '*' && text[i + 2] == '*') {
            val end = text.indexOf("***", i + 3)
            if (end > i + 3) {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic))
                appendInlineFormatted(text.substring(i + 3, end), accent, codeBg, textColor, baseFontSize, inlineContents)
                pop()
                i = end + 3
                continue
            }
        }
        // Bold **...**
        if (i + 1 < n && text[i] == '*' && text[i + 1] == '*') {
            val end = text.indexOf("**", i + 2)
            if (end > i + 2) {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                appendInlineFormatted(text.substring(i + 2, end), accent, codeBg, textColor, baseFontSize, inlineContents)
                pop()
                i = end + 2
                continue
            }
        }
        // Bold __...__
        if (i + 1 < n && text[i] == '_' && text[i + 1] == '_') {
            val end = text.indexOf("__", i + 2)
            if (end > i + 2) {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                appendInlineFormatted(text.substring(i + 2, end), accent, codeBg, textColor, baseFontSize, inlineContents)
                pop()
                i = end + 2
                continue
            }
        }
        // Strikethrough ~~...~~
        if (i + 1 < n && text[i] == '~' && text[i + 1] == '~') {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                appendInlineFormatted(text.substring(i + 2, end), accent, codeBg, textColor, baseFontSize, inlineContents)
                pop()
                i = end + 2
                continue
            }
        }
        // Markdown link [label](url)
        if (text[i] == '[') {
            val closeBracket = text.indexOf(']', i + 1)
            if (closeBracket > i + 1 && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
                val closeParen = text.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val label = text.substring(i + 1, closeBracket)
                    pushStyle(SpanStyle(color = accent, textDecoration = TextDecoration.Underline))
                    append(label)
                    pop()
                    i = closeParen + 1
                    continue
                }
            }
        }
        // Italic *...*
        if (text[i] == '*' && i + 1 < n && !text[i + 1].isWhitespace() && text[i + 1] != '*') {
            val end = text.indexOf('*', i + 1)
            if (end > i + 1 && !text[end - 1].isWhitespace()) {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                appendInlineFormatted(text.substring(i + 1, end), accent, codeBg, textColor, baseFontSize, inlineContents)
                pop()
                i = end + 1
                continue
            }
        }
        // Italic _..._ on word boundary
        if (text[i] == '_' && (i == 0 || !text[i - 1].isLetterOrDigit()) && i + 1 < n && !text[i + 1].isWhitespace() && text[i + 1] != '_') {
            val end = text.indexOf('_', i + 1)
            if (end > i + 1 && !text[end - 1].isWhitespace() && (end + 1 == n || !text[end + 1].isLetterOrDigit())) {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                appendInlineFormatted(text.substring(i + 1, end), accent, codeBg, textColor, baseFontSize, inlineContents)
                pop()
                i = end + 1
                continue
            }
        }
        append(text[i])
        i++
    }
}

internal data class CodeSyntaxPalette(
    val keyword: Color,
    val string: Color,
    val comment: Color,
    val number: Color,
    val type: Color,
    val function: Color,
    val base: Color,
)

private val CODE_KEYWORDS: Set<String> = setOf(
    // Python
    "def", "class", "return", "if", "elif", "else", "for", "while", "break", "continue",
    "pass", "import", "from", "as", "try", "except", "finally", "raise", "with", "yield",
    "lambda", "async", "await", "and", "or", "not", "in", "is", "None", "True", "False",
    "global", "nonlocal", "assert", "del", "match", "case",
    // Kotlin / Java / Swift / Rust / Go / JS / TS / C / C++
    "fun", "val", "var", "object", "interface", "sealed", "data", "override", "private",
    "public", "protected", "internal", "companion", "suspend", "inline", "when", "null",
    "true", "false", "this", "super", "new", "void", "static", "final", "abstract",
    "extends", "implements", "throws", "throw", "catch", "switch", "default", "do",
    "function", "const", "let", "export", "typeof", "instanceof", "enum", "struct",
    "impl", "trait", "fn", "pub", "mut", "ref", "use", "mod", "crate", "package", "func",
    "defer", "go", "chan", "select", "type", "sizeof", "typedef", "include", "define",
    // SQL / Bash
    "SELECT", "FROM", "WHERE", "JOIN", "LEFT", "RIGHT", "INNER", "GROUP", "ORDER", "BY",
    "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE", "CREATE", "TABLE", "INDEX",
    "LIMIT", "HAVING", "DISTINCT", "AND", "OR", "NOT", "NULL", "AS", "ON", "UNION",
    "fi", "then", "done", "esac", "echo", "export", "local",
)

internal fun highlightCode(
    code: String,
    language: String,
    palette: CodeSyntaxPalette,
): AnnotatedString = buildAnnotatedString {
    val lang = language.lowercase().trim()
    val hashComments = lang in setOf("py", "python", "sh", "bash", "zsh", "shell", "yaml", "yml", "rb", "ruby", "r", "toml")
    val slashComments = lang !in setOf("py", "python", "sql", "tex", "latex")
    val dashComments = lang == "sql"
    val percentComments = lang in setOf("tex", "latex")
    val isJson = lang == "json"

    val n = code.length
    var i = 0
    while (i < n) {
        val c = code[i]

        // Line comments
        if ((hashComments && c == '#') ||
            (percentComments && c == '%') ||
            (slashComments && c == '/' && i + 1 < n && code[i + 1] == '/') ||
            (dashComments && c == '-' && i + 1 < n && code[i + 1] == '-')
        ) {
            val end = code.indexOf('\n', i).let { if (it < 0) n else it }
            pushStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic))
            append(code.substring(i, end))
            pop()
            i = end
            continue
        }

        // Block comments /* ... */
        if (slashComments && c == '/' && i + 1 < n && code[i + 1] == '*') {
            val end = code.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
            pushStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic))
            append(code.substring(i, end))
            pop()
            i = end
            continue
        }

        // Triple-quoted Python / Kotlin strings
        if ((c == '"' || c == '\'') && i + 2 < n && code[i + 1] == c && code[i + 2] == c) {
            val delim = "$c$c$c"
            val end = code.indexOf(delim, i + 3).let { if (it < 0) n else it + 3 }
            pushStyle(SpanStyle(color = palette.string))
            append(code.substring(i, end))
            pop()
            i = end
            continue
        }

        // Single/double-quoted strings & backtick templates
        if (c == '"' || c == '\'' || c == '`') {
            var j = i + 1
            while (j < n) {
                if (code[j] == '\\' && j + 1 < n) {
                    j += 2
                    continue
                }
                if (code[j] == c) {
                    j++
                    break
                }
                if (code[j] == '\n' && c != '`') break
                j++
            }
            val token = code.substring(i, j)
            val isJsonKey = isJson && c == '"' && run {
                var k = j
                while (k < n && code[k] == ' ') k++
                k < n && code[k] == ':'
            }
            pushStyle(SpanStyle(color = if (isJsonKey) palette.type else palette.string))
            append(token)
            pop()
            i = j
            continue
        }

        // Decorators / annotations @Name or LaTeX \command
        if ((c == '@' || (percentComments && c == '\\')) && i + 1 < n && code[i + 1].isLetter()) {
            var j = i + 2
            while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
            pushStyle(SpanStyle(color = palette.keyword))
            append(code.substring(i, j))
            pop()
            i = j
            continue
        }

        // Numbers (hex, float, scientific)
        if (c.isDigit() && (i == 0 || (!code[i - 1].isLetterOrDigit() && code[i - 1] != '_'))) {
            var j = i + 1
            while (j < n && (code[j].isLetterOrDigit() || code[j] == '.' || code[j] == '_')) j++
            pushStyle(SpanStyle(color = palette.number))
            append(code.substring(i, j))
            pop()
            i = j
            continue
        }

        // Identifiers, keywords, types, function calls
        if (c.isLetter() || c == '_') {
            var j = i + 1
            while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
            val word = code.substring(i, j)
            val isCall = j < n && code[j] == '('
            val color = when {
                word in CODE_KEYWORDS -> palette.keyword
                word[0].isUpperCase() && word.any { it.isLowerCase() } -> palette.type
                isCall -> palette.function
                else -> null
            }
            if (color != null) {
                pushStyle(
                    SpanStyle(
                        color = color,
                        fontWeight = if (word in CODE_KEYWORDS) FontWeight.Medium else FontWeight.Normal,
                    ),
                )
                append(word)
                pop()
            } else {
                append(word)
            }
            i = j
            continue
        }

        append(c)
        i++
    }
}

/**
 * Editorial Markdown, LaTeX, and syntax-highlighted codeblock renderer shared across Android and Desktop.
 */
@Composable
fun AiMarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = Ink.Text,
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val palette = LocalAppPalette.current
    val accent = Ink.Accent
    val codeBg = Ink.Raised.copy(alpha = 0.85f)
    val syntaxPalette = remember(palette) {
        if (palette.isLight) {
            CodeSyntaxPalette(
                keyword = Color(0xFF2B6B54),
                string = Color(0xFF9A5B13),
                comment = palette.muted.copy(alpha = 0.85f),
                number = Color(0xFF6B4EA0),
                type = Color(0xFF1F5F8B),
                function = Color(0xFF2A587A),
                base = palette.text,
            )
        } else {
            CodeSyntaxPalette(
                keyword = palette.accent,
                string = palette.warm,
                comment = palette.muted.copy(alpha = 0.78f),
                number = Color(0xFFCBB6F2),
                type = Color(0xFF8CCAE8),
                function = Color(0xFFAED4C5),
                base = palette.text,
            )
        }
    }

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            for (block in blocks) {
                when (block) {
                    is MdBlock.Heading -> {
                        val (style, size) = when (block.level) {
                            1 -> MaterialTheme.typography.titleMedium to 16.sp
                            2 -> MaterialTheme.typography.titleSmall to 15.sp
                            else -> MaterialTheme.typography.bodyMedium to 14.sp
                        }
                        RichMarkdownTextLine(
                            text = block.text,
                            style = style.copy(fontWeight = FontWeight.SemiBold),
                            color = textColor,
                            baseFontSize = size,
                            accent = accent,
                            codeBg = codeBg,
                            modifier = Modifier.padding(top = if (block.level <= 2) 5.dp else 2.dp),
                        )
                    }

                    is MdBlock.Paragraph -> {
                        RichMarkdownTextLine(
                            text = block.text,
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                            color = textColor,
                            baseFontSize = 14.sp,
                            accent = accent,
                            codeBg = codeBg,
                        )
                    }

                    is MdBlock.MathBlock -> {
                        LatexFormulaBlock(
                            latex = block.latex,
                            textColor = textColor,
                            fontSize = 16.sp,
                        )
                    }

                    is MdBlock.ListItem -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = (4 + block.indentLevel * 14).dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text(
                                text = block.marker,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (block.checked == false) Ink.Muted else Ink.Accent,
                                fontWeight = FontWeight.Medium,
                            )
                            RichMarkdownTextLine(
                                text = block.text,
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                color = if (block.checked == true) textColor.copy(alpha = 0.72f) else textColor,
                                baseFontSize = 14.sp,
                                accent = accent,
                                codeBg = codeBg,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MdBlock.Quote -> {
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            Box(
                                modifier = Modifier
                                    .width(2.5.dp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Ink.Accent.copy(alpha = 0.65f)),
                            )
                            Spacer(Modifier.width(10.dp))
                            RichMarkdownTextLine(
                                text = block.text,
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp),
                                color = Ink.Muted,
                                baseFontSize = 13.sp,
                                accent = accent,
                                codeBg = codeBg,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    is MdBlock.Table -> {
                        MarkdownTableBlock(
                            table = block,
                            textColor = textColor,
                            accent = accent,
                            codeBg = codeBg,
                        )
                    }

                    is MdBlock.CodeBlock -> {
                        HighlightedCodeBlockCard(
                            language = block.language,
                            code = block.code,
                            syntaxPalette = syntaxPalette,
                        )
                    }

                    MdBlock.Divider -> {
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun RichMarkdownTextLine(
    text: String,
    style: TextStyle,
    color: Color,
    baseFontSize: TextUnit,
    accent: Color,
    codeBg: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign? = null,
) {
    val rich = remember(text, accent, codeBg, color, baseFontSize) {
        buildRichInlineMarkdown(
            text = text,
            accent = accent,
            codeBg = codeBg,
            textColor = color,
            baseFontSize = baseFontSize,
        )
    }
    Text(
        text = rich.text,
        inlineContent = rich.inlineContent,
        style = style,
        color = color,
        textAlign = textAlign,
        modifier = modifier,
    )
}

private fun estimateVisibleCellChars(raw: String): Int {
    val stripped = raw
        .replace(Regex("\\\\[a-zA-Z]+"), "X")
        .replace(Regex("[*$~`{}]"), "")
        .trim()
    return stripped.length
}

@Composable
private fun MarkdownTableBlock(
    table: MdBlock.Table,
    textColor: Color,
    accent: Color,
    codeBg: Color,
) {
    val colCount = maxOf(
        table.headers.size,
        table.rows.maxOfOrNull { it.size } ?: 0,
    )
    if (colCount == 0) return

    val colWeights = remember(table) {
        List(colCount) { c ->
            val headerLen = estimateVisibleCellChars(table.headers.getOrNull(c).orEmpty())
            val maxCellLen = table.rows.maxOfOrNull { estimateVisibleCellChars(it.getOrNull(c).orEmpty()) } ?: 0
            maxOf(headerLen, maxCellLen).coerceIn(5, 24).toFloat()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .border(0.75.dp, Ink.Line.copy(alpha = 0.65f), RoundedCornerShape(10.dp)),
    ) {
        val availWidth = maxWidth
        val naturalWidths = colWeights.map { chars -> (chars * 7.4f + 22f).dp.coerceIn(66.dp, 200.dp) }
        val totalNatural = naturalWidths.fold(0.dp) { acc, w -> acc + w }
        val fitsDirectly = colCount <= 4 && totalNatural <= availWidth + 44.dp
        val weightSum = colWeights.sum().coerceAtLeast(1f)
        val resolvedWidths = if (fitsDirectly) {
            val usable = (availWidth - 8.dp).coerceAtLeast(120.dp)
            colWeights.map { w -> usable * (w / weightSum) }
        } else {
            naturalWidths
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (!fitsDirectly) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
        ) {
            Column(modifier = if (fitsDirectly) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Max)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Ink.Raised.copy(alpha = 0.52f))
                        .padding(horizontal = 4.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (c in 0 until colCount) {
                        val cellAlign = when (table.alignments.getOrNull(c)) {
                            TableAlign.CENTER -> TextAlign.Center
                            TableAlign.END -> TextAlign.End
                            else -> TextAlign.Start
                        }
                        RichMarkdownTextLine(
                            text = table.headers.getOrNull(c).orEmpty(),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, lineHeight = 17.sp),
                            color = textColor,
                            baseFontSize = 12.sp,
                            accent = accent,
                            codeBg = codeBg,
                            textAlign = cellAlign,
                            modifier = Modifier.width(resolvedWidths[c]).padding(horizontal = 7.dp),
                        )
                    }
                }
                HorizontalDivider(color = Ink.Line.copy(alpha = 0.65f), thickness = 0.75.dp)
                table.rows.forEachIndexed { rowIdx, row ->
                    if (rowIdx > 0) {
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.35f), thickness = 0.5.dp)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (c in 0 until colCount) {
                            val cellAlign = when (table.alignments.getOrNull(c)) {
                                TableAlign.CENTER -> TextAlign.Center
                                TableAlign.END -> TextAlign.End
                                else -> TextAlign.Start
                            }
                            RichMarkdownTextLine(
                                text = row.getOrNull(c).orEmpty(),
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                                color = textColor.copy(alpha = 0.92f),
                                baseFontSize = 12.sp,
                                accent = accent,
                                codeBg = codeBg,
                                textAlign = cellAlign,
                                modifier = Modifier.width(resolvedWidths[c]).padding(horizontal = 7.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun HighlightedCodeBlockCard(
    language: String,
    code: String,
    syntaxPalette: CodeSyntaxPalette,
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copied by remember(code) { mutableStateOf(false) }
    val highlighted = remember(code, language, syntaxPalette) {
        highlightCode(code, language, syntaxPalette)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.Background.copy(alpha = 0.74f))
            .border(0.75.dp, Ink.Line.copy(alpha = 0.68f), RoundedCornerShape(12.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Ink.Raised.copy(alpha = 0.55f))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = language.ifBlank { "code" },
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = Ink.Muted,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                        scope.launch {
                            delay(1600L)
                            copied = false
                        }
                    }
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = if (copied) Symbols.Check else Symbols.Copy,
                    contentDescription = t("Copy code", "Copiar código"),
                    tint = if (copied) Ink.Accent else Ink.Muted,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = if (copied) t("Copied", "Copiado") else t("Copy", "Copiar"),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (copied) Ink.Accent else Ink.Muted,
                )
            }
        }
        HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = highlighted,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                ),
                color = syntaxPalette.base,
            )
        }
    }
}
