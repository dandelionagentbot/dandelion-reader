package app.dandelion.reader.tts

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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
 * - Full-width single-column reading order (never slicing normal prose lines in half)
 * - Two-column academic paper reading order (left column top→bottom, then right column), while
 *   keeping full-width titles, abstracts, figures, and footnotes intact above/below column bands
 * - Running edge isolated page-number stripping (line-level, so numbers inside body text stay intact)
 * - Inline superscripts (`x^{2}`) and subscripts (`a_{i}`) inferred from baseline shifts & script sizes
 * so [MathSpeechVerbalizer] can speak both prose and mathematical formulas cleanly.
 */
object PdfMathTextExtractorSupport {

    private data class VisualLine(
        val spans: MutableList<PdfMathGlyphSpan>,
        val baselineY: Float,
        val medianFontSize: Float,
        val minX: Float,
        val maxX: Float,
    )

    private enum class LineKind {
        CROSSING,
        SPLIT,
        LEFT_ONLY,
        RIGHT_ONLY,
    }

    private data class LayoutBand(
        val lines: List<VisualLine>,
        val isTwoColumn: Boolean,
        val splitLineCount: Int,
        val averageGutterWidth: Float,
    )

    private data class GutterCandidate(
        val gutterX: Float,
        val bands: List<LayoutBand>,
        val twoColLineCount: Int,
        val crossingLineCount: Int,
        val averageGutterWidth: Float,
    )

    fun assemblePageText(spans: List<PdfMathGlyphSpan>): String {
        val nonBlankSpans = spans.filter { it.text.isNotBlank() }
        if (nonBlankSpans.isEmpty()) return ""

        val visualLines = groupIntoVisualLines(nonBlankSpans)
            .filterNot(::isIsolatedEdgePageNumber)
        if (visualLines.isEmpty()) return ""

        val twoColLayout = detectTwoColumnLayout(visualLines)
            ?: return assembleLines(visualLines).trim()

        val g = twoColLayout.gutterX
        val parts = ArrayList<String>(twoColLayout.bands.size * 2)
        for (band in twoColLayout.bands) {
            if (!band.isTwoColumn) {
                val text = assembleLines(band.lines).trim()
                if (text.isNotEmpty()) parts += text
            } else {
                val bandSpans = band.lines.flatMap { it.spans }
                val leftSpans = bandSpans.filter { ((it.xLeft + it.xRight) * 0.5f) < g }
                val rightSpans = bandSpans.filter { ((it.xLeft + it.xRight) * 0.5f) >= g }
                // Re-group each column independently so staggered baselines stay cleanly separated
                if (leftSpans.isNotEmpty()) {
                    val leftText = assembleLines(groupIntoVisualLines(leftSpans)).trim()
                    if (leftText.isNotEmpty()) parts += leftText
                }
                if (rightSpans.isNotEmpty()) {
                    val rightText = assembleLines(groupIntoVisualLines(rightSpans)).trim()
                    if (rightText.isNotEmpty()) parts += rightText
                }
            }
        }
        return parts.joinToString("\n\n").trim()
    }

    private fun isIsolatedEdgePageNumber(line: VisualLine): Boolean {
        val atEdge = line.baselineY < 0.055f || line.baselineY > 0.945f
        if (!atEdge) return false
        val joined = line.spans.joinToString("") { it.text }.trim()
        return joined.isNotEmpty() && joined.length <= 6 && joined.all { it.isDigit() || it in "-–—·| " }
    }

    /**
     * Searches for a genuine vertical column gutter across `[0.38, 0.62]` using visual lines rather
     * than individual glyph boxes. Individual PDF characters are ~0.008 wide and almost never span
     * a wide central interval on their own, so checking line continuity across `g` is essential to
     * avoid falsely slicing single-column prose down the middle.
     */
    private fun detectTwoColumnLayout(lines: List<VisualLine>): GutterCandidate? {
        if (lines.size < 6) return null

        var best: GutterCandidate? = null
        var step = 38
        while (step <= 62) {
            val g = step / 100f
            val candidate = evaluateGutterCandidate(lines, g)
            if (candidate != null && (best == null || isBetterCandidate(candidate, best))) {
                best = candidate
            }
            step++
        }
        return best
    }

