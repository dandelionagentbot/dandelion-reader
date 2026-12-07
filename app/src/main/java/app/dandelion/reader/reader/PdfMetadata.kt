package app.dandelion.reader.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.util.LruCache
import app.dandelion.reader.data.normalizeSearch
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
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
import java.io.File
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class TocEntry(val title: String, val page: Int, val depth: Int)

data class PageCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val widthFraction: Float get() = (right - left).coerceAtLeast(0.1f)
    val heightFraction: Float get() = (bottom - top).coerceAtLeast(0.1f)
    val isCropped: Boolean get() = left > 0.001f || top > 0.001f || right < 0.999f || bottom < 0.999f
}

data class PdfSearchMatch(val page: Int, val bounds: List<RectF>)

data class PdfSelection(
    val page: Int,
    val text: String,
    val bounds: List<RectF>,
    val start: PointF,
    val end: PointF,
)

/** Conservative white-margin detector with symmetric floor guards for sparse pages. */
object MarginCropDetector {
    private const val WHITE_THRESHOLD = 245
    private const val PADDING = 0.02f
    private const val MIN_TRIM = 0.02f
    private const val MIN_WIDTH = 0.50f
    private const val MIN_HEIGHT = 0.45f

    fun detect(bitmap: Bitmap): PageCrop {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return PageCrop()
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return detect(w, h, pixels)
    }

    fun detect(width: Int, height: Int, pixels: IntArray): PageCrop {
        if (width < 8 || height < 8 || pixels.size < width * height) return PageCrop()
        val insetX = if (width > 16) 1 else 0
        val insetY = if (height > 16) 1 else 0
        var minX = width
        var maxX = -1
        var minY = height
        var maxY = -1
        for (y in insetY until height - insetY) {
            val rowOffset = y * width
            for (x in insetX until width - insetX) {
                val color = pixels[rowOffset + x]
                val r = (color ushr 16) and 0xFF
                val g = (color ushr 8) and 0xFF
                val b = color and 0xFF
                if (r < WHITE_THRESHOLD || g < WHITE_THRESHOLD || b < WHITE_THRESHOLD) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return PageCrop()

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
 * Pure-JVM PDFBox utilities for Table of Contents (all API levels) and text search/selection
 * fallback on Android 9–14 (API 28–34). Always opens documents with temp-file backing and
 * closes them promptly to keep heap usage low.
 */
object PdfDocumentTools {
    private val initialized = AtomicBoolean(false)
    private val pageTextCache = object : LruCache<String, ExtractedPageText>(6) {}

    fun ensureInitialized(context: Context?) {
        if (context != null && initialized.compareAndSet(false, true)) {
            runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        }
    }

    fun readOutline(file: File, pageCount: Int, context: Context? = null): List<TocEntry> {
        ensureInitialized(context)
        return runCatching {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val outline = doc.documentCatalog?.documentOutline ?: return@use emptyList()
                val pageMap = IdentityHashMap<COSBase, Int>(doc.numberOfPages)
                var idx = 0
                for (page in doc.pages) {
                    pageMap[page.cosObject] = idx++
                }
                val entries = ArrayList<TocEntry>()
                val visited = IdentityHashMap<COSBase, Boolean>()

                fun resolveDestination(dest: PDDestination?): Int? {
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

                fun walk(parent: PDOutlineNode, depth: Int) {
                    if (depth > 6 || entries.size >= 5_000) return
                    var child = parent.firstChild
                    while (child != null && entries.size < 5_000) {
                        val cos = child.cosObject
                        if (visited.put(cos, true) != null) break
                        val title = child.title.orEmpty().replace(Regex("\\s+"), " ").trim()
                        val dest = runCatching { child.destination }.getOrNull()
                            ?: runCatching { (child.action as? PDActionGoTo)?.destination }.getOrNull()
                        val page = resolveDestination(dest)
                        if (title.isNotEmpty() && page != null && page in 0 until pageCount) {
                            entries += TocEntry(title, page, depth)
                        }
                        if (child.hasChildren()) walk(child, depth + 1)
                        child = child.nextSibling
                    }
                }

                walk(outline, 0)
                entries
            }
        }.getOrDefault(emptyList())
    }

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
        runCatching {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val total = min(doc.numberOfPages, pages.size)
                var dirty = false
                for (pageIndex in 0 until total) {
                    currentCoroutineContext().ensureActive()
                    val extracted = extractPage(doc, pageIndex, pages[pageIndex])
                    val pageMatches = findMatches(extracted, pageIndex, needle)
                    if (pageMatches.isNotEmpty()) {
                        results += pageMatches
                        dirty = true
                    }
                    if (dirty && (pageIndex % 6 == 0 || pageIndex == total - 1)) {
                        onBatch(results.toList())
                        dirty = false
                    }
                }
            }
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
        val cacheKey = "${file.absolutePath}:${file.lastModified()}:$pageIndex"
        pageTextCache.get(cacheKey)?.let { return it }
        return runCatching {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                if (pageIndex !in 0 until doc.numberOfPages) return@use null
                extractPage(doc, pageIndex, pageSize).also { pageTextCache.put(cacheKey, it) }
            }
        }.getOrNull()
    }

    internal fun extractPage(doc: PDDocument, pageIndex: Int, pageSize: PageSize): ExtractedPageText {
        val text = StringBuilder()
        val rects = ArrayList<RectF?>()
        val pdPage = doc.getPage(pageIndex)
        val cropBox = pdPage.cropBox ?: pdPage.mediaBox
        val rotated = pdPage.rotation % 180 != 0
        val boxW = (if (rotated) cropBox.height else cropBox.width).coerceAtLeast(1f)
        val boxH = (if (rotated) cropBox.width else cropBox.height).coerceAtLeast(1f)
        val scaleX = pageSize.width / boxW
        val scaleY = pageSize.height / boxH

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
                    val left = (tp.xDirAdj * scaleX).coerceIn(0f, pageSize.width)
                    val right = ((tp.xDirAdj + w) * scaleX).coerceIn(left, pageSize.width)
                    val top = ((tp.yDirAdj - h) * scaleY).coerceIn(0f, pageSize.height)
                    val bottom = ((tp.yDirAdj + h * 0.25f) * scaleY).coerceIn(top, pageSize.height)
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
        val normBuilder = StringBuilder(extracted.text.length)
        val normToRaw = IntArray(extracted.text.length * 2)
        var normLen = 0
        var lastWasSpace = true
        for (i in extracted.text.indices) {
            val ch = extracted.text[i]
            if (ch.isWhitespace()) {
                if (!lastWasSpace) {
                    if (normLen < normToRaw.size) normToRaw[normLen] = i
                    normBuilder.append(' ')
                    normLen++
                    lastWasSpace = true
                }
            } else {
                val folded = normalizeSearch(ch.toString())
                for (fc in folded) {
                    if (normLen < normToRaw.size) normToRaw[normLen] = i
                    normBuilder.append(fc)
                    normLen++
                }
                lastWasSpace = false
            }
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
}
