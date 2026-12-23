package app.dandelion.reader.data

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import app.dandelion.reader.desktop.DesktopPaths
import app.dandelion.reader.network.*
import app.dandelion.reader.reader.DesktopPdfEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.LinkedHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import kotlin.math.roundToInt

internal const val COVER_MAX_EDGE = 420

/**
 * Skia `Bitmap` pixel buffers live in native C++ memory while their JVM wrappers are tiny (~100 B).
 * When scrolling Webtoon strips or flipping pages, evicted bitmaps can accumulate hundreds of MB
 * in native RSS before the JVM notices Java heap pressure. Tracking evicted native bytes and
 * triggering a rate-limited, asynchronous concurrent GC (`-XX:+ExplicitGCInvokesConcurrent`) lets
 * Skiko's Cleaners reclaim unreachable native buffers safely without stalling UI/render threads
 * or closing bitmaps still in use by Compose.
 */
internal object NativeBitmapReclaimer {
    private const val RECLAIM_THRESHOLD_BYTES = 64L * 1024L * 1024L
    private const val MIN_INTERVAL_MS = 1_500L
    private val evictedBytes = AtomicLong(0L)
    private val lastGcMs = AtomicLong(0L)
    private val scheduled = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dandelion-native-reclaim").apply { isDaemon = true }
    }

    fun onEvicted(bytes: Long) {
        if (bytes <= 0L) return
        val total = evictedBytes.addAndGet(bytes)
        if (total < RECLAIM_THRESHOLD_BYTES) return
        val now = System.currentTimeMillis()
        val prev = lastGcMs.get()
        if (now - prev >= MIN_INTERVAL_MS && lastGcMs.compareAndSet(prev, now) && scheduled.compareAndSet(false, true)) {
            evictedBytes.set(0L)
            worker.execute {
                try {
                    System.gc()
                } finally {
                    scheduled.set(false)
                }
            }
        }
    }
}

// The server may send WebP even for a cached file named .jpg. Decode by content.
internal fun File.openImage(): Image {
    if (!isFile || length() !in 1L..32L * 1024 * 1024) throw IOException("Invalid image file.")
    return Image.makeFromEncoded(readBytes())
}

internal fun Image.decodeRows(top: Int = 0, rows: Int = height, maxWidth: Int = 0): ImageBitmap {
    if (maxWidth > 0 && width > maxWidth) {
        val scale = maxWidth.toFloat() / width.toFloat()
        val dstW = maxWidth
        val dstH = (rows * scale).roundToInt().coerceAtLeast(1)
        if (dstW.toLong() * dstH <= 48_000_000L) {
            return Surface.makeRasterN32Premul(dstW, dstH).use { surface ->
                val src = Rect.makeXYWH(0f, top.toFloat(), width.toFloat(), rows.toFloat())
                val dst = Rect.makeWH(dstW.toFloat(), dstH.toFloat())
                surface.canvas.drawImageRect(this, src, dst, FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true)
                surface.makeImageSnapshot().use { it.decodeRows() }
            }
        }
    }
    val bitmap = Bitmap()
    if (width.toLong() * rows > 48_000_000 || !bitmap.allocN32Pixels(width, rows) || !readPixels(bitmap, 0, top)) {
        bitmap.close()
        throw IOException("Could not decode image.")
    }
    return bitmap.setImmutable().asComposeImageBitmap()
}

private fun File.validateImageHeader() {
    openImage().use { img ->
        if (img.width <= 0 || img.height <= 0) throw IOException("Invalid image dimensions.")
    }
}

private fun File.coverBitmap(): ImageBitmap = openImage().use { image ->
    val scale = COVER_MAX_EDGE.toFloat() / maxOf(image.width, image.height)
    if (scale >= 1f) return image.decodeRows()
    val w = (image.width * scale).toInt().coerceAtLeast(1)
    val h = (image.height * scale).toInt().coerceAtLeast(1)
    Surface.makeRasterN32Premul(w, h).use { surface ->
        val src = Rect.makeWH(image.width.toFloat(), image.height.toFloat())
        val dst = Rect.makeWH(w.toFloat(), h.toFloat())
        surface.canvas.drawImageRect(image, src, dst, FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true)
        surface.makeImageSnapshot().use { it.decodeRows() }
    }
}

internal fun renderFirstPageCover(document: PDDocument, target: File) {
    val box = document.getPage(0).cropBox
    val scale = COVER_MAX_EDGE.toFloat() / maxOf(box.width, box.height, 1f)
    val image = DesktopPdfEngine.createFastRenderer(document).renderImage(0, scale, ImageType.RGB)
    check(ImageIO.write(image, "png", target))
}

/**
 * Both sync and visible tiles use the same disk files, backed by a bounded in-memory LRU
 * so scrolling and opening detail panels are instant without accumulating native bitmaps.
 * Never publish a failed download.
 */
