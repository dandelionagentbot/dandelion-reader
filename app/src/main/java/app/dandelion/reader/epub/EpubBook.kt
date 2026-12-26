package app.dandelion.reader.epub

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em
import app.dandelion.reader.data.ExtractedBookMetadata
import app.dandelion.reader.data.LocalBookMetadataExtractor
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.util.LinkedHashMap
import java.util.zip.ZipFile
import kotlin.math.max
import kotlin.math.min

class InvalidEpub(cause: Throwable? = null) : IOException("Invalid, encrypted or unsupported EPUB.", cause)

enum class EpubTextAlign {
    DEFAULT,
    START,
    CENTER,
    END,
    JUSTIFY,
}

data class EpubTarget(
    val section: Int,
    val fragment: String = "",
    val label: String = "",
    val depth: Int = 0,
)

data class EpubFootnote(
    val id: String,
    val label: String,
    val text: String,
    val target: EpubTarget,
)

data class EpubSearchMatch(
    val section: Int,
    val chapterTitle: String,
    val blockIndex: Int,
    val snippet: String,
    val matchStart: Int,
    val matchEnd: Int,
)

sealed class EpubBlock {
    abstract val anchors: Map<String, Int>

    data class Heading(
        val level: Int,
        val text: AnnotatedString,
        override val anchors: Map<String, Int> = emptyMap(),
    ) : EpubBlock()

    data class Paragraph(
        val text: AnnotatedString,
        val indent: Boolean = false,
        val align: EpubTextAlign = EpubTextAlign.DEFAULT,
        override val anchors: Map<String, Int> = emptyMap(),
    ) : EpubBlock()

    data class Blockquote(
        val text: AnnotatedString,
        override val anchors: Map<String, Int> = emptyMap(),
    ) : EpubBlock()

    data class CodeBlock(
        val text: String,
        override val anchors: Map<String, Int> = emptyMap(),
    ) : EpubBlock()

    data class ListItem(
        val marker: String,
        val depth: Int,
        val text: AnnotatedString,
        override val anchors: Map<String, Int> = emptyMap(),
    ) : EpubBlock()

    data class Image(
        val resourcePath: String,
        val alt: String = "",
        val caption: String? = null,
        override val anchors: Map<String, Int> = emptyMap(),
    ) : EpubBlock()

    data class Table(
        val rows: List<List<String>>,
        val hasHeader: Boolean = false,
        override val anchors: Map<String, Int> = emptyMap(),
    ) : EpubBlock()

    data class HorizontalRule(
        override val anchors: Map<String, Int> = emptyMap(),
    ) : EpubBlock()
}

data class EpubSection(
    val index: Int,
    val path: String,
    val title: String,
    val blocks: List<EpubBlock>,
    val anchors: Map<String, Int>,
    val text: AnnotatedString,
    val images: Map<Int, String>,
) {
    val isEmpty: Boolean get() = blocks.isEmpty()
}

/**
 * Foliate-inspired offline EPUB2/EPUB3 engine.
 * Reads only named resources inside the ZIP archive — zero extraction, zero script execution,
 * zero network requests — with hierarchical TOC, structured typography blocks, weighted overall
 * book progress, full-text search, and footnote popover resolution.
 */
