package app.dandelion.reader.epub

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.PageTheme
import app.dandelion.reader.data.PdfHighlightColors
import app.dandelion.reader.data.PdfHighlightEntity
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class EpubFontFamily(val label: String, val composeFamily: FontFamily) {
    SERIF("Serif", FontFamily.Serif),
    SANS("Sans-serif", FontFamily.SansSerif),
    MONO("Monospace", FontFamily.Monospace);

    companion object {
        fun fromStored(raw: String?): EpubFontFamily =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: SERIF
    }
}

data class EpubTypography(
    val fontFamily: EpubFontFamily = EpubFontFamily.SERIF,
    val customFontFamily: FontFamily? = null,
    val customFontKey: String? = null,
    val fontSizeSp: Float = 18f,
    val lineHeightMultiplier: Float = 1.55f,
    val marginLevel: Int = 1, // 0 = Compact, 1 = Comfortable, 2 = Wide
    val justify: Boolean = true,
) {
    val resolvedFontFamily: FontFamily get() = customFontFamily ?: fontFamily.composeFamily
    val clampedFontSizeSp: Float get() = fontSizeSp.coerceIn(13f, 32f)
    val clampedLineHeight: Float get() = lineHeightMultiplier.coerceIn(1.2f, 2.1f)
    val clampedMarginLevel: Int get() = marginLevel.coerceIn(0, 2)
}

data class EpubThemePalette(
    val backdrop: Color,
    val pageBackground: Color,
    val text: Color,
    val mutedText: Color,
    val link: Color,
    val rule: Color,
    val codeBackground: Color,
    val quoteBar: Color,
    val highlight: Color,
)

object EpubThemeColors {
    fun palette(theme: PageTheme): EpubThemePalette = when (theme) {
        PageTheme.ORIGINAL -> EpubThemePalette(
            backdrop = Color(0xFFEBEAE4),
            pageBackground = Color(0xFFFAF9F5),
            text = Color(0xFF1D1F1E),
            mutedText = Color(0xFF5D6460),
            link = Color(0xFF2B6B4F),
            rule = Color(0xFFD5D2C8),
            codeBackground = Color(0xFFF0EFE9),
            quoteBar = Color(0xFF7B9B85),
            highlight = Color(0x55E5B84B),
        )
        PageTheme.SEPIA -> EpubThemePalette(
            backdrop = Color(0xFFE6D8BC),
            pageBackground = Color(0xFFF5E8CC),
            text = Color(0xFF342718),
            mutedText = Color(0xFF6B5942),
            link = Color(0xFF6E4720),
            rule = Color(0xFFD6C29C),
            codeBackground = Color(0xFFEBDCBC),
            quoteBar = Color(0xFF9C7B4F),
            highlight = Color(0x55D19A2B),
        )
        PageTheme.DARK -> EpubThemePalette(
            backdrop = Color(0xFF0E1113),
            pageBackground = Color(0xFF161B1E),
            text = Color(0xFFE2E6E1),
            mutedText = Color(0xFF939E98),
            link = Color(0xFF8EC59F),
            rule = Color(0xFF2A3236),
            codeBackground = Color(0xFF1E2529),
            quoteBar = Color(0xFF5E8A6E),
            highlight = Color(0x5575B889),
        )
        PageTheme.NIGHT -> EpubThemePalette(
            backdrop = Color(0xFF050607),
            pageBackground = Color(0xFF0A0B0C),
            text = Color(0xFFD8C8A8),
            mutedText = Color(0xFF8C7E66),
            link = Color(0xFFD6AC6A),
            rule = Color(0xFF221F1A),
            codeBackground = Color(0xFF131415),
            quoteBar = Color(0xFF8B7349),
            highlight = Color(0x55C99A49),
        )
    }
}

sealed class EpubPageSlice {
    abstract val blockIndex: Int

    data class Heading(
        override val blockIndex: Int,
        val level: Int,
        val text: AnnotatedString,
    ) : EpubPageSlice()

    data class Paragraph(
        override val blockIndex: Int,
        val text: AnnotatedString,
        val indent: Boolean,
        val align: EpubTextAlign,
        val isContinuation: Boolean,
    ) : EpubPageSlice()

