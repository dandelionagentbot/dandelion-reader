package app.dandelion.reader.data

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Single positioned text run extracted from the first page of a PDF for Zotero-style visual title
 * detection when PDF metadata is missing or contains authoring-tool boilerplate.
 */
data class TitleTextSpan(
    val text: String,
    val fontSizePt: Float,
    val isBold: Boolean = false,
    val xNorm: Float = 0f,
    val yNorm: Float = 0f,
    val widthNorm: Float = 0f,
    val heightNorm: Float = 0f,
    val isItalic: Boolean = false,
    val isRotated: Boolean = false,
)

data class ExtractedTitleBlock(
    val title: String,
    val minYNorm: Float,
    val maxYNorm: Float,
    val fontSizePt: Float,
    val endLineIndex: Int,
)

/**
 * Zotero-inspired local document title resolver shared across Android and Desktop:
 * 1. Inspects XMP `dc:title` and PDF Info `Title` metadata, repairing UTF-8/Latin-1 mojibake and
 *    filtering out authoring-tool placeholders, file paths, filenames, and raw IDs.
 * 2. When metadata lacks a trustworthy title, analyzes the first page's visual typography
 *    (largest prominent heading block in the upper area of page 1, ignoring running headers,
 *    watermarks, DOIs, arXiv stamps, copyright notices, and drop-caps).
 * 3. Falls back cleanly to the file's display name if neither metadata nor first-page layout yields
 *    a valid title.
 */
object LocalTitleExtractor {
    private val WHITESPACE_RE = Regex("\\s+")
    private val FILE_PATH_RE = Regex("^([A-Za-z]:[/\\\\]|\\\\\\\\|/|file://).*")
    private val FILE_EXT_RE = Regex(".*\\.(pdf|epub|docx?|pptx?|xlsx?|tex|dvi|ps|eps|odt|rtf|html?|indd|qxd|ai|pages|md|txt)$", RegexOption.IGNORE_CASE)
    private val URL_RE = Regex("^(https?://|www\\.).*", RegexOption.IGNORE_CASE)
    private val DOI_OR_ARXIV_RE = Regex("^(doi\\s*:?\\s*10\\.|10\\.\\d{4,}/|arxiv\\s*:\\s*\\d{4}\\.\\d+).*", RegexOption.IGNORE_CASE)
    private val OPAQUE_ID_RE = Regex("^[A-Za-z0-9_.-]{1,4}\\d{4,}[A-Za-z0-9_.-]*$")
    private val PURE_NUMBER_OR_DATE_RE = Regex("^[\\d\\s.,/\\-:()]+$")
    private val JUNK_PREFIXES = listOf(
        "microsoft word -",
        "microsoft word –",
        "microsoft powerpoint -",
        "microsoft excel -",
        "powerpoint presentation",
        "word document",
        "libreoffice",
        "openoffice",
        "adobe acrobat",
        "adobe indesign",
        "acrobat distiller",
        "scanned document",
        "camscanner",
        "img_",
        "scan_",
        "dsc_",
        "pxl_",
    )
    private val JUNK_EXACT = setOf(
        "untitled",
        "untitled document",
        "no title",
        "title",
        "document",
        "document1",
        "document 1",
        "slide 1",
        "presentation",
        "presentation1",
        "paper",
        "article",
        "manuscript",
        "preprint",
        "draft",
        "abstract",
        "introduction",
        "contents",
        "table of contents",
        "full text",
        "pdf",
        "ebook",
        "book",
        "cover",
        "report",
        "thesis",
        "template",
        "default",
        "unknown",
        "none",
        "n/a",
        "null",
    )
    private val NON_TITLE_LINE_PREFIXES = listOf(
        "published as",
        "published in",
        "accepted at",
        "accepted to",
        "accepted for",
        "under review",
        "preprint.",
        "preprint ",
        "proceedings of",
        "journal of",
        "transactions on",
        "ieee ",
        "acm ",
        "springer",
        "elsevier",
        "copyright",
        "©",
        "issn",
        "isbn",
        "doi:",
        "doi ",
        "arxiv:",
        "vol.",
        "volume ",
        "chapter ",
        "available online",
        "contents lists available",
        "original article",
        "research article",
        "review article",
        "technical report",
        "working paper",
    )
    private val AUTHOR_AFFILIATION_HINTS = listOf(
        "@",
        "university of ",
        "institute of ",
        "department of ",
        "school of ",
        "faculty of ",
        "laboratory",
        "correspondence:",
        "corresponding author",
    )

