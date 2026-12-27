package app.dandelion.reader.epub

import app.dandelion.reader.data.DrawingCodec
import app.dandelion.reader.data.DrawingColors
import app.dandelion.reader.data.PdfDrawingEntity
import app.dandelion.reader.data.PdfHighlightColors
import app.dandelion.reader.data.PdfHighlightEntity
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Shared pure-JVM EPUB exporter that embeds locally saved highlights, comments, and drawings
 * directly into a valid standards-compliant EPUB archive while preserving untouched resources
 * and the mandatory uncompressed `mimetype` first entry.
 */
object EpubAnnotationExporter {
    const val ANNOTATIONS_MANIFEST_ENTRY = "META-INF/dandelion-annotations.json"

    fun exportAnnotated(
        sourceEpub: File,
        outputFile: File,
        highlights: List<PdfHighlightEntity>,
        drawings: List<PdfDrawingEntity>,
    ) {
        if (!sourceEpub.isFile || sourceEpub.length() <= 0L) {
            throw IOException("Source EPUB file could not be found.")
        }
        outputFile.parentFile?.mkdirs()
        if (highlights.isEmpty() && drawings.isEmpty()) {
            sourceEpub.inputStream().use { inp ->
                outputFile.outputStream().use { out -> inp.copyTo(out) }
            }
            return
        }

        val spinePaths = EpubBook.open(sourceEpub).use { it.spine.toList() }
        val highlightsByPath = HashMap<String, MutableList<PdfHighlightEntity>>()
        for (hl in highlights) {
            val path = spinePaths.getOrNull(hl.page) ?: continue
            highlightsByPath.getOrPut(path) { ArrayList() }.add(hl)
        }
        val drawingsByPath = HashMap<String, MutableList<PdfDrawingEntity>>()
        for (dr in drawings) {
            val path = spinePaths.getOrNull(dr.page) ?: continue
            drawingsByPath.getOrPut(path) { ArrayList() }.add(dr)
        }

        val tmp = File(outputFile.parentFile, "${outputFile.name}.part")
        try {
            ZipFile(sourceEpub).use { zip ->
                val entries = zip.entries().toList()
                val mimetypeEntry = entries.firstOrNull { it.name == "mimetype" }
                val otherEntries = entries.filter {
                    it.name != "mimetype" && it.name != ANNOTATIONS_MANIFEST_ENTRY
                }

                ZipOutputStream(FileOutputStream(tmp)).use { zos ->
                    // EPUB OCF spec requires `mimetype` first and uncompressed (STORED).
                    val mimeBytes = mimetypeEntry?.let { zip.getInputStream(it).use { s -> s.readBytes() } }
                        ?: "application/epub+zip".toByteArray(Charsets.US_ASCII)
                    val storedMime = ZipEntry("mimetype").apply {
                        method = ZipEntry.STORED
                        size = mimeBytes.size.toLong()
                        compressedSize = mimeBytes.size.toLong()
                        crc = CRC32().apply { update(mimeBytes) }.value
                    }
                    zos.putNextEntry(storedMime)
                    zos.write(mimeBytes)
                    zos.closeEntry()

                    for (entry in otherEntries) {
                        val rawBytes = zip.getInputStream(entry).use { it.readBytes() }
                        val sectionHighlights = highlightsByPath[entry.name].orEmpty()
                        val sectionDrawings = drawingsByPath[entry.name].orEmpty()
                        val outBytes = if (!entry.isDirectory && (sectionHighlights.isNotEmpty() || sectionDrawings.isNotEmpty())) {
                            annotateSectionXhtml(
                                rawXhtml = rawBytes.toString(Charsets.UTF_8),
                                highlights = sectionHighlights,
                                drawings = sectionDrawings,
                            ).toByteArray(Charsets.UTF_8)
                        } else {
                            rawBytes
                        }
                        val nextEntry = ZipEntry(entry.name)
                        zos.putNextEntry(nextEntry)
                        if (!entry.isDirectory) {
                            zos.write(outBytes)
                        }
                        zos.closeEntry()
                    }

                    // Store structured annotation manifest for archival / lossless round-tripping.
                    val manifestBytes = buildAnnotationsJson(highlights, drawings).toByteArray(Charsets.UTF_8)
                    zos.putNextEntry(ZipEntry(ANNOTATIONS_MANIFEST_ENTRY))
                    zos.write(manifestBytes)
                    zos.closeEntry()
                }
            }
            if (outputFile.exists() && !outputFile.delete()) {
                // fallback overwrite
                tmp.inputStream().use { inp -> outputFile.outputStream().use { out -> inp.copyTo(out) } }
                tmp.delete()
            } else if (!tmp.renameTo(outputFile)) {
                tmp.inputStream().use { inp -> outputFile.outputStream().use { out -> inp.copyTo(out) } }
                tmp.delete()
            }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    internal fun annotateSectionXhtml(
        rawXhtml: String,
        highlights: List<PdfHighlightEntity>,
        drawings: List<PdfDrawingEntity>,
    ): String {
        val doc: Document = Jsoup.parse(rawXhtml, "", Parser.xmlParser())
        doc.outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .prettyPrint(false)

        val body = doc.selectFirst("body") ?: return rawXhtml

        val unplacedHighlights = ArrayList<PdfHighlightEntity>()
        for (hl in highlights) {
            val placed = wrapHighlightInBody(body, hl)
            if (!placed) {
                unplacedHighlights += hl
            }
        }

        if (drawings.isNotEmpty()) {
            embedDrawingsInBody(body, drawings)
        }

        if (unplacedHighlights.isNotEmpty()) {
            val section = Element("section")
                .attr("class", "dandelion-annotations")
                .attr("style", "margin-top: 1.5em; padding-top: 0.75em; border-top: 1px solid #999;")
            section.appendElement("h3").text("Annotations")
            for (hl in unplacedHighlights) {
                val hex = PdfHighlightColors.toHexRgb(PdfHighlightColors.sanitizeColor(hl.colorArgb))
                val rgba = toCssRgba(hl.colorArgb, 0.36f)
                val p = section.appendElement("p")
                    .attr("style", "border-left: 3px solid $hex; padding-left: 0.65em; margin: 0.5em 0;")
                p.appendElement("mark")
                    .attr("style", "background-color: $rgba; padding: 0 2px;")
                    .text(hl.text.ifBlank { "Highlight" })
                if (hl.comment.isNotBlank()) {
                    p.appendElement("br")
                    p.appendElement("em").text("Note: ${hl.comment}")
                }
            }
            body.appendChild(section)
        }

        return doc.outerHtml()
    }

    private fun wrapHighlightInBody(body: Element, hl: PdfHighlightEntity): Boolean {
        val needle = hl.text.trim()
        if (needle.isEmpty()) return false
        val rgba = toCssRgba(hl.colorArgb, 0.38f)
        val hex = PdfHighlightColors.toHexRgb(PdfHighlightColors.sanitizeColor(hl.colorArgb))

        val textNodes = ArrayList<TextNode>()
        fun collect(el: Element) {
            for (child in el.childNodes()) {
                when (child) {
                    is TextNode -> if (!child.isBlank) textNodes += child
                    is Element -> if (!child.tagName().equals("script", true) &&
                        !child.tagName().equals("style", true) &&
                        !child.tagName().equals("svg", true)
                    ) collect(child)
                }
            }
        }
        collect(body)

        for (tn in textNodes) {
            val whole = tn.wholeText
            val idx = whole.indexOf(needle, ignoreCase = true)
            if (idx < 0) continue
            val before = whole.substring(0, idx)
            val matched = whole.substring(idx, idx + needle.length)
            val after = whole.substring(idx + needle.length)

            val mark = Element("mark")
                .attr("data-dandelion-highlight", hl.id)
                .attr("style", "background-color: $rgba; border-radius: 2px; padding: 0 1px;")
            if (hl.comment.isNotBlank()) {
                mark.attr("title", hl.comment)
            }
            mark.text(matched)

            val parent = tn.parent() as? Element ?: continue
            val sibIndex = tn.siblingIndex()
            val replacements = ArrayList<org.jsoup.nodes.Node>()
            if (before.isNotEmpty()) replacements.add(TextNode(before))
            replacements.add(mark)
            if (hl.comment.isNotBlank()) {
                val note = Element("span")
                    .attr("class", "dandelion-comment")
                    .attr(
                        "style",
                        "font-size: 0.85em; border-left: 2px solid $hex; padding-left: 4px; margin-left: 4px; opacity: 0.88;",
                    )
                    .text("[Note: ${hl.comment}]")
                replacements.add(note)
            }
            if (after.isNotEmpty()) replacements.add(TextNode(after))
            tn.remove()
            for ((offset, node) in replacements.withIndex()) {
                parent.insertChildren(sibIndex + offset, node)
            }
            return true
        }
        return false
    }

    private fun embedDrawingsInBody(body: Element, drawings: List<PdfDrawingEntity>) {
        // Group strokes with nearby anchor fractions so each annotated page gets one crisp SVG.
        val groups = ArrayList<Pair<Float, MutableList<PdfDrawingEntity>>>()
        for (dr in drawings.sortedBy { it.anchorFraction }) {
            val existing = groups.lastOrNull { kotlin.math.abs(it.first - dr.anchorFraction) <= 0.12f }
            if (existing != null) existing.second += dr
            else groups += dr.anchorFraction to mutableListOf(dr)
        }

        val blockChildren = body.children().toList()
        // Insert in reverse order so earlier indices remain valid.
        for ((anchorFrac, strokes) in groups.asReversed()) {
            val svg = buildDrawingSvgElement(strokes) ?: continue
            val figure = Element("figure")
                .attr("class", "dandelion-drawing")
                .attr("style", "margin: 0.9em auto; text-align: center;")
            figure.appendChild(svg)

            if (blockChildren.isEmpty()) {
                body.appendChild(figure)
            } else {
                val idx = (anchorFrac.coerceIn(0f, 1f) * blockChildren.size).toInt().coerceIn(0, blockChildren.size)
                if (idx >= blockChildren.size) {
                    body.appendChild(figure)
                } else {
                    blockChildren[idx].before(figure)
                }
            }
        }
    }

    internal fun buildDrawingSvgElement(strokes: List<PdfDrawingEntity>): Element? {
        val viewW = 1000f
        val viewH = 1400f
        val svg = Element("svg")
            .attr("xmlns", "http://www.w3.org/2000/svg")
            .attr("viewBox", "0 0 1000 1400")
            .attr(
                "style",
                "width: 100%; max-width: 620px; height: auto; display: block; margin: 0 auto; " +
                    "border: 1px solid rgba(128,128,128,0.22); border-radius: 6px;",
            )
        var pathCount = 0
        for (dr in strokes) {
            val pts = DrawingCodec.decodePoints(dr.pointsJson)
            if (pts.isEmpty()) continue
            val hex = PdfHighlightColors.toHexRgb(DrawingColors.sanitizeColor(dr.colorArgb))
            val widthPx = (DrawingColors.sanitizeStrokeWidth(dr.strokeWidth) * viewW).coerceIn(1.5f, 24f)
            if (pts.size == 1) {
                svg.appendElement("circle")
                    .attr("cx", fmt(pts[0].x * viewW))
                    .attr("cy", fmt(pts[0].y * viewH))
                    .attr("r", fmt(widthPx * 0.55f))
                    .attr("fill", hex)
                pathCount++
            } else {
                val d = StringBuilder()
                pts.forEachIndexed { idx, p ->
                    d.append(if (idx == 0) "M" else " L")
                    d.append(fmt(p.x * viewW)).append(' ').append(fmt(p.y * viewH))
                }
                svg.appendElement("path")
                    .attr("d", d.toString())
                    .attr("fill", "none")
                    .attr("stroke", hex)
                    .attr("stroke-width", fmt(widthPx))
                    .attr("stroke-linecap", "round")
                    .attr("stroke-linejoin", "round")
                pathCount++
            }
        }
        return if (pathCount > 0) svg else null
    }

    internal fun buildAnnotationsJson(
        highlights: List<PdfHighlightEntity>,
        drawings: List<PdfDrawingEntity>,
    ): String {
        val root = JSONObject()
        val hlArr = JSONArray()
        for (hl in highlights) {
            hlArr.put(
                JSONObject()
                    .put("id", hl.id)
                    .put("page", hl.page)
                    .put("colorArgb", hl.colorArgb)
                    .put("text", hl.text)
                    .put("comment", hl.comment)
                    .put("rectsJson", hl.rectsJson)
                    .put("createdAt", hl.createdAt),
            )
        }
        val drArr = JSONArray()
        for (dr in drawings) {
            drArr.put(
                JSONObject()
                    .put("id", dr.id)
                    .put("page", dr.page)
                    .put("colorArgb", dr.colorArgb)
                    .put("strokeWidth", dr.strokeWidth.toDouble())
                    .put("pointsJson", dr.pointsJson)
                    .put("anchorFraction", dr.anchorFraction.toDouble())
                    .put("createdAt", dr.createdAt),
            )
        }
        root.put("version", 1)
        root.put("highlights", hlArr)
        root.put("drawings", drArr)
        return root.toString(2)
    }

    private fun toCssRgba(argb: Int, alpha: Float): String {
        val clean = PdfHighlightColors.sanitizeColor(argb)
        val r = (clean ushr 16) and 0xFF
        val g = (clean ushr 8) and 0xFF
        val b = clean and 0xFF
        return String.format(Locale.US, "rgba(%d,%d,%d,%.2f)", r, g, b, alpha.coerceIn(0f, 1f))
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.1f", v)
}