    data class Blockquote(
        override val blockIndex: Int,
        val text: AnnotatedString,
        val isContinuation: Boolean,
    ) : EpubPageSlice()

    data class ListItem(
        override val blockIndex: Int,
        val marker: String,
        val depth: Int,
        val text: AnnotatedString,
        val isContinuation: Boolean,
    ) : EpubPageSlice()

    data class CodeBlock(
        override val blockIndex: Int,
        val text: String,
    ) : EpubPageSlice()

    data class Image(
        override val blockIndex: Int,
        val resourcePath: String,
        val alt: String,
        val caption: String?,
        val maxHeightPx: Int,
    ) : EpubPageSlice()

    data class Table(
        override val blockIndex: Int,
        val rows: List<List<String>>,
        val hasHeader: Boolean,
    ) : EpubPageSlice()

    data class HorizontalRule(
        override val blockIndex: Int,
    ) : EpubPageSlice()
}

data class EpubPage(
    val index: Int,
    val slices: List<EpubPageSlice>,
    val startBlockIndex: Int,
    val endBlockIndex: Int,
)

/**
 * Foliate-style Compose TextMeasurer paginator that slices an [EpubSection] into exact,
 * non-clipped pages matching the live column dimensions and typography settings.
 */
object EpubPaginator {

    fun textStyleForHeading(level: Int, typography: EpubTypography, color: Color): TextStyle {
        val base = typography.clampedFontSizeSp
        val scale = when (level) {
            1 -> 1.58f
            2 -> 1.35f
            3 -> 1.18f
            4 -> 1.08f
            else -> 1.0f
        }
        val size = (base * scale).sp
        return TextStyle(
            fontFamily = typography.resolvedFontFamily,
            fontSize = size,
            lineHeight = (base * scale * 1.28f).sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
        )
    }

    fun textStyleForBody(
        typography: EpubTypography,
        color: Color,
        align: EpubTextAlign = EpubTextAlign.DEFAULT,
        indentFirstLine: Boolean = false,
        italic: Boolean = false,
    ): TextStyle {
        val base = typography.clampedFontSizeSp
        val resolvedAlign = when (align) {
            EpubTextAlign.CENTER -> TextAlign.Center
            EpubTextAlign.END -> TextAlign.End
            EpubTextAlign.START -> TextAlign.Start
            EpubTextAlign.JUSTIFY -> TextAlign.Justify
            EpubTextAlign.DEFAULT -> if (typography.justify) TextAlign.Justify else TextAlign.Start
        }
        return TextStyle(
            fontFamily = typography.resolvedFontFamily,
            fontSize = base.sp,
            lineHeight = (base * typography.clampedLineHeight).sp,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
            textAlign = resolvedAlign,
            textIndent = if (indentFirstLine) TextIndent(firstLine = (base * 1.35f).sp) else TextIndent.None,
            color = color,
        )
    }