    private val DC_TITLE_BLOCK_RE = Regex("<(?:[A-Za-z0-9_-]+:)?title\\b[^>]*>(.*?)</(?:[A-Za-z0-9_-]+:)?title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val RDF_LI_RE = Regex("<(?:[A-Za-z0-9_-]+:)?li\\b([^>]*)>(.*?)</(?:[A-Za-z0-9_-]+:)?li>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val XML_TAG_RE = Regex("<[^>]+>")

    fun resolvePdfTitle(
        xmpTitle: String?,
        infoTitle: String?,
        firstPageSpans: List<TitleTextSpan>,
        fallbackFileName: String,
    ): String {
        val cleanXmp = cleanMetadataTitle(xmpTitle)
        val cleanInfo = cleanMetadataTitle(infoTitle)
        val metaTitle = chooseBetterMetadataTitle(cleanXmp, cleanInfo)
        if (metaTitle != null) return metaTitle

        val pageTitle = extractTitleFromFirstPage(firstPageSpans)
        if (pageTitle != null) return pageTitle

        return cleanFileNameFallback(fallbackFileName)
    }

    fun resolveEpubTitle(
        opfTitle: String?,
        fallbackFileName: String,
    ): String {
        val clean = cleanMetadataTitle(opfTitle)
        return clean ?: cleanFileNameFallback(fallbackFileName)
    }

    fun cleanFileNameFallback(rawFileName: String): String {
        val base = rawFileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("(?i)\\.(pdf|epub)$"), "")
            .replace('_', ' ')
            .replace(WHITESPACE_RE, " ")
            .trim()
        return base.ifBlank { "Imported book" }
    }

    fun extractXmpTitle(xmpXml: String?): String? {
        if (xmpXml.isNullOrBlank()) return null
        val blockMatch = DC_TITLE_BLOCK_RE.find(xmpXml) ?: return null
        val inner = blockMatch.groupValues[1]
        val liMatches = RDF_LI_RE.findAll(inner).toList()
        val chosen = if (liMatches.isNotEmpty()) {
            val defaultLi = liMatches.firstOrNull {
                it.groupValues[1].contains("x-default", ignoreCase = true)
            } ?: liMatches.first()
            defaultLi.groupValues[2]
        } else {
            inner
        }
        val stripped = XML_TAG_RE.replace(chosen, " ")
        val unescaped = unescapeXmlEntities(stripped)
        return repairPdfMojibake(unescaped).replace(WHITESPACE_RE, " ").trim().takeIf { it.isNotEmpty() }
    }

    fun cleanMetadataTitle(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var s = repairPdfMojibake(raw)
            .replace('\u0000', ' ')
            .replace('\uFEFF', ' ')
            .replace(WHITESPACE_RE, " ")
            .trim()
        if (s.length >= 2 && ((s.startsWith('"') && s.endsWith('"')) || (s.startsWith('\'') && s.endsWith('\'')))) {
            s = s.substring(1, s.length - 1).trim()
        }
        if (s.length < 2 || s.length > 300) return null
        if (s.none { it.isLetter() }) return null
        if (FILE_PATH_RE.matches(s)) return null
        if (FILE_EXT_RE.matches(s)) return null
        if (URL_RE.matches(s)) return null
        if (DOI_OR_ARXIV_RE.matches(s)) return null
        if (OPAQUE_ID_RE.matches(s) && !s.contains(' ')) return null
        if (s.contains('_') && !s.contains(' ') && s.length <= 48) return null
        val lower = s.lowercase(Locale.ROOT)
        if (lower in JUNK_EXACT) return null
        if (JUNK_PREFIXES.any { lower.startsWith(it) }) return null
        return s
    }

