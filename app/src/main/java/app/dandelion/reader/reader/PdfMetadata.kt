package app.dandelion.reader.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.util.LruCache
import app.dandelion.reader.data.ExtractedBookMetadata
import app.dandelion.reader.data.LocalBookMetadataExtractor
import app.dandelion.reader.data.LocalTitleExtractor
import app.dandelion.reader.data.PaperReadingLayout
import app.dandelion.reader.data.PdfMetadataInput
import app.dandelion.reader.data.TitleTextSpan
import app.dandelion.reader.data.normalizeSearch
import app.dandelion.reader.tts.PdfMathGlyphSpan
import app.dandelion.reader.tts.PdfMathTextExtractorSupport
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class TocEntry(val title: String, val page: Int, val depth: Int)

data class PdfInfo(val title: String? = null, val author: String? = null)

sealed interface PdfLinkTarget {
    data class InternalPage(val page: Int) : PdfLinkTarget
    data class ExternalUri(val uri: String) : PdfLinkTarget
}

data class PdfLink(
    val page: Int,
    val bounds: RectF,
    val target: PdfLinkTarget,
)

data class PageCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val widthFraction: Float get() = (right - left).coerceAtLeast(0.05f)
    val heightFraction: Float get() = (bottom - top).coerceAtLeast(0.05f)
    val isCropped: Boolean get() = left > 0.001f || top > 0.001f || right < 0.999f || bottom < 0.999f

    fun quadrant(part: Int): PageCrop {
        if (part !in 0 until PaperReadingLayout.PARTS_PER_PAGE) return this
        val q = PaperReadingLayout.quadrantBounds(left, top, right, bottom, part)
        return PageCrop(q.left, q.top, q.right, q.bottom)
    }
}

data class PdfSearchMatch(val page: Int, val bounds: List<RectF>)

data class PdfSelection(
    val page: Int,
    val text: String,
    val bounds: List<RectF>,
    val start: PointF,
    val end: PointF,
)

object PdfCacheCodec {
    fun encodePageSizes(pages: List<PageSize>): String {
        val array = JSONArray()
        for (page in pages) {
            array.put(page.width.toDouble())
            array.put(page.height.toDouble())
        }
        return array.toString()
    }

    fun decodePageSizes(raw: String, expectedCount: Int): List<PageSize>? = runCatching {
        if (expectedCount <= 0 || raw.isBlank()) return null
        val array = JSONArray(raw)
        if (array.length() != expectedCount * 2) return null
        List(expectedCount) { i ->
            val w = array.getDouble(i * 2).toFloat()
            val h = array.getDouble(i * 2 + 1).toFloat()
            if (!w.isFinite() || !h.isFinite() || w <= 0f || h <= 0f) return null
            PageSize(w, h)
        }
    }.getOrNull()

    fun encodeCrops(crops: Map<Int, PageCrop>): String {
        val root = JSONObject()
        for ((page, crop) in crops) {
            val arr = JSONArray()
                .put(crop.left.toDouble())
                .put(crop.top.toDouble())
                .put(crop.right.toDouble())
                .put(crop.bottom.toDouble())
            root.put(page.toString(), arr)
        }
        return root.toString()
    }

    fun decodeCrops(raw: String): Map<Int, PageCrop> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val result = HashMap<Int, PageCrop>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val page = key.toIntOrNull() ?: continue
                val arr = root.optJSONArray(key) ?: continue
                if (arr.length() != 4) continue
                val l = arr.optDouble(0, 0.0).toFloat().coerceIn(0f, 0.9f)
                val t = arr.optDouble(1, 0.0).toFloat().coerceIn(0f, 0.9f)
                val r = arr.optDouble(2, 1.0).toFloat().coerceIn(l + 0.1f, 1f)
                val b = arr.optDouble(3, 1.0).toFloat().coerceIn(t + 0.1f, 1f)
                result[page] = PageCrop(l, t, r, b)
            }
            result
        }.getOrDefault(emptyMap())
    }
}

internal fun isSafeExternalLinkUri(uri: String): Boolean {
    val trimmed = uri.trim()
    if (trimmed.isEmpty()) return false
    val scheme = trimmed.substringBefore(':', "").lowercase(Locale.ROOT)
    return scheme in setOf("https", "http", "mailto")
}

/** Conservative white-margin detector with symmetric floor guards for sparse pages. */
object MarginCropDetector {
    private const val WHITE_THRESHOLD = 245
    private const val PADDING = 0.02f
    private const val MIN_TRIM = 0.02f
    private const val MIN_WIDTH = 0.50f
    private const val MIN_HEIGHT = 0.45f
    private val bufferLock = Any()
    private val bufferPool = ArrayDeque<IntArray>(2)

    private fun acquireBuffer(needed: Int): IntArray {
        val reused = synchronized(bufferLock) {
            if (bufferPool.isNotEmpty()) bufferPool.removeLast() else null
        }
        return if (reused != null && reused.size >= needed) reused else IntArray(needed)
    }

    private fun releaseBuffer(buffer: IntArray) {
        // Only pool reasonably sized preview buffers (<= 1M pixels ≈ 4 MB) up to 2 slots.
        if (buffer.size > 1_048_576) return
        synchronized(bufferLock) {
            if (bufferPool.size < 2) bufferPool.addLast(buffer)
        }
    }