    fun textStyleForCode(typography: EpubTypography, color: Color): TextStyle {
        val base = (typography.clampedFontSizeSp * 0.84f).coerceAtLeast(12f)
        return TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = base.sp,
            lineHeight = (base * 1.42f).sp,
            color = color,
        )
    }

    const val TAG_EPUB_HIGHLIGHT = "dandelion_epub_hl"

    fun applyLinkAndSearchStyling(
        source: AnnotatedString,
        linkColor: Color,
        highlightQuery: String,
        highlightBg: Color,
        savedHighlights: List<PdfHighlightEntity> = emptyList(),
        darkPage: Boolean = false,
        selectionRange: IntRange? = null,
        selectionBg: Color = Color.Transparent,
    ): AnnotatedString {
        val links = source.getStringAnnotations(EpubBook.TAG_EPUB_HREF, 0, source.length)
        val needle = highlightQuery.trim().lowercase()
        val hasSearch = needle.length >= 2 && source.text.lowercase().contains(needle)
        val rawLower = if (hasSearch || savedHighlights.isNotEmpty()) source.text.lowercase() else ""
        val matchedHighlights = if (savedHighlights.isEmpty() || rawLower.isEmpty()) {
            emptyList()
        } else {
            savedHighlights.mapNotNull { hl ->
                val q = hl.text.trim().lowercase()
                if (q.length < 2) return@mapNotNull null
                val idx = rawLower.indexOf(q)
                if (idx >= 0) Triple(hl, idx, idx + q.length) else null
            }
        }
        val validSelection = selectionRange?.let { r ->
            val s = r.first.coerceIn(0, source.length)
            val e = (r.last + 1).coerceIn(s, source.length)
            if (e > s && selectionBg.alpha > 0f) s to e else null
        }
        if (links.isEmpty() && !hasSearch && matchedHighlights.isEmpty() && validSelection == null) return source
        return buildAnnotatedString {
            append(source)
            for ((hl, start, end) in matchedHighlights) {
                val bg = if (darkPage) {
                    Color(PdfHighlightColors.translucentArgb(hl.colorArgb, 0.36f))
                } else {
                    Color(PdfHighlightColors.translucentArgb(hl.colorArgb, 0.42f))
                }
                addStyle(
                    SpanStyle(
                        background = bg,
                        textDecoration = if (hl.comment.isNotBlank()) TextDecoration.Underline else null,
                    ),
                    start,
                    end,
                )
                addStringAnnotation(TAG_EPUB_HIGHLIGHT, hl.id, start, end)
            }
            for (link in links) {
                addStyle(SpanStyle(color = linkColor), link.start, link.end)
            }
            if (hasSearch) {
                var from = 0
                while (true) {
                    val idx = rawLower.indexOf(needle, from)
                    if (idx < 0) break
                    addStyle(SpanStyle(background = highlightBg), idx, idx + needle.length)
                    from = idx + needle.length
                }
            }
            if (validSelection != null) {
                addStyle(SpanStyle(background = selectionBg), validSelection.first, validSelection.second)
            }
        }
    }

    fun paginate(
        section: EpubSection,
        textMeasurer: TextMeasurer,
        density: Density,
        columnWidthPx: Int,
        columnHeightPx: Int,
        typography: EpubTypography,
        palette: EpubThemePalette,
    ): List<EpubPage> {
        if (section.blocks.isEmpty() || columnWidthPx < 80 || columnHeightPx < 80) {
            return listOf(EpubPage(0, emptyList(), 0, 0))
        }

        val sliceSpacingPx = with(density) { (typography.clampedFontSizeSp * 0.56f).dp.roundToPx() }
        val headingExtraPx = with(density) { 8.dp.roundToPx() }
        val quoteIndentPx = with(density) { 18.dp.roundToPx() }
        val listMarkerReservePx = with(density) { 28.dp.roundToPx() }
        val listStepPx = with(density) { 18.dp.roundToPx() }
        val codePadPx = with(density) { 24.dp.roundToPx() }
        val ruleHeightPx = with(density) { 20.dp.roundToPx() }
        val minLineAllowancePx = with(density) { (typography.clampedFontSizeSp * typography.clampedLineHeight * 2.2f).sp.roundToPx() }
        // Conservative 1-line bottom safety guard so subpixel font-metric rounding never clips the last line.
        val safeColumnHeightPx = (columnHeightPx - with(density) { 12.dp.roundToPx() }).coerceAtLeast(80)

        val pages = ArrayList<EpubPage>()
        var currentSlices = ArrayList<EpubPageSlice>()
        var usedHeight = 0

        fun flushPage() {
            if (currentSlices.isEmpty()) return
            val startIdx = currentSlices.first().blockIndex
            val endIdx = currentSlices.last().blockIndex
            pages += EpubPage(pages.size, currentSlices, startIdx, endIdx)
            currentSlices = ArrayList()
            usedHeight = 0
        }

        fun spacingBeforeNext(): Int = if (currentSlices.isEmpty()) 0 else sliceSpacingPx

        fun splitAndAddTextBlock(
            blockIndex: Int,
            fullText: AnnotatedString,
            styleFirst: TextStyle,
            styleContinuation: TextStyle,
            availWidthPx: Int,
            makeSlice: (AnnotatedString, Boolean) -> EpubPageSlice,
        ) {
            var remaining = fullText
            var continuation = false
            var safety = 0
            while (remaining.isNotEmpty() && safety++ < 250) {
                val style = if (continuation) styleContinuation else styleFirst
                val layout = textMeasurer.measure(
                    text = remaining,
                    style = style,
                    constraints = Constraints(maxWidth = availWidthPx.coerceAtLeast(40)),
                )
                val gapBefore = spacingBeforeNext()
                val availH = safeColumnHeightPx - usedHeight - gapBefore
                if (layout.size.height <= availH) {
                    currentSlices += makeSlice(remaining, continuation)
                    usedHeight += gapBefore + layout.size.height
                    return
                }
                // Find the last complete line that fits in availH
                var lastFittingLine = -1
                for (line in 0 until layout.lineCount) {
                    if (ceil(layout.getLineBottom(line)).toInt() <= availH) {
                        lastFittingLine = line
                    } else {
                        break
                    }
                }
                if (lastFittingLine < 0) {
                    if (currentSlices.isNotEmpty()) {
                        flushPage()
                        continue
                    }
                    // Even an empty page can't fit line 0 (tiny viewport): force 1 line so we always progress
                    lastFittingLine = 0
                }
                val endOffset = layout.getLineEnd(lastFittingLine, visibleEnd = false).coerceIn(1, remaining.length)
                val piece = remaining.subSequence(0, endOffset)
                currentSlices += makeSlice(piece, continuation)
                flushPage()
                // Trim leading spaces on continuation fragment while preserving spans
                var nextStart = endOffset
                while (nextStart < remaining.length && remaining.text[nextStart] == ' ') nextStart++
                remaining = if (nextStart < remaining.length) remaining.subSequence(nextStart, remaining.length) else AnnotatedString("")
                continuation = true
            }
        }

        section.blocks.forEachIndexed { bIdx, block ->
            when (block) {
                is EpubBlock.Heading -> {
                    val style = textStyleForHeading(block.level, typography, palette.text)
                    val layout = textMeasurer.measure(
                        text = block.text,
                        style = style,
                        constraints = Constraints(maxWidth = columnWidthPx),
                    )
                    val gapBefore = spacingBeforeNext()
                    val totalH = gapBefore + layout.size.height + headingExtraPx
                    // Prevent orphan headings near the bottom of a page (Foliate break-after: avoid)
                    val hasNextBlock = bIdx < section.blocks.lastIndex
                    val minSpaceNeeded = totalH + if (hasNextBlock) sliceSpacingPx + minLineAllowancePx else 0
                    if (currentSlices.isNotEmpty() && usedHeight + minSpaceNeeded > safeColumnHeightPx) {
                        flushPage()
                    }
                    val actualGap = spacingBeforeNext()
                    currentSlices += EpubPageSlice.Heading(bIdx, block.level, block.text)
                    usedHeight += actualGap + layout.size.height + headingExtraPx
                }

                is EpubBlock.Paragraph -> {
                    val firstStyle = textStyleForBody(typography, palette.text, block.align, indentFirstLine = block.indent)
                    val contStyle = textStyleForBody(typography, palette.text, block.align, indentFirstLine = false)
                    splitAndAddTextBlock(
                        blockIndex = bIdx,
                        fullText = block.text,
                        styleFirst = firstStyle,
                        styleContinuation = contStyle,
                        availWidthPx = columnWidthPx,
                    ) { piece, cont ->
                        EpubPageSlice.Paragraph(bIdx, piece, indent = block.indent && !cont, align = block.align, isContinuation = cont)
                    }
                }

                is EpubBlock.Blockquote -> {
                    val style = textStyleForBody(typography, palette.mutedText, EpubTextAlign.START, indentFirstLine = false, italic = true)
                    splitAndAddTextBlock(
                        blockIndex = bIdx,
                        fullText = block.text,
                        styleFirst = style,
                        styleContinuation = style,
                        availWidthPx = (columnWidthPx - quoteIndentPx).coerceAtLeast(60),
                    ) { piece, cont ->
                        EpubPageSlice.Blockquote(bIdx, piece, isContinuation = cont)
                    }
                }

                is EpubBlock.ListItem -> {
                    val style = textStyleForBody(typography, palette.text, EpubTextAlign.START, indentFirstLine = false)
                    val indent = block.depth * listStepPx + listMarkerReservePx
                    splitAndAddTextBlock(
                        blockIndex = bIdx,
                        fullText = block.text,
                        styleFirst = style,
                        styleContinuation = style,
                        availWidthPx = (columnWidthPx - indent).coerceAtLeast(60),
                    ) { piece, cont ->
                        EpubPageSlice.ListItem(bIdx, block.marker, block.depth, piece, isContinuation = cont)
                    }
                }

                is EpubBlock.CodeBlock -> {
                    val style = textStyleForCode(typography, palette.text)
                    val layout = textMeasurer.measure(
                        text = block.text,
                        style = style,
                        constraints = Constraints(maxWidth = (columnWidthPx - codePadPx).coerceAtLeast(60)),
                    )
                    val needed = spacingBeforeNext() + layout.size.height + codePadPx
                    if (currentSlices.isNotEmpty() && usedHeight + needed > safeColumnHeightPx) {
                        flushPage()
                    }
                    val actualGap = spacingBeforeNext()
                    currentSlices += EpubPageSlice.CodeBlock(bIdx, block.text)
                    usedHeight += min(actualGap + layout.size.height + codePadPx, safeColumnHeightPx)
                }

                is EpubBlock.Image -> {
                    val captionReserve = if (block.caption != null) with(density) { 28.dp.roundToPx() } else 0
                    val idealHeight = (safeColumnHeightPx * 0.56f).roundToInt().coerceAtLeast(120)
                    val remaining = safeColumnHeightPx - usedHeight - spacingBeforeNext() - captionReserve
                    val allotted = if (remaining >= min(idealHeight, (safeColumnHeightPx * 0.34f).roundToInt())) {
                        min(idealHeight, remaining)
                    } else {
                        flushPage()
                        min(idealHeight, (safeColumnHeightPx - captionReserve).coerceAtLeast(100))
                    }
                    val actualGap = spacingBeforeNext()
                    currentSlices += EpubPageSlice.Image(bIdx, block.resourcePath, block.alt, block.caption, allotted)
                    usedHeight += actualGap + allotted + captionReserve
                }

                is EpubBlock.Table -> {
                    val rowH = with(density) { (typography.clampedFontSizeSp * 1.9f).dp.roundToPx() }
                    val estH = spacingBeforeNext() + block.rows.size * rowH
                    if (currentSlices.isNotEmpty() && usedHeight + estH > safeColumnHeightPx) {
                        flushPage()
                    }
                    val actualGap = spacingBeforeNext()
                    currentSlices += EpubPageSlice.Table(bIdx, block.rows, block.hasHeader)
                    usedHeight += min(actualGap + block.rows.size * rowH, safeColumnHeightPx)
                }

                is EpubBlock.HorizontalRule -> {
                    if (currentSlices.isNotEmpty() && usedHeight + spacingBeforeNext() + ruleHeightPx > safeColumnHeightPx) {
                        flushPage()
                    }
                    val actualGap = spacingBeforeNext()
                    currentSlices += EpubPageSlice.HorizontalRule(bIdx)
                    usedHeight += actualGap + ruleHeightPx
                }
            }
        }
        flushPage()
        if (pages.isEmpty()) {
            pages += EpubPage(0, emptyList(), 0, 0)
        }
        return pages
    }

    fun pageIndexForBlock(pages: List<EpubPage>, blockIndex: Int): Int {
        if (pages.isEmpty()) return 0
        val idx = pages.indexOfFirst { blockIndex in it.startBlockIndex..it.endBlockIndex }
        if (idx >= 0) return idx
        return pages.indexOfLast { it.startBlockIndex <= blockIndex }.coerceAtLeast(0)
    }

    fun pageIndexForFraction(pages: List<EpubPage>, fraction: Float): Int {
        if (pages.size <= 1) return 0
        return (fraction.coerceIn(0f, 1f) * (pages.size - 1)).roundToInt().coerceIn(0, pages.lastIndex)
    }

    fun fractionForPage(pages: List<EpubPage>, pageIndex: Int): Float {
        if (pages.size <= 1) return 0f
        return (pageIndex.coerceIn(0, pages.lastIndex).toFloat() / (pages.size - 1).toFloat()).coerceIn(0f, 1f)
    }
}
