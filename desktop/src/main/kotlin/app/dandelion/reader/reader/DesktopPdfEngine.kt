package app.dandelion.reader.reader

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.dandelion.reader.data.DesktopDatabase
import app.dandelion.reader.data.ExtractedBookMetadata
import app.dandelion.reader.data.LocalBookMetadataExtractor
import app.dandelion.reader.data.LocalTitleExtractor
import app.dandelion.reader.data.NativeBitmapReclaimer
import app.dandelion.reader.data.PdfCropCacheEntity
import app.dandelion.reader.data.PdfMetadataInput
import app.dandelion.reader.data.PdfPageCacheEntity
import app.dandelion.reader.data.TitleTextSpan
import app.dandelion.reader.data.normalizeSearch
import app.dandelion.reader.tts.PdfMathGlyphSpan
import app.dandelion.reader.tts.PdfMathTextExtractorSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSObject
import org.apache.pdfbox.io.MemoryUsageSetting
import org.apache.pdfbox.pdmodel.DefaultResourceCache
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.graphics.PDXObject
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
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
import java.util.LinkedHashMap
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * High-resolution desktop PDF engine backed by native Google PDFium (via JNA) for Evince/Chrome-class
 * speed and FreeType-hinted text sharpness, with Apache PDFBox 3.0 lazily loaded for TOC outlines,
 * hyperlinks, text selection, full-text search, and non-x64 fallback rendering.
 */
