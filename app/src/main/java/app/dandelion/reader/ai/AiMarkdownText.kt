package app.dandelion.reader.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.i18n.t
import app.dandelion.reader.ui.Ink
import app.dandelion.reader.ui.Symbols

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class BulletItem(val marker: String, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data object Divider : MdBlock
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    if (raw.isBlank()) return emptyList()
    val blocks = ArrayList<MdBlock>()
    val lines = raw.replace("\r\n", "\n").split('\n')
    var i = 0
    val para = StringBuilder()

    fun flushPara() {
        val t = para.toString().trim()
        if (t.isNotEmpty()) blocks += MdBlock.Paragraph(t)
        para.clear()
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.startsWith("```")) {
            flushPara()
            val lang = trimmed.removePrefix("```").trim()
            val codeBuf = StringBuilder()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                codeBuf.append(lines[i])
                i++
            }
            blocks += MdBlock.CodeBlock(lang, codeBuf.toString())
            if (i < lines.size) i++ // consume closing ```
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

        val headingMatch = Regex("^(#{1,4})\\s+(.+)$").matchEntire(trimmed)
        if (headingMatch != null) {
            flushPara()
            blocks += MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2].trim())
            i++
            continue
        }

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

        val bulletMatch = Regex("^[-*•]\\s+(.+)$").matchEntire(trimmed)
        if (bulletMatch != null) {
            flushPara()
            blocks += MdBlock.BulletItem("•", bulletMatch.groupValues[1])
            i++
            continue
        }

        val orderedMatch = Regex("^(\\d+\\.)\\s+(.+)$").matchEntire(trimmed)
        if (orderedMatch != null) {
            flushPara()
            blocks += MdBlock.BulletItem(orderedMatch.groupValues[1], orderedMatch.groupValues[2])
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

private fun buildInlineMarkdown(
    text: String,
    accent: Color,
    codeBg: Color,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = text.length
    while (i < n) {
        // Inline code `...`
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBg,
                        fontSize = 12.5.sp,
                    ),
                )
                append(text.substring(i + 1, end))
                pop()
                i = end + 1
                continue
            }
        }
        // Bold **...**
        if (i + 1 < n && text[i] == '*' && text[i + 1] == '*') {
            val end = text.indexOf("**", i + 2)
            if (end > i + 2) {
                pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold))
                append(text.substring(i + 2, end))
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
        // Italic *...* (single asterisk not followed by space)
        if (text[i] == '*' && i + 1 < n && text[i + 1] != ' ' && text[i + 1] != '*') {
            val end = text.indexOf('*', i + 1)
            if (end > i + 1 && text[end - 1] != ' ') {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(text.substring(i + 1, end))
                pop()
                i = end + 1
                continue
            }
        }
        append(text[i])
        i++
    }
}

/**
 * Editorial Markdown renderer shared across Android and Desktop AI chat views.
 */
@Composable
fun AiMarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = Ink.Text,
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val accent = Ink.Accent
    val codeBg = Ink.Raised.copy(alpha = 0.85f)
    val clipboard = LocalClipboardManager.current

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (block in blocks) {
                when (block) {
                    is MdBlock.Heading -> {
                        val style = when (block.level) {
                            1 -> MaterialTheme.typography.titleMedium
                            2 -> MaterialTheme.typography.titleSmall
                            else -> MaterialTheme.typography.bodyMedium
                        }
                        Text(
                            text = buildInlineMarkdown(block.text, accent, codeBg),
                            style = style,
                            fontWeight = FontWeight.SemiBold,
                            color = textColor,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    is MdBlock.Paragraph -> {
                        Text(
                            text = buildInlineMarkdown(block.text, accent, codeBg),
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 21.sp,
                            color = textColor,
                        )
                    }
                    is MdBlock.BulletItem -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = block.marker,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Ink.Accent,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = buildInlineMarkdown(block.text, accent, codeBg),
                                style = MaterialTheme.typography.bodyMedium,
                                lineHeight = 21.sp,
                                color = textColor,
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
                            Text(
                                text = buildInlineMarkdown(block.text, accent, codeBg),
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 19.sp,
                                color = Ink.Muted,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    is MdBlock.CodeBlock -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Ink.Background.copy(alpha = 0.72f))
                                .border(0.75.dp, Ink.Line.copy(alpha = 0.7f), RoundedCornerShape(12.dp)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Ink.Raised.copy(alpha = 0.6f))
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = block.language.ifBlank { "code" },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = Ink.Muted,
                                    modifier = Modifier.weight(1f),
                                )
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { clipboard.setText(AnnotatedString(block.code)) }
                                        .padding(horizontal = 6.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Symbols.Copy, t("Copy code", "Copiar código"), tint = Ink.Muted, modifier = Modifier.size(12.dp))
                                    Text(t("Copy", "Copiar"), style = MaterialTheme.typography.labelSmall, color = Ink.Muted)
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
                                    text = block.code,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp,
                                    ),
                                    color = Ink.Text,
                                )
                            }
                        }
                    }
                    MdBlock.Divider -> {
                        HorizontalDivider(color = Ink.Line.copy(alpha = 0.5f), thickness = 0.5.dp)
                    }
                }
            }
        }
    }
}
