package app.dandelion.reader.reader

import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.BookEntity
import app.dandelion.reader.data.PdfCropCacheEntity
import app.dandelion.reader.data.PdfPageCacheEntity
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.data.ReadingProgress
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File

data class PreparedPdf(
    val book: BookEntity,
    val file: File,
    val oldProgress: ReadingProgress?,
    val preferredMode: ReadingMode,
    val initialPage: Int,
    val engine: PdfEngine,
)

/**
 * Speculatively opens a tapped PDF and starts rendering its initial viewport while ReaderActivity
 * is still being launched and laid out, then transfers ownership atomically to ReaderViewModel.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PdfPrewarmer(private val app: DandelionApplication) {
    private class PendingEntry(
        val bookId: String,
        val deferred: Deferred<PreparedPdf>,
        var expiryJob: Job? = null,
    )

    private val lock = Any()
    private var pending: PendingEntry? = null

    fun prewarm(bookId: String) {
        if (bookId.isBlank()) return
        val replaced: PendingEntry?
        val created: PendingEntry
        synchronized(lock) {
            if (pending?.bookId == bookId && pending?.deferred?.isCancelled == false) return
            replaced = pending
            val deferred = app.applicationScope.async(Dispatchers.IO) {
                openPrepared(bookId)
            }
            created = PendingEntry(bookId, deferred)
            created.expiryJob = app.applicationScope.launch {
                delay(EXPIRY_MS)
                val expired = synchronized(lock) {
                    if (pending === created) {
                        pending = null
                        created
                    } else null
                }
                expired?.let(::disposeEntry)
            }
            pending = created
        }
        replaced?.let(::disposeEntry)
    }

    suspend fun takeOrOpen(bookId: String): PreparedPdf {
        val claimed = synchronized(lock) {
            val current = pending
            if (current != null && current.bookId == bookId) {
                pending = null
                current
            } else null
        }
        if (claimed != null) {
            claimed.expiryJob?.cancel()
            return try {
                claimed.deferred.await()
            } catch (e: CancellationException) {
                // If caller cancelled while awaiting, ensure any late-completing engine is closed.
                if (claimed.deferred.isCompleted && !claimed.deferred.isCancelled) {
                    runCatching { claimed.deferred.getCompleted().engine.close() }
                } else {
                    claimed.deferred.invokeOnCompletion { cause ->
                        if (cause == null) runCatching { claimed.deferred.getCompleted().engine.close() }
                    }
                    claimed.deferred.cancel()
                }
                throw e
            }
        }
        return openPrepared(bookId)
    }

    fun clear() {
        val old = synchronized(lock) {
            val current = pending
            pending = null
            current
        }
        old?.let(::disposeEntry)
    }

    private fun disposeEntry(entry: PendingEntry) {
        entry.expiryJob?.cancel()
        if (entry.deferred.isCompleted) {
            if (!entry.deferred.isCancelled) {
                runCatching { entry.deferred.getCompleted().engine.close() }
            }
        } else {
            entry.deferred.invokeOnCompletion { cause ->
                if (cause == null) runCatching { entry.deferred.getCompleted().engine.close() }
            }
            entry.deferred.cancel()
        }
    }

    private suspend fun openPrepared(bookId: String): PreparedPdf = coroutineScope {
        app.initialized.await()
        val dao = app.repository.dao
        val bookDeferred = async(Dispatchers.IO) { dao.book(bookId) }
        val fileDeferred = async(Dispatchers.IO) { app.repository.localPdf(bookId) }
        val progressDeferred = async(Dispatchers.IO) { dao.progress(bookId) }
        val prefsDeferred = async(Dispatchers.IO) { app.preferences.values.first() }
        val pageCacheDeferred = async(Dispatchers.IO) { dao.pageCache(bookId) }
        val cropCacheDeferred = async(Dispatchers.IO) { dao.cropCache(bookId) }

        val book = bookDeferred.await() ?: throw IllegalArgumentException("This book is no longer in your library.")
        val file = fileDeferred.await() ?: throw IllegalArgumentException("Download this PDF again to read it.")
        val old = progressDeferred.await()
        val prefs = prefsDeferred.await()
        val preferred = old?.mode ?: prefs.mode
        val initialPage = (old?.page ?: 0).coerceAtLeast(0)
        val fileLen = file.length()
        val fileMtime = file.lastModified()

        val cachedPages = pageCacheDeferred.await()
            ?.takeIf { it.fileLength == fileLen && it.lastModified == fileMtime }
            ?.let { PdfCacheCodec.decodePageSizes(it.dimensionsJson, it.pageCount) }
        val cachedCrops = cropCacheDeferred.await()
            ?.takeIf { it.fileLength == fileLen && it.lastModified == fileMtime }
            ?.let { PdfCacheCodec.decodeCrops(it.cropsJson) }
            .orEmpty()

        val engine = try {
            PdfEngine.open(
                file = file,
                context = app,
                initialPage = initialPage,
                cropMargins = prefs.cropMargins,
                cachedPages = cachedPages,
                cachedCrops = cachedCrops,
                onPagesMeasured = { measured ->
                    app.applicationScope.launch {
                        runCatching {
                            dao.putPageCache(
                                PdfPageCacheEntity(
                                    bookId = bookId,
                                    fileLength = fileLen,
                                    lastModified = fileMtime,
                                    pageCount = measured.size,
                                    dimensionsJson = PdfCacheCodec.encodePageSizes(measured),
                                ),
                            )
                        }
                    }
                },
                onCropsChanged = { crops ->
                    app.applicationScope.launch {
                        runCatching {
                            dao.putCropCache(
                                PdfCropCacheEntity(
                                    bookId = bookId,
                                    fileLength = fileLen,
                                    lastModified = fileMtime,
                                    cropsJson = PdfCacheCodec.encodeCrops(crops),
                                ),
                            )
                        }
                    }
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            app.repository.invalidatePdf(bookId)
            throw e
        }

        val dm = app.resources.displayMetrics
        val clampedPage = initialPage.coerceIn(engine.pages.indices)
        engine.prewarmViewport(
            page = clampedPage,
            viewportWidthPx = dm.widthPixels.coerceAtLeast(360),
            viewportHeightPx = dm.heightPixels.coerceAtLeast(640),
            continuous = preferred == ReadingMode.CONTINUOUS,
        )

        PreparedPdf(
            book = book,
            file = file,
            oldProgress = old,
            preferredMode = preferred,
            initialPage = clampedPage,
            engine = engine,
        )
    }

    companion object {
        private const val EXPIRY_MS = 15_000L
    }
}
