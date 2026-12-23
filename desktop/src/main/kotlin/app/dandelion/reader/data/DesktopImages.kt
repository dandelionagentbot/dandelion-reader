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
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.imageio.ImageIO

// The server may send WebP even for a cached file named .jpg. Decode by content.
internal fun File.openImage(): Image {
    if (!isFile || length() !in 1L..32L * 1024 * 1024) throw IOException("Invalid image file.")
    return Image.makeFromEncoded(readBytes())
}

internal fun Image.decodeRows(top: Int = 0, rows: Int = height): ImageBitmap {
    val bitmap = Bitmap()
    if (width.toLong() * rows > 48_000_000 || !bitmap.allocN32Pixels(width, rows) || !readPixels(bitmap, 0, top)) {
        bitmap.close()
        throw IOException("Could not decode image.")
    }
    return bitmap.setImmutable().asComposeImageBitmap()
}

private fun File.coverBitmap(): ImageBitmap = openImage().use { image ->
    val scale = 720f / maxOf(image.width, image.height)
    if (scale >= 1f) return image.decodeRows()
    val w = (image.width * scale).toInt().coerceAtLeast(1)
    val h = (image.height * scale).toInt().coerceAtLeast(1)
    Surface.makeRasterN32Premul(w, h).use { surface ->
        val src = Rect.makeWH(image.width.toFloat(), image.height.toFloat())
        val dst = Rect.makeWH(w.toFloat(), h.toFloat())
        surface.canvas.drawImageRect(image, src, dst, SamplingMode.LINEAR, null, true)
        surface.makeImageSnapshot().use { it.decodeRows() }
    }
}

internal fun renderFirstPageCover(document: PDDocument, target: File) {
    val box = document.getPage(0).cropBox
    val scale = 720f / maxOf(box.width, box.height, 1f)
    val image = DesktopPdfEngine.createFastRenderer(document).renderImage(0, scale, ImageType.RGB)
    check(ImageIO.write(image, "png", target))
}

/** Both sync and visible tiles use the same files. Never publish a failed download. */
class DesktopCovers(private val paths: DesktopPaths, private val db: DesktopDatabase) {
    private val locks = Array(32) { Mutex() }
    private val permits = Semaphore(4)

    private fun cacheFile(key: String) = File(paths.coversDir, "${stableHash(key)}.img")
    private fun bookKey(book: BookEntity) = "book:${book.id}:${book.coverUrl}:${book.revision}"
    private fun thumbnail(series: MangaSeriesEntity) = series.thumbnailUrl ?: "/api/v1/manga/${series.remoteId}/thumbnail"
    private fun mangaKey(series: MangaSeriesEntity) = "manga:${series.id}:${thumbnail(series)}"

    // Background sync only fills missing entries. Visible artwork still validates cached pixels.
    private fun present(key: String, path: String?): Boolean {
        val target = cacheFile(key)
        return path == target.absolutePath && target.isFile && target.length() > 0L
    }

    internal suspend fun prefetch(book: BookEntity, connection: Connection) {
        if (!present(bookKey(book), book.coverPath)) book(book, connection)
    }

    internal suspend fun prefetch(series: MangaSeriesEntity, client: SuwayomiClient) {
        if (!present(mangaKey(series), series.coverPath)) manga(series, client)
    }

    private suspend fun cached(
        key: String, previous: String? = null, savePath: (String) -> Unit = {},
        fetch: suspend (File) -> Unit,
    ): ImageBitmap? = withContext(Dispatchers.IO) {
        val target = cacheFile(key)
        locks[key.hashCode().mod(locks.size)].withLock {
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
                    bitmap
                } catch (e: Exception) {
                    ensureActive()
                    previous?.let { runCatching { File(it).coverBitmap() }.getOrNull() }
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
        return withContext(Dispatchers.IO) {
            book.coverPath?.let { path -> runCatching { File(path).coverBitmap() }.getOrNull()?.let { return@withContext it } }
            val pdf = db.getDownload(book.id)?.takeIf { it.state == DownloadEntity.READY }?.path ?: return@withContext null
            cached("first:${book.id}", book.coverPath, { db.setBookCover(book.id, it) }) { tmp ->
                Loader.loadPDF(File(pdf), DesktopPdfEngine.pdfStreamCache()).use { renderFirstPageCover(it, tmp) }
            }
        }
    }

    suspend fun manga(series: MangaSeriesEntity, client: SuwayomiClient?): ImageBitmap? {
        return cached(mangaKey(series), series.coverPath, { db.setMangaCover(series.id, it) }) { tmp ->
            requireNotNull(client?.takeIf { it.connection.id == series.serverId }).downloadMediaToFile(thumbnail(series), tmp, 8L * 1024 * 1024)
        }
    }

    suspend fun browse(url: String, client: SuwayomiClient) = cached("browse:${client.connection.id}:$url") {
        client.downloadMediaToFile(url, it, 8L * 1024 * 1024)
    }

    suspend fun shelfmark(url: String, client: ShelfmarkClient) = cached("shelfmark:${client.connection.endpoint}:$url") {
        it.writeBytes(requireNotNull(client.fetchCoverBytes(url)))
    }
}