class DesktopCovers(private val paths: DesktopPaths, private val db: DesktopDatabase) {
    private data class CachedCover(
        val bitmap: ImageBitmap,
        val bytes: Long,
        val fileLength: Long,
        val fileModified: Long,
    )

    private val locks = Array(32) { Mutex() }
    private val permits = Semaphore(4)
    private val memLock = Any()
    private val maxMemoryBytes = 32L * 1024L * 1024L
    private var currentMemoryBytes = 0L
    private val memoryCache = LinkedHashMap<String, CachedCover>(64, 0.75f, true)

    internal val cachedBitmapBytes: Long get() = synchronized(memLock) { currentMemoryBytes }
    internal val cachedBitmapCount: Int get() = synchronized(memLock) { memoryCache.size }

    private fun cacheFile(key: String) = File(paths.coversDir, "${stableHash(key)}.img")
    private fun bookKey(book: BookEntity) = "book:${book.id}:${book.coverUrl}:${book.revision}"
    private fun firstPageKey(book: BookEntity) = "first:${book.id}"
    private fun thumbnail(series: MangaSeriesEntity) = series.thumbnailUrl ?: "/api/v1/manga/${series.remoteId}/thumbnail"
    private fun mangaKey(series: MangaSeriesEntity) = "manga:${series.id}:${thumbnail(series)}"
    private fun browseKey(url: String, client: SuwayomiClient) = "browse:${client.connection.id}:$url"
    private fun shelfmarkKey(url: String, client: ShelfmarkClient) = "shelfmark:${client.connection.endpoint}:$url"

    private fun getMem(key: String, file: File): ImageBitmap? {
        val entry = synchronized(memLock) { memoryCache[key] } ?: return null
        if (file.isFile && file.length() == entry.fileLength && file.lastModified() == entry.fileModified) {
            return entry.bitmap
        }
        synchronized(memLock) {
            memoryCache.remove(key)?.let { currentMemoryBytes -= it.bytes }
        }
        return null
    }

    private fun putMem(key: String, file: File, bmp: ImageBitmap): ImageBitmap {
        val bytes = bmp.width.toLong() * bmp.height.toLong() * 4L
        val entry = CachedCover(bmp, bytes, file.length(), file.lastModified())
        var evicted = 0L
        synchronized(memLock) {
            memoryCache.put(key, entry)?.let { old ->
                currentMemoryBytes -= old.bytes
                evicted += old.bytes
            }
            currentMemoryBytes += bytes
            while (currentMemoryBytes > maxMemoryBytes && memoryCache.size > 1) {
                val eldest = memoryCache.keys.first()
                val removed = memoryCache.remove(eldest)!!
                currentMemoryBytes -= removed.bytes
                evicted += removed.bytes
            }
        }
        NativeBitmapReclaimer.onEvicted(evicted)
        return bmp
    }

    fun peekBook(book: BookEntity): ImageBitmap? {
        if (book.coverUrl != null && !book.isLocal) {
            val key = bookKey(book)
            getMem(key, cacheFile(key))?.let { return it }
        }
        book.coverPath?.let { path -> getMem("path:$path", File(path))?.let { bmp -> return bmp } }
        val fpKey = firstPageKey(book)
        return getMem(fpKey, cacheFile(fpKey))
    }

    fun peekManga(series: MangaSeriesEntity): ImageBitmap? {
        val key = mangaKey(series)
        return getMem(key, cacheFile(key))
    }

    fun peekBrowse(url: String, client: SuwayomiClient): ImageBitmap? {
        val key = browseKey(url, client)
        return getMem(key, cacheFile(key))
    }

    fun peekShelfmark(url: String, client: ShelfmarkClient): ImageBitmap? {
        val key = shelfmarkKey(url, client)
        return getMem(key, cacheFile(key))
    }

    fun clearMemoryCache() {
        synchronized(memLock) {
            memoryCache.clear()
            currentMemoryBytes = 0L
        }
    }

    // Background sync only fills missing entries without decoding full bitmaps into native RAM.
    private fun present(key: String, path: String?): Boolean {
        val target = cacheFile(key)
        return path == target.absolutePath && target.isFile && target.length() > 0L
    }

    private suspend fun prefetchFile(
        key: String,
        previous: String?,
        savePath: (String) -> Unit,
        fetch: suspend (File) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        val target = cacheFile(key)
        locks[key.hashCode().mod(locks.size)].withLock {
            permits.withPermit {
                try {
                    val alreadyValid = target.isFile && target.length() > 0L && runCatching { target.validateImageHeader() }.isSuccess
                    if (!alreadyValid) {
                        val tmp = File.createTempFile("cover", ".part", paths.coversDir)
                        try {
                            fetch(tmp)
                            tmp.validateImageHeader()
                            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        } finally { tmp.delete() }
                    }
                    if (target.absolutePath != previous) {
                        savePath(target.absolutePath)
                        true
                    } else {
                        false
                    }
                } catch (e: Exception) {
                    ensureActive()
                    false
                }
            }
        }
    }

