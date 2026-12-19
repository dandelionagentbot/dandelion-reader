package app.dandelion.reader.reader

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.math.*

data class RenderKey(val page: Int, val level: Int = 0, val x: Int = 0, val y: Int = 0)

/** One native page at a time, a conflated priority queue, lazy large-book sizing, and byte-bounded caches. */
class PdfEngine private constructor(
    val file: File,
    private val appContext: Context?,
    private val renderer: PdfRenderer,
    initialPages: List<PageSize>,
    private val measuredMask: BitSet,
    private val dispatcher: ExecutorCoroutineDispatcher,
    initialCropEnabled: Boolean,
    initialCrops: Map<Int, PageCrop>,
    private val onPagesMeasured: ((List<PageSize>) -> Unit)?,
    private val onCropsChanged: ((Map<Int, PageCrop>) -> Unit)?,
) : AutoCloseable {
    private val pageList = CopyOnWriteArrayList(initialPages)
    val pages: List<PageSize> get() = pageList
    private val budget = (Runtime.getRuntime().maxMemory() / 4).coerceIn(24L * 1024 * 1024, 96L * 1024 * 1024).toInt()
    private val previewBudget = budget * 22 / 100
    val tileBudget = budget - previewBudget
    private fun cache(bytes: Int) = object : LruCache<RenderKey, Bitmap>(bytes) {
        override fun sizeOf(key: RenderKey, value: Bitmap) = value.allocationByteCount
        // Do not recycle an evicted bitmap: Android's render thread may still reference it.
    }
    private val previews = cache(previewBudget)
    private val tiles = cache(tileBudget)
    private val latestFullPageKey = ConcurrentHashMap<Int, RenderKey>()
    private val linksCache = LruCache<Int, List<PdfLink>>(32)
    private val crops = ConcurrentHashMap<Int, PageCrop>(initialCrops)
    private val requests = Channel<List<RenderKey>>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var renderPage: PdfRenderer.Page? = null
    private var renderPageIndex = -1
    private var nextMeasureIndex = 0
    private var pagesPersisted = measuredMask.cardinality() >= initialPages.size
    @Volatile private var cropsDirty = false
    private var lastCropFlushAt = 0L
    private val failed = java.util.Collections.synchronizedSet(HashSet<RenderKey>())
    val firstRenderDone = CompletableDeferred<Unit>()
    @Volatile var cropEnabled: Boolean = initialCropEnabled; private set
    @Volatile var onRendered: (() -> Unit)? = null
    @Volatile var onCropUpdated: (() -> Unit)? = null
    @Volatile var onGeometryUpdated: (() -> Unit)? = null
    @Volatile var onError: (() -> Unit)? = null
    @Volatile private var closed = false
    @Volatile private var lastRequest: List<RenderKey> = emptyList()
    val cacheBytes: Int get() = previews.size() + tiles.size()
    val cacheLimit: Int get() = budget

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                var work: List<RenderKey> = emptyList()
                while (isActive) {
                    work = requests.tryReceive().getOrNull() ?: if (!pagesPersisted) {
                        measureNextChunk()
                        continue
                    } else {
                        maybeFlushCrops(force = true)
                        // Keep the active native PdfRenderer.Page warm briefly so pinch-zoom and
                        // incremental tile batches reuse PDFium's parsed page & decoded-image cache.
                        if (renderPage != null) {
                            withTimeoutOrNull(PAGE_IDLE_KEEPALIVE_MS) { requests.receive() } ?: run {
                                closeRenderPage()
                                requests.receive()
                            }
                        } else {
                            requests.receive()
                        }
                    }
                    var index = 0
                    while (index < work.size && isActive) {
                        requests.tryReceive().getOrNull()?.let { work = it; index = 0 }
                        if (index >= work.size) break
                        val key = work[index++]
                        if (bitmap(key) != null || failed.contains(key)) continue
                        try {
                            val result = render(key)
                            if (key.level == 0) {
                                previews.put(key, result)
                                recordCrop(key.page, result)
                            } else {
                                tiles.put(key, result)
                                if (key.x == FULL_PAGE_TILE && key.y == FULL_PAGE_TILE) {
                                    latestFullPageKey[key.page] = key
                                }
                            }
                            if (!firstRenderDone.isCompleted) firstRenderDone.complete(Unit)
                        } catch (_: OutOfMemoryError) {
                            closeRenderPage()
                            tiles.evictAll(); previews.evictAll(); latestFullPageKey.clear()
                            lastRequest = emptyList(); failed += key; onError?.invoke()
                        } catch (_: Exception) { closeRenderPage(); failed += key; onError?.invoke() }
                        onRendered?.invoke()
                        maybeFlushCrops(force = false)
                    }
                }
            } finally {
                if (!firstRenderDone.isCompleted) firstRenderDone.complete(Unit)
                maybeFlushCrops(force = true)
                try { closeRenderPage() }
                finally {
                    try { renderer.close() }
                    finally { previews.evictAll(); tiles.evictAll(); latestFullPageKey.clear(); linksCache.evictAll(); dispatcher.close() }
                }
            }
        }
    }

    private fun measureNextChunk() {
        var measuredAny = false
        var geometryChanged = false
        var steps = 0
        val count = pageList.size
        while (nextMeasureIndex < count && steps < 8) {
            if (requests.tryReceive().getOrNull()?.also { requests.trySend(it) } != null) break
            val idx = nextMeasureIndex++
            if (measuredMask.get(idx)) continue
            runCatching {
                val p = pageFor(idx)
                val actual = PageSize(p.width.toFloat().coerceAtLeast(1f), p.height.toFloat().coerceAtLeast(1f))
                val prev = pageList[idx]
                measuredMask.set(idx)
                measuredAny = true
                if (abs(prev.width - actual.width) > 0.5f || abs(prev.height - actual.height) > 0.5f) {
                    pageList[idx] = actual
                    geometryChanged = true
                }
            }
            steps++
        }
        if (measuredAny) closeRenderPage()
        if (geometryChanged) onGeometryUpdated?.invoke()
        if (nextMeasureIndex >= count && !pagesPersisted) {
            pagesPersisted = true
            onPagesMeasured?.invoke(ArrayList(pageList))
        }
    }

    fun cropFor(page: Int): PageCrop = if (cropEnabled) crops[page] ?: PageCrop() else PageCrop()
    fun hasCrop(page: Int): Boolean = crops.containsKey(page)

    fun effectivePages(): List<PageSize> {
        val snapshot = ArrayList(pageList)
        if (!cropEnabled) return snapshot
        return snapshot.mapIndexed { idx, size ->
            val c = crops[idx]
            if (c == null || !c.isCropped) size
            else PageSize((size.width * c.widthFraction).coerceAtLeast(1f), (size.height * c.heightFraction).coerceAtLeast(1f))
        }
    }

    fun setCropEnabled(enabled: Boolean) {
        if (cropEnabled == enabled) return
        cropEnabled = enabled
        tiles.evictAll()
        latestFullPageKey.clear()
        lastRequest = emptyList()
    }

    private fun recordCrop(page: Int, preview: Bitmap) {
        if (crops.containsKey(page)) return
        val detected = MarginCropDetector.detect(preview)
        crops[page] = detected
        cropsDirty = true
        if (cropEnabled && detected.isCropped) {
            tiles.snapshot().keys.filter { it.page == page }.forEach { tiles.remove(it) }
            latestFullPageKey.remove(page)
            lastRequest = emptyList()
            onCropUpdated?.invoke()
        }
    }

    private fun maybeFlushCrops(force: Boolean) {
        if (!cropsDirty) return
        val now = System.currentTimeMillis()
        if (!force && now - lastCropFlushAt < 1500L) return
        cropsDirty = false
        lastCropFlushAt = now
        onCropsChanged?.invoke(HashMap(crops))
    }

    private fun prewarmPage(page: Int) {
        if (crops.containsKey(page)) return
        val key = RenderKey(page)
        runCatching {
            val preview = render(key)
            previews.put(key, preview)
            crops[page] = MarginCropDetector.detect(preview)
            cropsDirty = true
        }
        closeRenderPage()
    }

    fun bitmap(key: RenderKey): Bitmap? = if (key.level == 0) previews.get(key) else tiles.get(key)

    fun bestFullPageBitmap(page: Int): Bitmap? {
        val key = latestFullPageKey[page] ?: return null
        val bmp = tiles.get(key)
        if (bmp == null) latestFullPageKey.remove(page, key)
        return bmp
    }

    fun canUseFullPage(fullWidth: Int, fullHeight: Int): Boolean =
        fullWidth <= MAX_SINGLE_PASS_WIDTH &&
            fullHeight <= MAX_SINGLE_PASS_HEIGHT &&
            fullWidth.toLong() * fullHeight * 4L <= (tileBudget / 3L)

    fun cachedLinks(page: Int): List<PdfLink>? = linksCache.get(page)

    fun putCachedLinks(page: Int, links: List<PdfLink>) {
        if (!closed && page in pageList.indices) linksCache.put(page, links)
    }

    fun request(keys: List<RenderKey>) {
        if (!closed && keys != lastRequest) {
            val snapshot = ArrayList(keys)
            lastRequest = snapshot
            requests.trySend(snapshot)
        }
    }

    /**
     * Immediately enqueues the initial page (and next page) at screen-fitted resolution so the
     * render thread starts producing sharp bitmaps while ReaderActivity is still inflating.
     */
    fun prewarmViewport(page: Int, viewportWidthPx: Int, viewportHeightPx: Int, continuous: Boolean) {
        if (closed || page !in pageList.indices || viewportWidthPx <= 0 || viewportHeightPx <= 0) return
        val keys = ArrayList<RenderKey>(6)
        val targets = listOfNotNull(
            page,
            (page + 1).takeIf { it in pageList.indices },
        )
        for (p in targets) {
            if (cropEnabled && !crops.containsKey(p)) {
                keys += RenderKey(p)
            }
            val source = pageList[p]
            val crop = cropFor(p)
            val croppedW = (source.width * crop.widthFraction).coerceAtLeast(1f)
            val croppedH = (source.height * crop.heightFraction).coerceAtLeast(1f)
            val fittedScale = if (continuous) {
                viewportWidthPx.toFloat() / croppedW
            } else {
                min(viewportWidthPx.toFloat() / croppedW, viewportHeightPx.toFloat() / croppedH)
            }
            val quality = min(1f, sqrt(tileBudget / (viewportWidthPx.toFloat() * viewportHeightPx * 4f * 1.8f)))
            val level = levelForScale(fittedScale * quality)
            val renderScale = scaleForLevel(level)
            val fullW = ceil(croppedW * renderScale).toInt().coerceAtLeast(1)
            val fullH = ceil(croppedH * renderScale).toInt().coerceAtLeast(1)
            if (canUseFullPage(fullW, fullH)) {
                keys += RenderKey(p, level, FULL_PAGE_TILE, FULL_PAGE_TILE)
            } else {
                keys += RenderKey(p)
            }
        }
        if (keys.isNotEmpty()) request(keys)
    }

    fun pageFailed(page: Int) = failed.contains(RenderKey(page))

    fun previewScale(page: Int): Float {
        val p = pageList[page]
        return minOf(
            360f / p.width,
            sqrt(240_000f / (p.width * p.height)),
            4096f / max(p.width, p.height),
        )
    }

    suspend fun prefetchLinksBatch(pagesToLoad: List<Int>) {
        if (closed) return
        val missing = pagesToLoad.distinct().filter { it in pageList.indices && linksCache.get(it) == null }
        if (missing.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 35) {
            for (idx in missing) {
                currentCoroutineContext().ensureActive()
                if (closed) break
                val loaded = linksNative(idx)
                linksCache.put(idx, loaded)
            }
        } else {
            val loadedMap = withContext(Dispatchers.IO) {
                PdfDocumentTools.readLinksBatch(file, missing, ArrayList(pageList), pageList.size, appContext)
            }
            for ((idx, links) in loadedMap) {
                linksCache.put(idx, links)
            }
        }
    }

    suspend fun linksForPage(page: Int): List<PdfLink> {
        if (closed || page !in pageList.indices) return emptyList()
        linksCache.get(page)?.let { return it }
        val loaded = if (Build.VERSION.SDK_INT >= 35) {
            linksNative(page)
        } else {
            withContext(Dispatchers.IO) {
                PdfDocumentTools.readLinks(file, page, pageList[page], pageList.size, appContext)
            }
        }
        linksCache.put(page, loaded)
        return loaded
    }

    @RequiresApi(35)
    private suspend fun linksNative(page: Int): List<PdfLink> = withContext(dispatcher) {
        if (closed) return@withContext emptyList()
        val out = ArrayList<PdfLink>()
        try {
            val p = pageFor(page)
            runCatching { p.gotoLinks }.getOrDefault(emptyList()).forEach { gotoLink ->
                val destPage = gotoLink.destination.pageNumber
                if (destPage in pageList.indices) {
                    gotoLink.bounds.forEach { rect ->
                        if (rect.width() > 0f && rect.height() > 0f) {
                            out += PdfLink(page, RectF(rect), PdfLinkTarget.InternalPage(destPage))
                        }
                    }
                }
            }
            runCatching { p.linkContents }.getOrDefault(emptyList()).forEach { uriLink ->
                val uri = uriLink.uri.toString()
                if (isSafeExternalLinkUri(uri)) {
                    uriLink.bounds.forEach { rect ->
                        if (rect.width() > 0f && rect.height() > 0f) {
                            out += PdfLink(page, RectF(rect), PdfLinkTarget.ExternalUri(uri))
                        }
                    }
                }
            }
        } finally {
            closeRenderPage()
        }
        out
    }

    suspend fun searchText(query: String, onBatch: (List<PdfSearchMatch>) -> Unit = {}): List<PdfSearchMatch> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || closed) return emptyList()
        return if (Build.VERSION.SDK_INT >= 35) {
            searchNative(trimmed, onBatch)
        } else {
            PdfDocumentTools.searchText(file, ArrayList(pageList), trimmed, appContext, onBatch)
        }
    }

    suspend fun selectWordAt(page: Int, point: PointF): PdfSelection? {
        if (closed || page !in pageList.indices) return null
        return if (Build.VERSION.SDK_INT >= 35) {
            selectNative(page, point, point)
        } else {
            PdfDocumentTools.selectWordAt(file, page, pageList[page], point, appContext)
        }
    }

    suspend fun selectRange(page: Int, start: PointF, end: PointF): PdfSelection? {
        if (closed || page !in pageList.indices) return null
        return if (Build.VERSION.SDK_INT >= 35) {
            selectNative(page, start, end)
        } else {
            PdfDocumentTools.selectRange(file, page, pageList[page], start, end, appContext)
        }
    }

    @RequiresApi(35)
    private suspend fun searchNative(query: String, onBatch: (List<PdfSearchMatch>) -> Unit): List<PdfSearchMatch> =
        withContext(dispatcher) {
            if (closed) return@withContext emptyList()
            val matches = ArrayList<PdfSearchMatch>()
            var dirty = false
            try {
                for (index in pageList.indices) {
                    ensureActive()
                    if (closed) break
                    val pageMatches = runCatching { pageFor(index).searchText(query) }.getOrDefault(emptyList())
                    for (match in pageMatches) {
                        val rects = match.bounds.filter { it.width() > 0f && it.height() > 0f }
                        if (rects.isNotEmpty()) {
                            matches += PdfSearchMatch(index, rects)
                            dirty = true
                        }
                    }
                    if (dirty && (index % 10 == 0 || index == pageList.lastIndex)) {
                        onBatch(matches.toList())
                        dirty = false
                    }
                }
            } finally {
                closeRenderPage()
            }
            matches
        }

    @RequiresApi(35)
    private suspend fun selectNative(page: Int, start: PointF, end: PointF): PdfSelection? =
        withContext(dispatcher) {
            if (closed) return@withContext null
            try {
                val p = pageFor(page)
                val s = SelectionBoundary(Point(start.x.roundToInt().coerceIn(0, p.width), start.y.roundToInt().coerceAtLeast(0).coerceAtMost(p.height)))
                val e = SelectionBoundary(Point(end.x.roundToInt().coerceIn(0, p.width), end.y.roundToInt().coerceAtLeast(0).coerceAtMost(p.height)))
                val result = runCatching { p.selectContent(s, e) }.getOrNull() ?: return@withContext null
                val contents = result.selectedTextContents
                val text = contents.joinToString("\n") { it.text }.trim()
                val bounds = contents.flatMap { it.bounds }.filter { it.width() > 0f && it.height() > 0f }
                if (text.isEmpty() || bounds.isEmpty()) return@withContext null
                val startPt = result.start.point?.let { PointF(it.x.toFloat(), it.y.toFloat()) }
                    ?: PointF(bounds.first().left, bounds.first().bottom)
                val endPt = result.stop.point?.let { PointF(it.x.toFloat(), it.y.toFloat()) }
                    ?: PointF(bounds.last().right, bounds.last().bottom)
                PdfSelection(page, text, bounds, startPt, endPt)
            } finally {
                closeRenderPage()
            }
        }

    private fun closeRenderPage() {
        val page = renderPage
        renderPage = null; renderPageIndex = -1
        page?.close()
    }

    private fun pageFor(index: Int): PdfRenderer.Page {
        if (renderPageIndex != index) {
            closeRenderPage()
            renderPage = renderer.openPage(index)
            renderPageIndex = index
            if (!measuredMask.get(index)) {
                val opened = requireNotNull(renderPage)
                val actual = PageSize(opened.width.toFloat().coerceAtLeast(1f), opened.height.toFloat().coerceAtLeast(1f))
                val prev = pageList[index]
                measuredMask.set(index)
                if (abs(prev.width - actual.width) > 0.5f || abs(prev.height - actual.height) > 0.5f) {
                    pageList[index] = actual
                    onGeometryUpdated?.invoke()
                }
            }
        }
        return requireNotNull(renderPage)
    }

    private fun render(key: RenderKey): Bitmap {
        val openedPage = pageFor(key.page)
        val size = pageList[key.page]
        val isPreview = key.level == 0
        val isFullPage = !isPreview && key.x == FULL_PAGE_TILE && key.y == FULL_PAGE_TILE
        val scale = if (isPreview) previewScale(key.page) else scaleForLevel(key.level)
        val crop = if (isPreview) PageCrop() else cropFor(key.page)
        val sourceW = size.width * crop.widthFraction
        val sourceH = size.height * crop.heightFraction
        val originX = size.width * crop.left
        val originY = size.height * crop.top
        val fullWidth = ceil(sourceW * scale).toInt().coerceAtLeast(1)
        val fullHeight = ceil(sourceH * scale).toInt().coerceAtLeast(1)
        val x = if (isPreview || isFullPage) 0 else key.x * TILE
        val y = if (isPreview || isFullPage) 0 else key.y * TILE
        val width = if (isPreview || isFullPage) fullWidth else min(TILE, fullWidth - x)
        val height = if (isPreview || isFullPage) fullHeight else min(TILE, fullHeight - y)
        require(width > 0 && height > 0)
        val bitmap = createBitmap(width, height)
        bitmap.eraseColor(Color.WHITE)
        try {
            // Adjacent tiles reuse the native page's parsed content and decoded-image cache.
            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(-(originX * scale + x.toFloat()), -(originY * scale + y.toFloat()))
            }
            openedPage.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        } catch (error: Throwable) { bitmap.recycle(); throw error }
        return bitmap
    }

    override fun close() {
        if (closed) return
        closed = true
        onRendered = null; onCropUpdated = null; onGeometryUpdated = null; onError = null
        scope.cancel()
    }

    companion object {
        const val TILE = 768
        const val FULL_PAGE_TILE = -1
        const val MAX_SINGLE_PASS_WIDTH = 1600
        const val MAX_SINGLE_PASS_HEIGHT = 2400
        const val LAZY_OPEN_THRESHOLD = 24
        private const val PAGE_IDLE_KEEPALIVE_MS = 1500L
        // Relative density buckets also work for very large engineering sheets at fitted scales < .25.
        fun levelForScale(scale: Float): Int = (ceil(log2(scale.toDouble().coerceAtLeast(1e-9)) * 4).toInt() + 128).coerceAtLeast(1)
        fun scaleForLevel(level: Int): Float = 2.0.pow((level - 128) / 4.0).toFloat()

        suspend fun open(
            file: File,
            context: Context? = null,
            initialPage: Int = 0,
            cropMargins: Boolean = false,
            cachedPages: List<PageSize>? = null,
            cachedCrops: Map<Int, PageCrop> = emptyMap(),
            onPagesMeasured: ((List<PageSize>) -> Unit)? = null,
            onCropsChanged: ((Map<Int, PageCrop>) -> Unit)? = null,
        ): PdfEngine {
            val dispatcher = Executors.newSingleThreadExecutor { task ->
                Thread(task, "pdf-render").apply { priority = (Thread.NORM_PRIORITY + 1).coerceAtMost(Thread.MAX_PRIORITY) }
            }.asCoroutineDispatcher()
            var created: PdfEngine? = null
            try {
                val result = withContext(dispatcher) {
                    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
                    try {
                        val count = renderer.pageCount
                        require(count > 0) { "This PDF has no pages." }
                        val safeInitial = initialPage.coerceIn(0, count - 1)
                        val mask = BitSet(count)
                        val pages: List<PageSize> = when {
                            cachedPages != null && cachedPages.size == count -> {
                                mask.set(0, count)
                                cachedPages
                            }
                            count <= LAZY_OPEN_THRESHOLD -> {
                                val measured = List(count) { index ->
                                    ensureActive()
                                    renderer.openPage(index).use {
                                        PageSize(it.width.toFloat().coerceAtLeast(1f), it.height.toFloat().coerceAtLeast(1f))
                                    }
                                }
                                mask.set(0, count)
                                onPagesMeasured?.invoke(measured)
                                measured
                            }
                            else -> {
                                // Instant open for large books: measure only initialPage and immediate neighbors
                                // and let the background render loop refine the rest when idle.
                                val window = linkedSetOf(safeInitial, 0)
                                for (delta in -1..1) {
                                    val idx = (safeInitial + delta).coerceIn(0, count - 1)
                                    window += idx
                                }
                                val measuredWindow = HashMap<Int, PageSize>(window.size)
                                for (idx in window) {
                                    ensureActive()
                                    measuredWindow[idx] = renderer.openPage(idx).use {
                                        PageSize(it.width.toFloat().coerceAtLeast(1f), it.height.toFloat().coerceAtLeast(1f))
                                    }
                                    mask.set(idx)
                                }
                                val fallback = measuredWindow[safeInitial] ?: PageSize(612f, 792f)
                                List(count) { idx -> measuredWindow[idx] ?: fallback }
                            }
                        }
                        PdfEngine(
                            file = file,
                            appContext = context?.applicationContext,
                            renderer = renderer,
                            initialPages = pages,
                            measuredMask = mask,
                            dispatcher = dispatcher,
                            initialCropEnabled = cropMargins,
                            initialCrops = cachedCrops,
                            onPagesMeasured = onPagesMeasured,
                            onCropsChanged = onCropsChanged,
                        ).also { engine ->
                            created = engine
                            if (cropMargins && pages.isNotEmpty()) {
                                engine.prewarmPage(safeInitial)
                            }
                        }
                    } catch (e: Throwable) { renderer.close(); throw e }
                }
                created = null
                return result
            } catch (e: Throwable) {
                val orphan = created
                if (orphan != null) orphan.close() else dispatcher.close()
                throw e
            }
        }
    }
}