    private fun evaluateGutterCandidate(lines: List<VisualLine>, g: Float): GutterCandidate? {
        val kinds = Array(lines.size) { i -> classifyLine(lines[i], g) }

        val bands = ArrayList<LayoutBand>()
        var i = 0
        while (i < lines.size) {
            if (kinds[i] == LineKind.CROSSING) {
                val start = i
                while (i < lines.size && kinds[i] == LineKind.CROSSING) i++
                bands += LayoutBand(
                    lines = lines.subList(start, i),
                    isTwoColumn = false,
                    splitLineCount = 0,
                    averageGutterWidth = 0f,
                )
            } else {
                val start = i
                while (i < lines.size && kinds[i] != LineKind.CROSSING) i++
                val slice = lines.subList(start, i)
                val sliceKinds = kinds.slice(start until i)
                val (isTwoCol, splitCount, avgGap) = validateTwoColumnBand(slice, sliceKinds, g)
                bands += LayoutBand(
                    lines = slice,
                    isTwoColumn = isTwoCol,
                    splitLineCount = splitCount,
                    averageGutterWidth = avgGap,
                )
            }
        }

        val twoColBands = bands.filter { it.isTwoColumn }
        if (twoColBands.isEmpty()) return null

        val twoColLines = twoColBands.sumOf { it.lines.size }
        val maxBandSplits = twoColBands.maxOf { it.splitLineCount }
        val crossingCount = kinds.count { it == LineKind.CROSSING }

        // Require substantial page coverage so a tiny isolated 2-col table doesn't re-order a prose page
        val hasEnoughCoverage = twoColLines >= (lines.size * 0.35f) || maxBandSplits >= 10
        if (!hasEnoughCoverage) return null

        val totalSplits = twoColBands.sumOf { it.splitLineCount }
        val avgGap = if (totalSplits > 0) {
            twoColBands.sumOf { (it.averageGutterWidth * it.splitLineCount).toDouble() }.toFloat() / totalSplits
        } else {
            twoColBands.map { it.averageGutterWidth }.average().toFloat()
        }

        return GutterCandidate(
            gutterX = g,
            bands = bands,
            twoColLineCount = twoColLines,
            crossingLineCount = crossingCount,
            averageGutterWidth = avgGap,
        )
    }

    private fun isBetterCandidate(a: GutterCandidate, b: GutterCandidate): Boolean {
        if (a.twoColLineCount != b.twoColLineCount) return a.twoColLineCount > b.twoColLineCount
        if (a.crossingLineCount != b.crossingLineCount) return a.crossingLineCount < b.crossingLineCount
        val gapDiff = a.averageGutterWidth - b.averageGutterWidth
        if (abs(gapDiff) > 0.004f) return gapDiff > 0f
        return abs(a.gutterX - 0.50f) < abs(b.gutterX - 0.50f)
    }

    private fun classifyLine(line: VisualLine, g: Float): LineKind {
        // Scale minimum gutter width gently with font size so large headings don't split on normal word spaces
        val minGutter = (line.medianFontSize * 0.00115f).coerceIn(0.015f, 0.030f)

        val directCrossing = line.spans.any { it.xLeft < g && it.xRight > g }
        if (directCrossing) {
            return when {
                line.minX < g - 0.02f && line.maxX > g + 0.02f -> LineKind.CROSSING
                line.maxX <= g + 0.02f -> LineKind.LEFT_ONLY
                else -> LineKind.RIGHT_ONLY
            }
        }

        var leftMaxRight = -1f
        var rightMinLeft = 2f
        for (s in line.spans) {
            val mid = (s.xLeft + s.xRight) * 0.5f
            if (mid < g) {
                if (s.xRight > leftMaxRight) leftMaxRight = s.xRight
            } else {
                if (s.xLeft < rightMinLeft) rightMinLeft = s.xLeft
            }
        }
        val hasLeft = leftMaxRight >= 0f
        val hasRight = rightMinLeft <= 1.5f
        return when {
            hasLeft && hasRight -> {
                val gap = rightMinLeft - leftMaxRight
                if (gap >= minGutter) LineKind.SPLIT else LineKind.CROSSING
            }
            hasLeft -> LineKind.LEFT_ONLY
            else -> LineKind.RIGHT_ONLY
        }
    }

    private data class BandValidation(
        val valid: Boolean,
        val splitCount: Int,
        val avgGutterWidth: Float,
    )