    internal fun chooseBetterMetadataTitle(xmp: String?, info: String?): String? {
        if (xmp == null) return info
        if (info == null) return xmp
        if (xmp.equals(info, ignoreCase = true)) return xmp
        // Prefer XMP (native UTF-8) unless Info is clearly a non-truncated superset of XMP.
        if (info.length > xmp.length + 6 && info.startsWith(xmp, ignoreCase = true)) return info
        return xmp
    }

    private data class VisualLine(
        val text: String,
        val fontSizePt: Float,
        val isBold: Boolean,
        val yNorm: Float,
        val xMin: Float,
        val xMax: Float,
        val heightNorm: Float,
    )

    fun extractTitleFromFirstPage(spans: List<TitleTextSpan>): String? =
        extractTitleBlockFromFirstPage(spans)?.title

    fun extractTitleBlockFromFirstPage(spans: List<TitleTextSpan>): ExtractedTitleBlock? {
        if (spans.isEmpty()) return null
        val cleanedSpans = spans
            .filterNot { it.isRotated }
            .mapNotNull { span ->
                val t = repairPdfMojibake(span.text).replace(WHITESPACE_RE, " ").trim()
                if (t.isEmpty() || !span.fontSizePt.isFinite() || span.fontSizePt <= 1f) null
                else span.copy(text = t)
            }
            .filter { it.yNorm in -0.05f..1.05f }
        if (cleanedSpans.isEmpty()) return null

        val lines = buildVisualLines(cleanedSpans)
        if (lines.isEmpty()) return null

        val bodyFontSize = weightedMedianFontSize(lines)
        val upperLines = lines.filter { it.yNorm <= 0.72f }.ifEmpty { lines }

        // Candidate lines eligible to seed a title block.
        val candidates = upperLines.filterIndexed { _, line ->
            isEligibleTitleSeed(line, bodyFontSize, isVeryTop = line.yNorm < 0.08f, hasMultipleLines = lines.size > 1)
        }
        if (candidates.isEmpty()) return null

        val maxFont = candidates.maxOf { it.fontSizePt }
        // Require the title to stand out above body text, OR be bold/clearly at top on a sparse cover page.
        val sparseCover = lines.size <= 8
        val standsOut = maxFont >= bodyFontSize * 1.12f || sparseCover

        val seedIdxInLines = lines.indexOfFirst { line ->
            line in candidates &&
                line.fontSizePt >= maxFont * 0.90f &&
                (standsOut || (line.isBold && line.yNorm <= 0.28f && line.fontSizePt >= bodyFontSize * 0.98f))
        }
        if (seedIdxInLines < 0) return null

        val seed = lines[seedIdxInLines]
        val titleLines = ArrayList<VisualLine>(4)
        titleLines += seed
        var prev = seed
        var totalChars = seed.text.length
        var endLineIdx = seedIdxInLines

        for (i in (seedIdxInLines + 1) until lines.size) {
            if (titleLines.size >= 5 || totalChars >= 220) break
            val next = lines[i]
            if (next.yNorm > 0.78f) break
            val sizeRatio = next.fontSizePt / seed.fontSizePt.coerceAtLeast(1f)
            if (sizeRatio < 0.86f || sizeRatio > 1.15f) break
            val lineHeight = max(prev.heightNorm, next.heightNorm).coerceAtLeast(0.015f)
            val verticalGap = next.yNorm - prev.yNorm
            if (verticalGap < -0.01f || verticalGap > max(lineHeight * 2.6f, 0.065f)) break
            if (!isEligibleTitleContinuation(next)) break
            titleLines += next
            totalChars += next.text.length + 1
            prev = next
            endLineIdx = i
        }

        val joined = joinTitleLines(titleLines.map { it.text })
        val validated = validateExtractedPageTitle(joined) ?: return null
        val minY = titleLines.minOf { it.yNorm }
        val maxY = titleLines.maxOf { it.yNorm + it.heightNorm }
        return ExtractedTitleBlock(
            title = validated,
            minYNorm = minY,
            maxYNorm = maxY,
            fontSizePt = seed.fontSizePt,
            endLineIndex = endLineIdx,
        )
    }

