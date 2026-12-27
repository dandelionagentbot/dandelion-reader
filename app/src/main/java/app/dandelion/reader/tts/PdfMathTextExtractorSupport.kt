package app.dandelion.reader.tts

import kotlin.math.abs

/**
 * Platform-independent glyph span captured from either `pdfbox-android` or Apache PDFBox 3.
 * All coordinates are normalized to `0f..1f` relative to page width/height (`yTop` increases downward).
 */
data class PdfMathGlyphSpan(
    val text: String,
    val xLeft: Float,
    val xRight: Float,
    val yBaseline: Float,
    val fontSizePt: Float,
    val fontName: String = "",
)

/**
 * Reconstructs clean reading-order text from PDF glyph spans, preserving:
 * - Two-column academic paper reading order (left column top→bottom, then right column)
 * - Running header/footer & isolated page-number stripping
 * - Inline superscripts (`x^{2}`) and subscripts (`a_{i}`) inferred from baseline shifts & script sizes
 * so [MathSpeechVerbalizer] can speak both prose and mathematical formulas cleanly.
 */
object PdfMathTextExtractorSupport {

    fun assemblePageText(spans: List<PdfMathGlyphSpan>): String {
        if (spans.isEmpty()) return ""

        // Filter out running headers/footers that are isolated page numbers near top/bottom edges
        val bodySpans = spans.filter { span ->
            val trimmed = span.text.trim()
            if (trimmed.isEmpty()) return@filter false
            val atEdge = span.yBaseline < 0.055f || span.yBaseline > 0.945f
            if (atEdge && trimmed.length <= 6 && trimmed.all { it.isDigit() || it in "-–—·| " }) {
                false
            } else {
                true
            }
        }
        if (bodySpans.isEmpty()) return ""

        // Detect two-column layout by checking if a clean vertical gutter exists near x = 0.50
        val columns = splitTwoColumnsIfApplicable(bodySpans)
        return columns.joinToString("\n\n") { colSpans -> assembleColumnText(colSpans) }.trim()
    }

    private fun splitTwoColumnsIfApplicable(spans: List<PdfMathGlyphSpan>): List<List<PdfMathGlyphSpan>> {
        if (spans.size < 16) return listOf(spans)
        val leftCount = spans.count { it.xRight <= 0.495f }
        val rightCount = spans.count { it.xLeft >= 0.505f }
        val crossing = spans.count { it.xLeft < 0.48f && it.xRight > 0.52f }
        // Only treat as 2-column when both sides have substantial content and very few spans cross the gutter
        val isTwoCol = leftCount >= 8 && rightCount >= 8 && crossing <= (spans.size * 0.12f).toInt()
        if (!isTwoCol) return listOf(spans)

        // Full-width top title/abstract stays before columns; full-width bottom stays after
        val firstColY = spans.filter { it.xRight <= 0.495f || it.xLeft >= 0.505f }
            .minOfOrNull { it.yBaseline } ?: 0f
        val topFull = spans.filter { it.xLeft < 0.48f && it.xRight > 0.52f && it.yBaseline <= firstColY + 0.02f }
        val left = spans.filter { it !in topFull && ((it.xLeft + it.xRight) * 0.5f) < 0.50f }
        val right = spans.filter { it !in topFull && ((it.xLeft + it.xRight) * 0.5f) >= 0.50f }
        return listOf(topFull, left, right).filter { it.isNotEmpty() }
    }

