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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.*

data class RenderKey(val page: Int, val level: Int = 0, val x: Int = 0, val y: Int = 0)

/** One native page at a time, a conflated priority queue, and byte-bounded preview/tile caches. */
class PdfEngine private constructor(
    val file: File,
    private val appContext: Context?,
    private val renderer: PdfRenderer,
    val pages: List<PageSize>,
    private val dispatcher: ExecutorCoroutineDispatcher,
    initialCropEnabled: Boolean,
) : AutoCloseable {
    private val budget = (Runtime.getRuntime().maxMemory() / 5).coerceIn(20L * 1024 * 1024, 64L * 1024 * 1024).toInt()
    val tileBudget = budget * 2 / 3
    private fun cache(bytes: Int) = object : LruCache<RenderKey, Bitmap>(bytes) {
        override fun sizeOf(key: RenderKey, value: Bitmap) = value.allocationByteCount
        // Do not recycle an evicted bitmap: Android's render thread may still reference it.
    }
    private val previews = cache(budget / 3)
    private val tiles = cache(tileBudget)
    private val crops = ConcurrentHashMap<Int, PageCrop>()
    private val requests = Channel<List<RenderKey>>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var renderPage: PdfRenderer.Page? = null
    private var renderPageIndex = -1
    private val failed = java.util.Collections.synchronizedSet(HashSet<RenderKey>())
    @Volatile var cropEnabled: Boolean = initialCropEnabled; private set
    @Volatile var onRendered: (() -> Unit)? = null
    @Volatile var onCropUpdated: (() -> Unit)? = null
    @Volatile var onError: (() -> Unit)? = null
    @Volatile private var closed = false
    @Volatile private var lastRequest: List<RenderKey> = emptyList()
    val cacheBytes: Int get() = previews.size() + tiles.size()
    val cacheLimit: Int get() = budget

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                var work = requests.receive()
                while (isActive) {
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
                    }
                    closeRenderPage()
                    work = requests.receive()
                }
            } finally {
                try { closeRenderPage() }
                finally {
                    try { renderer.close() }
                    finally { previews.evictAll(); tiles.evictAll(); dispatcher.close() }
                }
            }
        }
    }

    fun cropFor(page: Int): PageCrop = if (cropEnabled) crops[page] ?: PageCrop() else PageCrop()

    fun effectivePages(): List<PageSize> = if (!cropEnabled) pages else pages.mapIndexed { idx, size ->
        val c = crops[idx]
        if (c == null || !c.isCropped) size
        else PageSize((size.width * c.widthFraction).coerceAtLeast(1f), (size.height * c.heightFraction).coerceAtLeast(1f))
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
        if (cropEnabled && detected.isCropped) {
            tiles.snapshot().keys.filter { it.page == page }.forEach { tiles.remove(it) }
            lastRequest = emptyList()
            onCropUpdated?.invoke()
        }
    }

    private fun prewarmPage(page: Int) {
        val key = RenderKey(page)
        runCatching {
            val preview = render(key)
            previews.put(key, preview)
            crops[page] = MarginCropDetector.detect(preview)
        }
        closeRenderPage()
    }

    fun bitmap(key: RenderKey): Bitmap? = if (key.level == 0) previews.get(key) else tiles.get(key)
    fun request(keys: List<RenderKey>) {
        if (!closed && keys != lastRequest) {
            val snapshot = ArrayList(keys)
            lastRequest = snapshot
            requests.trySend(snapshot)
        }
    }
    fun pageFailed(page: Int) = failed.contains(RenderKey(page))
    fun previewScale(page: Int): Float = minOf(480f / pages[page].width,
        sqrt(400_000f / (pages[page].width * pages[page].height)), 4096f / max(pages[page].width, pages[page].height))

    suspend fun searchText(query: String, onBatch: (List<PdfSearchMatch>) -> Unit = {}): List<PdfSearchMatch> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || closed) return emptyList()
        return if (Build.VERSION.SDK_INT >= 35) {
            searchNative(trimmed, onBatch)
        } else {
            PdfDocumentTools.searchText(file, pages, trimmed, appContext, onBatch)
        }
    }

    suspend fun selectWordAt(page: Int, point: PointF): PdfSelection? {
        if (closed || page !in pages.indices) return null
        return if (Build.VERSION.SDK_INT >= 35) {
            selectNative(page, point, point)
        } else {
            PdfDocumentTools.selectWordAt(file, page, pages[page], point, appContext)
        }
    }

    suspend fun selectRange(page: Int, start: PointF, end: PointF): PdfSelection? {
        if (closed || page !in pages.indices) return null
        return if (Build.VERSION.SDK_INT >= 35) {
            selectNative(page, start, end)
        } else {
            PdfDocumentTools.selectRange(file, page, pages[page], start, end, appContext)
        }
    }

    @RequiresApi(35)
    private suspend fun searchNative(query: String, onBatch: (List<PdfSearchMatch>) -> Unit): List<PdfSearchMatch> =
        withContext(dispatcher) {
            if (closed) return@withContext emptyList()
            val matches = ArrayList<PdfSearchMatch>()
            var dirty = false
            try {
                for (index in pages.indices) {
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
                    if (dirty && (index % 10 == 0 || index == pages.lastIndex)) {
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
                val s = SelectionBoundary(Point(start.x.roundToInt().coerceIn(0, p.width), start.y.roundToInt().coerceIn(0, p.height)))
                val e = SelectionBoundary(Point(end.x.roundToInt().coerceIn(0, p.width), end.y.roundToInt().coerceIn(0, p.height)))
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
        }
        return requireNotNull(renderPage)
    }

    private fun render(key: RenderKey): Bitmap {
        val size = pages[key.page]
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
            pageFor(key.page).render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        } catch (error: Throwable) { bitmap.recycle(); throw error }
        return bitmap
    }

    override fun close() {
        if (closed) return
        closed = true
        onRendered = null; onCropUpdated = null; onError = null
        scope.cancel()
    }

    companion object {
        const val TILE = 512
        // Relative density buckets also work for very large engineering sheets at fitted scales < .25.
        fun levelForScale(scale: Float): Int = (ceil(log2(scale.toDouble().coerceAtLeast(1e-9)) * 4).toInt() + 128).coerceAtLeast(1)
        fun scaleForLevel(level: Int): Float = 2.0.pow((level - 128) / 4.0).toFloat()
        suspend fun open(
            file: File,
            context: Context? = null,
            initialPage: Int = 0,
            cropMargins: Boolean = false,
        ): PdfEngine {
            val dispatcher = Executors.newSingleThreadExecutor { task -> Thread(task, "pdf-render").apply { priority = Thread.NORM_PRIORITY - 1 } }.asCoroutineDispatcher()
            var created: PdfEngine? = null
            try {
                val result = withContext(dispatcher) {
                    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
                    try {
                        require(renderer.pageCount > 0) { "This PDF has no pages." }
                        val pages = List(renderer.pageCount) { index ->
                            ensureActive()
                            renderer.openPage(index).use { PageSize(it.width.toFloat().coerceAtLeast(1f), it.height.toFloat().coerceAtLeast(1f)) }
                        }
                        PdfEngine(file, context?.applicationContext, renderer, pages, dispatcher, cropMargins).also { engine ->
                            created = engine
                            if (cropMargins && pages.isNotEmpty()) {
                                engine.prewarmPage(initialPage.coerceIn(pages.indices))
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