    private fun buildVisualLines(spans: List<TitleTextSpan>): List<VisualLine> {
        val sorted = spans.sortedWith(compareBy<TitleTextSpan> { it.yNorm }.thenBy { it.xNorm })
        val groups = ArrayList<MutableList<TitleTextSpan>>()
        for (span in sorted) {
            val targetGroup = groups.lastOrNull()?.let { last ->
                val refY = last.first().yNorm
                val refH = max(last.maxOf { it.heightNorm }, span.heightNorm).coerceAtLeast(0.012f)
                val tol = max(refH * 0.55f, 0.008f)
                if (abs(span.yNorm - refY) <= tol) last else null
            }
            if (targetGroup != null) {
                targetGroup += span
            } else {
                groups += mutableListOf(span)
            }
        }
        return groups.mapNotNull { group ->
            group.sortBy { it.xNorm }
            val sb = StringBuilder()
            var weightedSize = 0.0
            var weightSum = 0.0
            var boldChars = 0
            var totalNonSpace = 0
            var minX = Float.MAX_VALUE
            var maxX = 0f
            var ySum = 0.0
            var maxH = 0f
            var prevEnd = -1f
            for (sp in group) {
                if (sb.isNotEmpty()) {
                    val gap = sp.xNorm - prevEnd
                    val approxCharW = (sp.widthNorm / sp.text.length.coerceAtLeast(1)).coerceIn(0.004f, 0.04f)
                    if (gap > approxCharW * 0.30f && !sb.endsWith(" ") && !sp.text.startsWith(" ")) {
                        sb.append(' ')
                    }
                }
                sb.append(sp.text)
                val nonSpace = sp.text.count { !it.isWhitespace() }.coerceAtLeast(1)
                weightedSize += sp.fontSizePt.toDouble() * nonSpace
                weightSum += nonSpace
                if (sp.isBold) boldChars += nonSpace
                totalNonSpace += nonSpace
                minX = min(minX, sp.xNorm)
                maxX = max(maxX, sp.xNorm + sp.widthNorm)
                ySum += sp.yNorm.toDouble() * nonSpace
                maxH = max(maxH, sp.heightNorm)
                prevEnd = max(prevEnd, sp.xNorm + sp.widthNorm)
            }
            val lineText = sb.toString().replace(WHITESPACE_RE, " ").trim()
            if (lineText.isEmpty()) return@mapNotNull null
            VisualLine(
                text = lineText,
                fontSizePt = (weightedSize / weightSum.coerceAtLeast(1.0)).toFloat(),
                isBold = boldChars * 2 >= totalNonSpace,
                yNorm = (ySum / weightSum.coerceAtLeast(1.0)).toFloat(),
                xMin = minX,
                xMax = maxX,
                heightNorm = maxH,
            )
        }
    }

    private fun weightedMedianFontSize(lines: List<VisualLine>): Float {
        val pairs = lines
            .map { it.fontSizePt to it.text.count { ch -> !ch.isWhitespace() }.coerceAtLeast(1) }
            .sortedBy { it.first }
        val totalWeight = pairs.sumOf { it.second }
        if (totalWeight <= 0) return lines.first().fontSizePt
        var acc = 0
        val half = totalWeight / 2
        for ((size, w) in pairs) {
            acc += w
            if (acc >= half) return size
        }
        return pairs.last().first
    }

    private fun isEligibleTitleSeed(
        line: VisualLine,
        bodyFontSize: Float,
        isVeryTop: Boolean,
        hasMultipleLines: Boolean,
    ): Boolean {
        val text = line.text
        val letterCount = text.count { it.isLetter() }
        // Reject single drop-caps, page numbers, and tiny labels.
        if (letterCount < 3) return false
        if (text.length > 220) return false
        if (hasMultipleLines && line.fontSizePt < 9f) return false
        if (isVeryTop && hasMultipleLines && line.fontSizePt <= bodyFontSize * 1.15f) return false
        if (isBoilerplateLine(text)) return false
        return true
    }

