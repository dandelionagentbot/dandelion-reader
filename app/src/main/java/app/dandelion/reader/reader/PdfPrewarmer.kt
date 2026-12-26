package app.dandelion.reader.reader

import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.BookEntity
import app.dandelion.reader.data.PaperReadingLayout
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
 * Speculatively opens a tapped (or inspected) PDF and starts hydrating/rendering its initial
 * viewport while ReaderActivity is still being launched, and also retains the most recently
 * closed PdfEngine briefly in memory so back-and-forth reopens are 0ms instant with all rendered
 * math/code/graph pages still hot in RAM.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PdfPrewarmer(private val app: DandelionApplication) {
    private class PendingEntry(
        val bookId: String,
        val deferred: Deferred<PreparedPdf>,
        var expiryJob: Job? = null,
    )

    private class WarmEntry(
        val bookId: String,
        val engine: PdfEngine,
        var expiryJob: Job? = null,
    )

    private val lock = Any()
    private var pending: PendingEntry? = null
    private var warm: WarmEntry? = null

    fun prewarm(bookId: String) {
        if (bookId.isBlank()) return
        val replacedPending: PendingEntry?
        val replacedWarm: WarmEntry?
        synchronized(lock) {
            // Already warm in RAM for this exact book: nothing to re-open.
            val currentWarm = warm
            if (currentWarm != null && currentWarm.bookId == bookId && !currentWarm.engine.isClosed) return
            if (pending?.bookId == bookId && pending?.deferred?.isCancelled == false) return
            replacedPending = pending
            replacedWarm = currentWarm
            warm = null
            val deferred = app.applicationScope.async(Dispatchers.IO) {
                openPrepared(bookId)
            }
            val created = PendingEntry(bookId, deferred)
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
        replacedPending?.let(::disposeEntry)
        replacedWarm?.let(::disposeWarm)
    }

    /**
     * Retains a recently closed [PdfEngine] in RAM for [RETAIN_WARM_MS] so reopening the same
     * book is instant without re-opening PDFium or re-rasterizing already-visited pages.
     */
    fun retainWarm(bookId: String, engine: PdfEngine) {
        if (bookId.isBlank() || engine.isClosed) return
        engine.onRendered = null
        engine.onCropUpdated = null
        engine.onGeometryUpdated = null
        engine.onError = null
        val replacedWarm: WarmEntry?
        synchronized(lock) {
            if (pending?.bookId == bookId) {
                // A fresh prewarm for this book is already in flight; just close the old instance.
                runCatching { engine.close() }
                return
            }
            replacedWarm = warm
            val entry = WarmEntry(bookId, engine)
            entry.expiryJob = app.applicationScope.launch {
                delay(RETAIN_WARM_MS)
                val expired = synchronized(lock) {
                    if (warm === entry) {
                        warm = null
                        entry
                    } else null
                }
                expired?.let(::disposeWarm)
            }
            warm = entry
        }
        replacedWarm?.let(::disposeWarm)
    }

    suspend fun takeOrOpen(bookId: String, password: String? = null): PreparedPdf {
        if (password != null) {
            evict(bookId)
            return openPrepared(bookId, password)
        }
        val claimedPending = synchronized(lock) {
            val current = pending
            if (current != null && current.bookId == bookId) {
                pending = null
                current
            } else null
        }
        if (claimedPending != null) {
            claimedPending.expiryJob?.cancel()
            return try {
                claimedPending.deferred.await()
            } catch (e: CancellationException) {
                if (claimedPending.deferred.isCompleted && !claimedPending.deferred.isCancelled) {
                    runCatching { claimedPending.deferred.getCompleted().engine.close() }
                } else {
                    claimedPending.deferred.invokeOnCompletion { cause ->
                        if (cause == null) runCatching { claimedPending.deferred.getCompleted().engine.close() }
                    }
                    claimedPending.deferred.cancel()
                }
                throw e
            }
        }

        val claimedWarm = synchronized(lock) {
            val current = warm
            if (current != null && current.bookId == bookId) {
                warm = null
                current
            } else null
        }
        if (claimedWarm != null) {
            claimedWarm.expiryJob?.cancel()
            val reused = runCatching { reuseWarm(bookId, claimedWarm.engine) }.getOrNull()
            if (reused != null) return reused
            runCatching { claimedWarm.engine.close() }
        } else {
            // Opening a different book: release any retained warm engine immediately to free RAM.
            val otherWarm = synchronized(lock) {
                val current = warm
                warm = null
                current
            }
            otherWarm?.let(::disposeWarm)
        }
        return openPrepared(bookId)
    }

    fun evict(bookId: String) {
        val oldPending: PendingEntry?
        val oldWarm: WarmEntry?
        synchronized(lock) {
            oldPending = if (pending?.bookId == bookId) pending.also { pending = null } else null
            oldWarm = if (warm?.bookId == bookId) warm.also { warm = null } else null
        }
        oldPending?.let(::disposeEntry)
        oldWarm?.let(::disposeWarm)
    }

    fun clear() {
        val oldPending: PendingEntry?
        val oldWarm: WarmEntry?
        synchronized(lock) {
            oldPending = pending
            pending = null
            oldWarm = warm
            warm = null
        }
        oldPending?.let(::disposeEntry)
        oldWarm?.let(::disposeWarm)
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

    private fun disposeWarm(entry: WarmEntry) {
        entry.expiryJob?.cancel()
        runCatching { entry.engine.close() }
    }

    private suspend fun reuseWarm(bookId: String, engine: PdfEngine): PreparedPdf? = coroutineScope {
        if (engine.isClosed) return@coroutineScope null
        app.initialized.await()
        val dao = app.repository.dao
        val bookDeferred = async(Dispatchers.IO) { dao.book(bookId) }
        val fileDeferred = async(Dispatchers.IO) { app.repository.localPdf(bookId) }
        val progressDeferred = async(Dispatchers.IO) { dao.progress(bookId) }
        val prefsDeferred = async(Dispatchers.IO) { app.preferences.values.first() }

        val book = bookDeferred.await() ?: return@coroutineScope null
        val file = fileDeferred.await() ?: return@coroutineScope null
        if (file.length() != engine.fileLength || file.lastModified() != engine.fileLastModified) {
            return@coroutineScope null
        }
        val old = progressDeferred.await()
        val prefs = prefsDeferred.await()
        val preferred = old?.mode ?: prefs.mode
        val clampedPage = (old?.page ?: 0).coerceIn(engine.pages.indices)
        engine.setCropEnabled(prefs.cropMargins)
        val dm = app.resources.displayMetrics
        val isLandscape = dm.widthPixels > dm.heightPixels
        val doublePage = preferred == ReadingMode.DOUBLE_PAGE ||
            (isLandscape && prefs.pdfDoublePageLandscape && preferred == ReadingMode.BOOK)
        engine.prewarmViewport(
            page = clampedPage,
            viewportWidthPx = dm.widthPixels.coerceAtLeast(360),
            viewportHeightPx = dm.heightPixels.coerceAtLeast(640),
            continuous = preferred == ReadingMode.CONTINUOUS,
            doublePage = doublePage,
            paperMode = preferred == ReadingMode.PAPER,
            initialPart = PaperReadingLayout.partFromFraction(old?.offset ?: 0f),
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

    private suspend fun openPrepared(bookId: String, password: String? = null): PreparedPdf = coroutineScope {
        app.initialized.await()
        val dao = app.repository.dao
        val bookDeferred = async(Dispatchers.IO) { dao.book(bookId) }
        val fileDeferred = async(Dispatchers.IO) { app.repository.localPdf(bookId) }
        val progressDeferred = async(Dispatchers.IO) { dao.progress(bookId) }
        val prefsDeferred = async(Dispatchers.IO) { app.preferences.values.first() }
        val pageCacheDeferred = async(Dispatchers.IO) { dao.pageCache(bookId) }
        val cropCacheDeferred = async(Dispatchers.IO) { dao.cropCache(bookId) }

        val book = bookDeferred.await() ?: throw IllegalArgumentException("This book is no longer in your library.")
        val file = fileDeferred.await() ?: throw IllegalArgumentException("Download this book again to read it.")
        if (file.extension.equals("epub", ignoreCase = true)) {
            throw IllegalStateException("EPUB books do not use PdfPrewarmer.")
        }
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
                diskCache = app.pdfDiskCache,
                password = password,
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
            if (e is java.io.IOException || (e is IllegalArgumentException && e.message == "This PDF has no pages.")) {
                app.repository.invalidatePdf(bookId)
            }
            throw e
        }

        val dm = app.resources.displayMetrics
        val isLandscape = dm.widthPixels > dm.heightPixels
        val doublePage = preferred == ReadingMode.DOUBLE_PAGE ||
            (isLandscape && prefs.pdfDoublePageLandscape && preferred == ReadingMode.BOOK)
        val clampedPage = initialPage.coerceIn(engine.pages.indices)
        engine.prewarmViewport(
            page = clampedPage,
            viewportWidthPx = dm.widthPixels.coerceAtLeast(360),
            viewportHeightPx = dm.heightPixels.coerceAtLeast(640),
            continuous = preferred == ReadingMode.CONTINUOUS,
            doublePage = doublePage,
            paperMode = preferred == ReadingMode.PAPER,
            initialPart = PaperReadingLayout.partFromFraction(old?.offset ?: 0f),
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
        private const val RETAIN_WARM_MS = 45_000L
    }
}
