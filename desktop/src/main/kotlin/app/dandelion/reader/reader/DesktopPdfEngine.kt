package app.dandelion.reader.reader

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.dandelion.reader.data.DesktopDatabase
import app.dandelion.reader.data.PdfCropCacheEntity
import app.dandelion.reader.data.PdfPageCacheEntity
import app.dandelion.reader.data.normalizeSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.MemoryUsageSetting
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.rendering.RenderDestination
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.jetbrains.skia.Bitmap as SkiaBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorInfo
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.awt.image.SinglePixelPackedSampleModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * High-resolution desktop PDF engine backed by Apache PDFBox 3.0 with:
 * - Bounded byte-budget LRU render cache (previews + zoom-aware high-DPI bitmaps)
 * - SQLite-persisted page dimensions & white-margin auto-crop bounds
 * - Table of Contents outline extraction, full-text search with bounding rects,
 *   per-page word extraction for mouse text selection, and internal/external link extraction
 */
class DesktopPdfEngine private constructor(
    val bookId: String,
    val file: File,
    private val document: PDDocument,
    val pages: List<PageSize>,
    initialCrops: Map<Int, PageCrop>,
    private val db: DesktopDatabase?,
) : AutoCloseable {

    private val renderLock = Any()
    private val renderer = createFastRenderer(document)
    // The first preview can discover a new aspect ratio. Invalidate both the page
    // surface and the spread layout as soon as that crop is known.
    private val crops = mutableStateMapOf<Int, PageCrop>().apply { putAll(initialCrops) }
    private val wordsCache = ConcurrentHashMap<Int, List<PdfWord>>()
    private val linksCache = ConcurrentHashMap<Int, List<PdfLink>>()
    private var tocCache: List<TocEntry>? = null

    private data class CacheKey(val page: Int, val dpiBucket: Int, val cropped: Boolean)

    private val cacheLock = Any()
    private val maxCacheBytes = 192L * 1024L * 1024L
    private var currentCacheBytes = 0L
    private val bitmapCache = LinkedHashMap<CacheKey, Pair<ImageBitmap, Long>>(32, 0.75f, true)

    val pageCount: Int get() = pages.size

    fun cropFor(page: Int): PageCrop = crops[page] ?: PageCrop()

    fun effectivePageSize(page: Int, cropEnabled: Boolean): PageSize {
        val base = pages.getOrElse(page) { PageSize(612f, 792f) }
        if (!cropEnabled) return base
        val c = crops[page] ?: return base
        return PageSize(base.width * c.widthFraction, base.height * c.heightFraction)
    }

    fun getCachedBitmap(page: Int, targetDpi: Int, cropEnabled: Boolean): ImageBitmap? {
        val bucket = quantizeDpi(targetDpi)
        synchronized(cacheLock) {
            return bitmapCache[CacheKey(page, bucket, cropEnabled)]?.first
                ?: bitmapCache.entries
                    .filter { it.key.page == page && it.key.cropped == cropEnabled }
                    .maxByOrNull { it.key.dpiBucket }
                    ?.value?.first
        }
    }

    fun hasExactCachedBitmap(page: Int, targetDpi: Int, cropEnabled: Boolean): Boolean {
        val bucket = quantizeDpi(targetDpi)
        synchronized(cacheLock) {
            return bitmapCache.containsKey(CacheKey(page, bucket, cropEnabled))
        }
    }

    internal fun displayDpi(page: Int, widthPx: Int, cropEnabled: Boolean): Int {
        val width = effectivePageSize(page, cropEnabled).width.coerceAtLeast(1f)
        return quantizeDpi(ceil(72f * 1.5f * widthPx / width).toInt())
    }

    private fun computeRenderScale(pageIndex: Int, dpiBucket: Int): Float {
        val (width, height) = pages[pageIndex]
        val maxEdge = max(width, height).coerceAtLeast(1f)
        val maxScale = min(5120f / maxEdge, sqrt(16_000_000f / (width * height).coerceAtLeast(1f)))
        return min(dpiBucket / 72f, maxScale)
    }

    suspend fun renderPage(page: Int, targetDpi: Int = 144, cropEnabled: Boolean = false): ImageBitmap =
        withContext(Dispatchers.IO) {
            val safePage = page.coerceIn(0, pageCount - 1)
            val bucket = quantizeDpi(targetDpi)
            val key = CacheKey(safePage, bucket, cropEnabled)
            synchronized(cacheLock) {
                bitmapCache[key]?.let { return@withContext it.first }
            }
            val scale = computeRenderScale(safePage, bucket)
            var cacheKey = key
            val raw: BufferedImage = try {
                synchronized(renderLock) {
                    renderer.renderImage(safePage, scale, ImageType.RGB)
                }
            } catch (_: OutOfMemoryError) {
                synchronized(cacheLock) {
                    bitmapCache.clear()
                    currentCacheBytes = 0L
                }
                cacheKey = key.copy(dpiBucket = 0)
                val fallbackScale = scale / 2f
                synchronized(renderLock) {
                    renderer.renderImage(safePage, fallbackScale, ImageType.RGB)
                }
            }
            val finalImage = if (cropEnabled) {
                val crop = crops[safePage] ?: detectWhiteMarginCrop(raw).also {
                    crops[safePage] = it
                    persistCrops()
                }
                if (crop.isCropped) {
                    val x = (crop.left * raw.width).roundToInt().coerceIn(0, raw.width - 1)
                    val y = (crop.top * raw.height).roundToInt().coerceIn(0, raw.height - 1)
                    val w = (crop.widthFraction * raw.width).roundToInt().coerceIn(1, raw.width - x)
                    val h = (crop.heightFraction * raw.height).roundToInt().coerceIn(1, raw.height - y)
                    raw.getSubimage(x, y, w, h)
                } else raw
            } else raw

            val composeBitmap = bufferedImageToComposeBitmapFast(finalImage)
            val bytes = finalImage.width.toLong() * finalImage.height.toLong() * 4L
            synchronized(cacheLock) {
                bitmapCache.put(cacheKey, composeBitmap to bytes)?.let { old -> currentCacheBytes -= old.second }
                currentCacheBytes += bytes
                while (currentCacheBytes > maxCacheBytes && bitmapCache.isNotEmpty()) {
                    currentCacheBytes -= bitmapCache.remove(bitmapCache.keys.first())!!.second
                }
            }
            composeBitmap
        }

    suspend fun extractToc(): List<TocEntry> = withContext(Dispatchers.IO) {
        tocCache?.let { return@withContext it }
        val result = ArrayList<TocEntry>()
        synchronized(renderLock) {
            val outline = document.documentCatalog.documentOutline
            if (outline != null) {
                walkOutline(outline, depth = 0, out = result)
            }
        }
        tocCache = result
        result
    }

    private fun walkOutline(node: PDOutlineNode, depth: Int, out: MutableList<TocEntry>) {
        if (depth > 8 || out.size > 1500) return
        var item = node.firstChild
        while (item != null && out.size <= 1500) {
            val title = repairPdfMojibake(item.title?.trim().orEmpty())
            val page = resolveDestinationPage(item.destination ?: (item.action as? PDActionGoTo)?.destination)
            if (title.isNotBlank() && page != null) {
                out += TocEntry(title, page, depth)
            }
            if (item.hasChildren()) {
                walkOutline(item, depth + 1, out)
            }
            item = item.nextSibling
        }
    }

    private fun resolveDestinationPage(dest: PDDestination?): Int? {
        val resolved = when (dest) {
            is PDNamedDestination -> document.documentCatalog.findNamedDestinationPage(dest)
            is PDPageDestination -> dest
            else -> null
        } ?: return null
        val pageObj = resolved.page
        if (pageObj != null) {
            val idx = document.pages.indexOf(pageObj)
            if (idx >= 0) return idx
        }
        val num = resolved.pageNumber
        return if (num in 0 until pageCount) num else null
    }

    suspend fun extractPageLinks(page: Int): List<PdfLink> = withContext(Dispatchers.IO) {
        linksCache[page]?.let { return@withContext it }
        val links = ArrayList<PdfLink>()
        synchronized(renderLock) {
            val pdPage = document.getPage(page)
            val box = pdPage.cropBox ?: pdPage.mediaBox
            val w = box.width.coerceAtLeast(1f)
            val h = box.height.coerceAtLeast(1f)
            for (annot in pdPage.annotations) {
                if (annot !is PDAnnotationLink) continue
                val rect = annot.rectangle ?: continue
                val target: PdfLinkTarget = when (val action = annot.action) {
                    is PDActionURI -> {
                        val uri = action.uri?.trim().orEmpty()
                        if (uri.isBlank()) continue
                        PdfLinkTarget.ExternalUri(uri)
                    }
                    is PDActionGoTo -> {
                        val p = resolveDestinationPage(action.destination) ?: continue
                        PdfLinkTarget.InternalPage(p)
                    }
                    else -> {
                        val p = resolveDestinationPage(annot.destination) ?: continue
                        PdfLinkTarget.InternalPage(p)
                    }
                }
                val nl = ((rect.lowerLeftX - box.lowerLeftX) / w).coerceIn(0f, 1f)
                val nr = ((rect.upperRightX - box.lowerLeftX) / w).coerceIn(0f, 1f)
                val nt = (1f - (rect.upperRightY - box.lowerLeftY) / h).coerceIn(0f, 1f)
                val nb = (1f - (rect.lowerLeftY - box.lowerLeftY) / h).coerceIn(0f, 1f)
                if (nr > nl && nb > nt) {
                    links += PdfLink(page, NormalizedRect(nl, nt, nr, nb), target)
                }
            }
        }
        linksCache[page] = links
        links
    }

    suspend fun extractPageWords(page: Int): List<PdfWord> = withContext(Dispatchers.IO) {
        wordsCache[page]?.let { return@withContext it }
        val words = ArrayList<PdfWord>()
        synchronized(renderLock) {
            val pdPage = document.getPage(page)
            val box = pdPage.cropBox ?: pdPage.mediaBox
            val pageW = box.width.coerceAtLeast(1f)
            val pageH = box.height.coerceAtLeast(1f)
            val stripper = object : PDFTextStripper() {
                init {
                    startPage = page + 1
                    endPage = page + 1
                    sortByPosition = true
                }

                override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                    if (textPositions.isNullOrEmpty()) return
                    val buf = StringBuilder()
                    var minX = Float.MAX_VALUE
                    var minY = Float.MAX_VALUE
                    var maxX = Float.MIN_VALUE
                    var maxY = Float.MIN_VALUE

                    fun flush() {
                        if (buf.isEmpty()) return
                        val wordText = buf.toString().trim()
                        if (wordText.isNotEmpty() && minX < maxX && minY < maxY) {
                            words += PdfWord(
                                text = wordText,
                                bounds = NormalizedRect(
                                    left = (minX / pageW).coerceIn(0f, 1f),
                                    top = (minY / pageH).coerceIn(0f, 1f),
                                    right = (maxX / pageW).coerceIn(0f, 1f),
                                    bottom = (maxY / pageH).coerceIn(0f, 1f),
                                ),
                            )
                        }
                        buf.setLength(0)
                        minX = Float.MAX_VALUE; minY = Float.MAX_VALUE
                        maxX = Float.MIN_VALUE; maxY = Float.MIN_VALUE
                    }

                    for (tp in textPositions) {
                        val u = tp.unicode ?: continue
                        if (u.isBlank()) {
                            flush()
                        } else {
                            buf.append(u)
                            val x1 = tp.xDirAdj
                            val y2 = tp.yDirAdj
                            val x2 = x1 + tp.widthDirAdj
                            val y1 = y2 - tp.heightDir.coerceAtLeast(6f)
                            minX = min(minX, x1)
                            minY = min(minY, y1)
                            maxX = max(maxX, x2)
                            maxY = max(maxY, y2)
                        }
                    }
                    flush()
                }
            }
            runCatching { stripper.getText(document) }
        }
        wordsCache[page] = words
        words
    }

    suspend fun searchText(query: String, maxMatches: Int = 200): List<PdfSearchMatch> = withContext(Dispatchers.IO) {
        val needle = normalizeSearch(query)
        if (needle.length < 2) return@withContext emptyList()
        val needleTerms = needle.split(' ').filter { it.isNotBlank() }
        val results = ArrayList<PdfSearchMatch>()
        for (p in 0 until pageCount) {
            if (results.size >= maxMatches) break
            val words = extractPageWords(p)
            if (words.isEmpty()) continue
            val normWords = words.map { normalizeSearch(it.text) }
            if (needleTerms.size == 1) {
                val term = needleTerms[0]
                words.forEachIndexed { idx, w ->
                    if (results.size < maxMatches && normWords[idx].contains(term)) {
                        val snippet = words.subList(max(0, idx - 3), min(words.size, idx + 5))
                            .joinToString(" ") { it.text }
                        results += PdfSearchMatch(p, snippet, listOf(w.bounds))
                    }
                }
            } else {
                for (i in 0..(words.size - needleTerms.size)) {
                    if (results.size >= maxMatches) break
                    var ok = true
                    for (j in needleTerms.indices) {
                        if (!normWords[i + j].contains(needleTerms[j])) {
                            ok = false
                            break
                        }
                    }
                    if (ok) {
                        val slice = words.subList(i, i + needleTerms.size)
                        val snippet = words.subList(max(0, i - 2), min(words.size, i + needleTerms.size + 4))
                            .joinToString(" ") { it.text }
                        results += PdfSearchMatch(p, snippet, slice.map { it.bounds })
                    }
                }
            }
        }
        results
    }

    private fun detectWhiteMarginCrop(img: BufferedImage): PageCrop {
        val w = img.width
        val h = img.height
        if (w < 32 || h < 32) return PageCrop()
        val stepX = max(1, w / 200)
        val stepY = max(1, h / 260)
        val threshold = 242

        fun isInk(rgb: Int): Boolean {
            val r = (rgb ushr 16) and 0xFF
            val g = (rgb ushr 8) and 0xFF
            val b = rgb and 0xFF
            return r < threshold || g < threshold || b < threshold
        }

        val dataBuf = img.raster.dataBuffer as? DataBufferInt
        val sampleModel = img.raster.sampleModel as? SinglePixelPackedSampleModel
        val pixels = dataBuf?.data
        val stride = sampleModel?.scanlineStride ?: w
        val baseOffset = if (dataBuf != null && sampleModel != null) {
            dataBuf.offset - img.raster.sampleModelTranslateY * stride - img.raster.sampleModelTranslateX
        } else 0

        var minX = w
        var maxX = 0
        var minY = h
        var maxY = 0
        var found = false
        var y = 0
        while (y < h) {
            val rowOff = baseOffset + y * stride
            var x = 0
            while (x < w) {
                val rgb = if (pixels != null) pixels[rowOff + x] else img.getRGB(x, y)
                if (isInk(rgb)) {
                    found = true
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x += stepX
            }
            y += stepY
        }
        if (!found) return PageCrop()
        val padX = (w * 0.025f).roundToInt()
        val padY = (h * 0.025f).roundToInt()
        val l = ((minX - padX).coerceAtLeast(0).toFloat() / w).coerceIn(0f, 0.35f)
        val t = ((minY - padY).coerceAtLeast(0).toFloat() / h).coerceIn(0f, 0.35f)
        val r = ((maxX + padX).coerceAtMost(w).toFloat() / w).coerceIn(l + 0.3f, 1f)
        val b = ((maxY + padY).coerceAtMost(h).toFloat() / h).coerceIn(t + 0.3f, 1f)
        return PageCrop(l, t, r, b)
    }

    private fun persistCrops() {
        val database = db ?: return
        runCatching {
            database.putCropCache(
                PdfCropCacheEntity(
                    bookId = bookId,
                    fileLength = file.length(),
                    lastModified = file.lastModified(),
                    cropsJson = PdfCacheCodec.encodeCrops(crops),
                ),
            )
        }
    }

    private fun quantizeDpi(dpi: Int): Int = when {
        dpi <= 24 -> 24
        dpi <= 48 -> 48
        dpi <= 72 -> 72
        dpi <= 96 -> 96
        dpi <= 144 -> 144
        dpi <= 192 -> 192
        dpi <= 256 -> 256
        dpi <= 320 -> 320
        dpi <= 400 -> 400
        dpi <= 512 -> 512
        dpi <= 720 -> 720
        else -> 1024
    }

    override fun close() {
        synchronized(cacheLock) {
            bitmapCache.clear()
            currentCacheBytes = 0L
        }
        synchronized(renderLock) {
            runCatching { document.close() }
        }
    }

    companion object {
        init {
            // Avoid slow per-image temporary disk cache files when decoding scanned JPEG/JBIG2/JP2 PDFs.
            ImageIO.setUseCache(false)
        }

        internal fun createFastRenderer(document: PDDocument): PDFRenderer =
            PDFRenderer(document).apply {
                isSubsamplingAllowed = true
                defaultDestination = RenderDestination.VIEW
                renderingHints = RenderingHints(
                    mapOf(
                        RenderingHints.KEY_INTERPOLATION to RenderingHints.VALUE_INTERPOLATION_BICUBIC,
                        RenderingHints.KEY_RENDERING to RenderingHints.VALUE_RENDER_QUALITY,
                        RenderingHints.KEY_COLOR_RENDERING to RenderingHints.VALUE_COLOR_RENDER_QUALITY,
                        RenderingHints.KEY_ALPHA_INTERPOLATION to RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY,
                        RenderingHints.KEY_ANTIALIASING to RenderingHints.VALUE_ANTIALIAS_ON,
                        RenderingHints.KEY_TEXT_ANTIALIASING to RenderingHints.VALUE_TEXT_ANTIALIAS_ON,
                        RenderingHints.KEY_FRACTIONALMETRICS to RenderingHints.VALUE_FRACTIONALMETRICS_ON,
                    ),
                )
            }

        /**
         * Fast direct pixel transfer from AWT `TYPE_INT_RGB` / `TYPE_INT_ARGB` `BufferedImage`
         * into a Skia `ImageBitmap`, bypassing slow PNG re-encoding.
         */
        private fun bufferedImageToComposeBitmapFast(img: BufferedImage): ImageBitmap {
            val type = img.type
            if (type == BufferedImage.TYPE_INT_RGB || type == BufferedImage.TYPE_INT_ARGB) {
                val dataBuf = img.raster.dataBuffer as? DataBufferInt
                val sampleModel = img.raster.sampleModel as? SinglePixelPackedSampleModel
                if (dataBuf != null && sampleModel != null) {
                    val w = img.width
                    val h = img.height
                    val src = dataBuf.data
                    // TYPE_INT_RGB leaves the high byte unspecified. Skia expects
                    // opaque BGRA samples even when filtering or applying a theme.
                    if (type == BufferedImage.TYPE_INT_RGB) {
                        for (i in src.indices) src[i] = src[i] or 0xff000000.toInt()
                    }
                    val stride = sampleModel.scanlineStride
                    val baseOffset = dataBuf.offset - img.raster.sampleModelTranslateY * stride - img.raster.sampleModelTranslateX
                    val bytes = ByteArray(w * h * 4)
                    val intBuf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                    if (stride == w && baseOffset == 0 && src.size >= w * h) {
                        intBuf.put(src, 0, w * h)
                    } else {
                        for (y in 0 until h) {
                            intBuf.put(src, baseOffset + y * stride, w)
                        }
                    }
                    val alphaType = if (type == BufferedImage.TYPE_INT_RGB) ColorAlphaType.OPAQUE else ColorAlphaType.UNPREMUL
                    val info = ImageInfo(ColorInfo(ColorType.BGRA_8888, alphaType, null), w, h)
                    val skiaBitmap = SkiaBitmap()
                    if (skiaBitmap.installPixels(info, bytes, w * 4)) {
                        skiaBitmap.setImmutable()
                        return skiaBitmap.asComposeImageBitmap()
                    }
                }
            }
            return img.toComposeImageBitmap()
        }

        internal fun pdfStreamCache() = MemoryUsageSetting.setupMixed(64L * 1024L * 1024L).streamCache

        /**
         * Repairs classic UTF-8-bytes-decoded-as-Latin-1 mojibake (common in older LaTeX/hyperref
         * PDF outlines and titles that omit the UTF-16BE BOM, e.g. `PrÃ³logo` -> `Prólogo`).
         * Leaves valid UTF-8 and pure ASCII strings completely unchanged.
         */
        internal fun repairPdfMojibake(raw: String): String {
            if (raw.isEmpty()) return raw
            var hasLead = false
            for (ch in raw) {
                val code = ch.code
                if (code > 0xFF) return raw // Already contains non-Latin-1 Unicode code points
                if (code in 0xC2..0xF4) hasLead = true
            }
            if (!hasLead) return raw
            val bytes = ByteArray(raw.length) { raw[it].code.toByte() }
            // Verify the byte array is strictly valid UTF-8 containing at least one multi-byte sequence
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

        suspend fun open(bookId: String, file: File, db: DesktopDatabase? = null): DesktopPdfEngine =
            withContext(Dispatchers.IO) {
                val doc = Loader.loadPDF(file, pdfStreamCache())
                val count = doc.numberOfPages
                val fileLen = file.length()
                val fileMod = file.lastModified()
                val cachedPages = db?.getPageCache(bookId)?.takeIf {
                    it.fileLength == fileLen && it.lastModified == fileMod && it.pageCount == count
                }?.let { PdfCacheCodec.decodePageSizes(it.dimensionsJson, count) }

                val pageSizes = cachedPages ?: List(count) { idx ->
                    val page = doc.getPage(idx)
                    val box = page.cropBox ?: page.mediaBox
                    val rot = ((page.rotation % 360) + 360) % 360
                    if (rot == 90 || rot == 270) PageSize(box.height, box.width) else PageSize(box.width, box.height)
                }.also { measured ->
                    if (db != null) {
                        runCatching {
                            db.putPageCache(
                                PdfPageCacheEntity(
                                    bookId = bookId,
                                    fileLength = fileLen,
                                    lastModified = fileMod,
                                    pageCount = count,
                                    dimensionsJson = PdfCacheCodec.encodePageSizes(measured),
                                ),
                            )
                        }
                    }
                }

                val cachedCrops = db?.getCropCache(bookId)?.takeIf {
                    it.fileLength == fileLen && it.lastModified == fileMod
                }?.let { PdfCacheCodec.decodeCrops(it.cropsJson) } ?: emptyMap()

                DesktopPdfEngine(bookId, file, doc, pageSizes, cachedCrops, db)
            }
    }
}