class DesktopPdfEngine private constructor(
    val bookId: String,
    val file: File,
    private val nativeDoc: DesktopPdfium.NativeDocument?,
    initialPdfBoxDoc: PDDocument?,
    val pages: List<PageSize>,
    initialCrops: Map<Int, PageCrop>,
    private val db: DesktopDatabase?,
) : AutoCloseable {

    private val renderLock = Any()
    private val pdfBoxLock = Any()
    @Volatile private var pdfBoxDoc: PDDocument? = initialPdfBoxDoc
    @Volatile private var closed = false
    private var pixelScratch = ByteArray(0)
    // The first preview can discover a new aspect ratio. Invalidate both the page
    // surface and the spread layout as soon as that crop is known.
    private val crops = mutableStateMapOf<Int, PageCrop>().apply { putAll(initialCrops) }
    private val metaLock = Any()
    private val wordsCache = object : LinkedHashMap<Int, List<PdfWord>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<PdfWord>>?): Boolean = size > MAX_WORDS_CACHE_PAGES
    }
    private val linksCache = object : LinkedHashMap<Int, List<PdfLink>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<PdfLink>>?): Boolean = size > MAX_LINKS_CACHE_PAGES
    }
    private var tocCache: List<TocEntry>? = null

    private data class CacheKey(
        val page: Int,
        val dpiBucket: Int,
        val cropped: Boolean,
        val isExactWidth: Boolean = false,
        val lcdText: Boolean = true,
        val part: Int = -1,
    )

    private val keyLocks = Array(16) { Mutex() }
    private val cacheLock = Any()
    private val maxCacheBytes = 80L * 1024L * 1024L
    private var currentCacheBytes = 0L
    private val bitmapCache = LinkedHashMap<CacheKey, Pair<ImageBitmap, Long>>(24, 0.75f, true)

    val pageCount: Int get() = pages.size
    val usingNativePdfium: Boolean get() = nativeDoc != null
    internal val cachedBitmapBytes: Long get() = synchronized(cacheLock) { currentCacheBytes }
    internal val cachedBitmapCount: Int get() = synchronized(cacheLock) { bitmapCache.size }
    internal val cachedWordPageCount: Int get() = synchronized(metaLock) { wordsCache.size }

    private fun requirePdfBoxDocument(): PDDocument = synchronized(pdfBoxLock) {
        check(!closed) { "PDF engine is closed." }
        pdfBoxDoc ?: Loader.loadPDF(file, pdfStreamCache()).apply {
            resourceCache = LightweightPdfResourceCache()
            pdfBoxDoc = this
        }
    }

    fun cropFor(page: Int): PageCrop = crops[page] ?: PageCrop()

    fun effectiveCrop(page: Int, cropEnabled: Boolean, part: Int = -1): PageCrop {
        val base = if (cropEnabled) (crops[page] ?: PageCrop()) else PageCrop()
        return if (part in 0..3) base.quadrant(part) else base
    }

    fun effectivePageSize(page: Int, cropEnabled: Boolean, part: Int = -1): PageSize {
        val base = pages.getOrElse(page) { PageSize(612f, 792f) }
        val c = effectiveCrop(page, cropEnabled, part)
        if (!c.isCropped) return base
        return PageSize(base.width * c.widthFraction, base.height * c.heightFraction)
    }

    fun getCachedBitmap(page: Int, targetDpi: Int, cropEnabled: Boolean, part: Int = -1): ImageBitmap? {
        val bucket = quantizeDpi(targetDpi)
        synchronized(cacheLock) {
            return bitmapCache[CacheKey(page, bucket, cropEnabled, part = part)]?.first
                ?: bitmapCache.entries
                    .filter { it.key.page == page && it.key.cropped == cropEnabled && it.key.part == part }
                    .maxByOrNull { it.key.dpiBucket }
                    ?.value?.first
        }
    }

    fun hasExactCachedBitmap(page: Int, targetDpi: Int, cropEnabled: Boolean, part: Int = -1): Boolean {
        val bucket = quantizeDpi(targetDpi)
        synchronized(cacheLock) {
            return bitmapCache.containsKey(CacheKey(page, bucket, cropEnabled, part = part))
        }
    }

    fun getCachedBitmapForWidth(
        page: Int,
        targetWidthPx: Int,
        cropEnabled: Boolean,
        lcdText: Boolean = true,
        part: Int = -1,
    ): ImageBitmap? {
        val safeW = targetWidthPx.coerceIn(64, 4096)
        synchronized(cacheLock) {
            bitmapCache[CacheKey(page, safeW, cropEnabled, isExactWidth = true, lcdText = lcdText, part = part)]?.first?.let { return it }
            // Accept a ±2px exact-width match to avoid pointless re-renders on subpixel rounding jitter
            bitmapCache.entries
                .firstOrNull {
                    it.key.page == page &&
                        it.key.cropped == cropEnabled &&
                        it.key.part == part &&
                        it.key.isExactWidth &&
                        it.key.lcdText == lcdText &&
                        abs(it.key.dpiBucket - safeW) <= 2
                }
                ?.value?.first?.let { return it }
            return bitmapCache.entries
                .filter { it.key.page == page && it.key.cropped == cropEnabled && it.key.part == part }
                .maxByOrNull { it.key.dpiBucket }
                ?.value?.first
        }
    }

    fun hasExactCachedBitmapForWidth(
        page: Int,
        targetWidthPx: Int,
        cropEnabled: Boolean,
        lcdText: Boolean = true,
        part: Int = -1,
    ): Boolean {
        val safeW = targetWidthPx.coerceIn(64, 4096)
        synchronized(cacheLock) {
            if (bitmapCache.containsKey(CacheKey(page, safeW, cropEnabled, isExactWidth = true, lcdText = lcdText, part = part))) return true
            return bitmapCache.keys.any {
                it.page == page &&
                    it.cropped == cropEnabled &&
                    it.part == part &&
                    it.isExactWidth &&
                    it.lcdText == lcdText &&
                    abs(it.dpiBucket - safeW) <= 2
            }
        }
    }

    /**
     * Renders a page (or Paper-mode quadrant [part] in `0..3`) at exact display physical pixel width (`targetWidthPx`).
     */
    suspend fun renderPageForDisplay(
        page: Int,
        targetWidthPx: Int,
        cropEnabled: Boolean = false,
        lcdText: Boolean = true,
        part: Int = -1,
    ): ImageBitmap = withContext(Dispatchers.IO) {
        val safePage = page.coerceIn(0, pageCount - 1)
        val safeW = targetWidthPx.coerceIn(64, 4096)
        val safePart = if (part in 0..3) part else -1
        val key = CacheKey(safePage, safeW, cropEnabled, isExactWidth = true, lcdText = lcdText, part = safePart)
        synchronized(cacheLock) {
            bitmapCache[key]?.let { return@withContext it.first }
            bitmapCache.entries
                .firstOrNull {
                    it.key.page == safePage &&
                        it.key.cropped == cropEnabled &&
                        it.key.part == safePart &&
                        it.key.isExactWidth &&
                        it.key.lcdText == lcdText &&
                        abs(it.key.dpiBucket - safeW) <= 2
                }
                ?.value?.first?.let { return@withContext it }
        }
        val slot = key.hashCode().mod(keyLocks.size)
        keyLocks[slot].withLock {
            synchronized(cacheLock) {
                bitmapCache[key]?.let { return@withContext it.first }
                bitmapCache.entries
                    .firstOrNull {
                        it.key.page == safePage &&
                            it.key.cropped == cropEnabled &&
                            it.key.part == safePart &&
                            it.key.isExactWidth &&
                            it.key.lcdText == lcdText &&
                            abs(it.key.dpiBucket - safeW) <= 2
                    }
                    ?.value?.first?.let { return@withContext it }
            }
            currentCoroutineContext().ensureActive()
            var cacheKey = key
            val composeBitmap = synchronized(renderLock) {
                val (pageW, pageH) = pages[safePage]
                val safePageW = pageW.coerceAtLeast(1f)
                val safePageH = pageH.coerceAtLeast(1f)
                val maxEdge = max(safePageW, safePageH)
                val maxScale = min(4096f / maxEdge, sqrt(18_000_000f / (safePageW * safePageH)))

                val pdfium = nativeDoc
                if (pdfium != null) {
                    val baseCrop = if (cropEnabled) {
                        crops[safePage] ?: pdfium.detectCrop(safePage, pages[safePage]).also {
                            crops[safePage] = it
                            persistCrops()
                        }
                    } else {
                        PageCrop()
                    }
                    val activeCrop = if (safePart in 0..3) baseCrop.quadrant(safePart) else baseCrop
                    val effW = if (activeCrop.isCropped) safePageW * activeCrop.widthFraction.coerceAtLeast(0.05f) else safePageW
                    val effH = if (activeCrop.isCropped) safePageH * activeCrop.heightFraction.coerceAtLeast(0.05f) else safePageH
                    val maxOutScale = min(4096f / max(effW, effH), sqrt(18_000_000f / (effW * effH)))
                    val outScale = min(safeW / effW, maxOutScale)
                    val outW = (effW * outScale).roundToInt().coerceIn(1, 4096)
                    val outH = (effH * outScale).roundToInt().coerceIn(1, 4096)
                    val rendered = pdfium.renderExact(
                        pageIndex = safePage,
                        outW = outW,
                        outH = outH,
                        crop = activeCrop,
                        lcdText = lcdText,
                    )
                    if (rendered != null) return@synchronized rendered
                }

                // Fallback: PDFBox with optical gamma 2x supersampling
                val doc = requirePdfBoxDocument()
                val baseCrop = if (cropEnabled) {
                    crops[safePage] ?: run {
                        val probeScale = min(320f / safePageW, maxScale)
                        val probe = createFastRenderer(doc).renderImage(safePage, probeScale, ImageType.RGB)
                        detectWhiteMarginCrop(probe).also {
                            crops[safePage] = it
                            persistCrops()
                        }
                    }
                } else {
                    PageCrop()
                }
                val activeCrop = if (safePart in 0..3) baseCrop.quadrant(safePart) else baseCrop

                val cropFracW = if (activeCrop.isCropped) activeCrop.widthFraction.coerceAtLeast(0.05f) else 1f
                val fullWidth1x = safeW / cropFracW
                val scale1x = min(fullWidth1x / safePageW, maxScale)
                val canSupersample2x = safeW <= 1800 && (scale1x * 2f) <= maxScale
                val renderScale = if (canSupersample2x) scale1x * 2f else scale1x
                var didSupersample = canSupersample2x

                val raw: BufferedImage = try {
                    createFastRenderer(doc).renderImage(safePage, renderScale, ImageType.RGB)
                } catch (_: OutOfMemoryError) {
                    synchronized(cacheLock) {
                        bitmapCache.clear()
                        currentCacheBytes = 0L
                    }
                    pixelScratch = ByteArray(0)
                    didSupersample = false
                    cacheKey = key.copy(dpiBucket = safeW / 2)
                    createFastRenderer(doc).renderImage(safePage, scale1x * 0.75f, ImageType.RGB)
                }

                val croppedImg = if (activeCrop.isCropped) {
                    val x = (activeCrop.left * raw.width).roundToInt().coerceIn(0, raw.width - 1)
                    val y = (activeCrop.top * raw.height).roundToInt().coerceIn(0, raw.height - 1)
                    val w = (activeCrop.widthFraction * raw.width).roundToInt().coerceIn(1, raw.width - x)
                    val h = (activeCrop.heightFraction * raw.height).roundToInt().coerceIn(1, raw.height - y)
                    raw.getSubimage(x, y, w, h)
                } else raw

                if (didSupersample && croppedImg.width >= 4 && croppedImg.height >= 4) {
                    bufferedImageToComposeBitmapDownsample2x(croppedImg)
                } else {
                    bufferedImageToComposeBitmapFast(croppedImg)
                }
            }

            val bytes = composeBitmap.width.toLong() * composeBitmap.height.toLong() * 4L
            var evicted = 0L
            synchronized(cacheLock) {
                // Evict stale resolutions for the same (page, cropped, part) so zooming never bloats RAM.
                val iter = bitmapCache.entries.iterator()
                while (iter.hasNext()) {
                    val entry = iter.next()
                    if (entry.key.page == safePage && entry.key.cropped == cropEnabled && entry.key.part == safePart && entry.key != cacheKey) {
                        currentCacheBytes -= entry.value.second
                        evicted += entry.value.second
                        iter.remove()
                    }
                }
                bitmapCache.put(cacheKey, composeBitmap to bytes)?.let { old ->
                    currentCacheBytes -= old.second
                    evicted += old.second
                }
                currentCacheBytes += bytes
                while (currentCacheBytes > maxCacheBytes && bitmapCache.size > 1) {
                    val eldestKey = bitmapCache.keys.first()
                    val removed = bitmapCache.remove(eldestKey)!!
                    currentCacheBytes -= removed.second
                    evicted += removed.second
                }
            }
            NativeBitmapReclaimer.onEvicted(evicted)
            composeBitmap
        }
    }

    internal fun displayDpi(page: Int, widthPx: Int, cropEnabled: Boolean): Int {
        if (widthPx <= 0) return 72
        val width = effectivePageSize(page, cropEnabled).width.coerceAtLeast(1f)
        // Supersample PDF vector typography (~2x for typical desktop page slots, tapering smoothly
        // for 4K/zoomed views) so small serif/math glyphs render sharp rather than soft 72-96 DPI.
        val oversampledPx = min(widthPx * 2.0f, widthPx * 1.5f + 500f)
        return quantizeDpi(ceil(72f * oversampledPx / width).toInt().coerceAtLeast(144))
    }

    internal fun previewDpi(page: Int, cropEnabled: Boolean): Int {
        val width = effectivePageSize(page, cropEnabled).width.coerceAtLeast(1f)
        return quantizeDpi(ceil(72f * 420f / width).toInt()).coerceAtMost(96)
    }

    private fun computeRenderScale(pageIndex: Int, dpiBucket: Int): Float {
        val (width, height) = pages[pageIndex]
        val maxEdge = max(width, height).coerceAtLeast(1f)
        val maxScale = min(4096f / maxEdge, sqrt(16_000_000f / (width * height).coerceAtLeast(1f)))
        return min(dpiBucket / 72f, maxScale)
    }

    suspend fun renderPage(page: Int, targetDpi: Int = 144, cropEnabled: Boolean = false, part: Int = -1): ImageBitmap =
        withContext(Dispatchers.IO) {
            val safePage = page.coerceIn(0, pageCount - 1)
            val safePart = if (part in 0..3) part else -1
            val bucket = quantizeDpi(targetDpi)
            val key = CacheKey(safePage, bucket, cropEnabled, part = safePart)
            synchronized(cacheLock) {
                bitmapCache[key]?.let { return@withContext it.first }
            }
            val slot = key.hashCode().mod(keyLocks.size)
            keyLocks[slot].withLock {
                synchronized(cacheLock) {
                    bitmapCache[key]?.let { return@withContext it.first }
                }
                currentCoroutineContext().ensureActive()
                val scale = computeRenderScale(safePage, bucket)
                var cacheKey = key
                val composeBitmap = synchronized(renderLock) {
                    val pdfium = nativeDoc
                    if (pdfium != null) {
                        val (pageW, pageH) = pages[safePage]
                        val baseCrop = if (cropEnabled) {
                            crops[safePage] ?: pdfium.detectCrop(safePage, pages[safePage]).also {
                                crops[safePage] = it
                                persistCrops()
                            }
                        } else {
                            PageCrop()
                        }
                        val activeCrop = if (safePart in 0..3) baseCrop.quadrant(safePart) else baseCrop
                        val effW = if (activeCrop.isCropped) pageW * activeCrop.widthFraction.coerceAtLeast(0.05f) else pageW
                        val effH = if (activeCrop.isCropped) pageH * activeCrop.heightFraction.coerceAtLeast(0.05f) else pageH
                        val outW = (effW * scale).roundToInt().coerceIn(1, 4096)
                        val outH = (effH * scale).roundToInt().coerceIn(1, 4096)
                        val rendered = pdfium.renderExact(
                            pageIndex = safePage,
                            outW = outW,
                            outH = outH,
                            crop = activeCrop,
                            lcdText = false,
                        )
                        if (rendered != null) return@synchronized rendered
                    }

                    val doc = requirePdfBoxDocument()
                    val raw: BufferedImage = try {
                        createFastRenderer(doc).renderImage(safePage, scale, ImageType.RGB)
                    } catch (_: OutOfMemoryError) {
                        synchronized(cacheLock) {
                            bitmapCache.clear()
                            currentCacheBytes = 0L
                        }
                        pixelScratch = ByteArray(0)
                        cacheKey = key.copy(dpiBucket = 0)
                        val fallbackScale = scale / 2f
                        createFastRenderer(doc).renderImage(safePage, fallbackScale, ImageType.RGB)
                    }
                    val baseCrop = if (cropEnabled) {
                        crops[safePage] ?: detectWhiteMarginCrop(raw).also {
                            crops[safePage] = it
                            persistCrops()
                        }
                    } else PageCrop()
                    val activeCrop = if (safePart in 0..3) baseCrop.quadrant(safePart) else baseCrop
                    val finalImage = if (activeCrop.isCropped) {
                        val x = (activeCrop.left * raw.width).roundToInt().coerceIn(0, raw.width - 1)
                        val y = (activeCrop.top * raw.height).roundToInt().coerceIn(0, raw.height - 1)
                        val w = (activeCrop.widthFraction * raw.width).roundToInt().coerceIn(1, raw.width - x)
                        val h = (activeCrop.heightFraction * raw.height).roundToInt().coerceIn(1, raw.height - y)
                        raw.getSubimage(x, y, w, h)
                    } else raw

                    bufferedImageToComposeBitmapFast(finalImage)
                }
                val bytes = composeBitmap.width.toLong() * composeBitmap.height.toLong() * 4L
                var evicted = 0L
                synchronized(cacheLock) {
                    // Evict lower-resolution preview bitmaps for the same page once a sharper render lands.
                    if (cacheKey.dpiBucket > 0) {
                        val iter = bitmapCache.entries.iterator()
                        while (iter.hasNext()) {
                            val entry = iter.next()
                            if (entry.key.page == safePage && entry.key.cropped == cropEnabled && entry.key.part == safePart && entry.key.dpiBucket < cacheKey.dpiBucket) {
                                currentCacheBytes -= entry.value.second
                                evicted += entry.value.second
                                iter.remove()
                            }
                        }
                    }
                    bitmapCache.put(cacheKey, composeBitmap to bytes)?.let { old ->
                        currentCacheBytes -= old.second
                        evicted += old.second
                    }
                    currentCacheBytes += bytes
                    while (currentCacheBytes > maxCacheBytes && bitmapCache.size > 1) {
                        val eldestKey = bitmapCache.keys.first()
                        val removed = bitmapCache.remove(eldestKey)!!
                        currentCacheBytes -= removed.second
                        evicted += removed.second
                    }
                }
                NativeBitmapReclaimer.onEvicted(evicted)
                composeBitmap
            }
        }

    suspend fun extractToc(): List<TocEntry> = withContext(Dispatchers.IO) {
        tocCache?.let { return@withContext it }
        val result = ArrayList<TocEntry>()
        synchronized(pdfBoxLock) {
            val doc = requirePdfBoxDocument()
            val outline = doc.documentCatalog.documentOutline
            if (outline != null) {
                walkOutline(doc, outline, depth = 0, out = result)
            }
        }
        tocCache = result
        result
    }

    private fun walkOutline(doc: PDDocument, node: PDOutlineNode, depth: Int, out: MutableList<TocEntry>) {
        if (depth > 8 || out.size > 1500) return
        var item = node.firstChild
        while (item != null && out.size <= 1500) {
            val title = repairPdfMojibake(item.title?.trim().orEmpty())
            val page = resolveDestinationPage(doc, item.destination ?: (item.action as? PDActionGoTo)?.destination)
            if (title.isNotBlank() && page != null) {
                out += TocEntry(title, page, depth)
            }
            if (item.hasChildren()) {
                walkOutline(doc, item, depth + 1, out)
            }
            item = item.nextSibling
        }
    }

    private fun resolveDestinationPage(doc: PDDocument, dest: PDDestination?): Int? {
        val resolved = when (dest) {
            is PDNamedDestination -> doc.documentCatalog.findNamedDestinationPage(dest)
            is PDPageDestination -> dest
            else -> null
        } ?: return null
        val pageObj = resolved.page
        if (pageObj != null) {
            val idx = doc.pages.indexOf(pageObj)
            if (idx >= 0) return idx
        }
        val num = resolved.pageNumber
        return if (num in 0 until pageCount) num else null
    }

    suspend fun extractPageLinks(page: Int): List<PdfLink> = withContext(Dispatchers.IO) {
        synchronized(metaLock) { linksCache[page] }?.let { return@withContext it }
        val links = ArrayList<PdfLink>()
        synchronized(pdfBoxLock) {
            val doc = requirePdfBoxDocument()
            val pdPage = doc.getPage(page)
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
                        val p = resolveDestinationPage(doc, action.destination) ?: continue
                        PdfLinkTarget.InternalPage(p)
                    }
                    else -> {
                        val p = resolveDestinationPage(doc, annot.destination) ?: continue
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
        synchronized(metaLock) { linksCache[page] = links }
        links
    }

    suspend fun extractPageWords(page: Int): List<PdfWord> = withContext(Dispatchers.IO) {
        synchronized(metaLock) { wordsCache[page] }?.let { return@withContext it }
        val words = extractPageWordsUncached(page)
        synchronized(metaLock) { wordsCache[page] = words }
        words
    }

    /**
     * Extracts reading-order text from a single PDF page with superscript/subscript geometry
     * preserved (`x^{2}`, `a_{i}`) for Supertonic 3 Read Aloud & LaTeX/math speech synthesis.
     */
    suspend fun extractPageTextForReadAloud(page: Int): String = withContext(Dispatchers.IO) {
        if (page !in 0 until pageCount) return@withContext ""
        runCatching {
            synchronized(pdfBoxLock) {
                val doc = requirePdfBoxDocument()
                val pdPage = doc.getPage(page)
                val cropBox = pdPage.cropBox ?: pdPage.mediaBox
                val rotation = ((pdPage.rotation % 360) + 360) % 360
                val rotated = rotation == 90 || rotation == 270
                val pageW = (if (rotated) cropBox.height else cropBox.width).coerceAtLeast(1f)
                val pageH = (if (rotated) cropBox.width else cropBox.height).coerceAtLeast(1f)
                val spans = ArrayList<PdfMathGlyphSpan>()
                val stripper = object : PDFTextStripper() {
                    init {
                        startPage = page + 1
                        endPage = page + 1
                        sortByPosition = true
                    }

                    override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                        if (textPositions.isNullOrEmpty()) return
                        for (tp in textPositions) {
                            val ch = tp.unicode ?: continue
                            if (ch.isEmpty()) continue
                            // PDFBox 3 PDFTextStripper already expresses xDirAdj/yDirAdj relative to cropBox's visual origin.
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
                stripper.getText(doc)
                val assembled = PdfMathTextExtractorSupport.assemblePageText(spans)
                if (assembled.isNotBlank()) assembled else {
                    PDFTextStripper().apply {
                        startPage = page + 1
                        endPage = page + 1
                        sortByPosition = false
                    }.getText(doc).orEmpty()
                }
            }
        }.getOrDefault("")
    }

    private fun extractPageWordsUncached(page: Int): List<PdfWord> {
        val words = ArrayList<PdfWord>()
        synchronized(pdfBoxLock) {
            val doc = requirePdfBoxDocument()
            val pdPage = doc.getPage(page)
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
            runCatching { stripper.getText(doc) }
        }
        return words
    }

    suspend fun searchText(query: String, maxMatches: Int = 200): List<PdfSearchMatch> = withContext(Dispatchers.IO) {
        val needle = normalizeSearch(query)
        if (needle.length < 2) return@withContext emptyList()
        val needleTerms = needle.split(' ').filter { it.isNotBlank() }
        val results = ArrayList<PdfSearchMatch>()
        for (p in 0 until pageCount) {
            currentCoroutineContext().ensureActive()
            if (results.size >= maxMatches) break
            // Stream uncached pages during full-document search so wordsCache stays bounded.
            val words = synchronized(metaLock) { wordsCache[p] } ?: extractPageWordsUncached(p)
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
        dpi <= 120 -> 120
        dpi <= 144 -> 144
        dpi <= 180 -> 180
        dpi <= 216 -> 216
        dpi <= 256 -> 256
        dpi <= 300 -> 300
        dpi <= 360 -> 360
        dpi <= 440 -> 440
        dpi <= 540 -> 540
        dpi <= 720 -> 720
        else -> 960
    }

    /**
     * Single-pass linear-light 2x2 supersampled downsample from an AWT `TYPE_INT_RGB` / `TYPE_INT_ARGB`
     * `BufferedImage` straight into a Skia `ImageBitmap` at exact 1:1 physical pixel resolution.
     * Uses precomputed sRGB<->linear LUTs (with a fast path for uniform 2x2 quads like paper margins)
     * to preserve crisp optical serif weight with sub-millisecond overhead.
     */
    private fun bufferedImageToComposeBitmapDownsample2x(img: BufferedImage): ImageBitmap {
        val type = img.type
        if (type == BufferedImage.TYPE_INT_RGB || type == BufferedImage.TYPE_INT_ARGB) {
            val dataBuf = img.raster.dataBuffer as? DataBufferInt
            val sampleModel = img.raster.sampleModel as? SinglePixelPackedSampleModel
            if (dataBuf != null && sampleModel != null) {
                val outW = (img.width / 2).coerceAtLeast(1)
                val outH = (img.height / 2).coerceAtLeast(1)
                val src = dataBuf.data
                val stride = sampleModel.scanlineStride
                val baseOffset = dataBuf.offset - img.raster.sampleModelTranslateY * stride - img.raster.sampleModelTranslateX
                val needed = outW * outH * 4
                val bytes = if (pixelScratch.size == needed) pixelScratch else ByteArray(needed).also {
                    if (needed <= MAX_RETAINED_SCRATCH_BYTES) pixelScratch = it
                }
                val s2l = SRGB_TO_LINEAR
                val l2s = LINEAR_TO_SRGB
                var dstIdx = 0
                for (oy in 0 until outH) {
                    val r0 = baseOffset + (oy shl 1) * stride
                    val r1 = r0 + stride
                    for (ox in 0 until outW) {
                        val sx = ox shl 1
                        val p00 = src[r0 + sx]
                        val p01 = src[r0 + sx + 1]
                        val p10 = src[r1 + sx]
                        val p11 = src[r1 + sx + 1]
                        if (p00 == p01 && p00 == p10 && p00 == p11) {
                            bytes[dstIdx++] = p00.toByte()
                            bytes[dstIdx++] = (p00 ushr 8).toByte()
                            bytes[dstIdx++] = (p00 ushr 16).toByte()
                            bytes[dstIdx++] = (-1).toByte()
                        } else {
                            val bLin = (s2l[p00 and 0xFF] + s2l[p01 and 0xFF] + s2l[p10 and 0xFF] + s2l[p11 and 0xFF] + 2) ushr 2
                            val gLin = (s2l[(p00 ushr 8) and 0xFF] + s2l[(p01 ushr 8) and 0xFF] + s2l[(p10 ushr 8) and 0xFF] + s2l[(p11 ushr 8) and 0xFF] + 2) ushr 2
                            val rLin = (s2l[(p00 ushr 16) and 0xFF] + s2l[(p01 ushr 16) and 0xFF] + s2l[(p10 ushr 16) and 0xFF] + s2l[(p11 ushr 16) and 0xFF] + 2) ushr 2
                            bytes[dstIdx++] = l2s[bLin]
                            bytes[dstIdx++] = l2s[gLin]
                            bytes[dstIdx++] = l2s[rLin]
                            bytes[dstIdx++] = (-1).toByte()
                        }
                    }
                }
                val info = ImageInfo(ColorInfo(ColorType.BGRA_8888, ColorAlphaType.OPAQUE, null), outW, outH)
                val skiaBitmap = SkiaBitmap()
                val installed = skiaBitmap.installPixels(info, bytes, outW * 4)
                if (installed) {
                    skiaBitmap.setImmutable()
                    return skiaBitmap.asComposeImageBitmap()
                }
                skiaBitmap.close()
            }
        }
        return bufferedImageToComposeBitmapFast(img)
    }

    /**
     * Single-pass direct pixel transfer from AWT `TYPE_INT_RGB` / `TYPE_INT_ARGB` `BufferedImage`
     * into a Skia `ImageBitmap`, reusing a scratch `ByteArray` under `renderLock` to minimize
     * humongous G1GC allocations.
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
                val stride = sampleModel.scanlineStride
                val baseOffset = dataBuf.offset - img.raster.sampleModelTranslateY * stride - img.raster.sampleModelTranslateX
                val needed = w * h * 4
                val bytes = if (pixelScratch.size == needed) pixelScratch else ByteArray(needed).also {
                    if (needed <= MAX_RETAINED_SCRATCH_BYTES) pixelScratch = it
                }
                val opaque = type == BufferedImage.TYPE_INT_RGB
                var dstIdx = 0
                for (y in 0 until h) {
                    var srcIdx = baseOffset + y * stride
                    val rowEnd = srcIdx + w
                    while (srcIdx < rowEnd) {
                        val px = src[srcIdx++]
                        bytes[dstIdx++] = px.toByte()
                        bytes[dstIdx++] = (px ushr 8).toByte()
                        bytes[dstIdx++] = (px ushr 16).toByte()
                        bytes[dstIdx++] = if (opaque) (-1).toByte() else (px ushr 24).toByte()
                    }
                }
                val alphaType = if (opaque) ColorAlphaType.OPAQUE else ColorAlphaType.UNPREMUL
                val info = ImageInfo(ColorInfo(ColorType.BGRA_8888, alphaType, null), w, h)
                val skiaBitmap = SkiaBitmap()
                val installed = skiaBitmap.installPixels(info, bytes, w * 4)
                if (installed) {
                    skiaBitmap.setImmutable()
                    return skiaBitmap.asComposeImageBitmap()
                }
                skiaBitmap.close()
            }
        }
        return img.toComposeImageBitmap()
    }

    override fun close() {
        closed = true
        val released: Long
        synchronized(cacheLock) {
            released = currentCacheBytes
            bitmapCache.clear()
            currentCacheBytes = 0L
        }
        synchronized(metaLock) {
            wordsCache.clear()
            linksCache.clear()
            tocCache = null
        }
        synchronized(renderLock) {
            pixelScratch = ByteArray(0)
            runCatching { nativeDoc?.close() }
        }
        synchronized(pdfBoxLock) {
            pdfBoxDoc?.let { doc ->
                runCatching { doc.resourceCache = null }
                runCatching { doc.close() }
            }
            pdfBoxDoc = null
        }
        NativeBitmapReclaimer.onEvicted(released)
    }

    private class LightweightPdfResourceCache : DefaultResourceCache() {
        override fun put(indirect: COSObject, xobject: PDXObject) {
            // Rendered pages are already cached in bitmapCache; skipping PDImageXObject avoids
            // PDFBox retaining hundreds of MB of decoded BufferedImages in SoftReferences while
            // keeping fonts, color spaces, and vector Form XObjects cached for fast rendering.
            if (xobject is PDImageXObject) return
            super.put(indirect, xobject)
        }
    }

    companion object {
        private const val MAX_WORDS_CACHE_PAGES = 32
        private const val MAX_LINKS_CACHE_PAGES = 64
        private const val MAX_RETAINED_SCRATCH_BYTES = 16 * 1024 * 1024

        private val SRGB_TO_LINEAR = IntArray(256) { i ->
            // Optical gamma ~1.45 (instead of full 2.2) preserves rich ink stem density on fallback downsamples.
            ((i / 255.0).pow(1.45) * 16383.0).roundToInt().coerceIn(0, 16383)
        }
        private val LINEAR_TO_SRGB = ByteArray(16384) { i ->
            ((i / 16383.0).pow(1.0 / 1.45) * 255.0).roundToInt().coerceIn(0, 255).toByte()
        }

        init {
            // Avoid slow per-image temporary disk cache files when decoding scanned JPEG/JBIG2/JP2 PDFs.
            ImageIO.setUseCache(false)
        }

        internal fun createFastRenderer(document: PDDocument): PDFRenderer =
            PDFRenderer(document).apply {
                isSubsamplingAllowed = false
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
                        RenderingHints.KEY_STROKE_CONTROL to RenderingHints.VALUE_STROKE_PURE,
                    ),
                )
            }

        internal fun pdfStreamCache() = MemoryUsageSetting.setupMixed(32L * 1024L * 1024L).streamCache

        internal fun repairPdfMojibake(raw: String): String = LocalTitleExtractor.repairPdfMojibake(raw)

        internal fun readRichMetadata(doc: PDDocument, fallbackFileName: String): ExtractedBookMetadata {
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
            return LocalBookMetadataExtractor.resolvePdfMetadata(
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

                override fun writeString(str: String?, textPositions: MutableList<TextPosition>?) {
                    if (textPositions.isNullOrEmpty()) return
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

        suspend fun open(bookId: String, file: File, db: DesktopDatabase? = null): DesktopPdfEngine =
            withContext(Dispatchers.IO) {
                val nativeDoc = DesktopPdfium.openDocument(file)
                val initialPdfBox = if (nativeDoc == null) {
                    Loader.loadPDF(file, pdfStreamCache()).apply {
                        resourceCache = LightweightPdfResourceCache()
                    }
                } else null
                val count = nativeDoc?.pageCount ?: initialPdfBox!!.numberOfPages
                val fileLen = file.length()
                val fileMod = file.lastModified()
                val cachedPages = db?.getPageCache(bookId)?.takeIf {
                    it.fileLength == fileLen && it.lastModified == fileMod && it.pageCount == count
                }?.let { PdfCacheCodec.decodePageSizes(it.dimensionsJson, count) }

                val pageSizes = cachedPages ?: (
                    nativeDoc?.measurePageSizes() ?: List(count) { idx ->
                        val page = initialPdfBox!!.getPage(idx)
                        val box = page.cropBox ?: page.mediaBox
                        val rot = ((page.rotation % 360) + 360) % 360
                        if (rot == 90 || rot == 270) PageSize(box.height, box.width) else PageSize(box.width, box.height)
                    }
                ).also { measured ->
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

                DesktopPdfEngine(bookId, file, nativeDoc, initialPdfBox, pageSizes, cachedCrops, db)
            }
    }
}