    fun detect(bitmap: Bitmap): PageCrop {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return PageCrop()
        val needed = w * h
        val pixels = acquireBuffer(needed)
        return try {
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            detect(w, h, pixels)
        } finally {
            releaseBuffer(pixels)
        }
    }

    private fun isInkPixel(color: Int): Boolean {
        val r = (color ushr 16) and 0xFF
        val g = (color ushr 8) and 0xFF
        val b = color and 0xFF
        return r < WHITE_THRESHOLD || g < WHITE_THRESHOLD || b < WHITE_THRESHOLD
    }

    fun detect(width: Int, height: Int, pixels: IntArray): PageCrop {
        if (width < 8 || height < 8 || pixels.size < width * height) return PageCrop()
        val insetX = if (width > 16) 1 else 0
        val insetY = if (height > 16) 1 else 0
        val startX = insetX
        val endX = width - insetX - 1
        val startY = insetY
        val endY = height - insetY - 1

        // 4-edge inward scan finds the exact same ink bounding box while skipping the dense page interior.
        var minY = -1
        topScan@ for (y in startY..endY) {
            val rowOffset = y * width
            for (x in startX..endX) {
                if (isInkPixel(pixels[rowOffset + x])) {
                    minY = y
                    break@topScan
                }
            }
        }
        if (minY < 0) return PageCrop()

        var maxY = minY
        bottomScan@ for (y in endY downTo minY + 1) {
            val rowOffset = y * width
            for (x in startX..endX) {
                if (isInkPixel(pixels[rowOffset + x])) {
                    maxY = y
                    break@bottomScan
                }
            }
        }

        var minX = endX
        leftScan@ for (x in startX..endX) {
            var y = minY
            while (y <= maxY) {
                if (isInkPixel(pixels[y * width + x])) {
                    minX = x
                    break@leftScan
                }
                y++
            }
        }

        var maxX = minX
        rightScan@ for (x in endX downTo minX + 1) {
            var y = minY
            while (y <= maxY) {
                if (isInkPixel(pixels[y * width + x])) {
                    maxX = x
                    break@rightScan
                }
                y++
            }
        }

        var left = (minX.toFloat() / width - PADDING).coerceIn(0f, 1f)
        var right = ((maxX + 1).toFloat() / width + PADDING).coerceIn(0f, 1f)
        var top = (minY.toFloat() / height - PADDING).coerceIn(0f, 1f)
        var bottom = ((maxY + 1).toFloat() / height + PADDING).coerceIn(0f, 1f)

        val (clampedLeft, clampedRight) = enforceMinSpan(left, right, MIN_WIDTH)
        val (clampedTop, clampedBottom) = enforceMinSpan(top, bottom, MIN_HEIGHT)
        left = clampedLeft
        right = clampedRight
        top = clampedTop
        bottom = clampedBottom

        if (left < MIN_TRIM && top < MIN_TRIM && right > 1f - MIN_TRIM && bottom > 1f - MIN_TRIM) {
            return PageCrop()
        }
        return PageCrop(left, top, right, bottom)
    }

    private fun enforceMinSpan(start: Float, end: Float, minSpan: Float): Pair<Float, Float> {
        val span = end - start
        if (span >= minSpan) return start to end
        val center = (start + end) / 2f
        var lo = center - minSpan / 2f
        var hi = center + minSpan / 2f
        if (lo < 0f) { hi = (hi - lo).coerceAtMost(1f); lo = 0f }
        if (hi > 1f) { lo = (lo - (hi - 1f)).coerceAtLeast(0f); hi = 1f }
        return lo to hi
    }
}

internal data class ExtractedPageText(
    val text: String,
    val rects: List<RectF?>,
)

/**
 * Pure-JVM PDFBox utilities for Table of Contents, links, document metadata, and two-phase
 * text search/selection fallback on Android 9–14 (API 28–34). Always opens documents with
 * temp-file backing and closes them promptly to keep heap usage low.
 */
object PdfDocumentTools {
    private const val PDFBOX_RAM_BUDGET_BYTES = 8L * 1024L * 1024L
    private val initialized = AtomicBoolean(false)
    private val pageTextCache = object : LruCache<String, ExtractedPageText>(16) {}
    private val plainTextCache = object : LruCache<String, Array<String?>>(3) {}
    private val outlineCache = object : LruCache<String, List<TocEntry>>(24) {}

    private fun memorySetting(): MemoryUsageSetting = MemoryUsageSetting.setupMixed(PDFBOX_RAM_BUDGET_BYTES)

    private fun docCacheKey(file: File): String = "${file.absolutePath}:${file.lastModified()}:${file.length()}"

    fun ensureInitialized(context: Context?) {
        if (context != null && initialized.compareAndSet(false, true)) {
            runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        }
    }

    internal fun clearSearchCaches() {
        pageTextCache.evictAll()
        plainTextCache.evictAll()
        outlineCache.evictAll()
    }

    fun cachedOutline(file: File): List<TocEntry>? = outlineCache.get(docCacheKey(file))

    fun putCachedOutline(file: File, entries: List<TocEntry>) {
        outlineCache.put(docCacheKey(file), entries)
    }

    fun readInfo(file: File, context: Context? = null): PdfInfo {
        val rich = readRichMetadata(file, fallbackFileName = "", context = context)
        return PdfInfo(
            title = rich.title.takeIf { it.isNotBlank() && it != "Imported book" },
            author = rich.authors.joinToString(", ").takeIf { it.isNotBlank() },
        )
    }

