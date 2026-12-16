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
    private val budget = (Runtime.getRuntime().maxMemory() / 5).coerceIn(20L * 1024 * 1024, 64L * 1024 * 1024).toInt()
    val tileBudget = budget * 2 / 3
    private fun cache(bytes: Int) = object : LruCache<RenderKey, Bitmap>(bytes) {
        override fun sizeOf(key: RenderKey, value: Bitmap) = value.allocationByteCount
        // Do not recycle an evicted bitmap: Android's render thread may still reference it.
    }
    private val previews = cache(budget / 3)
    private val tiles = cache(tileBudget)
    private val linksCache = LruCache<Int, List<PdfLink>>(24)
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
                        closeRenderPage()
                        maybeFlushCrops(force = true)
                        requests.receive()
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
                            }
                        } catch (_: OutOfMemoryError) {
                            closeRenderPage()
                            tiles.evictAll(); previews.evictAll(); lastRequest = emptyList(); failed += key; onError?.invoke()
                        } catch (_: Exception) { closeRenderPage(); failed += key; onError?.invoke() }
                        onRendered?.invoke()
                        maybeFlushCrops(force = false)
                    }
                    closeRenderPage()
                }
            } finally {
                maybeFlushCrops(force = true)
                try { closeRenderPage() }
                finally {
                    try { renderer.close() }
                    finally { previews.evictAll(); tiles.evictAll(); linksCache.evictAll(); dispatcher.close() }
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
        lastRequest = emptyList()
    }

    private fun recordCrop(page: Int, preview: Bitmap) {
        if (crops.containsKey(page)) return
        val detected = MarginCropDetector.detect(preview)
        crops[page] = detected
        cropsDirty = true
        if (cropEnabled && detected.isCropped) {
            tiles.snapshot().keys.filter { it.page == page }.forEach { tiles.remove(it) }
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
    fun cachedLinks(page: Int): List<PdfLink>? = linksCache.get(page)

    fun request(keys: List<RenderKey>) {
        if (!closed && keys != lastRequest) {
            val snapshot = ArrayList(keys)
            lastRequest = snapshot
            requests.trySend(snapshot)
        }
    }

    fun pageFailed(page: Int) = failed.contains(RenderKey(page))

    fun previewScale(page: Int): Float {
        val p = pageList[page]
        return minOf(
            480f / p.width,
            sqrt(400_000f / (p.width * p.height)),
            4096f / max(p.width, p.height),
        )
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
        val scale = if (key.level == 0) previewScale(key.page) else scaleForLevel(key.level)
        val crop = if (key.level == 0) PageCrop() else cropFor(key.page)
        val sourceW = size.width * crop.widthFraction
        val sourceH = size.height * crop.heightFraction
        val originX = size.width * crop.left
        val originY = size.height * crop.top
        val fullWidth = ceil(sourceW * scale).toInt().coerceAtLeast(1)
        val fullHeight = ceil(sourceH * scale).toInt().coerceAtLeast(1)
        val x = if (key.level == 0) 0 else key.x * TILE
        val y = if (key.level == 0) 0 else key.y * TILE
        val width = if (key.level == 0) fullWidth else min(TILE, fullWidth - x)
        val height = if (key.level == 0) fullHeight else min(TILE, fullHeight - y)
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
        const val TILE = 512
        const val LAZY_OPEN_THRESHOLD = 40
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
            val dispatcher = Executors.newSingleThreadExecutor { task -> Thread(task, "pdf-render").apply { priority = Thread.NORM_PRIORITY - 1 } }.asCoroutineDispatcher()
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
                                // Fast open for large books: measure only a tiny window around initialPage
                                // and let the background render loop refine the rest when idle.
                                val window = linkedSetOf(safeInitial, 0)
                                for (delta in -2..2) {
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
