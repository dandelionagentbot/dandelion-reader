package app.dandelion.reader.reader

import android.graphics.*
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.*

data class RenderKey(val page: Int, val level: Int = 0, val x: Int = 0, val y: Int = 0)

/** One native page at a time, a conflated priority queue, and byte-bounded preview/tile caches. */
class PdfEngine private constructor(
    private val renderer: PdfRenderer,
    val pages: List<PageSize>,
    private val dispatcher: ExecutorCoroutineDispatcher,
) : AutoCloseable {
    private val budget = (Runtime.getRuntime().maxMemory() / 5).coerceIn(20L * 1024 * 1024, 64L * 1024 * 1024).toInt()
    val tileBudget = budget * 2 / 3
    private fun cache(bytes: Int) = object : LruCache<RenderKey, Bitmap>(bytes) {
        override fun sizeOf(key: RenderKey, value: Bitmap) = value.allocationByteCount
        // Do not recycle an evicted bitmap: Android's render thread may still reference it.
    }
    private val previews = cache(budget / 3)
    private val tiles = cache(tileBudget)
    private val requests = Channel<List<RenderKey>>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var renderPage: PdfRenderer.Page? = null
    private var renderPageIndex = -1
    private val failed = java.util.Collections.synchronizedSet(HashSet<RenderKey>())
    @Volatile var onRendered: (() -> Unit)? = null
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
                            if (key.level == 0) previews.put(key, result) else tiles.put(key, result)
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
        val fullWidth = ceil(size.width * scale).toInt().coerceAtLeast(1)
        val fullHeight = ceil(size.height * scale).toInt().coerceAtLeast(1)
        val x = if (key.level == 0) 0 else key.x * TILE
        val y = if (key.level == 0) 0 else key.y * TILE
        val width = if (key.level == 0) fullWidth else min(TILE, fullWidth - x)
        val height = if (key.level == 0) fullHeight else min(TILE, fullHeight - y)
        require(width > 0 && height > 0)
        val bitmap = createBitmap(width, height)
        bitmap.eraseColor(Color.WHITE)
        try {
            // Adjacent tiles reuse the native page's parsed content and decoded-image cache.
            val matrix = Matrix().apply { setScale(scale, scale); postTranslate(-x.toFloat(), -y.toFloat()) }
            pageFor(key.page).render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        } catch (error: Throwable) { bitmap.recycle(); throw error }
        return bitmap
    }

    override fun close() {
        if (closed) return
        closed = true
        onRendered = null; onError = null
        scope.cancel()
    }

    companion object {
        const val TILE = 512
        // Relative density buckets also work for very large engineering sheets at fitted scales < .25.
        fun levelForScale(scale: Float): Int = (ceil(log2(scale.toDouble().coerceAtLeast(1e-9)) * 4).toInt() + 128).coerceAtLeast(1)
        fun scaleForLevel(level: Int): Float = 2.0.pow((level - 128) / 4.0).toFloat()
        suspend fun open(file: File): PdfEngine {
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
                        PdfEngine(renderer, pages, dispatcher).also { created = it }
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