    fun readRichMetadata(
        file: File,
        fallbackFileName: String,
        context: Context? = null,
    ): ExtractedBookMetadata {
        ensureInitialized(context)
        return runCatching {
            PDDocument.load(file, memorySetting()).use { doc ->
                val info = doc.documentInformation
                val xmpXml = runCatching {
                    doc.documentCatalog?.metadata?.exportXMPMetadata()?.use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull()
                val firstSpans = if (doc.numberOfPages > 0) extractTitleSpans(doc, 0) else emptyList()
                val secondSpans = if (doc.numberOfPages > 1) extractTitleSpans(doc, 1) else emptyList()
                val page1Text = if (doc.numberOfPages > 0) extractPlainPageText(doc, 0) else ""
                val page2Text = if (doc.numberOfPages > 1) extractPlainPageText(doc, 1) else ""
                val creationMs = runCatching { info?.creationDate?.timeInMillis ?: 0L }.getOrDefault(0L)
                val catalogLang = runCatching { doc.documentCatalog?.language }.getOrNull()
                LocalBookMetadataExtractor.resolvePdfMetadata(
                    PdfMetadataInput(
                        xmpXml = xmpXml,
                        infoTitle = info?.title,
                        infoAuthor = info?.author,
                        infoSubject = info?.subject,
                        infoKeywords = info?.keywords,
                        infoCreator = info?.creator,
                        infoProducer = info?.producer,
                        infoCreationDateMs = creationMs,
                        catalogLanguage = catalogLang,
                        firstPageSpans = firstSpans,
                        secondPageSpans = secondSpans,
                        page1PlainText = page1Text,
                        page2PlainText = page2Text,
                        fallbackFileName = fallbackFileName,
                    ),
                )
            }
        }.getOrElse {
            ExtractedBookMetadata(
                title = if (fallbackFileName.isBlank()) "" else LocalTitleExtractor.cleanFileNameFallback(fallbackFileName),
            )
        }
    }

    private fun extractPlainPageText(doc: PDDocument, pageIndex: Int): String = runCatching {
        PDFTextStripper().apply {
            sortByPosition = false
            startPage = pageIndex + 1
            endPage = pageIndex + 1
        }.getText(doc).orEmpty()
    }.getOrDefault("")

    internal fun extractFirstPageTitle(doc: PDDocument): String? {
        if (doc.numberOfPages <= 0) return null
        val maxPageToInspect = min(doc.numberOfPages, 2)
        for (pageIndex in 0 until maxPageToInspect) {
            val spans = extractTitleSpans(doc, pageIndex)
            if (spans.isEmpty()) continue
            val candidate = LocalTitleExtractor.extractTitleFromFirstPage(spans)
            if (candidate != null) return candidate
            // If page 0 already has substantial body text and yielded no title, don't mistakenly grab page 2's heading.
            if (spans.sumOf { it.text.length } >= 80) return null
        }
        return null
    }

    private fun extractTitleSpans(doc: PDDocument, pageIndex: Int): List<TitleTextSpan> {
        val pdPage = doc.getPage(pageIndex)
        val box = pdPage.cropBox ?: pdPage.mediaBox
        val rotation = ((pdPage.rotation % 360) + 360) % 360
        val rotated = rotation == 90 || rotation == 270
        val pageW = (if (rotated) box.height else box.width).coerceAtLeast(1f)
        val pageH = (if (rotated) box.width else box.height).coerceAtLeast(1f)
        val spans = ArrayList<TitleTextSpan>()
        val stripper = object : PDFTextStripper() {
            init {
                sortByPosition = true
                startPage = pageIndex + 1
                endPage = pageIndex + 1
            }

            override fun writeString(str: String, textPositions: MutableList<TextPosition>) {
                if (textPositions.isEmpty()) return
                val buf = StringBuilder()
                var minX = Float.MAX_VALUE
                var maxX = 0f
                var yBaseline = 0f
                var maxSize = 0f
                var maxHeight = 0f
                var boldChars = 0
                var italicChars = 0
                var rotatedChars = 0
                var count = 0
                for (tp in textPositions) {
                    val u = tp.unicode.orEmpty()
                    if (u.isEmpty()) continue
                    buf.append(u)
                    val x = tp.xDirAdj
                    val w = tp.widthDirAdj.coerceAtLeast(0.5f)
                    val pt = max(tp.fontSizeInPt, tp.heightDir * 1.15f).coerceAtLeast(1f)
                    val h = max(tp.heightDir, pt * 0.75f)
                    if (x < minX) minX = x
                    if (x + w > maxX) maxX = x + w
                    yBaseline += tp.yDirAdj
                    if (pt > maxSize) maxSize = pt
                    if (h > maxHeight) maxHeight = h
                    val fontName = tp.font?.name.orEmpty()
                    if (fontName.contains("Bold", ignoreCase = true) ||
                        fontName.contains("Black", ignoreCase = true) ||
                        fontName.contains("Heavy", ignoreCase = true) ||
                        fontName.contains("Demi", ignoreCase = true) ||
                        (tp.font?.fontDescriptor?.fontWeight ?: 0f) >= 600f
                    ) {
                        boldChars++
                    }
                    if (fontName.contains("Italic", ignoreCase = true) ||
                        fontName.contains("Oblique", ignoreCase = true) ||
                        (tp.font?.fontDescriptor?.isItalic == true)
                    ) {
                        italicChars++
                    }
                    val dir = tp.dir
                    if (abs(dir - 90f) < 5f || abs(dir - 270f) < 5f) {
                        rotatedChars++
                    }
                    count++
                }
                val text = buf.toString().trim()
                if (text.isEmpty() || count == 0 || minX >= maxX) return
                val avgY = yBaseline / count
                spans += TitleTextSpan(
                    text = text,
                    fontSizePt = maxSize,
                    isBold = boldChars * 2 >= count,
                    xNorm = (minX / pageW).coerceIn(0f, 1f),
                    yNorm = ((avgY - maxHeight) / pageH).coerceIn(0f, 1f),
                    widthNorm = ((maxX - minX) / pageW).coerceIn(0f, 1f),
                    heightNorm = (maxHeight / pageH).coerceIn(0.005f, 0.5f),
                    isItalic = italicChars * 2 >= count,
                    isRotated = rotatedChars * 2 >= count,
                )
            }
        }
        runCatching { stripper.getText(doc) }
        return spans
    }

    fun readOutline(
        file: File,
        pageCount: Int,
        context: Context? = null,
        diskHandle: PdfRenderDiskCache.DocumentHandle? = null,
    ): List<TocEntry> {
        val key = docCacheKey(file)
        outlineCache.get(key)?.let { return it }
        diskHandle?.readToc()?.let { cached ->
            outlineCache.put(key, cached)
            return cached
        }
        ensureInitialized(context)
        return runCatching {
            PDDocument.load(file, memorySetting()).use { doc ->
                val pageMap = buildPageMap(doc)
                extractOutline(doc, pageMap, pageCount)
            }
        }.getOrDefault(emptyList()).also {
            outlineCache.put(key, it)
            diskHandle?.writeToc(it)
        }
    }

    /**
     * Reads the outline and link annotations for multiple pages in a single PDDocument.load pass,
     * avoiding redundant multi-megabyte PDFBox parses on API 28–34 when opening a book.
     */
    fun readOutlineAndLinks(
        file: File,
        linkPages: List<Int>,
        pageSizes: List<PageSize>,
        pageCount: Int,
        context: Context? = null,
        diskHandle: PdfRenderDiskCache.DocumentHandle? = null,
    ): Pair<List<TocEntry>, Map<Int, List<PdfLink>>> {
        val key = docCacheKey(file)
        val cachedToc = outlineCache.get(key) ?: diskHandle?.readToc()?.also { outlineCache.put(key, it) }
        if (cachedToc != null && linkPages.isEmpty()) return cachedToc to emptyMap()
        ensureInitialized(context)
        return runCatching {
            PDDocument.load(file, memorySetting()).use { doc ->
                val pageMap = buildPageMap(doc)
                val toc = cachedToc ?: extractOutline(doc, pageMap, pageCount).also {
                    outlineCache.put(key, it)
                    diskHandle?.writeToc(it)
                }
                val linksByPage = HashMap<Int, List<PdfLink>>(linkPages.size)
                for (pageIndex in linkPages) {
                    val size = pageSizes.getOrNull(pageIndex) ?: continue
                    linksByPage[pageIndex] = extractLinksFromDoc(doc, pageMap, pageIndex, size, pageCount)
                }
                toc to linksByPage
            }
        }.getOrDefault((cachedToc ?: emptyList()) to emptyMap())
    }

    fun readLinksBatch(
        file: File,
        linkPages: List<Int>,
        pageSizes: List<PageSize>,
        pageCount: Int,
        context: Context? = null,
    ): Map<Int, List<PdfLink>> {
        if (linkPages.isEmpty()) return emptyMap()
        ensureInitialized(context)
        return runCatching {
            PDDocument.load(file, memorySetting()).use { doc ->
                val pageMap = buildPageMap(doc)
                val out = HashMap<Int, List<PdfLink>>(linkPages.size)
                for (pageIndex in linkPages) {
                    val size = pageSizes.getOrNull(pageIndex) ?: continue
                    out[pageIndex] = extractLinksFromDoc(doc, pageMap, pageIndex, size, pageCount)
                }
                out
            }
        }.getOrDefault(emptyMap())
    }

    private fun extractOutline(
        doc: PDDocument,
        pageMap: IdentityHashMap<COSBase, Int>,
        pageCount: Int,
    ): List<TocEntry> {
        val outline = doc.documentCatalog?.documentOutline ?: return emptyList()
        val entries = ArrayList<TocEntry>()
        val visited = IdentityHashMap<COSBase, Boolean>()

        fun walk(parent: PDOutlineNode, depth: Int) {
            if (depth > 6 || entries.size >= 5_000) return
            var child = parent.firstChild
            while (child != null && entries.size < 5_000) {
                val cos = child.cosObject
                if (visited.put(cos, true) != null) break
                val title = child.title.orEmpty().replace(Regex("\\s+"), " ").trim()
                val dest = runCatching { child.destination }.getOrNull()
                    ?: runCatching { (child.action as? PDActionGoTo)?.destination }.getOrNull()
                val page = resolveDestination(doc, pageMap, dest, pageCount)
                if (title.isNotEmpty() && page != null && page in 0 until pageCount) {
                    entries += TocEntry(title, page, depth)
                }
                if (child.hasChildren()) walk(child, depth + 1)
                child = child.nextSibling
            }
        }

        walk(outline, 0)
        return entries
    }

    fun readLinks(
        file: File,
        pageIndex: Int,
        pageSize: PageSize,
        pageCount: Int,
        context: Context? = null,
    ): List<PdfLink> {
        ensureInitialized(context)
        return runCatching {
            PDDocument.load(file, memorySetting()).use { doc ->
                val pageMap = buildPageMap(doc)
                extractLinksFromDoc(doc, pageMap, pageIndex, pageSize, pageCount)
            }
        }.getOrDefault(emptyList())
    }

    private fun extractLinksFromDoc(
        doc: PDDocument,
        pageMap: IdentityHashMap<COSBase, Int>,
        pageIndex: Int,
        pageSize: PageSize,
        pageCount: Int,
    ): List<PdfLink> {
        if (pageIndex !in 0 until doc.numberOfPages) return emptyList()
        val pdPage = doc.getPage(pageIndex)
        val annotations = pdPage.annotations.orEmpty()
        if (annotations.isEmpty()) return emptyList()
        val cropBox = pdPage.cropBox ?: pdPage.mediaBox
        val rotation = ((pdPage.rotation % 360) + 360) % 360
        val rotated = rotation == 90 || rotation == 270
        val boxW = (if (rotated) cropBox.height else cropBox.width).coerceAtLeast(1f)
        val boxH = (if (rotated) cropBox.width else cropBox.height).coerceAtLeast(1f)
        val scaleX = pageSize.width / boxW
        val scaleY = pageSize.height / boxH

        val links = ArrayList<PdfLink>()
        for (annotation in annotations) {
            val link = annotation as? PDAnnotationLink ?: continue
            val rect = link.rectangle ?: continue
            val target: PdfLinkTarget = when (val action = link.action) {
                is PDActionURI -> {
                    val uri = action.uri?.trim().orEmpty()
                    if (!isSafeExternalLinkUri(uri)) continue
                    PdfLinkTarget.ExternalUri(uri)
                }
                is PDActionGoTo -> {
                    val page = resolveDestination(doc, pageMap, action.destination, pageCount) ?: continue
                    PdfLinkTarget.InternalPage(page)
                }
                else -> {
                    val dest = runCatching { link.destination }.getOrNull() ?: continue
                    val page = resolveDestination(doc, pageMap, dest, pageCount) ?: continue
                    PdfLinkTarget.InternalPage(page)
                }
            }
            val viewRect = pdfRectToPageCoords(
                llx = rect.lowerLeftX,
                lly = rect.lowerLeftY,
                urx = rect.upperRightX,
                ury = rect.upperRightY,
                cropLeft = cropBox.lowerLeftX,
                cropBottom = cropBox.lowerLeftY,
                cropWidth = cropBox.width,
                cropHeight = cropBox.height,
                rotation = rotation,
                scaleX = scaleX,
                scaleY = scaleY,
                pageWidth = pageSize.width,
                pageHeight = pageSize.height,
            )
            if (viewRect.width() > 0f && viewRect.height() > 0f) {
                links += PdfLink(pageIndex, viewRect, target)
            }
        }
        return links
    }

    internal fun pdfRectToPageCoords(
        llx: Float,
        lly: Float,
        urx: Float,
        ury: Float,
        cropLeft: Float,
        cropBottom: Float,
        cropWidth: Float,
        cropHeight: Float,
        rotation: Int,
        scaleX: Float,
        scaleY: Float,
        pageWidth: Float,
        pageHeight: Float,
    ): RectF {
        val x0 = llx - cropLeft
        val y0 = lly - cropBottom
        val x1 = urx - cropLeft
        val y1 = ury - cropBottom
        val (rx0, ry0, rx1, ry1) = when (rotation) {
            90 -> arrayOf(y0, x0, y1, x1)
            180 -> arrayOf(cropWidth - x1, y0, cropWidth - x0, y1)
            270 -> arrayOf(cropHeight - y1, cropWidth - x1, cropHeight - y0, cropWidth - x0)
            else -> arrayOf(x0, cropHeight - y1, x1, cropHeight - y0)
        }
        val left = (min(rx0, rx1) * scaleX).coerceIn(0f, pageWidth)
        val top = (min(ry0, ry1) * scaleY).coerceIn(0f, pageHeight)
        val right = (max(rx0, rx1) * scaleX).coerceIn(left, pageWidth)
        val bottom = (max(ry0, ry1) * scaleY).coerceIn(top, pageHeight)
        return RectF(left, top, right, bottom)
    }

    private fun buildPageMap(doc: PDDocument): IdentityHashMap<COSBase, Int> {
        val pageMap = IdentityHashMap<COSBase, Int>(doc.numberOfPages)
        var idx = 0
        for (page in doc.pages) {
            pageMap[page.cosObject] = idx++
        }
        return pageMap
    }

    private fun resolveDestination(
        doc: PDDocument,
        pageMap: IdentityHashMap<COSBase, Int>,
        dest: PDDestination?,
        pageCount: Int,
    ): Int? {
        val resolved: PDPageDestination? = when (dest) {
            is PDPageDestination -> dest
            is PDNamedDestination -> runCatching { doc.documentCatalog.findNamedDestinationPage(dest) }.getOrNull()
            else -> null
        }
        if (resolved == null) return null
        val pageObj = resolved.page?.cosObject
        if (pageObj != null) {
            pageMap[pageObj]?.let { return it }
        }
        val num = resolved.retrievePageNumber()
        return num.takeIf { it in 0 until pageCount }
    }

    /**
     * Two-phase search for API 28–34:
     * 1) Fast normalized plain-text prefilter cached per document/page (zero RectF allocations).
     * 2) Detailed glyph-bound extraction (`extractPage`) only on pages containing the needle.
     */
    suspend fun searchText(
        file: File,
        pages: List<PageSize>,
        query: String,
        context: Context? = null,
        onBatch: (List<PdfSearchMatch>) -> Unit = {},
    ): List<PdfSearchMatch> = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        val needle = normalizeSearch(query)
        if (needle.isBlank()) return@withContext emptyList()
        val results = ArrayList<PdfSearchMatch>()
        val docKey = "${file.absolutePath}:${file.lastModified()}:${file.length()}"
        val cachedPlain = plainTextCache.get(docKey)?.takeIf { it.size >= pages.size }
        val plainArray = cachedPlain ?: arrayOfNulls<String>(pages.size)
        var doc: PDDocument? = null
        var fastStripper: PDFTextStripper? = null
        fun openDoc(): PDDocument {
            doc?.let { return it }
            return PDDocument.load(file, memorySetting()).also { doc = it }
        }
        try {
            val total = pages.size
            var dirty = false
            for (pageIndex in 0 until total) {
                currentCoroutineContext().ensureActive()
                var normalizedPage = plainArray[pageIndex]
                if (normalizedPage == null) {
                    val opened = openDoc()
                    if (pageIndex >= opened.numberOfPages) break
                    val stripper = fastStripper ?: PDFTextStripper().apply {
                        sortByPosition = true
                    }.also { fastStripper = it }
                    stripper.startPage = pageIndex + 1
                    stripper.endPage = pageIndex + 1
                    normalizedPage = normalizeSearch(stripper.getText(opened))
                    plainArray[pageIndex] = normalizedPage
                }
                if (!normalizedPage.contains(needle)) continue

                val pageCacheKey = "$docKey:$pageIndex"
                val extracted = pageTextCache.get(pageCacheKey) ?: run {
                    val opened = openDoc()
                    if (pageIndex >= opened.numberOfPages) null
                    else extractPage(opened, pageIndex, pages[pageIndex]).also {
                        pageTextCache.put(pageCacheKey, it)
                    }
                } ?: continue
                val pageMatches = findMatches(extracted, pageIndex, needle)
                if (pageMatches.isNotEmpty()) {
                    results += pageMatches
                    dirty = true
                }
                if (dirty && (results.size % 6 == 0 || pageIndex == total - 1)) {
                    onBatch(results.toList())
                    dirty = false
                }
            }
            if (dirty) onBatch(results.toList())
            if (cachedPlain == null && plainArray.any { it != null }) {
                plainTextCache.put(docKey, plainArray)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Return matches gathered before error.
        } finally {
            doc?.close()
        }
        results
    }

    suspend fun selectWordAt(
        file: File,
        pageIndex: Int,
        pageSize: PageSize,
        point: PointF,
        context: Context? = null,
    ): PdfSelection? = withContext(Dispatchers.IO) {
        val extracted = loadCachedPageText(file, pageIndex, pageSize, context) ?: return@withContext null
        selectWord(extracted, pageIndex, point)
    }

    suspend fun selectRange(
        file: File,
        pageIndex: Int,
        pageSize: PageSize,
        start: PointF,
        end: PointF,
        context: Context? = null,
    ): PdfSelection? = withContext(Dispatchers.IO) {
        val extracted = loadCachedPageText(file, pageIndex, pageSize, context) ?: return@withContext null
        selectBetween(extracted, pageIndex, start, end)
    }

    private fun loadCachedPageText(file: File, pageIndex: Int, pageSize: PageSize, context: Context?): ExtractedPageText? {
        ensureInitialized(context)
        val cacheKey = "${file.absolutePath}:${file.lastModified()}:${file.length()}:$pageIndex"
        pageTextCache.get(cacheKey)?.let { return it }
        return runCatching {
            PDDocument.load(file, memorySetting()).use { doc ->
                if (pageIndex !in 0 until doc.numberOfPages) return@use null
                extractPage(doc, pageIndex, pageSize).also { pageTextCache.put(cacheKey, it) }
            }
        }.getOrNull()
    }

    internal fun extractPage(doc: PDDocument, pageIndex: Int, pageSize: PageSize): ExtractedPageText {
        val text = StringBuilder()
        val rects = ArrayList<RectF?>()
        val pdPage = doc.getPage(pageIndex)
        val mediaBox = pdPage.mediaBox
        val cropBox = pdPage.cropBox ?: mediaBox
        val rotation = ((pdPage.rotation % 360) + 360) % 360
        val rotated = rotation % 180 != 0
        val boxW = (if (rotated) cropBox.height else cropBox.width).coerceAtLeast(1f)
        val boxH = (if (rotated) cropBox.width else cropBox.height).coerceAtLeast(1f)
        val scaleX = pageSize.width / boxW
        val scaleY = pageSize.height / boxH
        // PDFTextStripper's xDirAdj/yDirAdj are measured from mediaBox's visual top-left; adjust for inset cropBox.
        val cropOffsetX: Float
        val cropOffsetY: Float
        if (mediaBox != null) {
            when (rotation) {
                90 -> {
                    cropOffsetX = cropBox.lowerLeftY - mediaBox.lowerLeftY
                    cropOffsetY = cropBox.lowerLeftX - mediaBox.lowerLeftX
                }
                180 -> {
                    cropOffsetX = mediaBox.upperRightX - cropBox.upperRightX
                    cropOffsetY = cropBox.lowerLeftY - mediaBox.lowerLeftY
                }
                270 -> {
                    cropOffsetX = mediaBox.upperRightY - cropBox.upperRightY
                    cropOffsetY = mediaBox.upperRightX - cropBox.upperRightX
                }
                else -> {
                    cropOffsetX = cropBox.lowerLeftX - mediaBox.lowerLeftX
                    cropOffsetY = mediaBox.upperRightY - cropBox.upperRightY
                }
            }
        } else {
            cropOffsetX = 0f
            cropOffsetY = 0f
        }

        val stripper = object : PDFTextStripper() {
            init {
                sortByPosition = true
                startPage = pageIndex + 1
                endPage = pageIndex + 1
            }

            override fun writeString(str: String, textPositions: MutableList<TextPosition>) {
                for (tp in textPositions) {
                    val unicode = tp.unicode.orEmpty()
                    if (unicode.isEmpty()) continue
                    val h = max(tp.heightDir, tp.fontSizeInPt * 0.7f).coerceAtLeast(2f)
                    val w = tp.widthDirAdj.coerceAtLeast(1f)
                    val adjX = tp.xDirAdj - cropOffsetX
                    val adjY = tp.yDirAdj - cropOffsetY
                    val left = (adjX * scaleX).coerceIn(0f, pageSize.width)
                    val right = ((adjX + w) * scaleX).coerceIn(left, pageSize.width)
                    val top = ((adjY - h) * scaleY).coerceIn(0f, pageSize.height)
                    val bottom = ((adjY + h * 0.25f) * scaleY).coerceIn(top, pageSize.height)
                    val rect = RectF(left, top, right, bottom)
                    for (ch in unicode) {
                        text.append(ch)
                        rects.add(rect)
                    }
                }
            }

            override fun writeWordSeparator() {
                text.append(' ')
                rects.add(null)
            }

            override fun writeLineSeparator() {
                text.append('\n')
                rects.add(null)
            }
        }
        stripper.getText(doc)
        return ExtractedPageText(text.toString(), rects)
    }

    internal fun findMatches(extracted: ExtractedPageText, pageIndex: Int, normalizedNeedle: String): List<PdfSearchMatch> {
        if (normalizedNeedle.isBlank() || extracted.text.isEmpty()) return emptyList()
        val rawText = extracted.text
        val normBuilder = StringBuilder(rawText.length)
        var normToRaw = IntArray((rawText.length * 2).coerceAtLeast(16))
        var normLen = 0
        var lastWasSpace = true
        fun appendNormChar(ch: Char, rawIndex: Int) {
            if (normLen >= normToRaw.size) {
                normToRaw = normToRaw.copyOf(normToRaw.size * 2)
            }
            normToRaw[normLen++] = rawIndex
            normBuilder.append(ch)
        }
        var i = 0
        while (i < rawText.length) {
            val ch = rawText[i]
            val step = if (Character.isHighSurrogate(ch) && i + 1 < rawText.length && Character.isLowSurrogate(rawText[i + 1])) 2 else 1
            if (step == 1 && ch.isWhitespace()) {
                if (!lastWasSpace) {
                    appendNormChar(' ', i)
                    lastWasSpace = true
                }
            } else if (step == 1 && ch.code in 0x21..0x7E) {
                // Fast ASCII path: avoids Normalizer/String allocation for >95% of characters.
                appendNormChar(if (ch in 'A'..'Z') (ch.code + 32).toChar() else ch, i)
                lastWasSpace = false
            } else {
                val folded = normalizeSearch(rawText.substring(i, i + step))
                if (folded.isNotEmpty()) {
                    for (fc in folded) {
                        appendNormChar(fc, i)
                    }
                    lastWasSpace = false
                }
            }
            i += step
        }
        val haystack = normBuilder.toString()
        val matches = ArrayList<PdfSearchMatch>()
        var pos = 0
        while (pos <= haystack.length - normalizedNeedle.length) {
            val found = haystack.indexOf(normalizedNeedle, pos)
            if (found < 0) break
            val rawStart = normToRaw[found]
            val rawEnd = normToRaw[(found + normalizedNeedle.length - 1).coerceAtMost(normLen - 1)]
            val bounds = mergeLineRects(extracted.rects, rawStart, rawEnd)
            if (bounds.isNotEmpty()) matches += PdfSearchMatch(pageIndex, bounds)
            pos = found + normalizedNeedle.length.coerceAtLeast(1)
        }
        return matches
    }

    internal fun selectWord(extracted: ExtractedPageText, pageIndex: Int, point: PointF): PdfSelection? {
        val index = nearestCharIndex(extracted, point, maxDistance = 36f) ?: return null
        if (extracted.text[index].isWhitespace()) return null
        var start = index
        while (start > 0 && !extracted.text[start - 1].isWhitespace() && extracted.rects[start - 1] != null) start--
        var end = index
        while (end < extracted.text.lastIndex && !extracted.text[end + 1].isWhitespace() && extracted.rects[end + 1] != null) end++
        return buildSelection(extracted, pageIndex, start, end)
    }

    internal fun selectBetween(extracted: ExtractedPageText, pageIndex: Int, startPt: PointF, endPt: PointF): PdfSelection? {
        val a = nearestCharIndex(extracted, startPt, maxDistance = Float.MAX_VALUE) ?: return null
        val b = nearestCharIndex(extracted, endPt, maxDistance = Float.MAX_VALUE) ?: return null
        val lo = min(a, b)
        val hi = max(a, b)
        return buildSelection(extracted, pageIndex, lo, hi)
    }

    private fun buildSelection(extracted: ExtractedPageText, pageIndex: Int, lo: Int, hi: Int): PdfSelection? {
        val text = extracted.text.substring(lo, hi + 1).trim()
        val bounds = mergeLineRects(extracted.rects, lo, hi)
        if (text.isEmpty() || bounds.isEmpty()) return null
        val first = bounds.first()
        val last = bounds.last()
        return PdfSelection(
            page = pageIndex,
            text = text,
            bounds = bounds,
            start = PointF(first.left, first.bottom),
            end = PointF(last.right, last.bottom),
        )
    }

    private fun nearestCharIndex(extracted: ExtractedPageText, point: PointF, maxDistance: Float): Int? {
        var bestIdx = -1
        var bestDist = maxDistance
        for (i in extracted.rects.indices) {
            val rect = extracted.rects[i] ?: continue
            if (extracted.text[i].isWhitespace()) continue
            val dx = when {
                point.x < rect.left -> rect.left - point.x
                point.x > rect.right -> point.x - rect.right
                else -> 0f
            }
            val dy = when {
                point.y < rect.top -> rect.top - point.y
                point.y > rect.bottom -> point.y - rect.bottom
                else -> 0f
            }
            val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = i
                if (dist == 0f) break
            }
        }
        return bestIdx.takeIf { it >= 0 }
    }