class EpubBook private constructor(
    val file: File,
    val title: String,
    val authors: List<String>,
    val language: String,
    val description: String,
    val spine: List<String>,
    val toc: List<EpubTarget>,
    val cover: String?,
    val rtl: Boolean,
    private val sectionWeights: DoubleArray,
    val publisher: String = "",
    val subjects: List<String> = emptyList(),
    val series: String = "",
    val seriesIndex: String = "",
    val isbn: String = "",
    val publishedDate: String = "",
) : AutoCloseable {

    fun extractMetadata(fallbackFileName: String): ExtractedBookMetadata =
        LocalBookMetadataExtractor.resolveEpubMetadata(
            opfTitle = title,
            opfAuthors = authors,
            opfDescription = description,
            opfSubjects = subjects,
            opfSeries = series,
            opfSeriesIndex = seriesIndex,
            opfPublisher = publisher,
            opfLanguage = language,
            opfIsbn = isbn,
            opfDate = publishedDate,
            fallbackFileName = fallbackFileName,
        )

    private val zipLock = Any()
    private var openZip: ZipFile? = null
    @Volatile private var closed = false
    private val sectionCache = object : LinkedHashMap<Int, EpubSection>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, EpubSection>?): Boolean = size > MAX_CACHED_SECTIONS
    }
    private val imageCache = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > MAX_CACHED_IMAGES
    }

    val sectionCount: Int get() = spine.size

    private val totalWeight: Double = sectionWeights.sum().coerceAtLeast(1.0)
    private val cumulativeWeights: DoubleArray = DoubleArray(spine.size + 1).also { acc ->
        var running = 0.0
        for (i in spine.indices) {
            acc[i] = running
            running += sectionWeights[i]
        }
        acc[spine.size] = running
    }

    /** Foliate-style size-weighted overall book progress in [0f, 1f]. */
    fun overallProgress(sectionIndex: Int, sectionFraction: Float): Float {
        if (spine.isEmpty()) return 0f
        val idx = sectionIndex.coerceIn(0, spine.lastIndex)
        val clamped = sectionFraction.coerceIn(0f, 1f)
        val pos = cumulativeWeights[idx] + sectionWeights[idx] * clamped
        return (pos / totalWeight).toFloat().coerceIn(0f, 1f)
    }

    /** Maps a weighted overall progress in [0f, 1f] back to (sectionIndex, sectionFraction). */
    fun positionForOverallProgress(overall: Float): Pair<Int, Float> {
        if (spine.isEmpty()) return 0 to 0f
        val target = overall.coerceIn(0f, 1f).toDouble() * totalWeight
        for (i in spine.indices) {
            val end = cumulativeWeights[i + 1]
            if (target <= end || i == spine.lastIndex) {
                val start = cumulativeWeights[i]
                val w = sectionWeights[i].coerceAtLeast(1.0)
                val frac = ((target - start) / w).toFloat().coerceIn(0f, 1f)
                return i to frac
            }
        }
        return spine.lastIndex to 1f
    }

    /** Normalized [0f, 1f] tick positions for chapter markers along the progress scrubber. */
    fun chapterTicks(): List<Float> {
        if (spine.size <= 1) return emptyList()
        val sections = if (toc.isNotEmpty()) {
            toc.filter { it.depth == 0 }.map { it.section }.distinct().sorted()
        } else {
            spine.indices.toList()
        }
        return sections.mapNotNull { idx ->
            if (idx !in spine.indices) null
            else (cumulativeWeights[idx] / totalWeight).toFloat().coerceIn(0f, 1f)
        }
    }

    fun chapterTitleFor(sectionIndex: Int): String {
        val exactChapter = toc.firstOrNull { it.section == sectionIndex && it.depth == 0 && it.label.isNotBlank() }
            ?: toc.firstOrNull { it.section == sectionIndex && it.label.isNotBlank() }
            ?: toc.lastOrNull { it.section < sectionIndex && it.depth == 0 && it.label.isNotBlank() }
            ?: toc.lastOrNull { it.section <= sectionIndex && it.label.isNotBlank() }
        if (exactChapter != null) return exactChapter.label
        val sec = runCatching { section(sectionIndex) }.getOrNull()
        return sec?.title?.takeIf { it.isNotBlank() } ?: title.ifBlank { "Section ${sectionIndex + 1}" }
    }

    private fun withZipLocked(): ZipFile {
        check(!closed) { "EPUB book is closed." }
        return openZip ?: ZipFile(file).also { openZip = it }
    }

    fun image(path: String): ByteArray = synchronized(zipLock) {
        imageCache[path]?.let { return it }
        val bytes = withZipLocked().resource(path, 16 * MIB)
        if (bytes.size <= 4 * MIB) {
            imageCache[path] = bytes
        }
        bytes
    }

    fun target(path: String): EpubTarget? = target(spine, path, "", 0)

    /**
     * Resolves a Foliate-style footnote or endnote target (`#id` in same or another spine section)
     * into concise readable text for an inline popover without leaving the current reading position.
     */
    fun resolveFootnote(href: String, label: String = ""): EpubFootnote? {
        val resolvedTarget = target(href) ?: return null
        if (resolvedTarget.fragment.isBlank()) return null
        val path = spine.getOrNull(resolvedTarget.section) ?: return null
        return runCatching {
            val doc = synchronized(zipLock) { withZipLocked().xml(path) }
            val el = doc.getElementById(resolvedTarget.fragment)
                ?: doc.selectFirst("[id=\"${resolvedTarget.fragment.replace("\"", "")}\"]")
                ?: return@runCatching null
            val rawText = el.text().replace(whitespace, " ").trim()
            if (rawText.isBlank()) return@runCatching null
            val trimmed = if (rawText.length > 1400) rawText.take(1400).trimEnd() + "…" else rawText
            EpubFootnote(
                id = resolvedTarget.fragment,
                label = label.ifBlank { resolvedTarget.fragment },
                text = trimmed,
                target = resolvedTarget,
            )
        }.getOrNull()
    }

    fun section(index: Int): EpubSection {
        val safeIdx = index.coerceIn(0, spine.lastIndex)
        synchronized(zipLock) {
            sectionCache[safeIdx]?.let { return it }
        }
        val path = spine[safeIdx]
        val doc = synchronized(zipLock) { withZipLocked().xml(path) }
        val parsed = parseSection(safeIdx, path, doc)
        synchronized(zipLock) {
            sectionCache[safeIdx] = parsed
        }
        return parsed
    }

    fun search(query: String, maxMatches: Int = 200): List<EpubSearchMatch> {
        val needle = query.trim()
        if (needle.length < 2) return emptyList()
        val lowerNeedle = needle.lowercase()
        val results = ArrayList<EpubSearchMatch>()
        for (i in spine.indices) {
            if (results.size >= maxMatches) break
            val sec = runCatching { section(i) }.getOrNull() ?: continue
            val chapTitle = toc.lastOrNull { it.section <= i && it.label.isNotBlank() }?.label
                ?: sec.title.ifBlank { "Section ${i + 1}" }
            sec.blocks.forEachIndexed { bIdx, block ->
                if (results.size >= maxMatches) return@forEachIndexed
                val raw = blockPlainText(block)
                if (raw.isEmpty()) return@forEachIndexed
                val lower = raw.lowercase()
                var from = 0
                while (results.size < maxMatches) {
                    val hit = lower.indexOf(lowerNeedle, from)
                    if (hit < 0) break
                    val snipStart = max(0, hit - 42)
                    val snipEnd = min(raw.length, hit + needle.length + 58)
                    val prefix = if (snipStart > 0) "…" else ""
                    val suffix = if (snipEnd < raw.length) "…" else ""
                    val snippet = prefix + raw.substring(snipStart, snipEnd).replace('\n', ' ').trim() + suffix
                    results += EpubSearchMatch(
                        section = i,
                        chapterTitle = chapTitle,
                        blockIndex = bIdx,
                        snippet = snippet,
                        matchStart = hit,
                        matchEnd = hit + needle.length,
                    )
                    from = hit + needle.length
                }
            }
        }
        return results
    }

    override fun close() {
        synchronized(zipLock) {
            closed = true
            sectionCache.clear()
            imageCache.clear()
            runCatching { openZip?.close() }
            openZip = null
        }
    }

    private fun parseSection(index: Int, path: String, doc: Document): EpubSection {
        val body = doc.selectFirst("body, *|body") ?: doc
        val docTitle = doc.selectFirst("head > title, *|head > *|title")?.text()?.trim().orEmpty()
        val blocks = ArrayList<EpubBlock>()
        val sectionAnchors = LinkedHashMap<String, Int>()
        val flatText = AnnotatedString.Builder()
        val flatImages = LinkedHashMap<Int, String>()
        var firstHeadingTitle = ""

        val pendingAnchors = ArrayList<String>()

        fun emitBlock(block: EpubBlock) {
            val blockIdx = blocks.size
            for (a in pendingAnchors) {
                sectionAnchors.putIfAbsent(a, blockIdx)
            }
            for ((a, _) in block.anchors) {
                sectionAnchors.putIfAbsent(a, blockIdx)
            }
            pendingAnchors.clear()
            blocks += block
            // Maintain compatibility flat text/image summary for validation and fallback consumers
            val plain = blockPlainText(block)
            if (plain.isNotEmpty()) {
                if (flatText.length > 0) flatText.append("\n\n")
                flatText.append(plain)
            } else if (block is EpubBlock.Image) {
                flatImages[flatText.length] = block.resourcePath
                flatText.append('\uFFFC')
            }
        }

        fun detectAlign(el: Element): EpubTextAlign {
            val style = el.attr("style").lowercase().replace(" ", "")
            val cls = el.className().lowercase()
            return when {
                "text-align:center" in style || el.attr("align").equals("center", true) ||
                    cls.contains("center") || cls.contains("titlepage") -> EpubTextAlign.CENTER
                "text-align:right" in style || el.attr("align").equals("right", true) -> EpubTextAlign.END
                "text-align:left" in style || el.attr("align").equals("left", true) -> EpubTextAlign.START
                "text-align:justify" in style -> EpubTextAlign.JUSTIFY
                else -> EpubTextAlign.DEFAULT
            }
        }

        fun collectInline(
            node: Node,
            builder: AnnotatedString.Builder,
            localAnchors: MutableMap<String, Int>,
            depth: Int,
            pre: Boolean = false,
            inlineImages: MutableList<EpubBlock.Image>? = null,
        ) {
            if (depth > 100) throw InvalidEpub()
            if (node is TextNode) {
                val raw = node.wholeText
                if (pre) {
                    builder.append(raw)
                    return
                }
                val normalized = whitespace.replace(raw, " ")
                if (normalized.isEmpty()) return
                val needLeadingSpace = normalized.startsWith(' ') && builder.length > 0 && !builder.toAnnotatedString().endsWith(' ') && !builder.toAnnotatedString().endsWith('\n')
                val trimmed = normalized.trim(' ')
                if (needLeadingSpace && trimmed.isNotEmpty()) builder.append(' ')
                if (trimmed.isNotEmpty()) builder.append(trimmed)
                if (normalized.endsWith(' ') && builder.length > 0 && !builder.toAnnotatedString().endsWith(' ') && !builder.toAnnotatedString().endsWith('\n')) {
                    builder.append(' ')
                }
                return
            }
            if (node !is Element) return
            val tag = node.normalName().substringAfterLast(':')
            if (tag in ignored || isHidden(node)) return
            if (node.id().isNotEmpty()) {
                localAnchors.putIfAbsent(node.id(), builder.length)
            }
            if (tag == "br") {
                builder.append('\n')
                return
            }
            if (tag == "img" || tag == "image") {
                val src = node.attr("src").ifBlank { node.attr("href").ifBlank { node.attr("xlink:href") } }
                val resource = resolve(path, src) ?: return
                inlineImages?.add(EpubBlock.Image(resourcePath = resource, alt = node.attr("alt").trim()))
                return
            }
            val start = builder.length
            for (child in node.childNodes()) {
                collectInline(child, builder, localAnchors, depth + 1, pre || tag == "pre", inlineImages)
            }
            val end = builder.length
            if (end > start) {
                when (tag) {
                    "strong", "b" -> builder.addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, end)
                    "em", "i", "cite", "dfn", "var" -> builder.addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, end)
                    "u", "ins" -> builder.addStyle(SpanStyle(textDecoration = TextDecoration.Underline), start, end)
                    "s", "strike", "del" -> builder.addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), start, end)
                    "code", "kbd", "samp", "tt" -> builder.addStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.9.em), start, end)
                    "small" -> builder.addStyle(SpanStyle(fontSize = 0.85.em), start, end)
                    "sup" -> builder.addStyle(SpanStyle(fontSize = 0.72.em, baselineShift = BaselineShift.Superscript), start, end)
                    "sub" -> builder.addStyle(SpanStyle(fontSize = 0.72.em, baselineShift = BaselineShift.Subscript), start, end)
                    "a" -> {
                        val rawHref = node.attr("href").trim()
                        val resolvedHref = if (rawHref.startsWith("http://", true) || rawHref.startsWith("https://", true)) {
                            rawHref
                        } else {
                            resolve(path, rawHref)
                        }
                        if (resolvedHref != null) {
                            builder.addStringAnnotation(TAG_EPUB_HREF, resolvedHref, start, end)
                            val epubType = node.attr("epub:type").lowercase()
                            val role = node.attr("role").lowercase()
                            val linkText = builder.toAnnotatedString().text.substring(start, end).trim()
                            val looksLikeNoteRef = "noteref" in epubType ||
                                "doc-noteref" in role ||
                                node.selectFirst("sup") != null ||
                                node.parent()?.normalName()?.substringAfterLast(':') == "sup" ||
                                footnoteTextPattern.matches(linkText)
                            if (looksLikeNoteRef && resolvedHref.contains('#')) {
                                builder.addStringAnnotation(TAG_EPUB_NOTEREF, resolvedHref, start, end)
                            }
                            builder.addStyle(SpanStyle(textDecoration = TextDecoration.Underline), start, end)
                        }
                    }
                }
            }
        }

        fun trimAnnotated(src: AnnotatedString): AnnotatedString {
            val txt = src.text
            var s = 0
            var e = txt.length
            while (s < e && txt[s].isWhitespace()) s++
            while (e > s && txt[e - 1].isWhitespace()) e--
            if (s == 0 && e == txt.length) return src
            if (s >= e) return AnnotatedString("")
            return src.subSequence(s, e)
        }

        fun flushLooseInline(
            inlineNodes: MutableList<Node>,
            align: EpubTextAlign,
            depth: Int,
        ) {
            if (inlineNodes.isEmpty()) return
            val b = AnnotatedString.Builder()
            val anchors = LinkedHashMap<String, Int>()
            val imgs = ArrayList<EpubBlock.Image>()
            for (n in inlineNodes) {
                collectInline(n, b, anchors, depth + 1, pre = false, inlineImages = imgs)
            }
            inlineNodes.clear()
            val trimmed = trimAnnotated(b.toAnnotatedString())
            if (trimmed.isNotEmpty()) {
                emitBlock(EpubBlock.Paragraph(trimmed, indent = false, align = align, anchors = anchors))
            }
            for (img in imgs) emitBlock(img)
        }

        var prevWasParagraph = false

        fun walkBlocks(node: Node, depth: Int, listDepth: Int = 0) {
            if (depth > 100) throw InvalidEpub()
            if (node !is Element) return
            val tag = node.normalName().substringAfterLast(':')
            if (tag in ignored || isHidden(node)) return
            if (node.id().isNotEmpty()) {
                pendingAnchors += node.id()
            }

            when (tag) {
                "h1", "h2", "h3", "h4", "h5", "h6" -> {
                    val level = tag[1].digitToInt().coerceIn(1, 6)
                    val b = AnnotatedString.Builder()
                    val anchors = LinkedHashMap<String, Int>()
                    val imgs = ArrayList<EpubBlock.Image>()
                    for (c in node.childNodes()) collectInline(c, b, anchors, depth + 1, inlineImages = imgs)
                    val text = trimAnnotated(b.toAnnotatedString())
                    if (text.isNotEmpty()) {
                        if (firstHeadingTitle.isEmpty()) firstHeadingTitle = text.text
                        emitBlock(EpubBlock.Heading(level, text, anchors))
                    }
                    for (img in imgs) emitBlock(img)
                    prevWasParagraph = false
                }

                "p" -> {
                    val b = AnnotatedString.Builder()
                    val anchors = LinkedHashMap<String, Int>()
                    val imgs = ArrayList<EpubBlock.Image>()
                    for (c in node.childNodes()) collectInline(c, b, anchors, depth + 1, inlineImages = imgs)
                    val text = trimAnnotated(b.toAnnotatedString())
                    val align = detectAlign(node)
                    val style = node.attr("style").lowercase().replace(" ", "")
                    val noIndent = "text-indent:0" in style || align == EpubTextAlign.CENTER || !prevWasParagraph
                    if (text.isNotEmpty()) {
                        emitBlock(EpubBlock.Paragraph(text, indent = !noIndent, align = align, anchors = anchors))
                        prevWasParagraph = true
                    }
                    for (img in imgs) {
                        emitBlock(img)
                        prevWasParagraph = false
                    }
                }

                "blockquote" -> {
                    val b = AnnotatedString.Builder()
                    val anchors = LinkedHashMap<String, Int>()
                    val imgs = ArrayList<EpubBlock.Image>()
                    val children = node.childNodes()
                    var firstChild = true
                    for (c in children) {
                        if (c is Element && c.normalName().substringAfterLast(':') == "p") {
                            if (!firstChild && b.length > 0) b.append("\n\n")
                            for (gc in c.childNodes()) collectInline(gc, b, anchors, depth + 2, inlineImages = imgs)
                            firstChild = false
                        } else {
                            collectInline(c, b, anchors, depth + 1, inlineImages = imgs)
                            if (b.length > 0) firstChild = false
                        }
                    }
                    val text = trimAnnotated(b.toAnnotatedString())
                    if (text.isNotEmpty()) emitBlock(EpubBlock.Blockquote(text, anchors))
                    for (img in imgs) emitBlock(img)
                    prevWasParagraph = false
                }

                "pre" -> {
                    val raw = node.wholeText().trim('\n', '\r')
                    if (raw.isNotBlank()) {
                        emitBlock(EpubBlock.CodeBlock(raw))
                    }
                    prevWasParagraph = false
                }

                "ul", "ol" -> {
                    val ordered = tag == "ol"
                    var itemNum = node.attr("start").toIntOrNull() ?: 1
                    for (child in node.children()) {
                        val cTag = child.normalName().substringAfterLast(':')
                        if (cTag == "li") {
                            if (child.id().isNotEmpty()) pendingAnchors += child.id()
                            val marker = if (ordered) "${itemNum++}." else if (listDepth == 0) "•" else "◦"
                            val b = AnnotatedString.Builder()
                            val anchors = LinkedHashMap<String, Int>()
                            val imgs = ArrayList<EpubBlock.Image>()
                            val nestedLists = ArrayList<Element>()
                            for (liChild in child.childNodes()) {
                                val lt = (liChild as? Element)?.normalName()?.substringAfterLast(':')
                                if (liChild is Element && (lt == "ul" || lt == "ol")) {
                                    nestedLists.add(liChild)
                                } else {
                                    collectInline(liChild, b, anchors, depth + 2, inlineImages = imgs)
                                }
                            }
                            val text = trimAnnotated(b.toAnnotatedString())
                            if (text.isNotEmpty()) {
                                emitBlock(EpubBlock.ListItem(marker, listDepth, text, anchors))
                            }
                            for (img in imgs) emitBlock(img)
                            for (nl in nestedLists) walkBlocks(nl, depth + 2, listDepth + 1)
                        } else {
                            walkBlocks(child, depth + 1, listDepth)
                        }
                    }
                    prevWasParagraph = false
                }

                "figure" -> {
                    val imgEl = node.selectFirst("img, image, *|image")
                    val caption = node.selectFirst("figcaption")?.text()?.replace(whitespace, " ")?.trim()?.takeIf { it.isNotBlank() }
                    if (imgEl != null) {
                        val src = imgEl.attr("src").ifBlank { imgEl.attr("href").ifBlank { imgEl.attr("xlink:href") } }
                        val resource = resolve(path, src)
                        if (resource != null) {
                            emitBlock(EpubBlock.Image(resource, alt = imgEl.attr("alt").trim(), caption = caption))
                            prevWasParagraph = false
                            return
                        }
                    }
                    for (c in node.children()) walkBlocks(c, depth + 1, listDepth)
                }

                "img", "image", "svg" -> {
                    val imgEl = if (tag == "svg") node.selectFirst("image, *|image") else node
                    if (imgEl != null) {
                        val src = imgEl.attr("src").ifBlank { imgEl.attr("href").ifBlank { imgEl.attr("xlink:href") } }
                        val resource = resolve(path, src)
                        if (resource != null) {
                            emitBlock(EpubBlock.Image(resource, alt = imgEl.attr("alt").trim()))
                            prevWasParagraph = false
                        }
                    }
                }

                "hr" -> {
                    emitBlock(EpubBlock.HorizontalRule())
                    prevWasParagraph = false
                }

                "table" -> {
                    val rows = ArrayList<List<String>>()
                    var hasHeader = false
                    for (tr in node.select("tr")) {
                        val cells = tr.children()
                            .filter { it.normalName().substringAfterLast(':') in setOf("th", "td") }
                        if (cells.isEmpty()) continue
                        if (rows.isEmpty() && cells.all { it.normalName().substringAfterLast(':') == "th" }) {
                            hasHeader = true
                        }
                        rows += cells.map { it.text().replace(whitespace, " ").trim() }
                    }
                    if (rows.isNotEmpty()) {
                        emitBlock(EpubBlock.Table(rows, hasHeader))
                        prevWasParagraph = false
                    }
                }

                else -> {
                    // Container element (body, div, section, article, aside, main, header, dt, dd...)
                    val containerAlign = detectAlign(node)
                    val looseInline = ArrayList<Node>()
                    for (child in node.childNodes()) {
                        val childTag = (child as? Element)?.normalName()?.substringAfterLast(':')
                        if (childTag != null && childTag in blockContainers) {
                            flushLooseInline(looseInline, containerAlign, depth)
                            walkBlocks(child, depth + 1, listDepth)
                        } else {
                            looseInline += child
                        }
                    }
                    flushLooseInline(looseInline, containerAlign, depth)
                }
            }
        }

        walkBlocks(body, 0)
        val sectionTitle = firstHeadingTitle.ifBlank { docTitle }
        return EpubSection(
            index = index,
            path = path,
            title = sectionTitle,
            blocks = blocks,
            anchors = sectionAnchors,
            text = flatText.toAnnotatedString(),
            images = flatImages,
        )
    }

    companion object {
        const val TAG_EPUB_HREF = "epub"
        const val TAG_EPUB_NOTEREF = "epub_noteref"

        private const val MIB = 1024 * 1024
        private const val MAX_CACHED_SECTIONS = 16
        private const val MAX_CACHED_IMAGES = 16
        private val whitespace = Regex("[ \\t\\n\\r]+")
        private val footnoteTextPattern = Regex("^(\\[?\\d{1,4}\\]?|\\*+|†|‡|§|[a-z]\\)|\\([0-9]{1,3}\\))$", RegexOption.IGNORE_CASE)
        private val ignored = setOf("head", "style", "script", "iframe", "object", "audio", "video", "noscript", "title")
        private val blockContainers = setOf(
            "div", "p", "li", "pre", "ul", "ol", "table", "figure", "hr", "svg",
            "dt", "dd", "dl", "section", "article", "aside", "main", "header", "footer",
            "blockquote", "figcaption", "h1", "h2", "h3", "h4", "h5", "h6", "nav", "address",
        )

        private fun isHidden(el: Element): Boolean {
            if (el.hasAttr("hidden")) return true
            val style = el.attr("style").replace(" ", "").lowercase()
            return "display:none" in style || "visibility:hidden" in style
        }

        fun blockPlainText(block: EpubBlock): String = when (block) {
            is EpubBlock.Heading -> block.text.text
            is EpubBlock.Paragraph -> block.text.text
            is EpubBlock.Blockquote -> block.text.text
            is EpubBlock.CodeBlock -> block.text
            is EpubBlock.ListItem -> "${block.marker} ${block.text.text}"
            is EpubBlock.Image -> block.caption.orEmpty()
            is EpubBlock.Table -> block.rows.joinToString("\n") { it.joinToString(" | ") }
            is EpubBlock.HorizontalRule -> ""
        }

        fun open(file: File): EpubBook = try {
            ZipFile(file).use { zip ->
                if (zip.size() > 50_000) throw InvalidEpub()
                val container = zip.xml("META-INF/container.xml")
                val opf = container.selectFirst("rootfile, *|rootfile")?.attr("full-path") ?: throw InvalidEpub()
                val pkg = zip.xml(opf)
                val manifest = pkg.select("manifest > item, *|manifest > *|item").associateBy { it.id() }
                fun itemPath(item: Element?) = item?.let { resolve(opf, it.attr("href")) }
                val spineNode = pkg.selectFirst("spine, *|spine") ?: throw InvalidEpub()
                val spine = spineNode.select("itemref, *|itemref").mapNotNull { itemPath(manifest[it.attr("idref")]) }
                if (spine.isEmpty() || spine.size > 10_000 || spine.any { zip.getEntry(it) == null }) throw InvalidEpub()
                val weights = DoubleArray(spine.size) { i ->
                    zip.getEntry(spine[i])?.size?.coerceAtLeast(256L)?.toDouble() ?: 1024.0
                }
                val coverId = pkg.selectFirst("meta[name=cover]")?.attr("content")
                val cover = itemPath(
                    manifest.values.firstOrNull { "cover-image" in it.attr("properties").split(' ') }
                        ?: manifest[coverId],
                )
                val nav = itemPath(manifest.values.firstOrNull { "nav" in it.attr("properties").split(' ') })
                val ncx = itemPath(
                    manifest[spineNode.attr("toc")]
                        ?: manifest.values.firstOrNull { it.attr("media-type") == "application/x-dtbncx+xml" },
                )
                val toc = runCatching {
                    when {
                        nav != null -> parseNavToc(zip.xml(nav), nav, spine)
                        ncx != null -> parseNcxToc(zip.xml(ncx), ncx, spine)
                        else -> emptyList()
                    }
                }.getOrDefault(emptyList())

                val metaTitle = pkg.selectFirst("metadata > *|title, metadata > title")?.text()?.trim().orEmpty()
                val metaAuthors = pkg.select("metadata > *|creator, metadata > creator").eachText().map { it.trim() }.filter { it.isNotBlank() }
                val metaLang = pkg.selectFirst("metadata > *|language, metadata > language")?.text()?.trim().orEmpty()
                val metaDesc = pkg.selectFirst("metadata > *|description, metadata > description")?.text()?.trim().orEmpty()
                val metaPublisher = pkg.selectFirst("metadata > *|publisher, metadata > publisher")?.text()?.trim().orEmpty()
                val metaSubjects = pkg.select("metadata > *|subject, metadata > subject").eachText().map { it.trim() }.filter { it.isNotBlank() }
                val metaDate = pkg.selectFirst("metadata > *|date, metadata > date")?.text()?.trim().orEmpty()

                val calibreSeries = pkg.selectFirst("metadata > meta[name=calibre:series]")?.attr("content")?.trim().orEmpty()
                val calibreSeriesIndex = pkg.selectFirst("metadata > meta[name=calibre:series_index]")?.attr("content")?.trim().orEmpty()
                val collectionEl = pkg.selectFirst("metadata > meta[property=belongs-to-collection]")
                val collectionSeries = collectionEl?.text()?.trim().orEmpty()
                val collectionId = collectionEl?.id().orEmpty()
                val collectionPos = if (collectionId.isNotEmpty()) {
                    pkg.selectFirst("metadata > meta[property=group-position][refines=#$collectionId]")?.text()?.trim().orEmpty()
                } else {
                    pkg.selectFirst("metadata > meta[property=group-position]")?.text()?.trim().orEmpty()
                }
                val metaSeries = calibreSeries.ifBlank { collectionSeries }
                val metaSeriesIndex = if (calibreSeries.isNotBlank()) calibreSeriesIndex else collectionPos

                val metaIsbn = pkg.select("metadata > *|identifier, metadata > identifier")
                    .firstNotNullOfOrNull { el ->
                        val scheme = el.attr("opf:scheme").ifBlank { el.attr("scheme") }
                        val raw = el.text().trim()
                        if (scheme.equals("ISBN", ignoreCase = true) || raw.startsWith("urn:isbn:", ignoreCase = true)) {
                            LocalBookMetadataExtractor.normalizeIsbn(raw)
                        } else {
                            LocalBookMetadataExtractor.normalizeIsbn(raw)
                        }
                    }.orEmpty()

                EpubBook(
                    file = file,
                    title = metaTitle,
                    authors = metaAuthors,
                    language = metaLang,
                    description = metaDesc,
                    spine = spine,
                    toc = toc,
                    cover = cover,
                    rtl = spineNode.attr("page-progression-direction").equals("rtl", ignoreCase = true),
                    sectionWeights = weights,
                    publisher = metaPublisher,
                    subjects = metaSubjects,
                    series = metaSeries,
                    seriesIndex = metaSeriesIndex,
                    isbn = metaIsbn,
                    publishedDate = metaDate,
                )
            }
        } catch (e: InvalidEpub) {
            throw e
        } catch (e: Exception) {
            throw InvalidEpub(e)
        }

        private fun parseNavToc(doc: Document, navPath: String, spine: List<String>): List<EpubTarget> {
            val menus = doc.select("nav, *|nav")
            val menu = menus.firstOrNull { el ->
                val t = el.attr("epub:type").ifBlank { el.attr("type") }
                "toc" in t.split(' ')
            } ?: menus.firstOrNull() ?: return emptyList()
            val out = ArrayList<EpubTarget>()
            fun walkOl(ol: Element, depth: Int) {
                if (depth > 6 || out.size > 2000) return
                for (li in ol.children()) {
                    if (li.normalName().substringAfterLast(':') != "li") continue
                    val anchor = li.children().firstOrNull { it.normalName().substringAfterLast(':') == "a" }
                        ?: li.selectFirst("a[href]")
                    if (anchor != null && anchor.hasAttr("href")) {
                        val label = anchor.text().replace(whitespace, " ").trim()
                        val resolved = resolve(navPath, anchor.attr("href"))
                        target(spine, resolved, label, depth)?.let { out += it }
                    }
                    for (sub in li.children()) {
                        if (sub.normalName().substringAfterLast(':') == "ol") {
                            walkOl(sub, depth + 1)
                        }
                    }
                }
            }
            menu.children().firstOrNull { it.normalName().substringAfterLast(':') == "ol" }?.let { walkOl(it, 0) }
            if (out.isEmpty()) {
                menu.select("a[href]").mapNotNullTo(out) { a ->
                    target(spine, resolve(navPath, a.attr("href")), a.text().replace(whitespace, " ").trim(), 0)
                }
            }
            return out
        }

        private fun parseNcxToc(doc: Document, ncxPath: String, spine: List<String>): List<EpubTarget> {
            val navMap = doc.selectFirst("navMap, *|navMap") ?: return emptyList()
            val out = ArrayList<EpubTarget>()
            fun walkPoint(point: Element, depth: Int) {
                if (depth > 6 || out.size > 2000) return
                val src = point.children().firstOrNull { it.normalName().substringAfterLast(':') == "content" }?.attr("src")
                val label = point.children().firstOrNull { it.normalName().substringAfterLast(':') == "navLabel" }
                    ?.text()?.replace(whitespace, " ")?.trim().orEmpty()
                if (src != null) {
                    target(spine, resolve(ncxPath, src), label, depth)?.let { out += it }
                }
                for (child in point.children()) {
                    if (child.normalName().substringAfterLast(':') == "navPoint") {
                        walkPoint(child, depth + 1)
                    }
                }
            }
            for (child in navMap.children()) {
                if (child.normalName().substringAfterLast(':') == "navPoint") walkPoint(child, 0)
            }
            return out
        }

        fun validate(file: File): Int {
            open(file).use { book ->
                try {
                    val hasContent = book.spine.indices.take(8).any { idx ->
                        val sec = book.section(idx)
                        sec.text.isNotBlank() || sec.blocks.any { it is EpubBlock.Image }
                    }
                    if (!hasContent) throw InvalidEpub()
                } catch (e: InvalidEpub) {
                    throw e
                } catch (e: Exception) {
                    throw InvalidEpub(e)
                }
                return book.spine.size
            }
        }

        private fun target(spine: List<String>, path: String?, label: String, depth: Int): EpubTarget? {
            if (path == null) return null
            val index = spine.indexOf(path.substringBefore('#'))
            return if (index < 0) null else EpubTarget(index, path.substringAfter('#', ""), label, depth)
        }

        internal fun resolve(base: String, href: String): String? {
            if (href.isBlank() || href.startsWith('/') || ':' in href.substringBefore('#')) return null
            val decoded = runCatching { URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
            if (decoded.startsWith('#')) return base + decoded
            val fragment = decoded.substringAfter('#', "")
            val clean = decoded.substringBefore('#')
            val parts = base.split('/').dropLast(1).toMutableList()
            for (part in clean.split('/')) when (part) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
                else -> parts.add(part)
            }
            val joined = parts.joinToString("/")
            return if (fragment.isNotEmpty()) "$joined#$fragment" else joined
        }

        private fun ZipFile.xml(path: String): Document =
            Jsoup.parse(resource(path, 4 * MIB).inputStream(), null, "", Parser.xmlParser())

        private fun ZipFile.resource(path: String, limit: Int): ByteArray {
            val entry = getEntry(path) ?: throw InvalidEpub()
            if (entry.size > limit.toLong()) throw InvalidEpub()
            return getInputStream(entry).use { input ->
                val initCap = if (entry.size in 1L..limit.toLong()) entry.size.toInt() else 4096
                val out = ByteArrayOutputStream(initCap)
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (out.size() + n > limit) throw InvalidEpub()
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
        }
    }
}