    private fun validateTwoColumnBand(
        slice: List<VisualLine>,
        kinds: List<LineKind>,
        g: Float,
    ): BandValidation {
        val leftWidths = ArrayList<Float>()
        val rightWidths = ArrayList<Float>()
        var leftMinY = Float.MAX_VALUE
        var leftMaxY = -Float.MAX_VALUE
        var rightMinY = Float.MAX_VALUE
        var rightMaxY = -Float.MAX_VALUE
        var leftMinX = Float.MAX_VALUE
        var leftMaxX = -Float.MAX_VALUE
        var rightMinX = Float.MAX_VALUE
        var rightMaxX = -Float.MAX_VALUE
        var splitCount = 0
        var gapSum = 0f

        for (idx in slice.indices) {
            val line = slice[idx]
            val kind = kinds[idx]
            var lMin = Float.MAX_VALUE
            var lMax = -Float.MAX_VALUE
            var rMin = Float.MAX_VALUE
            var rMax = -Float.MAX_VALUE
            for (s in line.spans) {
                val mid = (s.xLeft + s.xRight) * 0.5f
                if (mid < g) {
                    if (s.xLeft < lMin) lMin = s.xLeft
                    if (s.xRight > lMax) lMax = s.xRight
                } else {
                    if (s.xLeft < rMin) rMin = s.xLeft
                    if (s.xRight > rMax) rMax = s.xRight
                }
            }
            if (lMin < lMax) {
                leftWidths += (lMax - lMin)
                if (line.baselineY < leftMinY) leftMinY = line.baselineY
                if (line.baselineY > leftMaxY) leftMaxY = line.baselineY
                if (lMin < leftMinX) leftMinX = lMin
                if (lMax > leftMaxX) leftMaxX = lMax
            }
            if (rMin < rMax) {
                rightWidths += (rMax - rMin)
                if (line.baselineY < rightMinY) rightMinY = line.baselineY
                if (line.baselineY > rightMaxY) rightMaxY = line.baselineY
                if (rMin < rightMinX) rightMinX = rMin
                if (rMax > rightMaxX) rightMaxX = rMax
            }
            if (kind == LineKind.SPLIT && lMin < lMax && rMin < rMax) {
                splitCount++
                gapSum += (rMin - lMax).coerceAtLeast(0f)
            }
        }

        if (leftWidths.size < 4 || rightWidths.size < 4) {
            return BandValidation(false, splitCount, 0f)
        }

        // Verify left and right columns genuinely share vertical space (handles aligned & staggered baselines)
        val overlapY = min(leftMaxY, rightMaxY) - max(leftMinY, rightMinY)
        val minSpanY = min(leftMaxY - leftMinY, rightMaxY - rightMinY).coerceAtLeast(0.01f)
        if (splitCount < 4 && overlapY < minSpanY * 0.35f) {
            return BandValidation(false, splitCount, 0f)
        }

        // Verify both columns carry real prose width (rejects TOCs with narrow right page numbers & margin notes)
        val leftW75 = percentile(leftWidths, 0.75f)
        val rightW75 = percentile(rightWidths, 0.75f)
        val leftExtent = (leftMaxX - leftMinX).coerceAtLeast(0f)
        val rightExtent = (rightMaxX - rightMinX).coerceAtLeast(0f)
        if (leftW75 < 0.16f || rightW75 < 0.16f || leftExtent < 0.18f || rightExtent < 0.18f) {
            return BandValidation(false, splitCount, 0f)
        }

        val avgGap = if (splitCount > 0) gapSum / splitCount else (rightMinX - leftMaxX).coerceAtLeast(0f)
        if (avgGap < 0.015f) {
            return BandValidation(false, splitCount, avgGap)
        }
        return BandValidation(true, splitCount, avgGap)
    }

    private fun percentile(values: List<Float>, p: Float): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private fun groupIntoVisualLines(spans: List<PdfMathGlyphSpan>): List<VisualLine> {
        if (spans.isEmpty()) return emptyList()
        val sorted = spans.sortedWith(compareBy<PdfMathGlyphSpan> { it.yBaseline }.thenBy { it.xLeft })
        val medianSize = sorted.map { it.fontSizePt }.filter { it > 0.5f }.sorted().let { list ->
            if (list.isEmpty()) 10f else list[list.size / 2]
        }

        // Group into visual lines (allowing small vertical offsets for superscripts/subscripts)
        val rawLines = ArrayList<MutableList<PdfMathGlyphSpan>>()
        for (span in sorted) {
            val targetLine = rawLines.lastOrNull()?.takeIf { line ->
                val anchorY = lineBaselineY(line)
                val refFont = max(lineMedianSize(line, medianSize), span.fontSizePt)
                val tol = (refFont * 0.00125f).coerceIn(0.008f, 0.022f)
                abs(span.yBaseline - anchorY) <= tol
            }
            if (targetLine != null) {
                targetLine += span
            } else {
                rawLines += mutableListOf(span)
            }
        }
        return rawLines.map { line ->
            line.sortBy { it.xLeft }
            VisualLine(
                spans = line,
                baselineY = lineBaselineY(line),
                medianFontSize = lineMedianSize(line, medianSize),
                minX = line.minOf { it.xLeft },
                maxX = line.maxOf { it.xRight },
            )
        }
    }

    private fun assembleLines(lines: List<VisualLine>): String {
        val out = StringBuilder()
        var prevBaseline = -1f
        for (line in lines) {
            val rendered = assembleLineWithScripts(line.spans, line.baselineY, line.medianFontSize)
            if (rendered.isEmpty()) continue
            if (out.isNotEmpty()) {
                val gap = line.baselineY - prevBaseline
                val paraGap = (line.medianFontSize * 0.0022f).coerceIn(0.022f, 0.048f)
                if (gap > paraGap) out.append("\n\n") else out.append('\n')
            }
            out.append(rendered)
            prevBaseline = line.baselineY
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
                val spaceGap = (lineFontSize * 0.00032f).coerceIn(0.0016f, 0.0065f)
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
