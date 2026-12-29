package app.dandelion.reader.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import app.dandelion.reader.epub.EpubBook
import app.dandelion.reader.epub.InvalidEpub
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.graphics.createBitmap
import androidx.work.*
import app.dandelion.reader.network.*
import app.dandelion.reader.reader.PdfDocumentTools
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import app.dandelion.reader.i18n.tr
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ExecutionException
import kotlin.math.max
import kotlin.math.roundToInt

data class SyncStatus(
    val active: Boolean = false,
    val count: Int = 0,
    val error: String? = null,
    val needsAuthentication: Boolean = false,
    val statusMessage: String? = null,
)

class LibraryRepository(
    private val context: Context,
    val dao: LibraryDao,
    val connections: SecureConnectionStore,
    val preferences: Preferences,
    private val scope: CoroutineScope,
    private val onPdfRemoved: ((String, File) -> Unit)? = null,
    private val academicLookup: AcademicMetadataLookup = AcademicMetadataLookup(),
    private val pdfValidator: PdfValidator = AndroidPdfValidator(),
) {
    private val syncMutex = Mutex()
    private val progressMutex = Mutex()
    private val downloadMutation = Mutex()
    private val academicEnrichSemaphore = Semaphore(3)
    private val downloadOwners = HashMap<String, String>()
    private var refreshJob: Job? = null
    private var coverSyncJob: Job? = null
    private val coversInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val reconcileMutex = Mutex()
    @Volatile private var lastReconcileAt = 0L
    @Volatile private var hasLocalFoldersCache = false
    private val mutableSync = MutableStateFlow(SyncStatus())
    val sync = mutableSync.asStateFlow()
    private val pdfDirectory = File(context.filesDir, "pdfs").apply { mkdirs() }
    private val coverDirectory = File(context.filesDir, "covers").apply { mkdirs() }
    private val work get() = WorkManager.getInstance(context)

    init {
        scope.launch(Dispatchers.IO) {
            hasLocalFoldersCache = runCatching { dao.localFolders().isNotEmpty() }.getOrDefault(false)
        }
    }

    internal fun updateLocalFoldersPresence(present: Boolean) {
        hasLocalFoldersCache = present
    }

    suspend fun connect(address: String, username: String, password: String, allowHttp: Boolean): Connection =
        connect(listOf(RouteDraft(address, allowHttp)), username, password)

    suspend fun testConnection(
        routes: List<RouteDraft>,
        username: String,
        password: String,
    ): String = withContext(Dispatchers.IO) {
        val cleaned = routes.filter { it.address.isNotBlank() }
        require(cleaned.isNotEmpty()) { "Enter your server address." }
        val planned = cleaned.map { draft ->
            val candidates = ServerAddress.candidates(draft.address, draft.allowHttp)
            Triple(draft, candidates, draft.allowHttp && candidates.first().scheme == "http")
        }
        val trimmedUser = username.trim()
        var failure: Exception? = null
        var reachable = 0
        for ((index, entry) in planned.withIndex()) {
            val (_, candidates, allowHttp) = entry
            val client = if (index < planned.lastIndex) TrustedHttp.probeClient else TrustedHttp.baseClient
            for (url in candidates) {
                val tentative = Connection(url.toString(), trimmedUser, password, allowHttp)
                try {
                    OpdsClient(TrustedHttp(tentative, client)).validate()
                    reachable++
                    break
                } catch (e: CancellationException) { throw e }
                catch (e: AuthenticationException) { throw e }
                catch (e: Exception) { if (failure == null) failure = e }
            }
        }
        if (reachable == 0) throw (failure ?: CatalogException("Could not connect to the OPDS catalog."))
        if (planned.size > 1) "Connected ($reachable of ${planned.size} routes reachable)" else "Connection successful"
    }

    suspend fun connect(
        routes: List<RouteDraft>,
        username: String,
        password: String,
        existingId: String? = null,
        name: String = "",
    ): Connection = withContext(Dispatchers.IO) {
        val cleaned = routes.filter { it.address.isNotBlank() }
        require(cleaned.isNotEmpty()) { "Enter your server address." }
        // Validate syntax and per-route HTTP approvals up front so misconfigured backup routes fail loudly.
        val planned = cleaned.map { draft ->
            val candidates = ServerAddress.candidates(draft.address, draft.allowHttp)
            Triple(draft, candidates, draft.allowHttp && candidates.first().scheme == "http")
        }
        val trimmedUser = username.trim()
        val validatedByIndex = HashMap<Int, ServerRoute>()
        var failure: Exception? = null
        for ((index, entry) in planned.withIndex()) {
            val (_, candidates, allowHttp) = entry
            val client = if (validatedByIndex.isNotEmpty() || index < planned.lastIndex) TrustedHttp.probeClient else TrustedHttp.baseClient
            for (url in candidates) {
                val tentative = Connection(url.toString(), trimmedUser, password, allowHttp)
                try {
                    val (validated, _) = OpdsClient(TrustedHttp(tentative, client)).validate()
                    validatedByIndex[index] = ServerRoute(validated.endpoint, allowHttp, validated.searchTemplate)
                    break
                } catch (e: CancellationException) { throw e }
                catch (e: AuthenticationException) { throw e }
                catch (e: Exception) { if (failure == null) failure = e }
            }
        }
        val activeIndex = (planned.indices).firstOrNull { it in validatedByIndex }
            ?: throw (failure ?: CatalogException("Could not connect to the OPDS catalog."))
        val active = validatedByIndex.getValue(activeIndex)
        val finalRoutes = planned.mapIndexed { index, (_, candidates, allowHttp) ->
            validatedByIndex[index] ?: ServerRoute(candidates.first().toString().trimEnd('/'), allowHttp)
        }.distinctBy { it.endpoint }

        val serverId = existingId ?: run {
            val candidateId = stableHash(active.endpoint.trimEnd('/'))
            if (connections.servers.value.any { it.id == candidateId }) java.util.UUID.randomUUID().toString()
            else candidateId
        }
        val connection = Connection(
            endpoint = active.endpoint,
            username = trimmedUser,
            password = password,
            allowHttp = active.allowHttp,
            searchTemplate = active.searchTemplate,
            id = serverId,
            name = name.trim(),
            routes = finalRoutes,
        )
        refreshJob?.cancelAndJoin()
        coverSyncJob?.cancel()
        connections.save(connection)
        connection
    }

    suspend fun selectServer(serverId: String) = withContext(Dispatchers.IO) {
        refreshJob?.cancelAndJoin()
        coverSyncJob?.cancel()
        mutableSync.value = SyncStatus()
        connections.select(serverId)
    }

    suspend fun removeServer(serverId: String) = withContext(Dispatchers.IO) {
        refreshJob?.cancelAndJoin()
        coverSyncJob?.cancel()
        mutableSync.value = SyncStatus()
        val books = dao.books(serverId)
        for (book in books) {
            removeDownload(book.id)
            book.coverPath?.let { File(it).delete() }
            markUnread(book.id)
            dao.deleteBookmarksForBook(book.id)
            dao.deleteHighlightsForBook(book.id)
            dao.deleteDrawingsForBook(book.id)
        }
        dao.deleteShelfCrossRefsForLibrary(serverId)
        dao.deleteShelvesForLibrary(serverId)
        dao.deleteBooksForLibrary(serverId)
        preferences.clearValidator(serverId)
        if (connections.connection.value?.id == serverId) {
            preferences.bookSelectedShelfId(null)
        }
        connections.remove(serverId)
    }

    suspend fun removeAllDownloads(libraryKey: String) = withContext(Dispatchers.IO) {
        val books = dao.books(libraryKey)
        for (book in books) {
            if (dao.download(book.id) != null || pdfFile(book.id).exists()) {
                removeDownload(book.id)
            }
        }
    }

    suspend fun <T> withFailover(connection: Connection, block: suspend (Connection, TrustedHttp) -> T): T {
        val routes = connection.orderedRoutes()
        var lastError: Exception? = null
        for ((index, route) in routes.withIndex()) {
            val routed = connection.withRoute(route)
            val client = if (index < routes.lastIndex) TrustedHttp.failoverClient else TrustedHttp.baseClient
            val http = TrustedHttp(routed, client)
            try {
                val result = block(routed, http)
                if (route.endpoint != connection.endpoint) {
                    connections.updateActiveRoute(connection.id, route)
                }
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val canFailover = index < routes.lastIndex && isFailoverEligible(e)
                if (!canFailover) throw e
                lastError = e
            }
        }
        throw lastError ?: CatalogException("Could not reach any route for this server.")
    }

    private fun isFailoverEligible(error: Exception): Boolean =
        error is IOException &&
            error !is AuthenticationException &&
            error !is InsufficientStorageException &&
            error !is InvalidPdfException &&
            (error !is CatalogException || isTransientCatalogError(error))

    private fun isTransientCatalogError(error: CatalogException): Boolean {
        val msg = error.message.orEmpty()
        return msg.contains("HTTP 502") || msg.contains("HTTP 503") || msg.contains("HTTP 504") ||
            msg.contains("not found", ignoreCase = true) || msg.contains("unreadable", ignoreCase = true)
    }

    @Synchronized fun refresh() = refresh(forceFull = true)

    @Synchronized fun refresh(forceFull: Boolean) {
        if (refreshJob?.isActive == true || mutableSync.value.active) return
        if (connections.connection.value == null && !hasLocalFoldersCache) return
        mutableSync.value = SyncStatus(active = true)
        refreshJob = scope.launch {
            try {
                synchronize(forceFull = forceFull, awaitCovers = false)
            } finally {
                if (mutableSync.value.active) mutableSync.value = SyncStatus()
            }
        }
    }

    private data class CalibreSyncOutcome(
        val count: Int = 0,
        val error: String? = null,
        val needsAuthentication: Boolean = false,
        val coverJob: Job? = null,
    )

    suspend fun synchronize(forceFull: Boolean = true, awaitCovers: Boolean = true) = syncMutex.withLock {
        val connection = connections.connection.value
        val folders = withContext(Dispatchers.IO) { dao.localFolders() }
        hasLocalFoldersCache = folders.isNotEmpty()
        if (connection == null && folders.isEmpty()) {
            if (mutableSync.value.active) mutableSync.value = SyncStatus()
            return@withLock
        }
        mutableSync.value = SyncStatus(active = true)
        try {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val calibreDeferred = if (connection != null) {
                        async { synchronizeCalibreInternal(connection, forceFull) }
                    } else null
                    val foldersDeferred = if (folders.isNotEmpty()) {
                        async {
                            try {
                                Result.success(scanLocalFoldersLocked(folders))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Result.failure<LocalFolderScanSummary>(e)
                            }
                        }
                    } else null

                    val calibreOutcome = calibreDeferred?.await()
                    val folderResult = foldersDeferred?.await()
                    val folderSummary = folderResult?.getOrNull()
                    val folderError = folderResult?.exceptionOrNull()?.let(::userMessage)
                        ?: folderSummary?.folderErrors?.firstOrNull()

                    val totalCount = (calibreOutcome?.count ?: 0) + (folderSummary?.totalMatchedFiles ?: 0)
                    val combinedError = calibreOutcome?.error ?: folderError
                    val needsAuth = calibreOutcome?.needsAuthentication == true

                    mutableSync.value = SyncStatus(
                        active = false,
                        count = totalCount,
                        error = combinedError,
                        needsAuthentication = needsAuth,
                    )
                    if (awaitCovers) calibreOutcome?.coverJob?.join()
                }
            }
        } catch (e: CancellationException) {
            mutableSync.value = SyncStatus()
            throw e
        } catch (e: Exception) {
            mutableSync.value = SyncStatus(error = userMessage(e), needsAuthentication = e is AuthenticationException)
        }
    }

    private suspend fun synchronizeCalibreInternal(
        connection: Connection,
        forceFull: Boolean,
    ): CalibreSyncOutcome {
        val generation = System.currentTimeMillis()
        return try {
            val old = dao.books(connection.libraryKey).associateBy { it.id }
            val prefs = preferences.values.first()
            val validator = if (!forceFull && old.isNotEmpty() && old.values.none { "EPUB" in it.formats && it.epubUrl == null }) prefs.syncValidators[connection.libraryKey] else null
            val covers = ArrayList<BookEntity>()
            var count = 0
            val (routedConnection, http, result) = withFailover(connection) { routed, clientHttp ->
                covers.clear()
                count = 0
                val syncResult = OpdsClient(clientHttp).synchronizeIncremental(generation, validator) { batch ->
                    currentCoroutineContext().ensureActive()
                    val merged = batch.map { book ->
                        val prev = old[book.id]
                        val effectivePublishedAt = when {
                            book.publishedAt > 0L -> book.publishedAt
                            prev != null && prev.publishedAt > 0L -> prev.publishedAt
                            prev != null && prev.seenAt > 0L -> prev.seenAt
                            else -> generation
                        }
                        book.copy(
                            coverPath = prev?.coverPath?.takeIf { File(it).isFile },
                            publishedAt = effectivePublishedAt,
                        )
                    }
                    dao.upsertBooks(merged)
                    count += batch.size
                    mutableSync.value = SyncStatus(active = true, count = count)
                    covers += merged.filter { it.coverUrl != null && it.coverPath != coverFile(it).path }
                }
                Triple(routed, clientHttp, syncResult)
            }
            if (result.notModified) {
                val missingCovers = old.values.filter { it.available && it.coverUrl != null && it.coverPath?.let(::File)?.isFile != true }
                preferences.synced(connection.libraryKey, result.validator)
                val job = scheduleCoverSync(http, missingCovers)
                CalibreSyncOutcome(count = old.size, coverJob = job)
            } else {
                dao.finishSync(connection.libraryKey, generation)
                if (result.shelvesSynced) {
                    val shelfEntities = result.shelves.map { shelf ->
                        BookShelfEntity(
                            libraryKey = connection.libraryKey,
                            id = shelf.id,
                            name = shelf.name,
                            isMagic = shelf.isMagic,
                            sortOrder = shelf.sortOrder,
                        )
                    }
                    val shelfRefs = result.shelves.flatMap { shelf ->
                        shelf.bookIds.map { bookId ->
                            BookShelfCrossRef(
                                libraryKey = connection.libraryKey,
                                shelfId = shelf.id,
                                bookId = bookId,
                            )
                        }
                    }
                    dao.replaceShelvesForLibrary(connection.libraryKey, shelfEntities, shelfRefs)
                    val persistedShelf = preferences.values.first().bookSelectedShelfId
                    if (persistedShelf != null && shelfEntities.none { it.id == persistedShelf }) {
                        preferences.bookSelectedShelfId(null)
                    }
                }
                if (connections.connection.value?.id == connection.id &&
                    (routedConnection.endpoint != connection.endpoint || result.searchTemplate != routedConnection.searchTemplate)
                ) {
                    connections.updateActiveRoute(connection.id, routedConnection.activeRoute.at(routedConnection.endpoint, result.searchTemplate))
                }
                val uniqueCovers = covers.distinctBy { it.id }
                preferences.synced(connection.libraryKey, result.validator)
                val job = scheduleCoverSync(http, uniqueCovers)
                CalibreSyncOutcome(count = count, coverJob = job)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CalibreSyncOutcome(error = userMessage(e), needsAuthentication = e is AuthenticationException)
        }
    }

    private fun scheduleCoverSync(http: TrustedHttp, covers: List<BookEntity>): Job? {
        if (covers.isEmpty()) return null
        val libraryKey = http.connection.libraryKey
        coverSyncJob?.cancel()
        return scope.launch(Dispatchers.IO) {
            // Prioritize books without any cached cover on disk so newly visible titles fill in first.
            val prioritized = covers.sortedBy { if (it.coverPath == null) 0 else 1 }
            val queue = kotlinx.coroutines.channels.Channel<BookEntity>(12)
            coroutineScope {
                repeat(COVER_WORKERS) {
                    launch {
                        for (book in queue) {
                            if (connections.connection.value?.libraryKey != libraryKey) break
                            cacheCover(http, book)
                        }
                    }
                }
                for (book in prioritized) {
                    if (connections.connection.value?.libraryKey != libraryKey) break
                    queue.send(book)
                }
                queue.close()
            }
        }.also { coverSyncJob = it }
    }

    suspend fun searchServer(query: String) = withContext(Dispatchers.IO) {
        val connection = connections.connection.value ?: return@withContext
        withFailover(connection) { _, http ->
            val coversToCache = ArrayList<BookEntity>()
            OpdsClient(http).search(query) { batch ->
                val merged = batch.map { incoming -> dao.book(incoming.id)?.let {
                    incoming.copy(
                        coverPath = it.coverPath?.takeIf { path -> File(path).isFile },
                        seenAt = it.seenAt,
                        publishedAt = incoming.publishedAt.takeIf { ts -> ts > 0L } ?: it.publishedAt,
                    )
                } ?: incoming }
                dao.upsertBooks(merged)
                coversToCache += merged.filter { it.coverUrl != null && it.coverPath == null }
            }
            if (coversToCache.isNotEmpty()) {
                scheduleCoverSync(http, coversToCache.distinctBy { it.id })
            }
        }
    }

    private fun coverFile(book: BookEntity) = File(coverDirectory, "${book.id}-${stableHash(book.revision).take(12)}.webp")

    private suspend fun cacheCover(http: TrustedHttp, book: BookEntity) {
        val rawUrl = book.coverUrl ?: return
        val url = http.connection.rewriteUrlForRoute(rawUrl)
        if (!coversInFlight.add(book.id)) return
        val target = coverFile(book)
        val raw = File(coverDirectory, "${book.id}.incoming")
        val partial = File(coverDirectory, "${book.id}.part")
        try {
            http.get(url, "image/*").consume { response ->
                val body = response.body ?: throw IOException("Empty cover.")
                if (body.contentLength() > 8 * 1024 * 1024) throw IOException("Cover is too large.")
                body.byteStream().use { input -> raw.outputStream().use { output ->
                    var count = 0L
                    val buffer = ByteArray(8192)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n == -1) break
                        count += n
                        if (count > 8 * 1024 * 1024) throw IOException("Cover is too large.")
                        output.write(buffer, 0, n)
                    }
                } }
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(raw.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return
            var sample = 1
            while (maxOf(options.outWidth, options.outHeight) / sample > 1200) sample *= 2
            options.inJustDecodeBounds = false; options.inSampleSize = sample
            val bitmap = BitmapFactory.decodeFile(raw.path, options) ?: return
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            try { partial.outputStream().use { bitmap.compress(format, 88, it) } }
            finally { bitmap.recycle() }
            if (partial.renameTo(target)) {
                dao.setCover(book.id, target.path)
                book.coverPath?.takeIf { it != target.path }?.let { File(it).delete() }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* A missing cover never blocks the catalog. Retry on next synchronization. */ }
        finally { raw.delete(); partial.delete(); coversInFlight.remove(book.id) }
    }

    fun bookFile(id: String, format: BookFormat) = File(pdfDirectory, "${stableHash(id)}.${format.extension}")

    fun pdfFile(id: String) = bookFile(id, BookFormat.PDF)

    // Derive storage paths locally, including when recovering an interrupted promotion.
    private fun storedFile(id: String) = bookFile(id, BookFormat.EPUB).takeIf { it.isFile } ?: pdfFile(id)

    private fun validateBook(file: File) = if (file.extension == "epub") EpubBook.validate(file) else pdfValidator.validate(file)

    fun deletePartialFiles(id: String) {
        for (format in BookFormat.entries) {
            val file = bookFile(id, format)
            PdfDownload.resumablePartialFile(file).delete()
            PdfDownload.resumableMetaFile(file).delete()
        }
    }

    suspend fun localPdf(id: String): File? = withContext(Dispatchers.IO) {
        // Fast path: avoid acquiring downloadMutation when an already-READY local PDF is intact on disk.
        val fastDownload = dao.download(id)
        if (fastDownload != null && fastDownload.state == DownloadEntity.READY) {
            val file = storedFile(id)
            if (fastDownload.path == file.path && file.isFile && file.length() > 0L) {
                return@withContext file
            }
        }
        downloadMutation.withLock { localPdfLocked(id) }
    }

    private suspend fun localPdfLocked(id: String): File? {
        val download = dao.download(id) ?: return null
        val file = storedFile(id)
        return if (download.state == DownloadEntity.READY && download.path == file.path && file.isFile && file.length() > 0) file
        else if (file.isFile && download.active && runCatching { validateBook(file) }.isSuccess) {
            // Recover the narrow crash window between atomic file promotion and the Room commit.
            dao.putDownload(DownloadEntity(id, DownloadEntity.READY, file.length(), file.length(), file.path))
            file
        } else { if (download.state == DownloadEntity.READY) dao.deleteDownload(id); null }
    }

    suspend fun enqueue(book: BookEntity, format: BookFormat = book.defaultFormat) = withContext(Dispatchers.IO) {
        if (format.url(book) == null) return@withContext
        downloadMutation.withLock {
            if (localPdfLocked(book.id) != null) return@withLock
            val existing = dao.download(book.id)
            if (existing?.active != true) dao.putDownload(DownloadEntity(book.id))
            val request = OneTimeWorkRequestBuilder<PdfDownloadWorker>()
                .setInputData(workDataOf("bookId" to book.id, "format" to format.name))
                // CONNECTED requires Android internet validation on modern WorkManager. A LAN-only
                // Calibre server can be reachable without public internet; try the approved server directly.
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, java.util.concurrent.TimeUnit.SECONDS)
                .addTag("pdf-download").build()
            work.enqueueUniqueWork(workName(book.id), ExistingWorkPolicy.KEEP, request).result.awaitResult()
        }
    }

    suspend fun cancelDownload(id: String) = withContext(Dispatchers.IO) {
        if (!id.startsWith("local:")) {
            runCatching { work.cancelUniqueWork(workName(id)).result.awaitResult() }
        }
        downloadMutation.withLock {
            downloadOwners.remove(id)
            deletePartialFiles(id)
            // Keep a successfully promoted file if cancellation raced completion.
            val file = storedFile(id)
            if (file.isFile) dao.putDownload(DownloadEntity(id, DownloadEntity.READY, file.length(), file.length(), file.path))
            else dao.deleteDownload(id)
        }
    }

    suspend fun removeDownload(id: String) = withContext(Dispatchers.IO) {
        cancelDownload(id)
        downloadMutation.withLock {
            deletePartialFiles(id)
            PdfExport.removeStagedShare(context, id)
            val file = storedFile(id)
            onPdfRemoved?.invoke(id, file)
            if (file.exists() && !file.delete()) throw IOException("Could not remove this local book.")
            dao.deleteDownload(id)
            dao.deletePageCache(id)
            dao.deleteCropCache(id)
        }
    }

    suspend fun importLocalPdf(uri: Uri): BookEntity = withContext(Dispatchers.IO) {
        importLocalStream(resolveDisplayName(uri)) { context.contentResolver.openInputStream(uri) }
    }

    private suspend fun importLocalStream(
        displayName: String,
        openInput: () -> InputStream?,
    ): BookEntity = withContext(Dispatchers.IO) {
        val temp = File(pdfDirectory, "import-${java.util.UUID.randomUUID()}.part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            val input = openInput()
                ?: throw IOException("Could not read the selected book.")
            input.use { stream ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = stream.read(buffer)
                        if (n == -1) break
                        if (pdfDirectory.usableSpace < 8L * 1024 * 1024) throw InsufficientStorageException()
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        copied += n
                    }
                    out.fd.sync()
                }
            }
            if (copied < 16L) throw InvalidPdfException("The selected file is not a valid PDF.")
            val isZip = temp.inputStream().use { it.read() == 0x50 && it.read() == 0x4b }
            val format = if (isZip) BookFormat.EPUB else BookFormat.PDF
            if (isZip) EpubBook.validate(temp) else pdfValidator.validate(temp)
            val contentHash = digest.digest().joinToString("") { "%02x".format(it) }
            val bookId = "local:${contentHash.take(24)}"
            val destination = bookFile(bookId, format)
            val existing = dao.book(bookId)
            downloadMutation.withLock {
                if (destination.isFile && destination.length() == copied) {
                    temp.delete()
                } else {
                    destination.delete()
                    if (!temp.renameTo(destination)) throw IOException("Could not save the imported book.")
                }
                dao.putDownload(DownloadEntity(bookId, DownloadEntity.READY, destination.length(), destination.length(), destination.path))
            }
            val epub = if (isZip) EpubBook.open(destination) else null
            try {
                val extracted = if (epub != null) {
                    epub.extractMetadata(displayName)
                } else {
                    PdfDocumentTools.readRichMetadata(destination, displayName, context)
                }
                val title = existing?.title?.takeIf { existing.revision.startsWith("edited:") && it.isNotBlank() }
                    ?: extracted.title
                val authors = existing?.authors?.takeIf { existing.revision.startsWith("edited:") || it.isNotEmpty() }
                    ?: extracted.authors
                val description = existing?.description?.takeIf { it.isNotBlank() } ?: extracted.description
                val tags = existing?.tags?.takeIf { it.isNotEmpty() } ?: extracted.tags
                val series = existing?.series?.takeIf { it.isNotBlank() } ?: extracted.series
                val publisher = existing?.publisher?.takeIf { it.isNotBlank() } ?: extracted.publisher
                val language = existing?.language?.takeIf { it.isNotBlank() } ?: extracted.language
                val isbn = existing?.isbn?.takeIf { it.isNotBlank() } ?: extracted.isbn
                val now = System.currentTimeMillis()
                val publishedAt = extracted.publishedAt.takeIf { it > 0L }
                    ?: existing?.publishedAt?.takeIf { it > 0L }
                    ?: now
                val coverPath = existing?.coverPath?.takeIf { File(it).isFile } ?: if (epub != null) {
                    epub.cover?.let { path -> runCatching {
                        File(coverDirectory, "local-${stableHash(bookId).take(16)}.img").apply { writeBytes(epub.image(path)) }.path
                    }.getOrNull() }
                } else renderLocalCover(bookId, destination)?.path
                val searchText = LocalBookMetadataExtractor.buildSearchText(
                    title = title,
                    authors = authors,
                    tags = tags,
                    series = series,
                    publisher = publisher,
                    isbn = isbn,
                    language = language,
                    description = description,
                    includeLocalToken = true,
                )
                val initialRevision = existing?.revision?.takeIf { it.startsWith("edited:") } ?: contentHash.take(12)
                val entity = BookEntity(
                    id = bookId,
                    libraryKey = LOCAL_LIBRARY_KEY,
                    remoteId = bookId,
                    title = title,
                    authors = authors,
                    description = description,
                    tags = tags,
                    series = series,
                    coverUrl = null,
                    coverPath = coverPath,
                    pdfUrl = null,
                    pdfBytes = if (isZip) 0 else destination.length(),
                    epubBytes = if (isZip) destination.length() else 0,
                    revision = initialRevision,
                    searchText = searchText,
                    seenAt = now,
                    available = true,
                    publishedAt = publishedAt,
                    language = language,
                    publisher = publisher,
                    isbn = isbn,
                    formats = listOf(format.name),
                )
                dao.upsertBooks(listOf(entity))
                if (extracted.hasAcademicIdentifier && !initialRevision.startsWith("edited:")) {
                    scheduleAcademicEnrichment(bookId, initialRevision, extracted, displayName)
                }
                entity
            } finally {
                epub?.close()
            }
        } catch (e: CancellationException) {
            temp.delete()
            throw e
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    private data class ScannedLocalDocument(
        val sourceUri: String,
        val displayName: String,
        val relativePath: String,
        val fileSize: Long,
        val lastModified: Long,
        val openInput: () -> InputStream?,
    )

    suspend fun addLocalFolder(treeUri: Uri): Pair<LocalFolderEntity, LocalFolderScanSummary> = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            if (treeUri.scheme.equals("content", ignoreCase = true)) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            val normalizedUri = normalizeFolderUri(treeUri)
            val folderId = stableHash("$LOCAL_FOLDER_SCOPE_BOOKS|$normalizedUri")
            val existing = dao.localFolder(folderId)
            val queriedName = queryFolderDisplayName(treeUri)
            val (displayName, pathLabel) = LocalFolderSupport.describeTreeUri(normalizedUri, queriedName)
            val now = System.currentTimeMillis()
            val folder = LocalFolderEntity(
                id = folderId,
                uri = normalizedUri,
                displayName = displayName,
                pathLabel = pathLabel,
                addedAt = existing?.addedAt ?: now,
                lastScannedAt = existing?.lastScannedAt ?: 0L,
                bookCount = existing?.bookCount ?: 0,
                lastError = null,
                scope = LOCAL_FOLDER_SCOPE_BOOKS,
            )
            dao.upsertLocalFolder(folder)
            hasLocalFoldersCache = true
            mutableSync.value = SyncStatus(
                active = true,
                statusMessage = tr("Scanning \"$displayName\"…", "Escaneando \"$displayName\"…"),
            )
            try {
                val summary = scanLocalFoldersLocked(listOf(folder))
                val updated = dao.localFolder(folderId) ?: folder
                mutableSync.value = SyncStatus(active = false, count = summary.totalMatchedFiles)
                updated to summary
            } catch (e: CancellationException) {
                mutableSync.value = SyncStatus()
                throw e
            } catch (e: Exception) {
                mutableSync.value = SyncStatus(error = userMessage(e))
                throw e
            }
        }
    }

    suspend fun scanLocalFolders(): LocalFolderScanSummary = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val folders = dao.localFolders()
            hasLocalFoldersCache = folders.isNotEmpty()
            if (folders.isEmpty()) return@withContext LocalFolderScanSummary()
            mutableSync.value = SyncStatus(
                active = true,
                statusMessage = tr("Scanning local folders…", "Escaneando carpetas locales…"),
            )
            try {
                val summary = scanLocalFoldersLocked(folders)
                mutableSync.value = SyncStatus(
                    active = false,
                    count = summary.totalMatchedFiles,
                    error = summary.folderErrors.firstOrNull(),
                )
                summary
            } catch (e: CancellationException) {
                mutableSync.value = SyncStatus()
                throw e
            } catch (e: Exception) {
                mutableSync.value = SyncStatus(error = userMessage(e))
                throw e
            }
        }
    }

    suspend fun removeLocalFolder(folderId: String) = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val folder = dao.localFolder(folderId) ?: return@withContext
            val entries = dao.localFolderEntries(folderId)
            if (folder.uri.startsWith("content://", ignoreCase = true)) {
                runCatching {
                    context.contentResolver.releasePersistableUriPermission(
                        Uri.parse(folder.uri),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            dao.deleteLocalFolderEntries(folderId)
            dao.deleteLocalFolder(folderId)
            hasLocalFoldersCache = dao.localFolders().isNotEmpty()
            val candidateBookIds = entries.map { it.bookId }.distinct()
            for (bookId in candidateBookIds) {
                if (dao.localFolderEntryCountForBook(bookId) == 0) {
                    removeFolderOrphanBook(bookId)
                }
            }
        }
    }

    private suspend fun scanLocalFoldersLocked(folders: List<LocalFolderEntity>): LocalFolderScanSummary {
        var total = LocalFolderScanSummary()
        for (folder in folders) {
            currentCoroutineContext().ensureActive()
            total += scanSingleLocalFolder(folder)
        }
        return total
    }

    private suspend fun scanSingleLocalFolder(folder: LocalFolderEntity): LocalFolderScanSummary {
        val scanGen = System.currentTimeMillis()
        val discovered = try {
            enumerateLocalFolder(Uri.parse(folder.uri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val errMsg = e.message?.takeIf { it.isNotBlank() }
                ?: tr("Could not read folder \"${folder.displayName}\".", "No se pudo leer la carpeta \"${folder.displayName}\".")
            dao.upsertLocalFolder(folder.copy(lastError = errMsg))
            return LocalFolderScanSummary(foldersScanned = 1, folderErrors = listOf(errMsg))
        }

        val existingBySource = dao.localFolderEntries(folder.id).associateBy { it.sourceUri }
        val existingLocalBookIds = dao.books(LOCAL_LIBRARY_KEY).mapTo(HashSet()) { it.id }
        val seenSources = HashSet<String>(discovered.size)
        val activeBookIds = HashSet<String>(discovered.size)
        var added = 0
        var updated = 0
        var skippedInvalid = 0

        for (doc in discovered) {
            currentCoroutineContext().ensureActive()
            seenSources += doc.sourceUri
            val prev = existingBySource[doc.sourceUri]
            val unchanged = prev != null &&
                doc.fileSize > 0L &&
                prev.fileSize == doc.fileSize &&
                prev.lastModified > 0L &&
                prev.lastModified == doc.lastModified &&
                dao.book(prev.bookId) != null &&
                localPdf(prev.bookId) != null
            if (unchanged) {
                if (prev.relativePath != doc.relativePath) {
                    dao.upsertLocalFolderEntry(prev.copy(relativePath = doc.relativePath, scannedAt = scanGen))
                }
                activeBookIds += prev.bookId
                continue
            }

            try {
                val existedBySourceBefore = prev != null
                val cleanedName = cleanDisplayName(doc.displayName)
                val imported = importLocalStream(cleanedName, doc.openInput)
                if (existingLocalBookIds.add(imported.id)) {
                    added++
                } else if (existedBySourceBefore) {
                    updated++
                }
                dao.upsertLocalFolderEntry(
                    LocalFolderEntryEntity(
                        folderId = folder.id,
                        sourceUri = doc.sourceUri,
                        bookId = imported.id,
                        relativePath = doc.relativePath,
                        fileSize = doc.fileSize,
                        lastModified = doc.lastModified,
                        scannedAt = scanGen,
                    ),
                )
                activeBookIds += imported.id
                if (prev != null && prev.bookId != imported.id && dao.localFolderEntryCountForBook(prev.bookId) == 0) {
                    removeFolderOrphanBook(prev.bookId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                skippedInvalid++
            }
        }

        var removed = 0
        for ((sourceUri, stale) in existingBySource) {
            if (sourceUri !in seenSources) {
                dao.deleteLocalFolderEntry(folder.id, sourceUri)
                if (dao.localFolderEntryCountForBook(stale.bookId) == 0) {
                    removeFolderOrphanBook(stale.bookId)
                    removed++
                }
            }
        }

        dao.upsertLocalFolder(
            folder.copy(
                lastScannedAt = scanGen,
                bookCount = activeBookIds.size,
                lastError = null,
            ),
        )
        return LocalFolderScanSummary(
            foldersScanned = 1,
            booksAdded = added,
            booksUpdated = updated,
            booksRemoved = removed,
            totalMatchedFiles = activeBookIds.size,
            skippedInvalid = skippedInvalid,
        )
    }

    /**
     * Removes a folder-indexed book and its app-private cached copy while preserving reading
     * progress, bookmarks, highlights, and drawings so moving the file retains reading state.
     */
    private suspend fun removeFolderOrphanBook(bookId: String) {
        val book = dao.book(bookId) ?: return
        if (!book.isLocal) return
        removeDownload(bookId)
        book.coverPath?.let { File(it).delete() }
        dao.deleteBook(bookId)
    }

    private fun normalizeFolderUri(uri: Uri): String {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: return uri.toString()
            val canonical = runCatching { File(path).canonicalFile }.getOrDefault(File(path))
            return Uri.fromFile(canonical).toString()
        }
        return uri.toString()
    }

    private fun queryFolderDisplayName(treeUri: Uri): String? {
        if (treeUri.scheme.equals("file", ignoreCase = true)) {
            return treeUri.path?.let { File(it).name }?.takeIf { it.isNotBlank() }
        }
        return runCatching {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            context.contentResolver.query(
                rootDocUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun enumerateLocalFolder(treeUri: Uri): List<ScannedLocalDocument> {
        if (treeUri.scheme.equals("file", ignoreCase = true)) {
            val rootPath = treeUri.path ?: throw IOException(tr("Invalid folder path.", "Ruta de carpeta no válida."))
            return enumerateFilesystemFolder(File(rootPath))
        }
        return enumerateSafDocumentTree(treeUri)
    }

    private fun enumerateFilesystemFolder(rootDir: File): List<ScannedLocalDocument> {
        if (!rootDir.isDirectory || !rootDir.canRead()) {
            throw IOException(tr("Folder is no longer accessible.", "La carpeta ya no está accesible."))
        }
        val results = ArrayList<ScannedLocalDocument>()
        val visitedDirs = HashSet<String>()
        val queue = ArrayDeque<Triple<File, String, Int>>()
        val canonicalRoot = runCatching { rootDir.canonicalFile }.getOrDefault(rootDir)
        visitedDirs += canonicalRoot.path
        queue.addLast(Triple(canonicalRoot, "", 0))

        while (queue.isNotEmpty() && results.size < LocalFolderSupport.MAX_FILES_PER_FOLDER) {
            val (dir, relPrefix, depth) = queue.removeFirst()
            val children = dir.listFiles()?.sortedBy { it.name.lowercase() } ?: continue
            for (child in children) {
                if (results.size >= LocalFolderSupport.MAX_FILES_PER_FOLDER) break
                if (child.isDirectory) {
                    if (depth >= LocalFolderSupport.MAX_SCAN_DEPTH) continue
                    if (LocalFolderSupport.shouldSkipDirectoryName(child.name)) continue
                    val canonicalChild = runCatching { child.canonicalFile }.getOrNull() ?: continue
                    if (visitedDirs.add(canonicalChild.path)) {
                        val childRel = LocalFolderSupport.normalizeRelativePath(relPrefix, child.name)
                        queue.addLast(Triple(canonicalChild, childRel, depth + 1))
                    }
                } else if (child.isFile) {
                    if (!LocalFolderSupport.isSupportedBookFileName(child.name)) continue
                    val canonicalFile = runCatching { child.canonicalFile }.getOrDefault(child)
                    val childRel = LocalFolderSupport.normalizeRelativePath(relPrefix, child.name)
                    results += ScannedLocalDocument(
                        sourceUri = Uri.fromFile(canonicalFile).toString(),
                        displayName = child.name,
                        relativePath = childRel,
                        fileSize = canonicalFile.length(),
                        lastModified = canonicalFile.lastModified(),
                        openInput = { canonicalFile.inputStream() },
                    )
                }
            }
        }
        return results
    }

    private fun enumerateSafDocumentTree(treeUri: Uri): List<ScannedLocalDocument> {
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (_: Exception) {
            throw IOException(tr("Invalid folder permission.", "Permiso de carpeta no válido."))
        }
        val resolver = context.contentResolver
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        try {
            val probe = resolver.query(
                rootDocUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null,
                null,
                null,
            )
            if (probe == null) {
                throw IOException(tr("Folder is no longer accessible.", "La carpeta ya no está accesible."))
            }
            probe.use { cursor ->
                if (!cursor.moveToFirst()) {
                    throw IOException(tr("Folder is no longer accessible.", "La carpeta ya no está accesible."))
                }
            }
        } catch (se: SecurityException) {
            throw IOException(
                tr(
                    "Folder permission expired. Remove and re-add the folder.",
                    "El permiso de la carpeta ha caducado. Quita la carpeta y vuelve a añadirla.",
                ),
                se,
            )
        }

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val results = ArrayList<ScannedLocalDocument>()
        val visitedIds = HashSet<String>().apply { add(rootDocId) }
        val queue = ArrayDeque<Triple<String, String, Int>>()
        queue.addLast(Triple(rootDocId, "", 0))

        while (queue.isNotEmpty() && results.size < LocalFolderSupport.MAX_FILES_PER_FOLDER) {
            val (dirDocId, relPrefix, depth) = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
            val cursor = try {
                resolver.query(childrenUri, projection, null, null, null)
            } catch (se: SecurityException) {
                if (dirDocId == rootDocId) {
                    throw IOException(
                        tr(
                            "Folder permission expired. Remove and re-add the folder.",
                            "El permiso de la carpeta ha caducado. Quita la carpeta y vuelve a añadirla.",
                        ),
                        se,
                    )
                }
                null
            } catch (_: Exception) {
                null
            } ?: continue

            cursor.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (c.moveToNext() && results.size < LocalFolderSupport.MAX_FILES_PER_FOLDER) {
                    val childId = if (idIdx >= 0) c.getString(idIdx) else null
                    val childName = if (nameIdx >= 0) c.getString(nameIdx) else null
                    val mime = if (mimeIdx >= 0) c.getString(mimeIdx) else null
                    val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else 0L
                    val lastMod = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                    if (childId.isNullOrBlank() || childName.isNullOrBlank()) continue
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth >= LocalFolderSupport.MAX_SCAN_DEPTH) continue
                        if (LocalFolderSupport.shouldSkipDirectoryName(childName)) continue
                        if (visitedIds.add(childId)) {
                            val childRel = LocalFolderSupport.normalizeRelativePath(relPrefix, childName)
                            queue.addLast(Triple(childId, childRel, depth + 1))
                        }
                    } else if (LocalFolderSupport.isSupportedBookFileName(childName, mime)) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val childRel = LocalFolderSupport.normalizeRelativePath(relPrefix, childName)
                        results += ScannedLocalDocument(
                            sourceUri = docUri.toString(),
                            displayName = childName,
                            relativePath = childRel,
                            fileSize = size,
                            lastModified = lastMod,
                            openInput = { resolver.openInputStream(docUri) },
                        )
                    }
                }
            }
        }
        results.sortBy { it.relativePath.lowercase() }
        return results
    }

    private fun scheduleAcademicEnrichment(
        bookId: String,
        expectedRevision: String,
        localMeta: ExtractedBookMetadata,
        fallbackFileName: String,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val enriched = academicEnrichSemaphore.withPermit {
                    runCatching { academicLookup.enrich(localMeta, fallbackFileName) }.getOrNull()
                } ?: return@launch
                val current = dao.book(bookId) ?: return@launch
                if (current.revision != expectedRevision || current.revision.startsWith("edited:")) return@launch
                val effectivePublishedAt = enriched.publishedAt.takeIf { it > 0L } ?: current.publishedAt
                val searchText = LocalBookMetadataExtractor.buildSearchText(
                    title = enriched.title,
                    authors = enriched.authors,
                    tags = enriched.tags,
                    series = enriched.series,
                    publisher = enriched.publisher,
                    isbn = enriched.isbn,
                    language = enriched.language,
                    description = enriched.description,
                    includeLocalToken = true,
                )
                dao.updateLocalBookFullMetadata(
                    id = bookId,
                    title = enriched.title,
                    authors = enriched.authors,
                    series = enriched.series,
                    tags = enriched.tags,
                    description = enriched.description,
                    publisher = enriched.publisher,
                    language = enriched.language,
                    isbn = enriched.isbn,
                    publishedAt = effectivePublishedAt,
                    revision = "${expectedRevision.take(12)}-enriched",
                    searchText = searchText,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort enrichment never crashes background teardown.
            }
        }
    }

    suspend fun refreshLocalBookMetadata(id: String): BookEntity? = withContext(Dispatchers.IO) {
        val current = dao.book(id) ?: return@withContext null
        if (!current.isLocal) return@withContext current
        val file = localPdf(id) ?: return@withContext null
        val isEpub = BookFormat.fromPath(file.path) == BookFormat.EPUB
        val fallbackName = current.title.ifBlank { file.name }
        val localExtracted = if (isEpub) {
            EpubBook.open(file).use { it.extractMetadata(fallbackName) }
        } else {
            PdfDocumentTools.readRichMetadata(file, fallbackName, context)
        }
        val finalMeta = if (localExtracted.hasAcademicIdentifier) {
            runCatching { academicLookup.enrich(localExtracted, fallbackName) }.getOrNull() ?: localExtracted
        } else {
            localExtracted
        }
        val nextCover = if (isEpub) {
            EpubBook.open(file).use { epub ->
                epub.cover?.let { path ->
                    runCatching {
                        File(coverDirectory, "local-${stableHash(id).take(16)}.img").apply { writeBytes(epub.image(path)) }.path
                    }.getOrNull()
                }
            }
        } else {
            renderLocalCover(id, file)?.path
        }
        val effectivePublishedAt = finalMeta.publishedAt.takeIf { it > 0L } ?: current.publishedAt
        val nextRevision = "refreshed:${System.currentTimeMillis()}"
        val searchText = LocalBookMetadataExtractor.buildSearchText(
            title = finalMeta.title,
            authors = finalMeta.authors,
            tags = finalMeta.tags,
            series = finalMeta.series,
            publisher = finalMeta.publisher,
            isbn = finalMeta.isbn,
            language = finalMeta.language,
            description = finalMeta.description,
            includeLocalToken = true,
        )
        dao.updateLocalBookFullMetadata(
            id = id,
            title = finalMeta.title,
            authors = finalMeta.authors,
            series = finalMeta.series,
            tags = finalMeta.tags,
            description = finalMeta.description,
            publisher = finalMeta.publisher,
            language = finalMeta.language,
            isbn = finalMeta.isbn,
            publishedAt = effectivePublishedAt,
            revision = nextRevision,
            searchText = searchText,
        )
        if (nextCover != current.coverPath) {
            dao.setCover(id, nextCover)
        }
        dao.book(id)
    }

    suspend fun updateLocalBookMetadata(
        id: String,
        title: String,
        authors: List<String>,
        series: String,
        tags: List<String>,
        description: String,
        publisher: String? = null,
    ) = withContext(Dispatchers.IO) {
        val current = dao.book(id)
        val cleanTitle = title.trim().ifBlank { "Untitled" }
        val cleanAuthors = authors.map { it.trim() }.filter { it.isNotBlank() }
        val cleanSeries = series.trim()
        val cleanTags = tags.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val cleanDescription = description.trim()
        val cleanPublisher = (publisher ?: current?.publisher.orEmpty()).trim()
        val language = current?.language.orEmpty()
        val isbn = current?.isbn.orEmpty()
        val publishedAt = current?.publishedAt ?: 0L
        val searchText = LocalBookMetadataExtractor.buildSearchText(
            title = cleanTitle,
            authors = cleanAuthors,
            tags = cleanTags,
            series = cleanSeries,
            publisher = cleanPublisher,
            isbn = isbn,
            language = language,
            description = cleanDescription,
            includeLocalToken = true,
        )
        dao.updateLocalBookFullMetadata(
            id = id,
            title = cleanTitle,
            authors = cleanAuthors,
            series = cleanSeries,
            tags = cleanTags,
            description = cleanDescription,
            publisher = cleanPublisher,
            language = language,
            isbn = isbn,
            publishedAt = publishedAt,
            revision = "edited:${System.currentTimeMillis()}",
            searchText = searchText,
        )
    }

    suspend fun removeLocalBook(id: String) = withContext(Dispatchers.IO) {
        val book = dao.book(id) ?: return@withContext
        val affectedFolderIds = dao.localFolderEntriesForBook(id).map { it.folderId }.distinct()
        dao.deleteLocalFolderEntriesForBook(id)
        for (folderId in affectedFolderIds) {
            val folder = dao.localFolder(folderId) ?: continue
            val remaining = dao.localFolderEntries(folderId).map { it.bookId }.distinct().size
            dao.upsertLocalFolder(folder.copy(bookCount = remaining))
        }
        removeDownload(id)
        book.coverPath?.let { File(it).delete() }
        markUnread(id)
        dao.deleteBookmarksForBook(id)
        dao.deleteHighlightsForBook(id)
        dao.deleteDrawingsForBook(id)
        dao.deleteBook(id)
    }

    suspend fun annotationSummary(bookId: String): BookAnnotationSummary = withContext(Dispatchers.IO) {
        val highlights = dao.highlights(bookId)
        val drawings = dao.drawings(bookId)
        BookAnnotationSummary(
            highlightCount = highlights.size,
            commentCount = highlights.count { it.comment.isNotBlank() },
            drawingCount = drawings.size,
        )
    }

    /**
     * Prepares a temporary annotated copy of [source] (PDF or EPUB) with comments, highlights,
     * and drawings embedded, or returns [source] directly when [includeAnnotations] is false
     * or the book has no saved annotations. Caller should delete the returned file if it differs
     * from [source].
     */
    suspend fun prepareBookForExport(
        bookId: String,
        source: File,
        includeAnnotations: Boolean,
    ): File = withContext(Dispatchers.IO) {
        if (!includeAnnotations) return@withContext source
        val highlights = dao.highlights(bookId)
        val drawings = dao.drawings(bookId)
        if (highlights.isEmpty() && drawings.isEmpty()) return@withContext source
        val format = BookFormat.fromPath(source.path)
        val exportCache = File(context.cacheDir, "annotated-export").apply { mkdirs() }
        val tmpOut = File(exportCache, "${stableHash(bookId).take(12)}-${System.nanoTime()}.${format.extension}")
        try {
            if (format == BookFormat.EPUB) {
                app.dandelion.reader.epub.EpubAnnotationExporter.exportAnnotated(
                    sourceEpub = source,
                    outputFile = tmpOut,
                    highlights = highlights,
                    drawings = drawings,
                )
            } else {
                PdfAnnotationExporter.exportAnnotated(
                    context = context,
                    sourcePdf = source,
                    outputFile = tmpOut,
                    highlights = highlights,
                    drawings = drawings,
                )
            }
            tmpOut
        } catch (e: Throwable) {
            tmpOut.delete()
            throw e
        }
    }

    private fun cleanDisplayName(raw: String): String =
        raw.replace(Regex("(?i)[.](pdf|epub)$"), "").replace('_', ' ').trim().ifBlank { "Imported book" }

    private fun resolveDisplayName(uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        val raw = queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Imported book"
        return cleanDisplayName(raw)
    }

    private fun renderLocalCover(bookId: String, pdf: File): File? = runCatching {
        val target = File(coverDirectory, "local-${stableHash(bookId).take(16)}.webp")
        val partial = File(coverDirectory, "local-${stableHash(bookId).take(16)}.part")
        val descriptor = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
        var wrote = false
        renderer.use { r ->
            if (r.pageCount <= 0) return null
            r.openPage(0).use { page ->
                val renderMaxSide = 1200f
                val scale = (renderMaxSide / max(page.width, page.height).coerceAtLeast(1)).coerceIn(0.2f, 3.5f)
                val w = (page.width * scale).roundToInt().coerceAtLeast(1)
                val h = (page.height * scale).roundToInt().coerceAtLeast(1)
                val rendered = createBitmap(w, h)
                try {
                    rendered.eraseColor(Color.WHITE)
                    page.render(rendered, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val pixels = IntArray(w * h)
                    rendered.getPixels(pixels, 0, w, 0, 0, w, h)
                    val analysis = LocalCoverFraming.analyze(w, h, pixels)
                    if (analysis.isBlankPage) return@use

                    val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                    val output: Bitmap = if (analysis.isWhitePaperDocument) {
                        val dstW = LocalCoverFraming.COVER_WIDTH
                        val dstH = LocalCoverFraming.COVER_HEIGHT
                        val rect = LocalCoverFraming.computePaperFrame(w, h, analysis, dstW, dstH)
                        val framed = createBitmap(dstW, dstH)
                        framed.eraseColor(Color.WHITE)
                        val canvas = android.graphics.Canvas(framed)
                        val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
                        val srcRect = android.graphics.Rect(rect.srcLeft, rect.srcTop, rect.srcLeft + rect.srcWidth, rect.srcTop + rect.srcHeight)
                        val dstRect = android.graphics.Rect(rect.dstLeft, rect.dstTop, rect.dstLeft + rect.dstWidth, rect.dstTop + rect.dstHeight)
                        canvas.drawBitmap(rendered, srcRect, dstRect, paint)
                        val outPx = IntArray(dstW * dstH)
                        framed.getPixels(outPx, 0, dstW, 0, 0, dstW, dstH)
                        for (i in outPx.indices) {
                            outPx[i] = LocalCoverFraming.tintPixelToArchivalPaper(outPx[i])
                        }
                        framed.setPixels(outPx, 0, dstW, 0, 0, dstW, dstH)
                        framed
                    } else {
                        val outScale = (720f / max(w, h)).coerceAtMost(1f)
                        val outW = (w * outScale).roundToInt().coerceAtLeast(1)
                        val outH = (h * outScale).roundToInt().coerceAtLeast(1)
                        if (outW == w && outH == h) rendered
                        else Bitmap.createScaledBitmap(rendered, outW, outH, true)
                    }
                    try {
                        partial.outputStream().use { output.compress(format, 90, it) }
                        wrote = true
                    } finally {
                        if (output !== rendered) output.recycle()
                    }
                } finally {
                    rendered.recycle()
                }
            }
        }
        if (wrote && partial.renameTo(target)) target else { partial.delete(); null }
    }.getOrNull()

    suspend fun saveReadingSession(session: ReadingSessionEntity): Long = withContext(Dispatchers.IO) {
        dao.upsertSession(session)
    }

    suspend fun clearReadingHistory() = withContext(Dispatchers.IO) {
        dao.clearSessions()
    }

    suspend fun commitPdf(id: String, owner: String, partial: File, destination: File) = downloadMutation.withLock {
        currentCoroutineContext().ensureActive()
        if (downloadOwners[id] != owner || dao.download(id)?.state != DownloadEntity.RUNNING) throw CancellationException("Download cancelled")
        if (!partial.renameTo(destination)) throw IOException("Could not store the downloaded book.")
        PdfDownload.resumableMetaFile(destination).delete()
        dao.putDownload(DownloadEntity(id, DownloadEntity.READY, destination.length(), destination.length(), destination.path))
        downloadOwners.remove(id)
    }

    suspend fun beginDownload(id: String, owner: String) = downloadMutation.withLock {
        currentCoroutineContext().ensureActive()
        if (dao.download(id)?.active != true) throw CancellationException("Download cancelled")
        downloadOwners[id] = owner
        val existing = dao.download(id)
        dao.putDownload(DownloadEntity(id, DownloadEntity.RUNNING, existing?.bytes ?: 0, existing?.total ?: 0))
    }

    suspend fun downloadProgress(id: String, owner: String, bytes: Long, total: Long) = downloadMutation.withLock {
        currentCoroutineContext().ensureActive()
        if (downloadOwners[id] != owner || dao.download(id)?.state != DownloadEntity.RUNNING) throw CancellationException("Download cancelled")
        dao.putDownload(DownloadEntity(id, DownloadEntity.RUNNING, bytes, total))
    }

    suspend fun cleanupCancelledDownload(id: String, owner: String) = downloadMutation.withLock {
        if (downloadOwners[id] != owner) return@withLock
        downloadOwners.remove(id)
        if (dao.download(id)?.active == true) {
            val file = storedFile(id)
            if (file.isFile) dao.putDownload(DownloadEntity(id, DownloadEntity.READY, file.length(), file.length(), file.path))
            else dao.deleteDownload(id)
        }
    }

    suspend fun failDownload(id: String, owner: String, record: DownloadEntity) = downloadMutation.withLock {
        if (downloadOwners[id] == owner) {
            downloadOwners.remove(id)
            dao.putDownload(record)
        }
    }

    suspend fun reconcileDownloads(force: Boolean = false) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && lastReconcileAt > 0L && now - lastReconcileAt < 60_000L) return@withContext
        if (!reconcileMutex.tryLock()) return@withContext
        try {
            if (!force && lastReconcileAt > 0L && System.currentTimeMillis() - lastReconcileAt < 60_000L) return@withContext
            reconcileDownloadsInternal()
            lastReconcileAt = System.currentTimeMillis()
        } finally {
            reconcileMutex.unlock()
        }
    }

    private suspend fun reconcileDownloadsInternal() {
        pdfDirectory.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { partial ->
            val meta = File(partial.path + ".meta")
            val owner = PdfDownload.readOwner(meta)
                ?: runCatching { java.util.UUID.fromString(partial.name.removeSuffix(".part").substringAfterLast('.')) }.getOrNull()
            // Keep resumable partials owned by unfinished/enqueued WorkManager work; clean finished orphans.
            if (owner == null || work.getWorkInfoById(owner).awaitResult()?.state?.isFinished != false) {
                partial.delete()
                meta.delete()
            }
        }
        pdfDirectory.listFiles()?.filter { it.name.endsWith(".part.meta") }?.forEach { meta ->
            val partial = File(meta.path.removeSuffix(".meta"))
            if (!partial.isFile) meta.delete()
        }
        coverDirectory.listFiles()?.filter { it.name.endsWith(".incoming") || it.name.endsWith(".part") }?.forEach { temp ->
            val bookId = temp.name.substringBeforeLast('.')
            if (bookId !in coversInFlight) temp.delete()
        }
        for (snapshot in dao.downloads()) {
            downloadMutation.withLock {
                val download = dao.download(snapshot.bookId) ?: return@withLock
                val file = storedFile(download.bookId)
                if (download.state == DownloadEntity.READY) {
                    if (!file.isFile) dao.deleteDownload(download.bookId)
                    else if (file.length() != download.bytes || runCatching { if (file.extension == "epub") EpubBook.open(file) else PdfIntegrity.check(file) }.isFailure) {
                        file.delete()
                        dao.putDownload(download.copy(state = DownloadEntity.FAILED, path = null, error = "The saved book is damaged. Download it again."))
                    }
                } else if (download.active && download.bookId !in downloadOwners) {
                    val infos = work.getWorkInfosForUniqueWork(workName(download.bookId)).awaitResult()
                    if (infos.none { !it.state.isFinished }) {
                        deletePartialFiles(download.bookId)
                        if (file.isFile) {
                            val valid = runCatching { validateBook(file) }.isSuccess
                            if (valid) dao.putDownload(download.copy(state = DownloadEntity.READY, bytes = file.length(), total = file.length(), path = file.path, error = null))
                            else { file.delete(); dao.putDownload(download.copy(state = DownloadEntity.FAILED, path = null, error = "The book is damaged. Download it again.")) }
                        } else dao.putDownload(download.copy(state = DownloadEntity.FAILED, path = null, error = "Download interrupted. Tap to retry."))
                    }
                }
            }
        }
    }

    fun saveProgress(progress: ReadingProgress) {
        scope.launch { progressMutex.withLock { dao.saveProgress(progress) } }
    }

    suspend fun markUnread(id: String) = progressMutex.withLock { dao.markUnread(id) }

    suspend fun invalidatePdf(id: String) = downloadMutation.withLock {
        val old = dao.download(id) ?: return@withLock
        if (!old.active) {
            deletePartialFiles(id)
            val file = storedFile(id)
            onPdfRemoved?.invoke(id, file)
            file.delete()
            dao.deletePageCache(id)
            dao.deleteCropCache(id)
            dao.putDownload(old.copy(state = DownloadEntity.FAILED, path = null, error = "The saved book could not be opened. Download it again."))
        }
    }

    companion object {
        private const val COVER_WORKERS = 6
        fun workName(id: String) = "pdf-${stableHash(id)}"
        fun userMessage(error: Throwable): String = when (error) {
            is AuthenticationException -> tr("Check your username and password.", "Comprueba tu nombre de usuario y contraseña.")
            is SecurityException -> tr("This PDF is password-protected.", "Este PDF está protegido con contraseña.")
            is InsufficientStorageException -> tr("Not enough storage for this PDF.", "No hay suficiente almacenamiento para este PDF.")
            is InvalidEpub -> tr("Invalid, encrypted or unsupported EPUB.", "EPUB no válido, cifrado o incompatible.")
            is InvalidPdfException -> tr("The server returned an incomplete or invalid PDF. Try downloading it again.", "El servidor ha devuelto un PDF incompleto o no válido. Prueba a descargarlo de nuevo.")
            is javax.net.ssl.SSLException -> tr("The server's TLS certificate could not be verified.", "No se pudo verificar el certificado TLS del servidor.")
            is java.net.UnknownHostException -> tr("Server not found. Check the address and your network.", "No se ha encontrado el servidor. Comprueba la dirección y tu conexión.")
            is java.net.SocketTimeoutException -> tr("The server took too long to respond. Try again.", "El servidor tardó demasiado en responder. Inténtalo de nuevo.")
            is CatalogException, is IllegalArgumentException -> error.message ?: tr("Could not read the catalog.", "No se pudo leer el catálogo.")
            is java.io.IOException -> if (error.message?.contains("space", true) == true || error.message?.contains("storage", true) == true)
                tr("Not enough storage for this PDF.", "No hay suficiente almacenamiento para este PDF.")
            else tr("Connection interrupted. Your saved books are still available.", "Conexión interrumpida. Tus libros guardados siguen disponibles.")
            else -> tr("Something went wrong. Try again.", "Algo ha salido mal. Inténtalo de nuevo.")
        }
    }
}

private suspend fun <T> com.google.common.util.concurrent.ListenableFuture<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addListener({
        if (!continuation.isActive) return@addListener
        try { continuation.resumeWith(Result.success(get())) }
        catch (e: ExecutionException) { continuation.resumeWith(Result.failure(e.cause ?: e)) }
        catch (e: Exception) { continuation.resumeWith(Result.failure(e)) }
    }, java.util.concurrent.Executor { it.run() })
}