    private fun isEligibleTitleContinuation(line: VisualLine): Boolean {
        val text = line.text
        if (text.none { it.isLetter() }) return false
        if (isBoilerplateLine(text)) return false
        val lower = text.lowercase(Locale.ROOT)
        if (AUTHOR_AFFILIATION_HINTS.any { lower.contains(it) }) return false
        return true
    }

    private fun isBoilerplateLine(text: String): Boolean {
        val trimmed = text.trim()
        if (PURE_NUMBER_OR_DATE_RE.matches(trimmed)) return true
        if (URL_RE.matches(trimmed)) return true
        if (DOI_OR_ARXIV_RE.matches(trimmed)) return true
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in JUNK_EXACT) return true
        if (NON_TITLE_LINE_PREFIXES.any { lower.startsWith(it) }) return true
        if (AUTHOR_AFFILIATION_HINTS.any { lower.contains(it) }) return true
        return false
    }

    private fun joinTitleLines(lines: List<String>): String {
        val sb = StringBuilder()
        for (raw in lines) {
            val part = raw.trim()
            if (part.isEmpty()) continue
            if (sb.isEmpty()) {
                sb.append(part)
            } else if (sb.length >= 2 && sb[sb.length - 1] == '-' && sb[sb.length - 2].isLetter() && part.first().isLowerCase()) {
                // Rejoin hyphenated word split across lines (e.g. "Multi-\nmodal" -> "Multimodal").
                sb.deleteCharAt(sb.length - 1)
                sb.append(part)
            } else {
                sb.append(' ').append(part)
            }
        }
        return sb.toString().replace(WHITESPACE_RE, " ").trim()
    }

    private fun validateExtractedPageTitle(raw: String): String? {
        val cleaned = cleanMetadataTitle(raw) ?: return null
        if (cleaned.count { it.isLetter() } < 3) return null
        if (cleaned.length > 220) return cleaned.take(220).substringBeforeLast(' ').trim().takeIf { it.length >= 3 }
        return cleaned
    }

    internal fun unescapeXmlEntities(raw: String): String {
        if (!raw.contains('&')) return raw
        val numericReplaced = Regex("&#(x?[0-9A-Fa-f]+);").replace(raw) { m ->
            val token = m.groupValues[1]
            val code = if (token.startsWith("x", ignoreCase = true)) {
                token.substring(1).toIntOrNull(16)
            } else {
                token.toIntOrNull(10)
            }
            if (code != null && code in 0x20..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        return numericReplaced
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
    }

    /**
     * Repairs classic UTF-8-bytes-decoded-as-Latin-1 mojibake (e.g. `PrÃ³logo` -> `Prólogo`).
     * Leaves valid UTF-8 and pure ASCII strings completely unchanged.
     */
    fun repairPdfMojibake(raw: String): String {
        if (raw.isEmpty()) return raw
        var hasLead = false
        for (ch in raw) {
            val code = ch.code
            if (code > 0xFF) return raw
            if (code in 0xC2..0xF4) hasLead = true
        }
        if (!hasLead) return raw
        val bytes = ByteArray(raw.length) { raw[it].code.toByte() }
        var i = 0
        var multiByteCount = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            when {
                b0 < 0x80 -> i += 1
                b0 in 0xC2..0xDF -> {
                    if (i + 1 >= bytes.size || (bytes[i + 1].toInt() and 0xC0) != 0x80) return raw
                    multiByteCount++
                    i += 2
                }
                b0 in 0xE0..0xEF -> {
                    if (i + 2 >= bytes.size ||
                        (bytes[i + 1].toInt() and 0xC0) != 0x80 ||
                        (bytes[i + 2].toInt() and 0xC0) != 0x80
                    ) return raw
                    multiByteCount++
                    i += 3
                }
                b0 in 0xF0..0xF4 -> {
                    if (i + 3 >= bytes.size ||
                        (bytes[i + 1].toInt() and 0xC0) != 0x80 ||
                        (bytes[i + 2].toInt() and 0xC0) != 0x80 ||
                        (bytes[i + 3].toInt() and 0xC0) != 0x80
                    ) return raw
                    multiByteCount++
                    i += 4
                }
                else -> return raw
            }
        }
        if (multiByteCount == 0) return raw
        return String(bytes, Charsets.UTF_8)
    }
}
