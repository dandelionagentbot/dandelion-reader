package app.dandelion.reader.data

import app.dandelion.reader.desktop.DesktopPaths
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO

object DesktopPdfIntegrity {
    fun validate(file: File): Int {
        if (!file.isFile || file.length() < 16L) throw IOException("Incomplete PDF file.")
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(minOf(1024L, file.length()).toInt()).also(raf::readFully)
            if (!String(head, Charsets.ISO_8859_1).contains("%PDF-")) {
                throw IOException("File does not have a valid PDF header.")
            }
            raf.seek((file.length() - 4096L).coerceAtLeast(0L))
            val tail = ByteArray(minOf(4096L, file.length()).toInt()).also(raf::readFully)
            if (!String(tail, Charsets.ISO_8859_1).contains("%%EOF")) {
                throw IOException("PDF download is incomplete (missing EOF marker).")
            }
        }
        return Loader.loadPDF(file).use { doc ->
            if (doc.numberOfPages <= 0) throw IOException("This PDF has no pages.")
            doc.numberOfPages
        }
    }
}

class DesktopLibraryRepository(
    val paths: DesktopPaths,
    val db: DesktopDatabase,
    val connections: DesktopConnectionStore,
    val preferences: DesktopPreferences,
    private val scope: CoroutineScope,
) {
    private val downloadMutexes = ConcurrentHashMap<String, Mutex>()
    private val activeDownloadJobs = ConcurrentHashMap<String, Job>()
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()
    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val books: Flow<List<LibraryBook>> = connections.connection
        .flatMapLatest { conn -> db.observeBooks(conn?.libraryKey) }

    val sessions: Flow<List<ReadingSessionEntity>> = db.observeAllSessions()

    suspend fun testConnection(connection: Connection): Result<Connection> = withContext(Dispatchers.IO) {
        runCatching {
            val client = OpdsClient(TrustedHttp(connection))
            client.validate().first
        }
    }

    suspend fun refresh(forceFull: Boolean = false): Result<Int> = withContext(Dispatchers.IO) {
        val connection = connections.connection.value ?: return@withContext Result.success(0)
        if (_syncing.value) return@withContext Result.success(0)
        _syncing.value = true
        _syncError.value = null
        try {
            val prefs = preferences.current
            val validator = if (forceFull || prefs.syncKey != connection.libraryKey) null else prefs.syncValidators[connection.endpoint]
            val http = TrustedHttp(connection)
            val client = OpdsClient(http)
            val generation = System.currentTimeMillis()
            var count = 0
            val synced = ArrayList<BookEntity>()
            val result = client.synchronizeIncremental(
                generation = generation,
                validator = validator,
                onBatch = { batch ->
                    db.upsertBooks(batch)
                    synced += batch
                    count += batch.size
                },
            )
            if (!result.notModified) {
                db.finishSync(connection.libraryKey, generation)
            }
            val nextValidators = prefs.syncValidators.toMutableMap()
            if (result.validator != null) {
                nextValidators[connection.endpoint] = result.validator
            }
            if (result.searchTemplate != null && result.searchTemplate != connection.searchTemplate) {
                connections.save(connection.at(connection.endpoint, result.searchTemplate), makeActive = true)
            }
            preferences.update {
                it.copy(
                    syncKey = connection.libraryKey,
                    lastSync = System.currentTimeMillis(),
                    syncValidators = nextValidators,
                )
            }
            scope.launch(Dispatchers.IO) {
                fetchMissingCovers(connection, synced.ifEmpty { db.getBooksForLibrary(connection.libraryKey) })
            }
            Result.success(count)
        } catch (e: Throwable) {
            _syncError.value = e.message ?: "Sync failed."
            Result.failure(e)
        } finally {
            _syncing.value = false
        }
    }

    private suspend fun fetchMissingCovers(connection: Connection, books: List<BookEntity>) {
        val http = TrustedHttp(connection)
        for (book in books) {
            val url = book.coverUrl ?: continue
            val existing = book.coverPath?.let(::File)
            if (existing != null && existing.isFile && existing.length() > 0L) continue
            runCatching {
                val target = File(paths.coversDir, "book_${stableHash(book.id).take(16)}.jpg")
                http.get(url).consume { resp ->
                    val bytes = resp.body?.bytes() ?: return@consume
                    if (bytes.isNotEmpty()) {
                        target.writeBytes(bytes)
                        db.setBookCover(book.id, target.absolutePath)
                    }
                }
            }
        }
    }

    private fun fileContentSha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Imports a local PDF into `<Documents>\DandelionReader\Books\`,
     * extracts PDF metadata & first-page thumbnail, and registers it in SQLite.
     *
     * Deduplicates by canonical file path and SHA-256 content hash so reopening a PDF
     * from the file explorer, CLI, or `Documents\DandelionReader\Books\` returns the
     * existing library entry (preserving reading progress and bookmarks) without copying
     * or creating duplicate rows.
     */
    suspend fun importLocalPdf(sourceFile: File): Result<LibraryBook> = withContext(Dispatchers.IO) {
        runCatching {
            DesktopPdfIntegrity.validate(sourceFile)
            val canonicalSource = sourceFile.canonicalFile
            val existingLocals = db.queryLibraryBooks(null)

            // 1. Exact path match (e.g. opening a file already stored in Documents\DandelionReader\Books\)
            existingLocals.firstOrNull { entry ->
                val p = entry.download?.path ?: return@firstOrNull false
                val f = File(p)
                f.isFile && runCatching { f.canonicalFile == canonicalSource }.getOrDefault(false)
            }?.let { return@runCatching it }

            // 2. Deterministic content hash match (same PDF opened from Downloads, Explorer, etc.)
            val contentHash = fileContentSha256(sourceFile)
            val id = "local:${contentHash.take(20)}"
            db.getLibraryBook(id)?.takeIf { existing ->
                val p = existing.download?.path
                p != null && File(p).isFile
            }?.let { return@runCatching it }

            val sourceLength = sourceFile.length()
            existingLocals.firstOrNull { entry ->
                val p = entry.download?.path ?: return@firstOrNull false
                val f = File(p)
                f.isFile && f.length() == sourceLength && runCatching { fileContentSha256(f) == contentHash }.getOrDefault(false)
            }?.let { return@runCatching it }

            val coverFile = File(paths.coversDir, "book_${stableHash(id).take(16)}.png")
            val (pdfTitle, pdfAuthor) = Loader.loadPDF(sourceFile, app.dandelion.reader.reader.DesktopPdfEngine.pdfStreamCache()).use { doc ->
                val info = doc.documentInformation
                val rawTitle = app.dandelion.reader.reader.DesktopPdfEngine.repairPdfMojibake(info?.title?.trim().orEmpty())
                val looksLikeFilePath = rawTitle.matches(Regex("^[A-Za-z]:[/\\\\].*")) || rawTitle.startsWith("/")
                val t = if (rawTitle.isBlank() || looksLikeFilePath) sourceFile.nameWithoutExtension else rawTitle
                val a = app.dandelion.reader.reader.DesktopPdfEngine.repairPdfMojibake(info?.author?.trim().orEmpty())
                runCatching {
                    if (doc.numberOfPages > 0) {
                        val firstPage = doc.getPage(0)
                        val box = firstPage.cropBox ?: firstPage.mediaBox
                        val maxPt = maxOf(box.width, box.height).coerceAtLeast(1f)
                        val thumbScale = minOf(1.2f, 480f / maxPt).coerceAtLeast(0.1f)
                        val renderer = app.dandelion.reader.reader.DesktopPdfEngine.createFastRenderer(doc)
                        val rendered = renderer.renderImage(0, thumbScale, org.apache.pdfbox.rendering.ImageType.RGB)
                        ImageIO.write(rendered, "png", coverFile)
                    }
                }
                t to a
            }

            val dest = if (canonicalSource.parentFile == paths.booksDownloadDir.canonicalFile) {
                canonicalSource
            } else {
                val target = paths.bookDownloadFile(id, pdfTitle)
                sourceFile.copyTo(target, overwrite = true)
                target
            }

            val authors = if (pdfAuthor.isBlank()) emptyList() else listOf(pdfAuthor)
            val book = BookEntity(
                id = id,
                libraryKey = LOCAL_LIBRARY_KEY,
                remoteId = dest.name,
                title = pdfTitle,
                authors = authors,
                coverPath = coverFile.takeIf { it.isFile }?.absolutePath,
                pdfBytes = dest.length(),
                searchText = normalizeSearch((listOf(pdfTitle) + authors).joinToString(" ")),
                seenAt = System.currentTimeMillis(),
                available = true,
                formats = listOf("PDF"),
            )
            db.upsertBooks(listOf(book))
            db.putDownload(
                DownloadEntity(
                    bookId = id,
                    state = DownloadEntity.READY,
                    bytes = dest.length(),
                    total = dest.length(),
                    path = dest.absolutePath,
                ),
            )
            db.getLibraryBook(id) ?: LibraryBook(book, null, db.getDownload(id))
        }
    }

    /**
     * Streams a Calibre-Web PDF into `<Documents>\DandelionReader\Books\<Sanitized Title>.pdf`
     * via an atomic `.part` file, validates PDF integrity, and updates SQLite progress.
     */
    fun enqueueDownload(book: BookEntity) {
        val url = book.pdfUrl ?: return
        val connection = connections.connection.value ?: return
        activeDownloadJobs[book.id]?.cancel()
        db.putDownload(DownloadEntity(bookId = book.id, state = DownloadEntity.QUEUED, bytes = 0L, total = book.pdfBytes))
        val job = scope.launch(Dispatchers.IO) {
            val mutex = downloadMutexes.computeIfAbsent(book.id) { Mutex() }
            mutex.withLock {
                val existingPath = db.getDownload(book.id)?.path
                val dest = paths.bookDownloadFile(book.id, book.title, existingPath)
                val part = File(dest.parentFile, ".${dest.name}.part")
                try {
                    db.putDownload(DownloadEntity(book.id, DownloadEntity.RUNNING, 0L, book.pdfBytes, dest.absolutePath))
                    val http = TrustedHttp(connection)
                    http.get(url, accept = "application/pdf").consume { resp ->
                        val body = resp.body ?: throw IOException("Empty download response.")
                        val total = body.contentLength().takeIf { it > 0L } ?: book.pdfBytes
                        dest.parentFile?.mkdirs()
                        var copied = 0L
                        var lastEmit = 0L
                        body.byteStream().use { input ->
                            FileOutputStream(part).use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    copied += n
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmit >= 200L) {
                                        lastEmit = now
                                        db.putDownload(DownloadEntity(book.id, DownloadEntity.RUNNING, copied, total, dest.absolutePath))
                                    }
                                }
                                out.fd.sync()
                            }
                        }
                    }
                    DesktopPdfIntegrity.validate(part)
                    if (dest.exists()) dest.delete()
                    if (!part.renameTo(dest)) {
                        part.copyTo(dest, overwrite = true)
                        part.delete()
                    }
                    db.putDownload(
                        DownloadEntity(
                            bookId = book.id,
                            state = DownloadEntity.READY,
                            bytes = dest.length(),
                            total = dest.length(),
                            path = dest.absolutePath,
                        ),
                    )
                } catch (ce: CancellationException) {
                    part.delete()
                    db.deleteDownload(book.id)
                    throw ce
                } catch (e: Throwable) {
                    part.delete()
                    db.putDownload(
                        DownloadEntity(
                            bookId = book.id,
                            state = DownloadEntity.FAILED,
                            bytes = 0L,
                            total = book.pdfBytes,
                            error = e.message ?: "Download failed.",
                        ),
                    )
                }
            }
        }
        activeDownloadJobs[book.id] = job
    }

    fun cancelDownload(bookId: String) {
        activeDownloadJobs.remove(bookId)?.cancel()
        db.deleteDownload(bookId)
    }

    suspend fun removeDownload(book: BookEntity) = withContext(Dispatchers.IO) {
        activeDownloadJobs.remove(book.id)?.cancel()
        val mutex = downloadMutexes.computeIfAbsent(book.id) { Mutex() }
        mutex.withLock {
            val dl = db.getDownload(book.id)
            if (dl?.path != null) File(dl.path).delete()
            if (book.isLocal) db.deleteBook(book.id) else db.deleteDownload(book.id)
        }
    }

    fun reconcileDownloads() {
        for (dl in db.getAllDownloads()) {
            if (dl.state == DownloadEntity.READY) {
                val f = dl.path?.let(::File)
                if (f == null || !f.isFile || f.length() < 16L) {
                    db.deleteDownload(dl.bookId)
                }
            } else if (dl.active) {
                db.putDownload(dl.copy(state = DownloadEntity.FAILED, error = "Interrupted before completion."))
            }
        }
    }

    fun saveProgress(progress: ReadingProgress) = db.saveProgress(progress)
    fun markUnread(bookId: String) = db.markBookUnread(bookId)
    fun recordSession(session: ReadingSessionEntity) = db.recordSession(session)
}

class DesktopShelfmarkRepository(
    val store: DesktopShelfmarkStore,
    private val scope: CoroutineScope,
    private val onDownloadCompleted: () -> Unit,
) {
    private val _status = MutableStateFlow(ShelfmarkStatusSnapshot())
    val status: StateFlow<ShelfmarkStatusSnapshot> = _status.asStateFlow()
    private val _sources = MutableStateFlow<List<ShelfmarkReleaseSource>>(emptyList())
    val sources: StateFlow<List<ShelfmarkReleaseSource>> = _sources.asStateFlow()
    private var pollJob: Job? = null
    private val completedIds = HashSet<String>()

    private fun clientOrNull(): ShelfmarkClient? = store.connection.value?.let(::ShelfmarkClient)

    suspend fun testConnection(connection: ShelfmarkConnection): Result<Pair<ShelfmarkConfig, List<ShelfmarkReleaseSource>>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val result = ShelfmarkClient(connection).testConnection()
                _sources.value = result.second
                result
            }
        }

    suspend fun loadSources(): Result<List<ShelfmarkReleaseSource>> = withContext(Dispatchers.IO) {
        runCatching {
            val client = clientOrNull() ?: return@runCatching emptyList()
            val list = client.getReleaseSources()
            _sources.value = list
            list
        }
    }

    suspend fun search(query: String, page: Int = 1): Result<ShelfmarkSearchPage> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = clientOrNull() ?: error("Connect Shelfmark first.")
                client.searchBooks(query, page = page)
            }
        }

    suspend fun fetchReleases(book: ShelfmarkBook, source: String): Result<ShelfmarkReleasesResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = clientOrNull() ?: error("Connect Shelfmark first.")
                client.getReleases(book, source = source)
            }
        }

    suspend fun queueRelease(book: ShelfmarkBook, release: ShelfmarkRelease): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = clientOrNull() ?: error("Connect Shelfmark first.")
                client.queueDownload(book, release)
                refreshStatus()
                ensurePolling()
            }
        }

    suspend fun refreshStatus(): Result<ShelfmarkStatusSnapshot> = withContext(Dispatchers.IO) {
        runCatching {
            val client = clientOrNull() ?: return@runCatching ShelfmarkStatusSnapshot()
            val snap = client.getStatus()
            val newlyCompleted = snap.completed.filter { it.id !in completedIds }
            if (newlyCompleted.isNotEmpty()) {
                newlyCompleted.forEach { completedIds += it.id }
                onDownloadCompleted()
            }
            _status.value = snap
            snap
        }
    }

    suspend fun cancelDownload(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = clientOrNull() ?: error("Connect Shelfmark first.")
            client.cancelDownload(id)
            refreshStatus()
            Unit
        }
    }

    suspend fun retryDownload(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = clientOrNull() ?: error("Connect Shelfmark first.")
            client.retryDownload(id)
            refreshStatus()
            ensurePolling()
        }
    }

    suspend fun dismissActivity(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = clientOrNull() ?: error("Connect Shelfmark first.")
            client.dismissActivity(id)
            refreshStatus()
            Unit
        }
    }

    fun ensurePolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val snap = refreshStatus().getOrNull()
                val hasActive = snap != null && snap.active.isNotEmpty()
                if (!hasActive) break
                delay(3_000L)
            }
        }
    }
}

class DesktopMangaRepository(
    val paths: DesktopPaths,
    val db: DesktopDatabase,
    val connections: DesktopSuwayomiStore,
    val preferences: DesktopPreferences,
    private val scope: CoroutineScope,
) {
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()
    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()
    private val activeChapterDownloads = ConcurrentHashMap<String, Job>()

    @OptIn(ExperimentalCoroutinesApi::class)
    val categories: Flow<List<MangaCategoryEntity>> = connections.connection
        .flatMapLatest { conn -> if (conn == null) flowOf(emptyList()) else db.observeMangaCategories(conn.id) }

    @OptIn(ExperimentalCoroutinesApi::class)
    val library: Flow<List<MangaSeriesWithCategories>> = connections.connection
        .flatMapLatest { conn -> if (conn == null) flowOf(emptyList()) else db.observeMangaLibrary(conn.id) }

    @OptIn(ExperimentalCoroutinesApi::class)
    val updates: Flow<List<MangaChapterWithSeries>> = connections.connection
        .flatMapLatest { conn -> if (conn == null) flowOf(emptyList()) else db.observeRecentMangaUpdates(conn.id) }

    private fun clientOrNull(): SuwayomiClient? = connections.connection.value?.let(::SuwayomiClient)

    suspend fun testConnection(connection: SuwayomiConnection): Result<SuwayomiServerInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val authed = SuwayomiClient(connection).authenticateIfNeeded()
                SuwayomiClient(authed).aboutServer()
            }
        }

    suspend fun syncLibrary(): Result<Int> = withContext(Dispatchers.IO) {
        val rawConn = connections.connection.value ?: return@withContext Result.success(0)
        if (_syncing.value) return@withContext Result.success(0)
        _syncing.value = true
        _syncError.value = null
        try {
            val conn = SuwayomiClient(rawConn).authenticateIfNeeded()
            if (conn.bearerToken != rawConn.bearerToken) {
                connections.save(conn, makeActive = true)
            }
            val client = SuwayomiClient(conn)
            flushPendingSync(conn, client)
            val remoteCategories = client.fetchCategories()
            val catEntities = remoteCategories.map {
                MangaCategoryEntity(
                    serverId = conn.id,
                    id = it.id,
                    name = it.name,
                    sortOrder = it.order,
                    isDefault = it.isDefault,
                )
            }
            db.replaceMangaCategories(conn.id, catEntities)

            val remoteManga = client.fetchLibraryMangas()
            val seriesEntities = remoteManga.map { m ->
                val id = mangaSeriesId(conn.id, m.remoteId)
                MangaSeriesEntity(
                    id = id,
                    serverId = conn.id,
                    remoteId = m.remoteId,
                    title = m.title,
                    author = m.author,
                    artist = m.artist,
                    description = m.description,
                    status = m.status,
                    genresJson = encodeGenresJson(m.genres),
                    sourceId = m.sourceId,
                    sourceName = m.sourceName,
                    thumbnailUrl = m.thumbnailUrl,
                    inLibrary = true,
                    unreadCount = m.unreadCount,
                    downloadedCount = m.downloadCount,
                    totalChapters = m.totalChapters,
                    lastReadAt = m.lastReadAt,
                    latestChapterAt = m.latestChapterAt,
                    searchText = buildMangaSearchText(m.title, m.author, m.artist, m.genres, m.sourceName),
                )
            }
            db.upsertMangaSeries(seriesEntities)
            for (m in remoteManga) {
                db.replaceSeriesCategories(mangaSeriesId(conn.id, m.remoteId), m.categoryIds)
            }
            preferences.update { it.copy(mangaLastSync = System.currentTimeMillis(), mangaSyncKey = conn.id) }
            scope.launch(Dispatchers.IO) { fetchMissingMangaCovers(client, seriesEntities) }
            Result.success(seriesEntities.size)
        } catch (e: Throwable) {
            _syncError.value = e.message ?: "Suwayomi sync failed."
            Result.failure(e)
        } finally {
            _syncing.value = false
        }
    }

    private suspend fun fetchMissingMangaCovers(client: SuwayomiClient, seriesList: List<MangaSeriesEntity>) {
        for (s in seriesList) {
            val url = s.thumbnailUrl ?: continue
            val existing = s.coverPath?.let(::File)
            if (existing != null && existing.isFile && existing.length() > 0L) continue
            runCatching {
                val target = File(paths.coversDir, "manga_${stableHash(s.id).take(16)}.jpg")
                client.downloadMediaToFile(url, target)
                if (target.isFile && target.length() > 0L) {
                    db.setMangaCover(s.id, target.absolutePath)
                }
            }
        }
    }

    suspend fun syncSeriesChapters(series: MangaSeriesEntity, fetchOnline: Boolean = false): Result<List<MangaChapterEntity>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val conn = connections.connection.value ?: error("No Suwayomi server connected.")
                val client = SuwayomiClient(conn)
                val remote = client.fetchChapters(series.remoteId, refreshOnline = fetchOnline)
                val existing = db.queryMangaChapters(series.id).associateBy { it.id }
                val entities = remote.map { ch ->
                    val cid = mangaChapterId(conn.id, ch.remoteId)
                    val prev = existing[cid]
                    MangaChapterEntity(
                        id = cid,
                        seriesId = series.id,
                        remoteId = ch.remoteId,
                        name = ch.name,
                        chapterNumber = ch.chapterNumber,
                        scanlator = ch.scanlator,
                        uploadDate = ch.uploadDate,
                        fetchedAt = ch.fetchedAt,
                        pageCount = ch.pageCount,
                        isRead = ch.isRead,
                        isBookmarked = ch.isBookmarked,
                        lastPageRead = ch.lastPageRead,
                        lastReadAt = ch.lastReadAt,
                        localState = prev?.localState ?: MangaChapterEntity.NONE,
                        localPath = prev?.localPath,
                        localBytes = prev?.localBytes ?: 0L,
                        serverDownloaded = ch.isDownloaded,
                        sourceOrder = ch.sourceOrder,
                    )
                }
                db.upsertMangaChapters(entities)
                entities
            }
        }

    /**
     * Downloads a Manga chapter's pages locally into `<Documents>\DandelionReader\Manga\<Series>\<Chapter>\`.
     */
    fun downloadChapterToDocuments(series: MangaSeriesEntity, chapter: MangaChapterEntity) {
        val conn = connections.connection.value ?: return
        activeChapterDownloads[chapter.id]?.cancel()
        db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.QUEUED, null, 0L)
        val job = scope.launch(Dispatchers.IO) {
            val dir = paths.mangaChapterDownloadDir(series.title, chapter.name, chapter.remoteId)
            try {
                db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.RUNNING, dir.absolutePath, 0L)
                val client = SuwayomiClient(conn)
                val pageUrls = client.fetchChapterPages(chapter.remoteId)
                if (pageUrls.isEmpty()) throw IOException("Chapter has no pages.")
                var totalBytes = 0L
                pageUrls.forEachIndexed { idx, pageUrl ->
                    ensureActive()
                    val outFile = File(dir, "%04d.img".format(idx + 1))
                    client.downloadMediaToFile(pageUrl, outFile)
                    val ext = guessImageExt(outFile)
                    val finalFile = File(dir, "%04d.%s".format(idx + 1, ext))
                    if (finalFile != outFile) {
                        if (finalFile.exists()) finalFile.delete()
                        outFile.renameTo(finalFile)
                    }
                    totalBytes += finalFile.length()
                }
                db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.READY, dir.absolutePath, totalBytes)
            } catch (ce: CancellationException) {
                db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.NONE, null, 0L)
                throw ce
            } catch (_: Throwable) {
                db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.FAILED, null, 0L)
            }
        }
        activeChapterDownloads[chapter.id] = job
    }

    suspend fun loadChapterPageFiles(chapter: MangaChapterEntity): Result<List<File>> = withContext(Dispatchers.IO) {
        runCatching {
            val localDir = chapter.localPath?.let(::File)
            if (chapter.isDownloaded && localDir != null && localDir.isDirectory) {
                val files = localDir.listFiles()
                    ?.filter { it.isFile && it.length() > 0L }
                    ?.sortedBy { it.name }
                    .orEmpty()
                if (files.isNotEmpty()) return@runCatching files
            }
            val conn = connections.connection.value ?: error("Connect Suwayomi to read undownloaded chapters.")
            val client = SuwayomiClient(conn)
            val cacheDir = File(paths.mangaTempCacheDir, stableHash(chapter.id).take(16)).apply { mkdirs() }
            val urls = client.fetchChapterPages(chapter.remoteId)
            urls.mapIndexed { idx, url ->
                val existing = cacheDir.listFiles()?.firstOrNull { it.nameWithoutExtension == "%04d".format(idx + 1) }
                if (existing != null && existing.length() > 0L) {
                    existing
                } else {
                    val tmp = File(cacheDir, "%04d.img".format(idx + 1))
                    client.downloadMediaToFile(url, tmp)
                    val finalFile = File(cacheDir, "%04d.%s".format(idx + 1, guessImageExt(tmp)))
                    if (finalFile != tmp) {
                        if (finalFile.exists()) finalFile.delete()
                        tmp.renameTo(finalFile)
                    }
                    finalFile
                }
            }
        }
    }

    suspend fun updateChapterState(
        chapter: MangaChapterEntity,
        isRead: Boolean? = null,
        lastPageRead: Int? = null,
        isBookmarked: Boolean? = null,
    ) = withContext(Dispatchers.IO) {
        if (preferences.current.mangaIncognito && isBookmarked == null) return@withContext
        val now = System.currentTimeMillis()
        db.updateMangaChapterProgress(chapter.id, isRead, lastPageRead, isBookmarked, now)
        val conn = connections.connection.value ?: return@withContext
        val ok = runCatching {
            SuwayomiClient(conn).updateChapter(
                chapterId = chapter.remoteId,
                isRead = isRead,
                lastPageRead = lastPageRead,
                isBookmarked = isBookmarked,
            )
            true
        }.getOrDefault(false)
        if (!ok) {
            db.putPendingMangaSync(
                PendingMangaSyncEntity(
                    chapterId = chapter.id,
                    serverId = conn.id,
                    remoteChapterId = chapter.remoteId,
                    isRead = isRead,
                    lastPageRead = lastPageRead,
                    isBookmarked = isBookmarked,
                    updatedAt = now,
                ),
            )
        }
    }

    private suspend fun flushPendingSync(conn: SuwayomiConnection, client: SuwayomiClient) {
        for (item in db.getPendingMangaSync(conn.id)) {
            val ok = runCatching {
                client.updateChapter(item.remoteChapterId, item.isRead, item.lastPageRead, item.isBookmarked)
                true
            }.getOrDefault(false)
            if (ok) db.deletePendingMangaSync(item.chapterId)
        }
    }

    suspend fun fetchSources(): Result<List<RemoteMangaSource>> = withContext(Dispatchers.IO) {
        runCatching { (clientOrNull() ?: error("Connect Suwayomi first.")).fetchSources() }
    }

    suspend fun browseSource(sourceId: String, type: SourceFetchType, query: String = "", page: Int = 1): Result<RemoteSourcePage> =
        withContext(Dispatchers.IO) {
            runCatching {
                (clientOrNull() ?: error("Connect Suwayomi first.")).fetchSourceManga(
                    sourceId = sourceId,
                    type = type,
                    page = page,
                    query = query.takeIf { it.isNotBlank() },
                )
            }
        }

    suspend fun fetchExtensions(refreshOnline: Boolean = false): Result<List<RemoteMangaExtension>> = withContext(Dispatchers.IO) {
        runCatching { (clientOrNull() ?: error("Connect Suwayomi first.")).fetchExtensions(refreshOnline) }
    }

    suspend fun updateExtension(pkgName: String, install: Boolean? = null, update: Boolean? = null, uninstall: Boolean? = null): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                (clientOrNull() ?: error("Connect Suwayomi first.")).updateExtension(pkgName, install, update, uninstall)
                Unit
            }
        }

    suspend fun createCategory(name: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            (clientOrNull() ?: error("Connect Suwayomi first.")).createCategory(name)
            syncLibrary()
            Unit
        }
    }

    suspend fun fetchServerDownloadStatus(): Result<SuwayomiServerDownloadStatus> = withContext(Dispatchers.IO) {
        runCatching { (clientOrNull() ?: error("Connect Suwayomi first.")).fetchDownloadStatus() }
    }

    suspend fun toggleSeriesInLibrary(remoteId: Int, inLibrary: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            (clientOrNull() ?: error("Connect Suwayomi first.")).updateMangaInLibrary(remoteId, inLibrary)
            syncLibrary()
            Unit
        }
    }

    suspend fun updateSeriesCategories(remoteId: Int, addIds: List<Int>, removeIds: List<Int>): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            (clientOrNull() ?: error("Connect Suwayomi first.")).updateMangaCategories(remoteId, addIds, removeIds)
            syncLibrary()
            Unit
        }
    }

    private fun guessImageExt(file: File): String {
        val head = ByteArray(4)
        val n = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
        if (n >= 4) {
            if (head[0] == 0x89.toByte() && head[1] == 0x50.toByte()) return "png"
            if (head[0] == 0x52.toByte() && head[1] == 0x49.toByte()) return "webp"
            if (head[0] == 0x47.toByte() && head[1] == 0x49.toByte()) return "gif"
        }
        return "jpg"
    }

    fun startPeriodicUpdateChecker() {
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(30L * 60_000L)
                if (!preferences.current.mangaNotifyNewChapters) continue
                val before = connections.connection.value?.let { db.queryRecentMangaUpdates(it.id, 10).map { u -> u.chapter.id }.toSet() }.orEmpty()
                if (syncLibrary().isSuccess) {
                    val after = connections.connection.value?.let { db.queryRecentMangaUpdates(it.id, 10) }.orEmpty()
                    val fresh = after.filter { it.chapter.id !in before }
                    if (fresh.isNotEmpty()) {
                        WindowsPlatform.showNotification(
                            "Dandelion Reader — New Chapters",
                            "${fresh.size} new manga chapter(s) available.",
                        )
                    }
                }
            }
        }
    }
}