    private fun assembleColumnText(spans: List<PdfMathGlyphSpan>): String {
        val sorted = spans.sortedWith(compareBy<PdfMathGlyphSpan> { it.yBaseline }.thenBy { it.xLeft })
        val medianSize = sorted.map { it.fontSizePt }.filter { it > 0.5f }.sorted().let { list ->
            if (list.isEmpty()) 10f else list[list.size / 2]
        }

        // Group into visual lines (allowing small vertical offsets for superscripts/subscripts)
        val lines = ArrayList<MutableList<PdfMathGlyphSpan>>()
        for (span in sorted) {
            val targetLine = lines.lastOrNull()?.takeIf { line ->
                val anchorY = lineBaselineY(line)
                val tol = (lineMedianSize(line, medianSize) * 0.00125f).coerceIn(0.009f, 0.024f)
                abs(span.yBaseline - anchorY) <= tol
            }
            if (targetLine != null) {
                targetLine += span
            } else {
                lines += mutableListOf(span)
            }
        }

        val out = StringBuilder()
        var prevBaseline = -1f
        for (line in lines) {
            line.sortBy { it.xLeft }
            val baseline = lineBaselineY(line)
            val lineFont = lineMedianSize(line, medianSize)
            if (out.isNotEmpty()) {
                val gap = baseline - prevBaseline
                val paraGap = (lineFont * 0.0022f).coerceIn(0.022f, 0.048f)
                if (gap > paraGap) out.append("\n\n") else out.append('\n')
            }
            out.append(assembleLineWithScripts(line, baseline, lineFont))
            prevBaseline = baseline
        }
        return out.toString()
    }

    private fun assembleLineWithScripts(
        line: List<PdfMathGlyphSpan>,
        baselineY: Float,
        lineFontSize: Float,
    ): String {
        val sb = StringBuilder()
        var prevRight = -1f
        var prevWasBaseChar = false
        var prevEndedPunct = false

        val scriptYThreshold = (lineFontSize * 0.00032f).coerceIn(0.0025f, 0.008f)

        for (span in line) {
            val raw = span.text
            if (raw.isBlank()) continue
            val trimmed = raw.trim()
            val isSmaller = span.fontSizePt > 0.5f && span.fontSizePt <= lineFontSize * 0.86f
            val dy = span.yBaseline - baselineY // negative = raised (superscript), positive = lowered (subscript)
            val isRaised = isSmaller && dy < -scriptYThreshold
            val isLowered = isSmaller && dy > scriptYThreshold
            val closeHorizontally = prevRight < 0f || (span.xLeft - prevRight) <= 0.018f

            if ((isRaised || isLowered) && prevWasBaseChar && closeHorizontally && trimmed.length <= 16) {
                // Skip trailing footnote reference markers after punctuation (e.g. "word.1")
                if (isRaised && prevEndedPunct && trimmed.all { it.isDigit() }) {
                    prevRight = span.xRight
                    continue
                }
                val marker = if (isRaised) '^' else '_'
                sb.append(marker).append('{').append(trimmed).append('}')
                prevRight = span.xRight
                prevWasBaseChar = false
                prevEndedPunct = false
                continue
            }

            if (sb.isNotEmpty() && prevRight >= 0f) {
                val gap = span.xLeft - prevRight
                val spaceGap = (lineFontSize * 0.00035f).coerceIn(0.0025f, 0.007f)
                if (gap > spaceGap && !sb.endsWith(" ") && !raw.startsWith(" ")) {
                    sb.append(' ')
                }
            }
            sb.append(raw)
            prevRight = span.xRight
            val lastChar = trimmed.lastOrNull()
            prevEndedPunct = lastChar != null && lastChar in ".,;:!?\"”’»)"
            prevWasBaseChar = lastChar != null && (lastChar.isLetterOrDigit() || lastChar in ")αβγδεζηθικλμνξπρστυφχψω")
        }
        return sb.toString().trim()
    }

    private fun lineBaselineY(line: List<PdfMathGlyphSpan>): Float {
        // Use the largest/main body glyphs on the line as the true baseline
        val maxFont = line.maxOfOrNull { it.fontSizePt } ?: 10f
        val main = line.filter { it.fontSizePt >= maxFont * 0.88f }.ifEmpty { line }
        val sortedY = main.map { it.yBaseline }.sorted()
        return sortedY[sortedY.size / 2]
    }

    private fun lineMedianSize(line: List<PdfMathGlyphSpan>, fallback: Float): Float {
        val sizes = line.map { it.fontSizePt }.filter { it > 0.5f }.sorted()
        return if (sizes.isEmpty()) fallback else sizes[sizes.size / 2]
    }
}