    internal fun mergeLineRects(rects: List<RectF?>, start: Int, end: Int): List<RectF> {
        val merged = ArrayList<RectF>()
        var current: RectF? = null
        for (i in start.coerceAtLeast(0)..end.coerceAtMost(rects.lastIndex)) {
            val r = rects[i] ?: continue
            if (r.width() <= 0f || r.height() <= 0f) continue
            val prev = current
            if (prev == null) {
                current = RectF(r)
            } else {
                val sameLine = abs(prev.centerY() - r.centerY()) <= max(prev.height(), r.height()) * 0.65f &&
                    r.left >= prev.left - max(prev.height(), r.height()) * 1.5f
                if (sameLine) {
                    prev.union(r)
                } else {
                    merged += prev
                    current = RectF(r)
                }
            }
        }
        if (current != null) merged += current
        return merged
    }

    /**
     * Extracts reading-order text from a single PDF page with superscript/subscript geometry
     * preserved (`x^{2}`, `a_{i}`) for Read Aloud & LaTeX/math speech synthesis.
     */
    fun extractPageTextForReadAloud(
        file: File,
        pageIndex: Int,
        password: String? = null,
        context: Context? = null,
    ): String {
        ensureInitialized(context)
        return runCatching {
            val doc = if (!password.isNullOrEmpty()) {
                PDDocument.load(file, password, memorySetting())
            } else {
                PDDocument.load(file, memorySetting())
            }
            doc.use { pdDoc ->
                if (pageIndex !in 0 until pdDoc.numberOfPages) return@use ""
                val pdPage = pdDoc.getPage(pageIndex)
                val cropBox = pdPage.cropBox ?: pdPage.mediaBox
                val rotation = ((pdPage.rotation % 360) + 360) % 360
                val rotated = rotation == 90 || rotation == 270
                val pageW = (if (rotated) cropBox.height else cropBox.width).coerceAtLeast(1f)
                val pageH = (if (rotated) cropBox.width else cropBox.height).coerceAtLeast(1f)
                val spans = ArrayList<PdfMathGlyphSpan>()
                val stripper = object : PDFTextStripper() {
                    init {
                        sortByPosition = true
                        startPage = pageIndex + 1
                        endPage = pageIndex + 1
                    }

                    override fun writeString(str: String, textPositions: MutableList<TextPosition>) {
                        if (textPositions.isEmpty()) return
                        for (tp in textPositions) {
                            val ch = tp.unicode ?: continue
                            if (ch.isEmpty()) continue
                            // PDFBox PDFTextStripper expresses xDirAdj/yDirAdj relative to cropBox's visual origin.
                            val rawX0 = tp.xDirAdj / pageW
                            val rawX1 = (tp.xDirAdj + tp.widthDirAdj) / pageW
                            val rawY = tp.yDirAdj / pageH
                            if (rawX1 < -0.02f || rawX0 > 1.02f || rawY < -0.02f || rawY > 1.05f) continue
                            val x0 = rawX0.coerceIn(0f, 1f)
                            val x1 = rawX1.coerceIn(x0, 1f)
                            val yBase = rawY.coerceIn(0f, 1f)
                            val sz = tp.fontSizeInPt.takeIf { it > 0.5f } ?: tp.fontSize.coerceAtLeast(1f)
                            val fontName = runCatching { tp.font?.name.orEmpty() }.getOrDefault("")
                            spans += PdfMathGlyphSpan(
                                text = ch,
                                xLeft = x0,
                                xRight = x1,
                                yBaseline = yBase,
                                fontSizePt = sz,
                                fontName = fontName,
                            )
                        }
                    }
                }
                stripper.getText(pdDoc)
                val assembled = PdfMathTextExtractorSupport.assemblePageText(spans)
                if (assembled.isNotBlank()) assembled else extractPlainPageText(pdDoc, pageIndex)
            }
        }.getOrDefault("")
    }
}