    internal suspend fun prefetch(book: BookEntity, connection: Connection): Boolean {
        val url = book.coverUrl ?: return false
        if (book.isLocal || present(bookKey(book), book.coverPath)) return false
        return prefetchFile(
            key = bookKey(book),
            previous = book.coverPath,
            savePath = { db.setBookCover(book.id, it, notify = false) },
        ) { tmp ->
            val server = requireNotNull(connection.takeIf { it.libraryKey == book.libraryKey })
            TrustedHttp(server).get(url, "image/*").consume { response ->
                val input = requireNotNull(response.body).byteStream()
                val limit = 8 * 1024 * 1024
                val bytes = input.readNBytes(limit + 1)
                require(bytes.size <= limit)
                tmp.writeBytes(bytes)
            }
        }
    }

    internal suspend fun prefetch(series: MangaSeriesEntity, client: SuwayomiClient): Boolean {
        if (present(mangaKey(series), series.coverPath)) return false
        return prefetchFile(
            key = mangaKey(series),
            previous = series.coverPath,
            savePath = { db.setMangaCover(series.id, it, notify = false) },
        ) { tmp ->
            requireNotNull(client.takeIf { it.connection.id == series.serverId })
                .downloadMediaToFile(thumbnail(series), tmp, 8L * 1024 * 1024)
        }
    }

    private suspend fun cached(
        key: String,
        previous: String? = null,
        savePath: (String) -> Unit = {},
        fetch: suspend (File) -> Unit,
    ): ImageBitmap? {
        val target = cacheFile(key)
        getMem(key, target)?.let { return it }
        return withContext(Dispatchers.IO) {
            locks[key.hashCode().mod(locks.size)].withLock {
                getMem(key, target)?.let { return@withContext it }
                permits.withPermit {
                    try {
                        val bitmap = runCatching { target.coverBitmap() }.getOrNull() ?: run {
                            val tmp = File.createTempFile("cover", ".part", paths.coversDir)
                            try {
                                fetch(tmp)
                                val decoded = tmp.coverBitmap()
                                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                                decoded
                            } finally { tmp.delete() }
                        }
                        if (target.absolutePath != previous) savePath(target.absolutePath)
                        putMem(key, target, bitmap)
                    } catch (e: Exception) {
                        ensureActive()
                        previous?.let { prev ->
                            val prevFile = File(prev)
                            runCatching { prevFile.coverBitmap() }.getOrNull()?.let { putMem("path:$prev", prevFile, it) }
                        }
                    }
                }
            }
        }
    }

    suspend fun book(book: BookEntity, connection: Connection?): ImageBitmap? {
        val url = book.coverUrl
        if (url != null && !book.isLocal) {
            val image = cached(bookKey(book), book.coverPath, { db.setBookCover(book.id, it) }) { tmp ->
                val server = requireNotNull(connection?.takeIf { it.libraryKey == book.libraryKey })
                TrustedHttp(server).get(url, "image/*").consume { response ->
                    val input = requireNotNull(response.body).byteStream()
                    val limit = 8 * 1024 * 1024
                    val bytes = input.readNBytes(limit + 1)
                    require(bytes.size <= limit)
                    tmp.writeBytes(bytes)
                }
            }
            if (image != null) return image
        }
        book.coverPath?.let { path ->
            getMem("path:$path", File(path))?.let { return it }
        }
        return withContext(Dispatchers.IO) {
            book.coverPath?.let { path ->
                val f = File(path)
                runCatching { f.coverBitmap() }.getOrNull()?.let { return@withContext putMem("path:$path", f, it) }
            }
            val pdf = db.getDownload(book.id)?.takeIf { it.state == DownloadEntity.READY }?.path ?: return@withContext null
            cached(firstPageKey(book), book.coverPath, { db.setBookCover(book.id, it) }) { tmp ->
                if (pdf.endsWith(".epub", true)) {
                    val epub = app.dandelion.reader.epub.EpubBook.open(File(pdf))
                    tmp.writeBytes(epub.image(requireNotNull(epub.cover)))
                } else Loader.loadPDF(File(pdf), DesktopPdfEngine.pdfStreamCache()).use { renderFirstPageCover(it, tmp) }
            }
        }
    }

    suspend fun manga(series: MangaSeriesEntity, client: SuwayomiClient?): ImageBitmap? {
        return cached(mangaKey(series), series.coverPath, { db.setMangaCover(series.id, it) }) { tmp ->
            requireNotNull(client?.takeIf { it.connection.id == series.serverId }).downloadMediaToFile(thumbnail(series), tmp, 8L * 1024 * 1024)
        }
    }

    suspend fun browse(url: String, client: SuwayomiClient) = cached(browseKey(url, client)) {
        client.downloadMediaToFile(url, it, 8L * 1024 * 1024)
    }

    suspend fun shelfmark(url: String, client: ShelfmarkClient) = cached(shelfmarkKey(url, client)) {
        it.writeBytes(requireNotNull(client.fetchCoverBytes(url)))
    }
}
