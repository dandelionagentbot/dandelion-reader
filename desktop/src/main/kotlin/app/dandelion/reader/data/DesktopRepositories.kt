package app.dandelion.reader.data

import app.dandelion.reader.desktop.DesktopPaths
import app.dandelion.reader.desktop.WindowsPlatform
import app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID
import app.dandelion.reader.localmanga.LocalExtensionRepo
import app.dandelion.reader.localmanga.LocalMangaEngine
import app.dandelion.reader.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.apache.pdfbox.Loader
import app.dandelion.reader.epub.EpubBook
import org.apache.pdfbox.io.MemoryUsageSetting
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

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
        return Loader.loadPDF(file, MemoryUsageSetting.setupMixed(16L * 1024L * 1024L).streamCache).use { doc ->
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
    private val covers: DesktopCovers = DesktopCovers(paths, db),
    private val academicLookup: AcademicMetadataLookup = AcademicMetadataLookup(),
) {
    private val syncMutex = Mutex()
    private val academicEnrichSemaphore = Semaphore(3)
    private val downloadMutexes = ConcurrentHashMap<String, Mutex>()
    private val activeDownloadJobs = ConcurrentHashMap<String, Job>()
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()
    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()
    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage: StateFlow<String?> = _syncMessage.asStateFlow()

    fun clearSyncMessage() {
        _syncMessage.value = null
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val books: Flow<List<LibraryBook>> = connections.connection
        .flatMapLatest { conn -> db.observeBooks(conn?.libraryKey) }

    @OptIn(ExperimentalCoroutinesApi::class)
    val shelves: Flow<List<BookShelfEntity>> = connections.connection
        .flatMapLatest { conn -> db.observeBookShelves(conn?.libraryKey) }

    @OptIn(ExperimentalCoroutinesApi::class)
    val shelfCrossRefs: Flow<List<BookShelfCrossRef>> = connections.connection
        .flatMapLatest { conn -> db.observeBookShelfCrossRefs(conn?.libraryKey) }

    val localFolders: Flow<List<LocalFolderEntity>> = db.observeLocalFolders(LOCAL_FOLDER_SCOPE_BOOKS)
    val localFolderEntries: Flow<List<LocalFolderEntryEntity>> = db.observeAllLocalFolderEntries()

    val sessions: Flow<List<ReadingSessionEntity>> = db.observeAllSessions()

    suspend fun testConnection(connection: Connection): Result<Connection> = withContext(Dispatchers.IO) {
        runCatching {
            val client = OpdsClient(TrustedHttp(connection))
            client.validate().first
        }
    }

    suspend fun refresh(forceFull: Boolean = false): Result<Int> = withContext(Dispatchers.IO) {
        if (_syncing.value) return@withContext Result.success(0)
        syncMutex.withLock {
            val connection = connections.connection.value
            val folders = db.queryLocalFolders()
            if (connection == null && folders.isEmpty()) return@withLock Result.success(0)
            _syncing.value = true
            _syncError.value = null
            try {
                coroutineScope {
                    val calibreDeferred = if (connection != null) {
                        async { refreshCalibreInternal(connection, forceFull) }
                    } else null
                    val foldersDeferred = if (folders.isNotEmpty()) {
                        async {
                            try {
                                Result.success(scanLocalFoldersLocked(folders))
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Throwable) {
                                Result.failure<LocalFolderScanSummary>(e)
                            }
                        }
                    } else null

                    val calibreResult = calibreDeferred?.await()
                    val folderResult = foldersDeferred?.await()
                    val folderSummary = folderResult?.getOrNull()
                    val folderErr = folderResult?.exceptionOrNull()?.message
                        ?: folderSummary?.folderErrors?.firstOrNull()
                    val calibreErr = calibreResult?.exceptionOrNull()?.message

                    if (folderSummary != null) {
                        LocalFolderSupport.formatRescanSummaryMessage(folderSummary)?.let { msg ->
                            _syncMessage.value = msg
                        }
                    }

                    val combinedErr = calibreErr ?: folderErr
                    if (combinedErr != null) {
                        _syncError.value = combinedErr
                    }
                    val totalCount = (calibreResult?.getOrNull() ?: 0) + (folderSummary?.totalMatchedFiles ?: 0)
                    when {
                        calibreResult?.isFailure == true -> Result.failure(calibreResult.exceptionOrNull()!!)
                        folderResult?.isFailure == true -> Result.failure(folderResult.exceptionOrNull()!!)
                        else -> Result.success(totalCount)
                    }
                }
            } finally {
                _syncing.value = false
            }
        }
    }

    private suspend fun refreshCalibreInternal(connection: Connection, forceFull: Boolean): Result<Int> {
        return try {
            val prefs = preferences.current
            val validator = if (forceFull || prefs.syncKey != connection.libraryKey || db.needsEpubSync(connection.libraryKey)) null else prefs.syncValidators[connection.endpoint]
            val http = TrustedHttp(connection)
            val client = OpdsClient(http)
            val generation = System.currentTimeMillis()
            var count = 0
            val result = client.synchronizeIncremental(
                generation = generation,
                validator = validator,
                onBatch = { batch ->
                    db.upsertBooks(batch)
                    count += batch.size
                },
            )
            if (!result.notModified) {
                db.finishSync(connection.libraryKey, generation)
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
                    db.replaceBookShelves(connection.libraryKey, shelfEntities, shelfRefs)
                    val persistedShelf = preferences.current.bookSelectedShelfId
                    if (persistedShelf != null && shelfEntities.none { it.id == persistedShelf }) {
                        preferences.update { it.copy(bookSelectedShelfId = null) }
                    }
                }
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
                var updated = 0
                for (book in db.getBooksForLibrary(connection.libraryKey)) {
                    if (book.available && book.coverUrl != null && covers.prefetch(book, connection)) {
                        updated++
                        if (updated % 25 == 0) db.notifyBooksChanged()
                    }
                }
                if (updated % 25 != 0) db.notifyBooksChanged()
            }
            Result.success(count)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            Result.failure(e)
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
    suspend fun importLocalPdf(sourceFile: File): Result<LibraryBook> =
        indexLocalBookFile(sourceFile, copyToBooksDir = true)

    private suspend fun indexLocalBookFile(
        sourceFile: File,
        copyToBooksDir: Boolean,
    ): Result<LibraryBook> = withContext(Dispatchers.IO) {
        runCatching {
            val format = BookFormat.fromPath(sourceFile.path)
            if (format == BookFormat.EPUB) EpubBook.validate(sourceFile) else DesktopPdfIntegrity.validate(sourceFile)
            val canonicalSource = sourceFile.canonicalFile
            val existingLocals = db.queryLibraryBooks(null)

            // 1. Exact path match (e.g. opening a file already stored in Documents\DandelionReader\Books\ or a watched folder)
            existingLocals.firstOrNull { entry ->
                val p = entry.download?.path ?: return@firstOrNull false
                val f = File(p)
                f.isFile && runCatching { f.canonicalFile == canonicalSource }.getOrDefault(false)
            }?.let { return@runCatching it }

            // 2. Deterministic content hash match (same PDF/EPUB opened from Downloads, Explorer, or moved between folders)
            val contentHash = fileContentSha256(sourceFile)
            val id = "local:${contentHash.take(20)}"
            val existingById = db.getLibraryBook(id)
            if (existingById != null) {
                val existingPath = existingById.download?.path?.let(::File)
                if (existingPath != null && existingPath.isFile) {
                    return@runCatching existingById
                }
            }

            val sourceLength = sourceFile.length()
            existingLocals.firstOrNull { entry ->
                val p = entry.download?.path ?: return@firstOrNull false
                val f = File(p)
                f.isFile && f.length() == sourceLength && runCatching { fileContentSha256(f) == contentHash }.getOrDefault(false)
            }?.let { return@runCatching it }

            val coverFile = File(paths.coversDir, "book_${stableHash(id).take(16)}.png")
            val extracted: ExtractedBookMetadata = if (format == BookFormat.EPUB) {
                EpubBook.open(sourceFile).use { epub ->
                    epub.cover?.let { runCatching { coverFile.writeBytes(epub.image(it)) }.onFailure { coverFile.delete() } }
                    epub.extractMetadata(sourceFile.name)
                }
            } else Loader.loadPDF(sourceFile, app.dandelion.reader.reader.DesktopPdfEngine.pdfStreamCache()).use { doc ->
                val meta = app.dandelion.reader.reader.DesktopPdfEngine.readRichMetadata(doc, sourceFile.name)
                val renderedCover = runCatching { renderFirstPageCover(doc, coverFile) }.getOrDefault(false)
                if (!renderedCover) coverFile.delete()
                meta
            }

            val dest = if (!copyToBooksDir || canonicalSource.parentFile == paths.booksDownloadDir.canonicalFile) {
                canonicalSource
            } else {
                val target = paths.bookDownloadFile(id, extracted.title, format = format)
                sourceFile.copyTo(target, overwrite = true)
                target
            }

            val prevBook = existingById?.book
            val keepEdited = prevBook?.revision?.startsWith("edited:") == true
            val title = prevBook?.title?.takeIf { keepEdited && it.isNotBlank() } ?: extracted.title
            val authors = prevBook?.authors?.takeIf { keepEdited || it.isNotEmpty() } ?: extracted.authors
            val description = prevBook?.description?.takeIf { it.isNotBlank() } ?: extracted.description
            val tags = prevBook?.tags?.takeIf { it.isNotEmpty() } ?: extracted.tags
            val series = prevBook?.series?.takeIf { it.isNotBlank() } ?: extracted.series
            val publisher = prevBook?.publisher?.takeIf { it.isNotBlank() } ?: extracted.publisher
            val language = prevBook?.language?.takeIf { it.isNotBlank() } ?: extracted.language
            val isbn = prevBook?.isbn?.takeIf { it.isNotBlank() } ?: extracted.isbn
            val now = System.currentTimeMillis()
            val initialRevision = prevBook?.revision?.takeIf { keepEdited } ?: contentHash.take(12)
            val book = BookEntity(
                id = id,
                libraryKey = LOCAL_LIBRARY_KEY,
                remoteId = dest.name,
                title = title,
                authors = authors,
                description = description,
                tags = tags,
                series = series,
                coverPath = prevBook?.coverPath?.takeIf { File(it).isFile } ?: coverFile.takeIf { it.isFile }?.absolutePath,
                pdfBytes = if (format != BookFormat.EPUB) dest.length() else 0,
                epubBytes = if (format == BookFormat.EPUB) dest.length() else 0,
                revision = initialRevision,
                searchText = LocalBookMetadataExtractor.buildSearchText(
                    title = title,
                    authors = authors,
                    tags = tags,
                    series = series,
                    publisher = publisher,
                    isbn = isbn,
                    language = language,
                    description = description,
                    includeLocalToken = true,
                ),
                seenAt = now,
                available = true,
                publishedAt = extracted.publishedAt.takeIf { it > 0L } ?: prevBook?.publishedAt?.takeIf { it > 0L } ?: now,
                language = language,
                publisher = publisher,
                isbn = isbn,
                formats = listOf(format.name),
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
            if (extracted.hasAcademicIdentifier && !keepEdited) {
                scheduleAcademicEnrichment(id, initialRevision, extracted, sourceFile.name)
            }
            db.getLibraryBook(id) ?: LibraryBook(book, null, db.getDownload(id))
        }
    }

    suspend fun addLocalFolder(folderDir: File): Result<Pair<LocalFolderEntity, LocalFolderScanSummary>> =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                _syncing.value = true
                _syncError.value = null
                try {
                    val canonical = folderDir.canonicalFile
                    if (!canonical.isDirectory || !canonical.canRead()) {
                        return@withLock Result.failure(IOException("Selected folder is not accessible."))
                    }
                    val folderId = stableHash("$LOCAL_FOLDER_SCOPE_BOOKS|${canonical.absolutePath}")
                    val existing = db.getLocalFolder(folderId)
                    val displayName = canonical.name.ifBlank { canonical.absolutePath }
                    val now = System.currentTimeMillis()
                    val folder = LocalFolderEntity(
                        id = folderId,
                        uri = canonical.absolutePath,
                        displayName = displayName,
                        pathLabel = canonical.absolutePath,
                        addedAt = existing?.addedAt ?: now,
                        lastScannedAt = existing?.lastScannedAt ?: 0L,
                        bookCount = existing?.bookCount ?: 0,
                        lastError = null,
                        scope = LOCAL_FOLDER_SCOPE_BOOKS,
                    )
                    db.upsertLocalFolder(folder)
                    val summary = scanLocalFoldersLocked(listOf(folder))
                    val updated = db.getLocalFolder(folderId) ?: folder
                    _syncMessage.value = LocalFolderSupport.formatAddFolderMessage(updated.displayName, summary)
                    Result.success(updated to summary)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    _syncError.value = e.message ?: "Could not add local folder."
                    Result.failure(e)
                } finally {
                    _syncing.value = false
                }
            }
        }

    suspend fun scanLocalFolders(): Result<LocalFolderScanSummary> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val folders = db.queryLocalFolders()
            if (folders.isEmpty()) return@withLock Result.success(LocalFolderScanSummary())
            _syncing.value = true
            _syncError.value = null
            try {
                val summary = scanLocalFoldersLocked(folders)
                _syncMessage.value = LocalFolderSupport.formatRescanSummaryMessage(summary)
                    ?: app.dandelion.reader.i18n.tr("Local folders are up to date", "Las carpetas locales están al día")
                if (summary.folderErrors.isNotEmpty()) {
                    _syncError.value = summary.folderErrors.first()
                }
                Result.success(summary)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                _syncError.value = e.message ?: "Folder scan failed."
                Result.failure(e)
            } finally {
                _syncing.value = false
            }
        }
    }

    suspend fun removeLocalFolder(folderId: String) = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val folder = db.getLocalFolder(folderId) ?: return@withLock
            val removedEntries = db.queryLocalFolderEntries(folderId)
            val removedPathsByBook = removedEntries.groupBy({ it.bookId }, { it.sourceUri })
            db.deleteLocalFolder(folderId)
            for ((bookId, removedPaths) in removedPathsByBook) {
                reconcileBookAfterFolderEntryRemoval(bookId, removedPaths.toSet())
            }
            _syncMessage.value = app.dandelion.reader.i18n.tr(
                "Removed local folder \"${folder.displayName}\"",
                "Carpeta local \"${folder.displayName}\" eliminada",
            )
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
        val rootDir = File(folder.uri)
        if (!rootDir.isDirectory || !rootDir.canRead()) {
            val errMsg = app.dandelion.reader.i18n.tr(
                "Folder \"${folder.displayName}\" is currently unavailable.",
                "La carpeta \"${folder.displayName}\" no está disponible en este momento.",
            )
            db.upsertLocalFolder(folder.copy(lastError = errMsg))
            return LocalFolderScanSummary(foldersScanned = 1, folderErrors = listOf(errMsg))
        }

        val discovered = enumerateDesktopFolder(rootDir)
        val existingBySource = db.queryLocalFolderEntries(folder.id).associateBy { it.sourceUri }
        val existingLocalBookIds = db.getBooksForLibrary(LOCAL_LIBRARY_KEY).mapTo(HashSet()) { it.id }
        val seenSources = HashSet<String>(discovered.size)
        val activeBookIds = HashSet<String>(discovered.size)
        var added = 0
        var updated = 0
        var skippedInvalid = 0

        for ((file, relativePath) in discovered) {
            currentCoroutineContext().ensureActive()
            val sourceUri = file.absolutePath
            seenSources += sourceUri
            val size = file.length()
            val lastMod = file.lastModified()
            val prev = existingBySource[sourceUri]
            val prevEntryValid = prev != null &&
                size > 0L &&
                prev.fileSize == size &&
                prev.lastModified > 0L &&
                prev.lastModified == lastMod &&
                db.getLibraryBook(prev.bookId)?.let { lb ->
                    val dlPath = lb.download?.path
                    lb.download?.state == DownloadEntity.READY && dlPath != null && File(dlPath).isFile
                } == true
            if (prevEntryValid) {
                if (prev.relativePath != relativePath) {
                    db.upsertLocalFolderEntry(prev.copy(relativePath = relativePath, scannedAt = scanGen))
                }
                activeBookIds += prev.bookId
                continue
            }

            val result = indexLocalBookFile(file, copyToBooksDir = false)
            if (result.isFailure) {
                val err = result.exceptionOrNull()
                if (err is CancellationException) throw err
                skippedInvalid++
                continue
            }
            val imported = result.getOrThrow()
            if (existingLocalBookIds.add(imported.book.id)) {
                added++
            } else if (prev != null) {
                updated++
            }
            db.upsertLocalFolderEntry(
                LocalFolderEntryEntity(
                    folderId = folder.id,
                    sourceUri = sourceUri,
                    bookId = imported.book.id,
                    relativePath = relativePath,
                    fileSize = size,
                    lastModified = lastMod,
                    scannedAt = scanGen,
                ),
            )
            activeBookIds += imported.book.id
            if (prev != null && prev.bookId != imported.book.id) {
                reconcileBookAfterFolderEntryRemoval(prev.bookId, setOf(sourceUri))
            }
        }

        var removed = 0
        for ((sourceUri, stale) in existingBySource) {
            if (sourceUri !in seenSources) {
                db.deleteLocalFolderEntry(folder.id, sourceUri)
                if (reconcileBookAfterFolderEntryRemoval(stale.bookId, setOf(sourceUri))) {
                    removed++
                }
            }
        }

        db.upsertLocalFolder(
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
     * Reconciles a book after one or more of its watched-folder entries are deleted.
     * - Never deletes original user files on disk.
     * - Repoints `downloads.path` if another watched folder still contains the same book.
     * - Keeps manually imported copies living in `Documents/DandelionReader/Books/`.
     * - Preserves reading progress, bookmarks, highlights, and drawings.
     * @return true if the book catalog entry was removed from the library.
     */
    private fun reconcileBookAfterFolderEntryRemoval(bookId: String, removedPaths: Set<String>): Boolean {
        val remainingEntries = db.queryLocalFolderEntriesForBook(bookId)
        val currentBook = db.getLibraryBook(bookId) ?: return false
        val currentPath = currentBook.download?.path
        val currentPathRemoved = currentPath == null ||
            currentPath in removedPaths ||
            !File(currentPath).isFile

        if (remainingEntries.isNotEmpty()) {
            if (currentPathRemoved) {
                val replacement = remainingEntries
                    .map { File(it.sourceUri) }
                    .firstOrNull { it.isFile }
                if (replacement != null) {
                    db.putDownload(
                        DownloadEntity(
                            bookId = bookId,
                            state = DownloadEntity.READY,
                            bytes = replacement.length(),
                            total = replacement.length(),
                            path = replacement.absolutePath,
                        ),
                    )
                }
            }
            return false
        }

        // If this book also has an intact manually imported copy inside Documents/DandelionReader/Books/
        // that wasn't part of the removed folder, preserve it.
        if (currentPath != null && currentPath !in removedPaths) {
            val existingFile = File(currentPath)
            if (existingFile.isFile && isManagedBookDownloadFile(existingFile)) {
                return false
            }
        }

        currentBook.book.coverPath?.let { coverPath ->
            val coverFile = File(coverPath)
            if (isManagedCoverFile(coverFile)) coverFile.delete()
        }
        db.deleteBookCatalogOnly(bookId)
        return true
    }

    private fun enumerateDesktopFolder(rootDir: File): List<Pair<File, String>> {
        val results = ArrayList<Pair<File, String>>()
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
                    results += canonicalFile to childRel
                }
            }
        }
        return results
    }

    private fun isManagedBookDownloadFile(file: File): Boolean {
        val managedRoot = runCatching { paths.booksDownloadDir.canonicalPath }.getOrNull() ?: return false
        val target = runCatching { file.canonicalPath }.getOrNull() ?: return false
        return target.startsWith(managedRoot + File.separator)
    }

    private fun isManagedCoverFile(file: File): Boolean {
        val managedRoot = runCatching { paths.coversDir.canonicalPath }.getOrNull() ?: return false
        val target = runCatching { file.canonicalPath }.getOrNull() ?: return false
        return target.startsWith(managedRoot + File.separator)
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
                val current = db.getLibraryBook(bookId)?.book ?: return@launch
                if (current.revision != expectedRevision || current.revision.startsWith("edited:")) return@launch
                val effectivePublishedAt = enriched.publishedAt.takeIf { it > 0L } ?: current.publishedAt
                db.updateLocalBookFullMetadata(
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
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort enrichment never crashes background teardown.
            }
        }
    }

    suspend fun refreshLocalBookMetadata(bookId: String): Result<LibraryBook?> = withContext(Dispatchers.IO) {
        runCatching {
            val entry = db.getLibraryBook(bookId) ?: return@runCatching null
            if (!entry.book.isLocal) return@runCatching entry
            val file = entry.download?.path?.let(::File)?.takeIf { it.isFile } ?: return@runCatching null
            val format = BookFormat.fromPath(file.path)
            val fallbackName = entry.book.remoteId.ifBlank { file.name }
            val coverFile = File(paths.coversDir, "book_${stableHash(bookId).take(16)}.png")
            val localMeta = if (format == BookFormat.EPUB) {
                EpubBook.open(file).use { epub ->
                    epub.cover?.let { runCatching { coverFile.writeBytes(epub.image(it)) }.onFailure { coverFile.delete() } }
                    epub.extractMetadata(fallbackName)
                }
            } else {
                Loader.loadPDF(file, app.dandelion.reader.reader.DesktopPdfEngine.pdfStreamCache()).use { doc ->
                    val meta = app.dandelion.reader.reader.DesktopPdfEngine.readRichMetadata(doc, fallbackName)
                    val renderedCover = runCatching { renderFirstPageCover(doc, coverFile) }.getOrDefault(false)
                    if (!renderedCover) coverFile.delete()
                    meta
                }
            }
            val finalMeta = if (localMeta.hasAcademicIdentifier) {
                runCatching { academicLookup.enrich(localMeta, fallbackName) }.getOrNull() ?: localMeta
            } else {
                localMeta
            }
            val effectivePublishedAt = finalMeta.publishedAt.takeIf { it > 0L } ?: entry.book.publishedAt
            val nextRevision = "refreshed:${System.currentTimeMillis()}"
            val coverPath = coverFile.takeIf { it.isFile }?.absolutePath
            db.updateLocalBookFullMetadata(
                id = bookId,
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
                coverPath = coverPath,
            )
            if (coverPath == null && entry.book.coverPath != null) {
                db.setBookCover(bookId, null)
            }
            db.getLibraryBook(bookId)
        }
    }

    /**
     * Streams a Calibre-Web PDF into `<Documents>\DandelionReader\Books\<Sanitized Title>.pdf`
     * via an atomic `.part` file, validates PDF integrity, and updates SQLite progress.
     */
    fun enqueueDownload(book: BookEntity, format: BookFormat = book.defaultFormat) {
        val url = format.url(book) ?: return
        val connection = connections.servers.value.firstOrNull { it.libraryKey == book.libraryKey } ?: return
        if (db.getDownload(book.id)?.state == DownloadEntity.READY || activeDownloadJobs[book.id]?.isActive == true) return
        val sizeHint = format.bytes(book)
        db.putDownload(DownloadEntity(bookId = book.id, state = DownloadEntity.QUEUED, bytes = 0L, total = sizeHint))
        val job = scope.launch(Dispatchers.IO) {
            val mutex = downloadMutexes.computeIfAbsent(book.id) { Mutex() }
            mutex.withLock {
                val dest = paths.bookDownloadFile(book.id, book.title, format = format)
                val part = File(dest.parentFile, ".${stableHash(book.id)}.part")
                try {
                    db.putDownload(DownloadEntity(book.id, DownloadEntity.RUNNING, 0L, sizeHint, dest.absolutePath))
                    val http = TrustedHttp(connection)
                    http.get(connection.rewriteUrlForRoute(url), accept = format.mime).consume { resp ->
                        val body = resp.body ?: throw IOException("Empty download response.")
                        val total = body.contentLength().takeIf { it > 0L } ?: sizeHint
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
                    if (format == BookFormat.EPUB) EpubBook.validate(part) else DesktopPdfIntegrity.validate(part)
                    ensureActive()
                    java.nio.file.Files.move(part.toPath(), dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    db.putDownload(
                        DownloadEntity(
                            bookId = book.id,
                            state = DownloadEntity.READY,
                            bytes = dest.length(),
                            total = dest.length(),
                            path = dest.absolutePath,
                        ),
                    )
                    if (book.coverPath == null) scope.launch(Dispatchers.IO) { covers.book(book, connection) }
                } catch (ce: CancellationException) {
                    part.delete()
                    if (!db.isClosed) runCatching { db.deleteDownload(book.id) }
                    throw ce
                } catch (e: Throwable) {
                    part.delete()
                    db.putDownload(
                        DownloadEntity(
                            bookId = book.id,
                            state = DownloadEntity.FAILED,
                            bytes = 0L,
                            total = sizeHint,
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
            val folderEntries = db.queryLocalFolderEntriesForBook(book.id)
            val affectedFolderIds = folderEntries.map { it.folderId }.distinct()
            val dlFile = dl?.path?.let(::File)
            val isFolderSourceFile = dlFile != null && folderEntries.any {
                runCatching { File(it.sourceUri).canonicalFile == dlFile.canonicalFile }.getOrDefault(false)
            }
            // Never delete user-owned files inside watched folders or outside Dandelion's managed Books dir.
            if (dlFile != null && !isFolderSourceFile && isManagedBookDownloadFile(dlFile)) {
                dlFile.delete()
            }
            if (book.isLocal) {
                book.coverPath?.let { coverPath ->
                    val coverFile = File(coverPath)
                    if (isManagedCoverFile(coverFile)) coverFile.delete()
                }
                db.deleteBook(book.id)
                for (folderId in affectedFolderIds) {
                    val folder = db.getLocalFolder(folderId) ?: continue
                    val remaining = db.queryLocalFolderEntries(folderId).map { it.bookId }.distinct().size
                    db.upsertLocalFolder(folder.copy(bookCount = remaining))
                }
            } else {
                db.deleteDownload(book.id)
            }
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
    private val _config = MutableStateFlow<ShelfmarkConfig?>(null)
    val config: StateFlow<ShelfmarkConfig?> = _config.asStateFlow()
    private val _status = MutableStateFlow(ShelfmarkStatusSnapshot())
    val status: StateFlow<ShelfmarkStatusSnapshot> = _status.asStateFlow()
    private val _statusError = MutableStateFlow<String?>(null)
    val statusError: StateFlow<String?> = _statusError.asStateFlow()
    private val _sources = MutableStateFlow<List<ShelfmarkReleaseSource>>(emptyList())
    val sources: StateFlow<List<ShelfmarkReleaseSource>> = _sources.asStateFlow()
    private var pollJob: Job? = null
    private val completedIds = HashSet<String>()
    private val recentBooksBySourceId = ConcurrentHashMap<String, ShelfmarkBook>()
    private val recentBooksByTitle = ConcurrentHashMap<String, ShelfmarkBook>()

    private fun clientOrNull(): ShelfmarkClient? = store.connection.value?.let(::ShelfmarkClient)

    fun clearSession() {
        pollJob?.cancel()
        _config.value = null
        _sources.value = emptyList()
        _status.value = ShelfmarkStatusSnapshot()
        _statusError.value = null
        completedIds.clear()
        recentBooksBySourceId.clear()
        recentBooksByTitle.clear()
    }

    suspend fun testConnection(connection: ShelfmarkConnection): Result<Pair<ShelfmarkConfig, List<ShelfmarkReleaseSource>>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val result = ShelfmarkClient(connection).testConnection()
                _config.value = result.first
                _sources.value = result.second.filter { it.enabled && it.supportsEbooks }
                result
            }
        }

    suspend fun loadConfigAndSources(): Result<Pair<ShelfmarkConfig?, List<ShelfmarkReleaseSource>>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = clientOrNull() ?: return@runCatching (null to emptyList())
                val cfg = runCatching { client.getConfig(useProbe = true) }.getOrNull()
                if (cfg != null) _config.value = cfg
                val rawSources = client.getReleaseSources(useProbe = true)
                val enabledEbooks = rawSources.filter { it.enabled && it.supportsEbooks }
                _sources.value = enabledEbooks
                (cfg ?: _config.value) to enabledEbooks
            }
        }

    suspend fun loadSources(): Result<List<ShelfmarkReleaseSource>> =
        loadConfigAndSources().map { it.second }

    suspend fun search(
        query: String,
        page: Int = 1,
        sort: String = "relevance",
    ): Result<ShelfmarkSearchPage> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = clientOrNull() ?: error("Connect Shelfmark first.")
                if (_config.value == null || _sources.value.isEmpty()) {
                    runCatching { loadConfigAndSources() }
                }
                val cfg = _config.value
                val defaultSrc = _sources.value.firstOrNull { it.name == cfg?.defaultReleaseSource }
                    ?: _sources.value.firstOrNull()
                val directMode = cfg?.searchMode.equals("direct", ignoreCase = true) ||
                    defaultSrc?.browseResultsAreReleases == true
                client.searchBooks(
                    query = query,
                    page = page,
                    limit = 24,
                    sort = sort,
                    directMode = directMode,
                    source = defaultSrc?.name,
                )
            }
        }

    suspend fun fetchReleases(
        book: ShelfmarkBook,
        source: String?,
        expandSearch: Boolean = false,
    ): Result<ShelfmarkReleasesResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = clientOrNull() ?: error("Connect Shelfmark first.")
                val langs = _config.value?.defaultLanguages.orEmpty()
                val res = client.getReleases(
                    book = book,
                    source = source,
                    expandSearch = expandSearch,
                    languages = langs,
                )
                res.copy(releases = res.releases.distinctBy { "${it.source}:${it.sourceId}" })
            }
        }

    suspend fun queueRelease(book: ShelfmarkBook, release: ShelfmarkRelease): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val client = clientOrNull() ?: error("Connect Shelfmark first.")
                recentBooksBySourceId[release.sourceId] = book
                recentBooksByTitle[normalizeSearch(book.title)] = book
                client.queueDownload(book, release)
                refreshStatus()
                ensurePolling()
            }
        }

    fun resolveBookForDownload(item: ShelfmarkDownloadItem): ShelfmarkBook? {
        recentBooksBySourceId[item.id]?.let { return it }
        recentBooksByTitle[normalizeSearch(item.title)]?.let { return it }
        if (!item.provider.isNullOrBlank() && !item.providerId.isNullOrBlank()) {
            return ShelfmarkBook(
                provider = item.provider,
                providerDisplayName = item.provider.replaceFirstChar { it.uppercase() },
                providerId = item.providerId,
                title = item.title,
                authors = if (item.author.isNotBlank()) listOf(item.author) else emptyList(),
                coverUrl = item.previewUrl,
            )
        }
        return null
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
            _statusError.value = null
            snap
        }.onFailure { err ->
            if (err !is CancellationException) {
                _statusError.value = userMessage(err)
            }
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
            _status.update { current -> ShelfmarkStatusSnapshot(current.items.filterNot { it.id == id }) }
            refreshStatus()
            Unit
        }
    }

    suspend fun dismissTerminalItems(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = clientOrNull() ?: return@runCatching
            val terminal = _status.value.items.filter { it.bucket.isTerminal }
            for (item in terminal) {
                runCatching { client.dismissActivity(item.id) }
            }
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

    companion object {
        fun userMessage(error: Throwable): String = when (error) {
            is AuthenticationException -> app.dandelion.reader.i18n.tr(
                "Shelfmark rejected the API key. Check your SHELFMARK_API_KEY.",
                "Shelfmark ha rechazado la clave API. Comprueba tu SHELFMARK_API_KEY.",
            )
            else -> error.message?.takeIf { it.isNotBlank() } ?: app.dandelion.reader.i18n.tr(
                "Shelfmark request failed.",
                "Error en la solicitud a Shelfmark.",
            )
        }
    }
}

class DesktopChapterPages(val count: Int, private val load: suspend (Int, Boolean) -> File) {
    init { if (count <= 0) throw IOException("Chapter has no pages.") }

    suspend fun fileAt(index: Int, refresh: Boolean = false): File {
        require(index in 0 until count)
        return load(index, refresh)
    }
}

class DesktopMangaRepository(
    val paths: DesktopPaths,
    val db: DesktopDatabase,
    val connections: DesktopSuwayomiStore,
    val preferences: DesktopPreferences,
    private val scope: CoroutineScope,
    private val covers: DesktopCovers = DesktopCovers(paths, db),
    val localEngine: LocalMangaEngine? = null,
) {
    private val comicMutex = Mutex()
    private val pdfComicLocks = ConcurrentHashMap<String, Mutex>()
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()
    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()
    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage: StateFlow<String?> = _syncMessage.asStateFlow()
    private val _localUpdateStatus = MutableStateFlow(SuwayomiLibraryUpdateStatus())
    val localUpdateStatus: StateFlow<SuwayomiLibraryUpdateStatus> = _localUpdateStatus.asStateFlow()
    private val activeChapterDownloads = ConcurrentHashMap<String, Job>()

    val isLocalMode: Boolean get() = preferences.current.mangaLocalMode
    val localRepos: StateFlow<List<LocalExtensionRepo>> = localEngine?.repos ?: MutableStateFlow(emptyList())
    val localComicFolders: Flow<List<LocalFolderEntity>> = db.observeLocalFolders(LOCAL_FOLDER_SCOPE_MANGA)

    fun clearSyncMessage() {
        _syncMessage.value = null
    }

    private val activeScopeId: Flow<String?> = combine(
        preferences.values.map { it.mangaLocalMode }.distinctUntilChanged(),
        connections.connection,
    ) { local, conn ->
        if (local) LOCAL_MANGA_SERVER_ID else conn?.id
    }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    val categories: Flow<List<MangaCategoryEntity>> = activeScopeId
        .flatMapLatest { scopeId -> if (scopeId == null) flowOf(emptyList()) else db.observeMangaCategories(scopeId) }

    @OptIn(ExperimentalCoroutinesApi::class)
    val library: Flow<List<MangaSeriesWithCategories>> = activeScopeId
        .flatMapLatest { scopeId -> db.observeMangaLibrary(scopeId ?: LOCAL_COMIC_SERVER_ID) }

    @OptIn(ExperimentalCoroutinesApi::class)
    val updates: Flow<List<MangaChapterWithSeries>> = activeScopeId
        .flatMapLatest { scopeId -> db.observeRecentMangaUpdates(scopeId ?: LOCAL_COMIC_SERVER_ID) }

    private fun clientOrNull(): SuwayomiClient? = connections.connection.value?.let(::SuwayomiClient)

    private fun requireLocalEngine(): LocalMangaEngine =
        requireNotNull(localEngine) { "Local manga engine is not available." }

    fun ensureLocalReady() {
        val existing = db.queryMangaCategories(LOCAL_MANGA_SERVER_ID)
        if (existing.isEmpty()) {
            db.replaceMangaCategories(
                LOCAL_MANGA_SERVER_ID,
                listOf(
                    MangaCategoryEntity(
                        serverId = LOCAL_MANGA_SERVER_ID,
                        id = 0,
                        name = "Default",
                        sortOrder = 0,
                        isDefault = true,
                    ),
                ),
            )
        }
        if (localEngine != null) {
            scope.launch(Dispatchers.IO) { runCatching { localEngine.ensureLoaded() } }
        }
    }

    suspend fun testConnection(connection: SuwayomiConnection): Result<SuwayomiServerInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val authed = SuwayomiClient(connection).authenticateIfNeeded()
                SuwayomiClient(authed).aboutServer()
            }
        }

    private var suwayomiUpdatePollJob: Job? = null

    suspend fun syncLibrary(categoryId: Int? = null, userInitiated: Boolean = false): Result<Int> = withContext(Dispatchers.IO) {
        if (isLocalMode) {
            return@withContext refreshLocalLibraryFromSources(categoryId)
        }
        val rawConn = connections.connection.value
        val comicFolders = db.queryLocalFolders(LOCAL_FOLDER_SCOPE_MANGA)
        if (rawConn == null && comicFolders.isEmpty()) return@withContext Result.success(0)
        if (_syncing.value) return@withContext Result.success(0)
        _syncing.value = true
        _syncError.value = null
        try {
            coroutineScope {
                val remoteDeferred = if (rawConn != null) {
                    async {
                        syncSuwayomiInternal(
                            rawConn = rawConn,
                            triggerServerUpdate = userInitiated && preferences.current.mangaPullUpdatesServer,
                            categoryId = categoryId,
                        )
                    }
                } else null
                val foldersDeferred = if (comicFolders.isNotEmpty()) {
                    async {
                        try {
                            Result.success(comicMutex.withLock { scanLocalComicFoldersLocked(comicFolders) })
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Throwable) {
                            Result.failure<LocalFolderScanSummary>(e)
                        }
                    }
                } else null

                val remoteResult = remoteDeferred?.await()
                val folderResult = foldersDeferred?.await()
                val folderSummary = folderResult?.getOrNull()
                if (folderSummary != null) {
                    LocalFolderSupport.formatRescanSummaryMessage(folderSummary)?.let { msg ->
                        _syncMessage.value = msg
                    }
                }
                val remoteErr = remoteResult?.exceptionOrNull()?.message
                val folderErr = folderResult?.exceptionOrNull()?.message
                    ?: folderSummary?.folderErrors?.firstOrNull()
                val combinedErr = remoteErr ?: folderErr
                if (combinedErr != null) {
                    _syncError.value = combinedErr
                }
                val total = (remoteResult?.getOrNull() ?: 0) + (folderSummary?.totalMatchedFiles ?: 0)
                when {
                    remoteResult?.isFailure == true -> Result.failure(remoteResult.exceptionOrNull()!!)
                    folderResult?.isFailure == true -> Result.failure(folderResult.exceptionOrNull()!!)
                    else -> Result.success(total)
                }
            }
        } finally {
            _syncing.value = false
        }
    }

    private fun pollSuwayomiUpdateUntilDone(serverId: String) {
        suwayomiUpdatePollJob?.cancel()
        suwayomiUpdatePollJob = scope.launch(Dispatchers.IO) {
            repeat(45) {
                delay(2_000L)
                val conn = connections.connection.value?.takeIf { it.id == serverId } ?: return@launch
                val status = runCatching { activeClient(serverId).fetchLibraryUpdateStatus() }.getOrNull() ?: return@launch
                if (!status.isRunning) {
                    runCatching { syncSuwayomiInternal(conn) }
                    return@launch
                }
            }
        }
    }

    private suspend fun syncSuwayomiInternal(
        rawConn: SuwayomiConnection,
        triggerServerUpdate: Boolean = false,
        categoryId: Int? = null,
    ): Result<Int> = try {
        val conn = SuwayomiClient(rawConn).authenticateIfNeeded()
        if (conn.bearerToken != rawConn.bearerToken) {
            connections.save(conn, makeActive = true)
        }
        val client = SuwayomiClient(conn)
        flushPendingSync(conn, client)
        if (triggerServerUpdate) {
            client.triggerLibraryUpdate(categoryId?.let(::listOf))
            val status = runCatching { client.fetchLibraryUpdateStatus() }.getOrNull()
            if (status?.isRunning == true) {
                pollSuwayomiUpdateUntilDone(conn.id)
            }
        }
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
        // Some Suwayomi versions lack the recent-updates query. Library sync can still succeed.
        val libraryIds = remoteManga.mapTo(hashSetOf()) { it.remoteId }
        val updates = runCatching { client.fetchRecentUpdates() }.getOrElse { currentCoroutineContext().ensureActive(); emptyList() }
        db.upsertMangaChapters(updates.mapNotNull { update ->
            val chapter = update.chapter
            if (chapter.mangaRemoteId !in libraryIds) return@mapNotNull null
            chapter.toDesktopChapter(conn.id, mangaSeriesId(conn.id, chapter.mangaRemoteId))
        })
        preferences.update { it.copy(mangaLastSync = System.currentTimeMillis(), mangaSyncKey = conn.id) }
        scope.launch(Dispatchers.IO) {
            var updated = 0
            for (entry in db.queryMangaLibrary(conn.id)) {
                if (entry.series.isLocalComic) continue
                if (covers.prefetch(entry.series, client)) {
                    updated++
                    if (updated % 25 == 0) db.notifyMangaChanged()
                }
            }
            if (updated % 25 != 0) db.notifyMangaChanged()
        }
        Result.success(seriesEntities.size)
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Throwable) {
        Result.failure(e)
    }

    suspend fun refreshLocalLibraryFromSources(categoryId: Int? = null): Result<Int> = withContext(Dispatchers.IO) {
        if (_syncing.value) return@withContext Result.success(0)
        _syncing.value = true
        _syncError.value = null
        try {
            ensureLocalReady()
            val allEntries = db.queryMangaLibrary(LOCAL_MANGA_SERVER_ID)
            val mihonEntries = allEntries.filterNot { it.series.isLocalComic }
            val targets = if (categoryId == null) mihonEntries else mihonEntries.filter { categoryId in it.categoryIds }
            val comicFolders = db.queryLocalFolders(LOCAL_FOLDER_SCOPE_MANGA)

            var folderSummary: LocalFolderScanSummary? = null
            var folderErr: String? = null
            var mihonSucceeded = 0
            var mihonFailed = 0
            var firstMihonErr: String? = null

            coroutineScope {
                val foldersDeferred = if (comicFolders.isNotEmpty()) {
                    async {
                        try {
                            Result.success(comicMutex.withLock { scanLocalComicFoldersLocked(comicFolders) })
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Throwable) {
                            Result.failure<LocalFolderScanSummary>(e)
                        }
                    }
                } else null

                if (targets.isNotEmpty()) {
                    _localUpdateStatus.value = SuwayomiLibraryUpdateStatus(
                        isRunning = true,
                        totalJobs = targets.size,
                        finishedJobs = 0,
                        failedJobs = 0,
                    )
                    var finished = 0
                    for (entry in targets) {
                        ensureActive()
                        val res = syncLocalSeriesDetailAndChapters(entry.series, fetchOnline = true)
                        if (res.isFailure) {
                            mihonFailed++
                            if (firstMihonErr == null) firstMihonErr = res.exceptionOrNull()?.message
                        } else {
                            mihonSucceeded++
                        }
                        finished++
                        _localUpdateStatus.value = SuwayomiLibraryUpdateStatus(
                            isRunning = true,
                            totalJobs = targets.size,
                            finishedJobs = finished,
                            failedJobs = mihonFailed,
                        )
                    }
                }

                val folderRes = foldersDeferred?.await()
                folderSummary = folderRes?.getOrNull()
                folderErr = folderRes?.exceptionOrNull()?.message ?: folderSummary?.folderErrors?.firstOrNull()
            }

            preferences.update { it.copy(mangaLastSync = System.currentTimeMillis(), mangaSyncKey = LOCAL_MANGA_SERVER_ID) }
            folderSummary?.let { summary ->
                LocalFolderSupport.formatRescanSummaryMessage(summary)?.let { msg ->
                    _syncMessage.value = msg
                }
            }
            if (mihonFailed > 0 && mihonFailed == targets.size && firstMihonErr != null) {
                _syncError.value = firstMihonErr
            } else if (folderErr != null) {
                _syncError.value = folderErr
            }
            Result.success(mihonSucceeded + (folderSummary?.totalMatchedFiles ?: 0))
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            _syncError.value = e.message ?: "Source refresh failed."
            Result.failure(e)
        } finally {
            _localUpdateStatus.value = SuwayomiLibraryUpdateStatus()
            _syncing.value = false
        }
    }

    private fun RemoteMangaChapter.toDesktopChapter(serverId: String, seriesId: String) = MangaChapterEntity(
        id = mangaChapterId(serverId, remoteId), seriesId = seriesId, remoteId = remoteId, name = name,
        chapterNumber = chapterNumber, scanlator = scanlator, uploadDate = uploadDate, fetchedAt = fetchedAt,
        pageCount = pageCount, isRead = isRead, isBookmarked = isBookmarked, lastPageRead = lastPageRead,
        lastReadAt = lastReadAt, serverDownloaded = isDownloaded, sourceOrder = sourceOrder, remoteUrl = url,
    )

    suspend fun syncSeriesChapters(series: MangaSeriesEntity, fetchOnline: Boolean = false): Result<List<MangaChapterEntity>> =
        withContext(Dispatchers.IO) {
            if (series.isLocalComic) {
                return@withContext Result.success(db.queryMangaChapters(series.id))
            }
            if (series.isLocalManga) {
                val cached = db.queryMangaChapters(series.id)
                if (!fetchOnline && cached.isNotEmpty()) return@withContext Result.success(cached)
                return@withContext syncLocalSeriesDetailAndChapters(series, fetchOnline = true).map { it.second }
            }
            runCatching {
                val client = activeClient(series.serverId)
                val remote = client.fetchChapters(series.remoteId, refreshOnline = fetchOnline)
                db.upsertMangaChapters(remote.map { it.toDesktopChapter(series.serverId, series.id) })
                db.queryMangaChapters(series.id)
            }
        }

    /**
     * Downloads a Manga chapter's pages locally into `<Documents>\DandelionReader\Manga\<Series>\<Chapter>\`.
     */
    fun downloadChapterToDocuments(series: MangaSeriesEntity, chapter: MangaChapterEntity) {
        if (series.isLocalComic || chapter.isLocalComicFile) return
        val isLocal = series.isLocalManga
        val conn = if (isLocal) null else (connections.connection.value ?: return)
        activeChapterDownloads[chapter.id]?.cancel()
        db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.QUEUED, null, 0L)
        val job = scope.launch(Dispatchers.IO) {
            val dir = paths.mangaChapterDownloadDir(series.title, chapter.name, chapter.remoteId)
            try {
                db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.RUNNING, dir.absolutePath, 0L)
                var totalBytes = 0L
                if (isLocal) {
                    val engine = requireLocalEngine()
                    val pages = engine.fetchChapterPages(series.sourceId, chapter.remoteUrl)
                    if (pages.isEmpty()) throw IOException("Chapter has no pages.")
                    pages.forEachIndexed { idx, page ->
                        ensureActive()
                        val outFile = File(dir, "%04d.img".format(idx + 1))
                        engine.downloadPageImage(series.sourceId, page, outFile)
                        val ext = guessImageExt(outFile)
                        val finalFile = File(dir, "%04d.%s".format(idx + 1, ext))
                        if (finalFile != outFile) {
                            if (finalFile.exists()) finalFile.delete()
                            outFile.renameTo(finalFile)
                        }
                        totalBytes += finalFile.length()
                    }
                } else {
                    val client = SuwayomiClient(requireNotNull(conn))
                    val pageUrls = pageUrls(client, chapter)
                    if (pageUrls.isEmpty()) throw IOException("Chapter has no pages.")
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
                }
                db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.READY, dir.absolutePath, totalBytes)
                db.recomputeMangaSeriesCounts(series.id)
            } catch (ce: CancellationException) {
                if (!db.isClosed) runCatching { db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.NONE, null, 0L) }
                throw ce
            } catch (_: Throwable) {
                db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.FAILED, null, 0L)
            }
        }
        activeChapterDownloads[chapter.id] = job
    }

    private suspend fun pageUrls(client: SuwayomiClient, chapter: MangaChapterEntity): List<String> {
        val series = db.getMangaSeries(chapter.seriesId)
        require(series == null || series.serverId == client.connection.id) { "The active Suwayomi server changed." }
        // Server downloads already have an index. Avoid refreshing the source just to read them.
        if (series != null && chapter.serverDownloaded && chapter.sourceOrder > 0 && chapter.pageCount > 0) {
            return List(chapter.pageCount) { index ->
                "/api/v1/manga/${series.remoteId}/chapter/${chapter.sourceOrder}/page/$index?updateProgress=false"
            }
        }
        // Prefetch and downloads must never advance the user's progress, even outside incognito.
        return client.fetchChapterPages(chapter.remoteId).map { url ->
            client.checkedUrl(url).newBuilder().setQueryParameter("updateProgress", "false").build().toString()
        }
    }

    suspend fun loadChapterPages(chapter: MangaChapterEntity): Result<DesktopChapterPages> = withContext(Dispatchers.IO) {
        runCatching {
            if (chapter.isLocalComicFile) {
                return@runCatching loadLocalComicChapterPages(chapter)
            }
            val localDir = chapter.localPath?.let(::File)
            if (chapter.isDownloaded && localDir != null && localDir.isDirectory) {
                val files = localDir.listFiles()
                    ?.filter { it.isFile && it.length() > 0L && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "gif", "webp", "img") }
                    ?.sortedBy { it.name }
                    .orEmpty()
                if (files.isNotEmpty()) return@runCatching DesktopChapterPages(files.size) { index, _ -> files[index] }
            }
            val series = db.getMangaSeries(chapter.seriesId)
            val cacheDir = File(paths.mangaTempCacheDir, stableHash(chapter.id).take(16)).apply { mkdirs() }
            if (series?.isLocalManga == true || chapter.id.startsWith("$LOCAL_MANGA_SERVER_ID:")) {
                val s = requireNotNull(series) { "Series not found." }
                val engine = requireLocalEngine()
                val pages = engine.fetchChapterPages(s.sourceId, chapter.remoteUrl)
                return@runCatching DesktopChapterPages(pages.size) { idx, refresh ->
                    withContext(Dispatchers.IO) {
                        val file = File(cacheDir, "%04d.img".format(idx + 1))
                        if (refresh || !file.isFile || runCatching { file.openImage().close() }.isFailure) {
                            engine.downloadPageImage(s.sourceId, pages[idx], file)
                        }
                        file
                    }
                }
            }
            val conn = connections.connection.value ?: error("Connect Suwayomi to read undownloaded chapters.")
            val client = SuwayomiClient(conn)
            val urls = pageUrls(client, chapter)
            DesktopChapterPages(urls.size) { idx, refresh ->
                withContext(Dispatchers.IO) {
                    val file = File(cacheDir, "%04d.img".format(idx + 1))
                    if (refresh || !file.isFile || runCatching { file.openImage().close() }.isFailure) {
                        client.downloadMediaToFile(urls[idx], file)
                    }
                    file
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
        if (chapter.id.startsWith("$LOCAL_MANGA_SERVER_ID:") || chapter.id.startsWith("$LOCAL_COMIC_SERVER_ID:")) {
            db.recomputeMangaSeriesCounts(chapter.seriesId, lastReadAt = if (isRead != null || lastPageRead != null) now else null)
            return@withContext
        }
        val conn = connections.connection.value ?: return@withContext
        if (chapter.id != mangaChapterId(conn.id, chapter.remoteId)) return@withContext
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

    suspend fun addLocalExtensionRepo(rawUrl: String): Result<LocalExtensionRepo> = withContext(Dispatchers.IO) {
        runCatching { requireLocalEngine().addRepository(rawUrl) }
    }

    suspend fun removeLocalExtensionRepo(repoUrl: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { requireLocalEngine().removeRepository(repoUrl) }
    }

    suspend fun fetchSources(): Result<List<RemoteMangaSource>> = withContext(Dispatchers.IO) {
        runCatching {
            if (isLocalMode) requireLocalEngine().fetchSources()
            else (clientOrNull() ?: error("Connect Suwayomi first.")).fetchSources()
        }
    }

    suspend fun browseSource(sourceId: String, type: SourceFetchType, query: String = "", page: Int = 1): Result<RemoteSourcePage> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (isLocalMode) {
                    val res = requireLocalEngine().fetchSourceManga(sourceId, type, page, query.takeIf { it.isNotBlank() })
                    val libIds = db.queryMangaLibrary(LOCAL_MANGA_SERVER_ID).mapTo(HashSet()) { it.series.remoteId }
                    res.copy(mangas = res.mangas.map { it.copy(inLibrary = it.remoteId in libIds) })
                } else {
                    (clientOrNull() ?: error("Connect Suwayomi first.")).fetchSourceManga(
                        sourceId = sourceId,
                        type = type,
                        page = page,
                        query = query.takeIf { it.isNotBlank() },
                    )
                }
            }
        }

    suspend fun fetchExtensions(refreshOnline: Boolean = false): Result<List<RemoteMangaExtension>> = withContext(Dispatchers.IO) {
        runCatching {
            if (isLocalMode) requireLocalEngine().fetchExtensions(refreshOnline)
            else (clientOrNull() ?: error("Connect Suwayomi first.")).fetchExtensions(refreshOnline)
        }
    }

    suspend fun updateExtension(pkgName: String, install: Boolean? = null, update: Boolean? = null, uninstall: Boolean? = null): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (isLocalMode) {
                    val engine = requireLocalEngine()
                    when {
                        uninstall == true -> engine.uninstallExtension(pkgName)
                        install == true || update == true -> engine.installOrUpdateExtension(pkgName)
                    }
                } else {
                    (clientOrNull() ?: error("Connect Suwayomi first.")).updateExtension(pkgName, install, update, uninstall)
                }
                Unit
            }
        }

    suspend fun createCategory(name: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = name.trim()
            require(trimmed.isNotBlank()) { "Enter a shelf name." }
            if (isLocalMode) {
                ensureLocalReady()
                val existing = db.queryMangaCategories(LOCAL_MANGA_SERVER_ID)
                require(existing.none { it.name.equals(trimmed, ignoreCase = true) }) { "Shelf already exists." }
                val nextId = (existing.maxOfOrNull { it.id } ?: 0) + 1
                val nextOrder = (existing.maxOfOrNull { it.sortOrder } ?: 0) + 1
                db.replaceMangaCategories(
                    LOCAL_MANGA_SERVER_ID,
                    existing + MangaCategoryEntity(LOCAL_MANGA_SERVER_ID, nextId, trimmed, nextOrder, isDefault = false),
                )
            } else {
                val client = clientOrNull() ?: error("Connect Suwayomi first.")
                val serverId = client.connection.id
                val existing = db.queryMangaCategories(serverId)
                require(existing.none { it.name.equals(trimmed, ignoreCase = true) }) { "Shelf already exists." }
                val created = client.createCategory(trimmed)
                db.replaceMangaCategories(serverId, existing + MangaCategoryEntity(serverId, created.id, created.name, created.order, created.isDefault))
            }
        }
    }

    suspend fun fetchServerDownloadStatus(): Result<SuwayomiServerDownloadStatus> = withContext(Dispatchers.IO) {
        if (isLocalMode) return@withContext Result.success(SuwayomiServerDownloadStatus())
        runCatching { (clientOrNull() ?: error("Connect Suwayomi first.")).fetchDownloadStatus() }
    }

    private fun activeClient(serverId: String) = requireNotNull(clientOrNull()?.takeIf { it.connection.id == serverId }) {
        "The active Suwayomi server changed."
    }

    suspend fun removeLocalDownloads(serverId: String) = withContext(Dispatchers.IO) {
        if (serverId != LOCAL_MANGA_SERVER_ID) activeClient(serverId)
        val root = paths.mangaDownloadDir.canonicalFile
        val pageName = Regex("""\d{4,}\.(jpg|png|webp|gif|img)""")
        val touchedSeries = HashSet<String>()
        for (chapter in db.localMangaDownloads(serverId)) {
            if (chapter.isLocalComicFile) continue
            val dir = File(requireNotNull(chapter.localPath)).canonicalFile
            require(dir.parentFile?.parentFile == root) { "Chapter is outside the downloads folder." }
            if (dir.exists()) {
                // Documents is user-accessible. Leave unrelated files and subfolders alone.
                val files = dir.listFiles() ?: throw IOException("Could not list chapter pages.")
                for (file in files) {
                    if (file.isFile && pageName.matches(file.name)) java.nio.file.Files.delete(file.toPath())
                }
                dir.delete() // succeeds only if empty
            }
            db.updateMangaChapterLocalDownload(chapter.id, MangaChapterEntity.NONE, null, 0L)
            touchedSeries += chapter.seriesId
        }
        for (sid in touchedSeries) {
            db.recomputeMangaSeriesCounts(sid)
        }
    }

    suspend fun removeServerDownloads(serverId: String) = withContext(Dispatchers.IO) {
        require(!isLocalMode && serverId != LOCAL_MANGA_SERVER_ID) { "Server downloads are disabled in local mode." }
        val client = activeClient(serverId)
        client.fetchAllServerDownloadedChapterIds().chunked(200).forEach { client.deleteServerDownloads(it) }
        db.clearServerDownloads(serverId)
    }

    suspend fun dequeueChapter(serverId: String, chapterId: Int): SuwayomiServerDownloadStatus {
        require(!isLocalMode && serverId != LOCAL_MANGA_SERVER_ID) { "Server download queue is disabled in local mode." }
        val client = activeClient(serverId)
        client.dequeueServerDownloads(listOf(chapterId))
        return client.fetchDownloadStatus()
    }

    suspend fun controlQueue(serverId: String, running: Boolean?): SuwayomiServerDownloadStatus {
        require(!isLocalMode && serverId != LOCAL_MANGA_SERVER_ID) { "Server download queue is disabled in local mode." }
        val client = activeClient(serverId)
        when (running) {
            true -> client.startServerDownloader()
            false -> client.stopServerDownloader()
            null -> client.clearServerDownloader()
        }
        return client.fetchDownloadStatus()
    }

    suspend fun triggerLibraryUpdate(serverId: String, categoryId: Int?) {
        if (isLocalMode || serverId == LOCAL_MANGA_SERVER_ID) {
            refreshLocalLibraryFromSources(categoryId).getOrThrow()
        } else {
            activeClient(serverId).triggerLibraryUpdate(categoryId?.let(::listOf))
        }
    }

    suspend fun ensureRemoteSeriesSaved(remote: RemoteMangaSeries): Result<MangaSeriesEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val scopeId = if (isLocalMode) {
                ensureLocalReady()
                LOCAL_MANGA_SERVER_ID
            } else {
                connections.connection.value?.id ?: error("Connect Suwayomi first.")
            }
            val sid = mangaSeriesId(scopeId, remote.remoteId)
            val existing = db.getMangaSeries(sid)
            val entity = existing?.copy(
                title = remote.title.ifBlank { existing.title },
                author = remote.author.ifBlank { existing.author },
                artist = remote.artist.ifBlank { existing.artist },
                description = remote.description.ifBlank { existing.description },
                status = if (remote.status != "UNKNOWN") remote.status else existing.status,
                sourceId = remote.sourceId.ifBlank { existing.sourceId },
                sourceName = remote.sourceName.ifBlank { existing.sourceName },
                thumbnailUrl = remote.thumbnailUrl ?: existing.thumbnailUrl,
                inLibrary = remote.inLibrary || existing.inLibrary,
                remoteUrl = remote.url.ifBlank { existing.remoteUrl },
            ) ?: MangaSeriesEntity(
                id = sid,
                serverId = scopeId,
                remoteId = remote.remoteId,
                title = remote.title,
                author = remote.author,
                artist = remote.artist,
                description = remote.description,
                status = remote.status,
                genresJson = encodeGenresJson(remote.genres),
                sourceId = remote.sourceId,
                sourceName = remote.sourceName,
                thumbnailUrl = remote.thumbnailUrl,
                inLibrary = remote.inLibrary,
                unreadCount = remote.unreadCount,
                totalChapters = remote.totalChapters,
                searchText = buildMangaSearchText(remote.title, remote.author, remote.artist, remote.genres, remote.sourceName),
                remoteUrl = remote.url,
            )
            db.upsertMangaSeries(listOf(entity))
            entity
        }
    }

    private suspend fun syncLocalSeriesDetailAndChapters(
        series: MangaSeriesEntity,
        fetchOnline: Boolean,
    ): Result<Pair<MangaSeriesEntity, List<MangaChapterEntity>>> = withContext(Dispatchers.IO) {
        runCatching {
            val engine = requireLocalEngine()
            val existing = db.getMangaSeries(series.id) ?: series
            val existingChapters = db.queryMangaChapters(series.id)
            if (!fetchOnline && existingChapters.isNotEmpty()) {
                return@runCatching existing to existingChapters
            }
            val (detail, remoteChapters) = engine.fetchMangaDetailAndChapters(
                sourceId = existing.sourceId,
                mangaUrl = existing.remoteUrl,
                fallbackTitle = existing.title,
            )
            val byRemoteId = existingChapters.associateBy { it.remoteId }
            val byUrl = existingChapters.filter { it.remoteUrl.isNotBlank() }.associateBy { it.remoteUrl }
            val now = System.currentTimeMillis()
            val mergedChapters = remoteChapters.map { ch ->
                val prev = byRemoteId[ch.remoteId] ?: byUrl[ch.url]
                MangaChapterEntity(
                    id = prev?.id ?: mangaChapterId(LOCAL_MANGA_SERVER_ID, ch.remoteId),
                    seriesId = existing.id,
                    remoteId = prev?.remoteId ?: ch.remoteId,
                    name = ch.name,
                    chapterNumber = ch.chapterNumber,
                    scanlator = ch.scanlator,
                    uploadDate = ch.uploadDate,
                    fetchedAt = prev?.fetchedAt?.takeIf { it > 0L } ?: now,
                    pageCount = maxOf(ch.pageCount, prev?.pageCount ?: 0),
                    isRead = prev?.isRead ?: false,
                    isBookmarked = prev?.isBookmarked ?: false,
                    lastPageRead = prev?.lastPageRead ?: 0,
                    lastReadAt = prev?.lastReadAt ?: 0L,
                    serverDownloaded = false,
                    sourceOrder = ch.sourceOrder,
                    localState = prev?.localState ?: MangaChapterEntity.NONE,
                    localPath = prev?.localPath,
                    localBytes = prev?.localBytes ?: 0L,
                    remoteUrl = ch.url.ifBlank { prev?.remoteUrl.orEmpty() },
                )
            }
            val updated = existing.copy(
                title = detail.title.ifBlank { existing.title },
                author = detail.author.ifBlank { existing.author },
                artist = detail.artist.ifBlank { existing.artist },
                description = detail.description.ifBlank { existing.description },
                status = if (detail.status != "UNKNOWN") detail.status else existing.status,
                genresJson = if (detail.genres.isNotEmpty()) encodeGenresJson(detail.genres) else existing.genresJson,
                sourceId = detail.sourceId.ifBlank { existing.sourceId },
                sourceName = detail.sourceName.ifBlank { existing.sourceName },
                thumbnailUrl = detail.thumbnailUrl ?: existing.thumbnailUrl,
                remoteUrl = detail.url.ifBlank { existing.remoteUrl },
                searchText = buildMangaSearchText(
                    detail.title.ifBlank { existing.title },
                    detail.author.ifBlank { existing.author },
                    detail.artist.ifBlank { existing.artist },
                    detail.genres,
                    detail.sourceName.ifBlank { existing.sourceName },
                ),
            )
            db.upsertMangaSeries(listOf(updated))
            if (mergedChapters.isNotEmpty()) {
                db.upsertMangaChapters(mergedChapters)
                val keepIds = mergedChapters.mapTo(HashSet()) { it.id }
                for (old in existingChapters) {
                    if (old.id !in keepIds && !old.isDownloaded) {
                        db.deleteMangaChapter(old.id)
                    }
                }
            }
            db.recomputeMangaSeriesCounts(existing.id)
            val refreshedSeries = db.getMangaSeries(existing.id) ?: updated
            scope.launch(Dispatchers.IO) {
                if (covers.prefetch(refreshedSeries, null)) db.notifyMangaChanged()
            }
            refreshedSeries to db.queryMangaChapters(existing.id)
        }
    }

    suspend fun syncSeriesDetailAndChapters(
        series: MangaSeriesEntity,
        fetchOnline: Boolean = true,
    ): Result<Pair<MangaSeriesEntity, List<MangaChapterEntity>>> = withContext(Dispatchers.IO) {
        if (series.isLocalComic) {
            return@withContext Result.success((db.getMangaSeries(series.id) ?: series) to db.queryMangaChapters(series.id))
        }
        if (series.isLocalManga) {
            return@withContext syncLocalSeriesDetailAndChapters(series, fetchOnline)
        }
        runCatching {
            val client = activeClient(series.serverId)
            val (detail, remoteChapters) = client.fetchMangaAndChapters(
                mangaId = series.remoteId,
                refreshOnline = fetchOnline,
            )
            val existing = db.getMangaSeries(series.id) ?: series
            val updated = existing.copy(
                title = detail.title.ifBlank { existing.title },
                author = detail.author.ifBlank { existing.author },
                artist = detail.artist.ifBlank { existing.artist },
                description = detail.description.ifBlank { existing.description },
                status = if (detail.status != "UNKNOWN") detail.status else existing.status,
                genresJson = if (detail.genres.isNotEmpty()) encodeGenresJson(detail.genres) else existing.genresJson,
                sourceId = detail.sourceId.ifBlank { existing.sourceId },
                sourceName = detail.sourceName.ifBlank { existing.sourceName },
                thumbnailUrl = detail.thumbnailUrl ?: existing.thumbnailUrl,
                inLibrary = detail.inLibrary,
                unreadCount = detail.unreadCount,
                downloadedCount = maxOf(detail.downloadCount, existing.downloadedCount),
                totalChapters = maxOf(detail.totalChapters, remoteChapters.size),
                searchText = buildMangaSearchText(
                    detail.title.ifBlank { existing.title },
                    detail.author.ifBlank { existing.author },
                    detail.artist.ifBlank { existing.artist },
                    detail.genres,
                    detail.sourceName.ifBlank { existing.sourceName },
                ),
            )
            db.upsertMangaSeries(listOf(updated))
            if (detail.categoryIds.isNotEmpty()) {
                db.replaceSeriesCategories(updated.id, detail.categoryIds)
            }
            db.upsertMangaChapters(remoteChapters.map { it.toDesktopChapter(series.serverId, series.id) })
            updated to db.queryMangaChapters(series.id)
        }
    }

    suspend fun toggleSeriesInLibrary(remoteId: Int, inLibrary: Boolean, seriesId: String? = null): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (seriesId != null && seriesId.startsWith("$LOCAL_COMIC_SERVER_ID:")) {
                if (!inLibrary) {
                    removeLocalComicSeries(seriesId)
                }
                return@runCatching
            }
            if (isLocalMode) {
                ensureLocalReady()
                val sid = mangaSeriesId(LOCAL_MANGA_SERVER_ID, remoteId)
                val existing = db.getMangaSeries(sid) ?: error("Series not found.")
                db.upsertMangaSeries(listOf(existing.copy(inLibrary = inLibrary)))
                if (inLibrary && db.querySeriesCategoryIds(sid).isEmpty()) {
                    val defaultId = db.queryMangaCategories(LOCAL_MANGA_SERVER_ID).firstOrNull { it.isDefault }?.id ?: 0
                    db.replaceSeriesCategories(sid, listOf(defaultId))
                }
                db.recomputeMangaSeriesCounts(sid)
                return@runCatching
            }
            val client = clientOrNull() ?: error("Connect Suwayomi first.")
            client.updateMangaInLibrary(remoteId, inLibrary)
            val sid = mangaSeriesId(client.connection.id, remoteId)
            db.getMangaSeries(sid)?.let { existing ->
                db.upsertMangaSeries(listOf(existing.copy(inLibrary = inLibrary)))
            }
            syncLibrary()
            Unit
        }
    }

    suspend fun updateSeriesCategories(
        remoteId: Int,
        addIds: List<Int>,
        removeIds: List<Int>,
        seriesId: String? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (seriesId != null && seriesId.startsWith("$LOCAL_COMIC_SERVER_ID:")) {
                val current = db.querySeriesCategoryIds(seriesId).toMutableSet()
                current.addAll(addIds)
                current.removeAll(removeIds.toSet())
                db.replaceSeriesCategories(seriesId, current)
                return@runCatching
            }
            if (isLocalMode) {
                val sid = mangaSeriesId(LOCAL_MANGA_SERVER_ID, remoteId)
                val current = db.querySeriesCategoryIds(sid).toMutableSet()
                current.addAll(addIds)
                current.removeAll(removeIds.toSet())
                db.replaceSeriesCategories(sid, current)
                return@runCatching
            }
            (clientOrNull() ?: error("Connect Suwayomi first.")).updateMangaCategories(remoteId, addIds, removeIds)
            syncLibrary()
            Unit
        }
    }

    // ── Local comics (CBZ / CBR / PDF / EPUB — single file & watched folders) ──

    private fun comicFileSha256(file: File): String {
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

    private fun isManagedLocalComicFile(file: File): Boolean {
        val managedRoot = runCatching { paths.localComicsDir.canonicalPath }.getOrNull() ?: return false
        val target = runCatching { file.canonicalPath }.getOrNull() ?: return false
        return target.startsWith(managedRoot + File.separator)
    }

    private fun isManagedCoverFile(file: File): Boolean {
        val managedRoot = runCatching { paths.coversDir.canonicalPath }.getOrNull() ?: return false
        val target = runCatching { file.canonicalPath }.getOrNull() ?: return false
        return target.startsWith(managedRoot + File.separator)
    }

    private fun renderDesktopPdfPageToPng(sourceFile: File, pageIndex: Int, target: File, maxEdge: Int = 1800) {
        // Fast native PDFium path first; falls back cleanly to Apache PDFBox 3.0 if PDFium is unavailable.
        val nativeOk = runCatching {
            app.dandelion.reader.reader.DesktopPdfium.openDocument(sourceFile)?.use { doc ->
                doc.renderPageToPng(pageIndex, maxEdge, target)
            } ?: false
        }.getOrDefault(false)
        if (nativeOk && target.isFile && target.length() > 0L) return

        Loader.loadPDF(sourceFile, app.dandelion.reader.reader.DesktopPdfEngine.pdfStreamCache()).use { doc ->
            require(pageIndex in 0 until doc.numberOfPages) { "PDF page $pageIndex out of range." }
            val page = doc.getPage(pageIndex)
            val box = page.cropBox ?: page.mediaBox
            val rot = ((page.rotation % 360) + 360) % 360
            val rotated = rot == 90 || rot == 270
            val pageW = (if (rotated) box.height else box.width).coerceAtLeast(1f)
            val pageH = (if (rotated) box.width else box.height).coerceAtLeast(1f)
            val scale = (maxEdge.toFloat() / maxOf(pageW, pageH)).coerceIn(0.25f, 3.5f)
            val rendered = app.dandelion.reader.reader.DesktopPdfEngine.createFastRenderer(doc)
                .renderImage(pageIndex, scale, org.apache.pdfbox.rendering.ImageType.RGB)
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, "${target.name}.part")
            try {
                check(javax.imageio.ImageIO.write(rendered, "png", part)) { "Failed to encode PDF page image." }
                java.nio.file.Files.move(part.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally {
                part.delete()
            }
        }
    }

    private suspend fun loadLocalComicChapterPages(chapter: MangaChapterEntity): DesktopChapterPages {
        val rawPath = chapter.localPath?.takeIf { it.isNotBlank() }
            ?: throw IOException("Local comic file is missing.")
        val sourceFile = File(rawPath)
        if (!sourceFile.isFile) {
            throw IOException("Comic file not found on disk: ${sourceFile.name}")
        }
        if (chapter.isLocalComicEpubText) {
            throw IOException("This EPUB is a text book and opens in the EPUB reader.")
        }
        val cacheDir = File(paths.mangaTempCacheDir, "comic_${stableHash(chapter.id).take(16)}").apply { mkdirs() }
        val marker = chapter.remoteUrl
        return when (marker) {
            LOCAL_COMIC_CBZ_MARKER -> {
                val (images, _) = LocalComicSupport.listCbzImages(sourceFile)
                DesktopChapterPages(images.size) { idx, refresh ->
                    withContext(Dispatchers.IO) {
                        val target = File(cacheDir, "%04d.img".format(idx + 1))
                        if (refresh || !target.isFile || target.length() == 0L) {
                            LocalComicSupport.extractCbzEntry(sourceFile, images[idx], target)
                        }
                        target
                    }
                }
            }
            LOCAL_COMIC_CBR_MARKER -> {
                val extracted = LocalComicSupport.extractAllCbrImages(sourceFile, cacheDir)
                DesktopChapterPages(extracted.size) { idx, _ -> extracted[idx] }
            }
            LOCAL_COMIC_PDF_MARKER -> {
                val pageCount = chapter.pageCount.takeIf { it > 0 } ?: DesktopPdfIntegrity.validate(sourceFile)
                val lock = pdfComicLocks.computeIfAbsent(chapter.id) { Mutex() }
                DesktopChapterPages(pageCount) { idx, refresh ->
                    withContext(Dispatchers.IO) {
                        val target = File(cacheDir, "%04d.png".format(idx + 1))
                        if (refresh || !target.isFile || target.length() == 0L) {
                            lock.withLock {
                                if (refresh || !target.isFile || target.length() == 0L) {
                                    renderDesktopPdfPageToPng(sourceFile, idx, target)
                                }
                            }
                        }
                        target
                    }
                }
            }
            LOCAL_COMIC_EPUB_IMAGES_MARKER -> {
                val inspection = LocalComicSupport.inspectEpubForManga(sourceFile)
                val images = inspection.spineImagePaths
                if (images.isEmpty()) throw IOException("No images found in EPUB comic.")
                DesktopChapterPages(images.size) { idx, refresh ->
                    withContext(Dispatchers.IO) {
                        val target = File(cacheDir, "%04d.img".format(idx + 1))
                        if (refresh || !target.isFile || target.length() == 0L) {
                            LocalComicSupport.extractCbzEntry(sourceFile, images[idx], target)
                        }
                        target
                    }
                }
            }
            else -> throw IOException("Unsupported local comic format.")
        }
    }

    suspend fun importLocalComic(sourceFile: File): Result<MangaSeriesEntity> = withContext(Dispatchers.IO) {
        comicMutex.withLock {
            runCatching {
                val canonical = sourceFile.canonicalFile
                if (!canonical.isFile || !canonical.canRead()) {
                    throw IOException("Selected comic file is not readable.")
                }
                val format = LocalComicSupport.detectFormat(canonical, canonical.name)
                    ?: throw IOException("Unsupported comic file: ${canonical.name}")
                val contentHash = comicFileSha256(canonical)
                val dest = if (isManagedLocalComicFile(canonical)) {
                    canonical
                } else {
                    val safeStem = sanitizeFileName(canonical.nameWithoutExtension, maxLen = 90, fallback = "comic")
                    val target = File(paths.localComicsDir, "${safeStem}_${contentHash.take(8)}.${format.extension}")
                    target.parentFile?.mkdirs()
                    if (!target.isFile || target.length() != canonical.length()) {
                        canonical.copyTo(target, overwrite = true)
                    }
                    target
                }
                val (series, _) = indexLocalComicFileLocked(
                    comicFile = dest,
                    displayFileName = canonical.name,
                    relativePath = canonical.name,
                    folderId = null,
                    contentHash = contentHash,
                )
                _syncMessage.value = app.dandelion.reader.i18n.tr(
                    "Added \"${series.title}\" to Manga library",
                    "\"${series.title}\" añadido a la biblioteca de Manga",
                )
                series
            }
        }
    }

    suspend fun addLocalComicFolder(folderDir: File): Result<Pair<LocalFolderEntity, LocalFolderScanSummary>> =
        withContext(Dispatchers.IO) {
            comicMutex.withLock {
                _syncing.value = true
                _syncError.value = null
                try {
                    val canonical = folderDir.canonicalFile
                    if (!canonical.isDirectory || !canonical.canRead()) {
                        return@withLock Result.failure(IOException("Selected folder is not accessible."))
                    }
                    val folderId = stableHash("$LOCAL_FOLDER_SCOPE_MANGA|${canonical.absolutePath}")
                    val existing = db.getLocalFolder(folderId)
                    val displayName = canonical.name.ifBlank { canonical.absolutePath }
                    val now = System.currentTimeMillis()
                    val folder = LocalFolderEntity(
                        id = folderId,
                        uri = canonical.absolutePath,
                        displayName = displayName,
                        pathLabel = canonical.absolutePath,
                        addedAt = existing?.addedAt ?: now,
                        lastScannedAt = existing?.lastScannedAt ?: 0L,
                        bookCount = existing?.bookCount ?: 0,
                        lastError = null,
                        scope = LOCAL_FOLDER_SCOPE_MANGA,
                    )
                    db.upsertLocalFolder(folder)
                    val summary = scanLocalComicFoldersLocked(listOf(folder))
                    val updated = db.getLocalFolder(folderId) ?: folder
                    _syncMessage.value = LocalComicSupport.formatAddComicFolderMessage(updated.displayName, summary)
                    Result.success(updated to summary)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    _syncError.value = e.message ?: "Could not add comic folder."
                    Result.failure(e)
                } finally {
                    _syncing.value = false
                }
            }
        }

    suspend fun scanLocalComicFolders(): Result<LocalFolderScanSummary> = withContext(Dispatchers.IO) {
        comicMutex.withLock {
            val folders = db.queryLocalFolders(LOCAL_FOLDER_SCOPE_MANGA)
            if (folders.isEmpty()) return@withLock Result.success(LocalFolderScanSummary())
            _syncing.value = true
            _syncError.value = null
            try {
                val summary = scanLocalComicFoldersLocked(folders)
                _syncMessage.value = LocalFolderSupport.formatRescanSummaryMessage(summary)
                    ?: app.dandelion.reader.i18n.tr("Comic folders are up to date", "Las carpetas de cómics están al día")
                if (summary.folderErrors.isNotEmpty()) {
                    _syncError.value = summary.folderErrors.first()
                }
                Result.success(summary)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                _syncError.value = e.message ?: "Comic folder scan failed."
                Result.failure(e)
            } finally {
                _syncing.value = false
            }
        }
    }

    suspend fun removeLocalComicFolder(folderId: String) = withContext(Dispatchers.IO) {
        comicMutex.withLock {
            val folder = db.getLocalFolder(folderId) ?: return@withLock
            val removedEntries = db.queryLocalFolderEntries(folderId)
            val removedPathsByChapter = removedEntries.groupBy({ it.bookId }, { it.sourceUri })
            db.deleteLocalFolder(folderId)
            val touchedSeries = HashSet<String>()
            for ((chapterId, removedPaths) in removedPathsByChapter) {
                reconcileComicChapterAfterFolderRemoval(chapterId, removedPaths.toSet())?.let { touchedSeries += it }
            }
            for (seriesId in touchedSeries) {
                cleanupOrReindexLocalComicSeries(seriesId)
            }
            _syncMessage.value = app.dandelion.reader.i18n.tr(
                "Removed comic folder \"${folder.displayName}\"",
                "Carpeta de cómics \"${folder.displayName}\" eliminada",
            )
        }
    }

    suspend fun removeLocalComicSeries(seriesId: String) = withContext(Dispatchers.IO) {
        comicMutex.withLock {
            val series = db.getMangaSeries(seriesId) ?: return@withLock
            if (!series.isLocalComic) return@withLock
            val chapters = db.queryMangaChapters(seriesId)
            val affectedFolderIds = HashSet<String>()
            for (ch in chapters) {
                val entries = db.queryLocalFolderEntriesForBook(ch.id)
                for (entry in entries) {
                    affectedFolderIds += entry.folderId
                    db.deleteLocalFolderEntry(entry.folderId, entry.sourceUri)
                }
                // Only delete files managed inside Dandelion's Local comics folder — NEVER user files in watched folders.
                ch.localPath?.let(::File)?.let { f ->
                    if (f.isFile && isManagedLocalComicFile(f)) f.delete()
                }
                File(paths.mangaTempCacheDir, "comic_${stableHash(ch.id).take(16)}").deleteRecursively()
                db.deleteMangaChapter(ch.id)
            }
            series.coverPath?.let(::File)?.let { coverFile ->
                if (coverFile.isFile && isManagedCoverFile(coverFile)) coverFile.delete()
            }
            db.deleteMangaSeries(seriesId)
            for (fid in affectedFolderIds) {
                val folder = db.getLocalFolder(fid) ?: continue
                val remaining = db.queryLocalFolderEntries(fid).map { it.bookId }.distinct().size
                db.upsertLocalFolder(folder.copy(bookCount = remaining))
            }
        }
    }

    private suspend fun scanLocalComicFoldersLocked(folders: List<LocalFolderEntity>): LocalFolderScanSummary {
        var total = LocalFolderScanSummary()
        for (folder in folders) {
            currentCoroutineContext().ensureActive()
            total += scanSingleLocalComicFolderLocked(folder)
        }
        return total
    }

    private suspend fun scanSingleLocalComicFolderLocked(folder: LocalFolderEntity): LocalFolderScanSummary {
        val scanGen = System.currentTimeMillis()
        val rootDir = File(folder.uri)
        if (!rootDir.isDirectory || !rootDir.canRead()) {
            val errMsg = app.dandelion.reader.i18n.tr(
                "Folder \"${folder.displayName}\" is currently unavailable.",
                "La carpeta \"${folder.displayName}\" no está disponible en este momento.",
            )
            db.upsertLocalFolder(folder.copy(lastError = errMsg))
            return LocalFolderScanSummary(foldersScanned = 1, folderErrors = listOf(errMsg))
        }

        val discovered = enumerateDesktopComicFolder(rootDir)
        val existingBySource = db.queryLocalFolderEntries(folder.id).associateBy { it.sourceUri }
        val seenSources = HashSet<String>(discovered.size)
        val activeChapterIds = HashSet<String>(discovered.size)
        val touchedSeriesIds = HashSet<String>()
        var added = 0
        var updated = 0
        var skippedInvalid = 0

        for ((file, relativePath) in discovered) {
            currentCoroutineContext().ensureActive()
            val sourceUri = file.absolutePath
            seenSources += sourceUri
            val size = file.length()
            val lastMod = file.lastModified()
            val prev = existingBySource[sourceUri]
            val existingChapter = prev?.let { db.getMangaChapter(it.bookId) }
            val prevEntryValid = prev != null &&
                existingChapter != null &&
                size > 0L &&
                prev.fileSize == size &&
                prev.lastModified > 0L &&
                prev.lastModified == lastMod &&
                existingChapter.localPath?.let(::File)?.isFile == true
            if (prevEntryValid) {
                if (prev.relativePath != relativePath) {
                    db.upsertLocalFolderEntry(prev.copy(relativePath = relativePath, scannedAt = scanGen))
                }
                activeChapterIds += existingChapter.id
                continue
            }

            val indexed = runCatching {
                val contentHash = comicFileSha256(file)
                indexLocalComicFileLocked(
                    comicFile = file,
                    displayFileName = file.name,
                    relativePath = relativePath,
                    folderId = folder.id,
                    contentHash = contentHash,
                )
            }
            if (indexed.isFailure) {
                val err = indexed.exceptionOrNull()
                if (err is CancellationException) throw err
                skippedInvalid++
                continue
            }
            val (series, chapter) = indexed.getOrThrow()
            val existedBefore = prev != null && existingChapter != null && prev.bookId == chapter.id
            if (existedBefore) updated++ else added++

            db.upsertLocalFolderEntry(
                LocalFolderEntryEntity(
                    folderId = folder.id,
                    sourceUri = sourceUri,
                    bookId = chapter.id,
                    relativePath = relativePath,
                    fileSize = size,
                    lastModified = lastMod,
                    scannedAt = scanGen,
                ),
            )
            activeChapterIds += chapter.id
            touchedSeriesIds += series.id
            if (prev != null && prev.bookId != chapter.id) {
                reconcileComicChapterAfterFolderRemoval(prev.bookId, setOf(sourceUri))?.let { touchedSeriesIds += it }
            }
        }

        var removed = 0
        for ((sourceUri, stale) in existingBySource) {
            if (sourceUri !in seenSources) {
                db.deleteLocalFolderEntry(folder.id, sourceUri)
                val affectedSeries = reconcileComicChapterAfterFolderRemoval(stale.bookId, setOf(sourceUri))
                if (affectedSeries != null) {
                    touchedSeriesIds += affectedSeries
                    removed++
                }
            }
        }

        for (seriesId in touchedSeriesIds) {
            cleanupOrReindexLocalComicSeries(seriesId)
        }

        db.upsertLocalFolder(
            folder.copy(
                lastScannedAt = scanGen,
                bookCount = activeChapterIds.size,
                lastError = null,
            ),
        )
        return LocalFolderScanSummary(
            foldersScanned = 1,
            booksAdded = added,
            booksUpdated = updated,
            booksRemoved = removed,
            totalMatchedFiles = activeChapterIds.size,
            skippedInvalid = skippedInvalid,
        )
    }

    private fun indexLocalComicFileLocked(
        comicFile: File,
        displayFileName: String,
        relativePath: String,
        folderId: String?,
        contentHash: String,
    ): Pair<MangaSeriesEntity, MangaChapterEntity> {
        val format = LocalComicSupport.detectFormat(comicFile, displayFileName)
            ?: throw IOException("Unsupported comic format: $displayFileName")
        val now = System.currentTimeMillis()
        var comicInfo: ComicInfoMetadata? = null
        var marker = format.marker
        var pageCount = 0
        var fallbackTitle = LocalComicSupport.cleanComicTitle(displayFileName)
        var author = ""
        var artist = ""
        var description = ""
        var genres = emptyList<String>()
        val coverTarget = File(paths.coversDir, "comic_${contentHash.take(16)}.img")
        var coverExtracted = coverTarget.isFile && coverTarget.length() > 0L

        when (format) {
            LocalComicFormat.CBZ -> {
                val (images, info) = LocalComicSupport.listCbzImages(comicFile)
                pageCount = images.size
                comicInfo = info
                if (!coverExtracted) {
                    coverExtracted = runCatching {
                        LocalComicSupport.extractCbzEntry(comicFile, images.first(), coverTarget)
                        coverTarget.isFile && coverTarget.length() > 0L
                    }.getOrDefault(false)
                }
            }
            LocalComicFormat.CBR -> {
                val (images, info) = LocalComicSupport.listCbrImages(comicFile)
                pageCount = images.size
                comicInfo = info
                if (!coverExtracted) {
                    coverExtracted = runCatching {
                        LocalComicSupport.extractCbrSingleImage(comicFile, images.first(), coverTarget)
                        coverTarget.isFile && coverTarget.length() > 0L
                    }.getOrDefault(false)
                }
            }
            LocalComicFormat.PDF -> {
                pageCount = DesktopPdfIntegrity.validate(comicFile)
                Loader.loadPDF(comicFile, app.dandelion.reader.reader.DesktopPdfEngine.pdfStreamCache()).use { doc ->
                    val meta = app.dandelion.reader.reader.DesktopPdfEngine.readRichMetadata(doc, displayFileName)
                    fallbackTitle = meta.title.ifBlank { fallbackTitle }
                    author = meta.authors.joinToString(", ")
                    description = meta.description
                    genres = meta.tags
                    if (!coverExtracted) {
                        coverExtracted = runCatching {
                            renderDesktopPdfPageToPng(comicFile, 0, coverTarget, maxEdge = 760)
                            coverTarget.isFile && coverTarget.length() > 0L
                        }.getOrDefault(false)
                    }
                }
            }
            LocalComicFormat.EPUB -> {
                val inspection = LocalComicSupport.inspectEpubForManga(comicFile, displayFileName)
                fallbackTitle = inspection.title.ifBlank { fallbackTitle }
                author = inspection.author
                description = inspection.description
                genres = inspection.genres
                if (inspection.isImageComic) {
                    marker = LOCAL_COMIC_EPUB_IMAGES_MARKER
                    pageCount = inspection.spineImagePaths.size
                } else {
                    marker = LOCAL_COMIC_EPUB_TEXT_MARKER
                    pageCount = 1
                }
                val coverEntry = inspection.coverImagePath
                if (!coverExtracted && coverEntry != null) {
                    coverExtracted = runCatching {
                        LocalComicSupport.extractCbzEntry(comicFile, coverEntry, coverTarget)
                        coverTarget.isFile && coverTarget.length() > 0L
                    }.getOrDefault(false)
                }
            }
        }

        if (comicInfo != null) {
            if (comicInfo.writer.isNotBlank()) author = comicInfo.writer
            if (comicInfo.penciller.isNotBlank()) artist = comicInfo.penciller
            if (comicInfo.summary.isNotBlank()) description = comicInfo.summary
            if (comicInfo.genres.isNotEmpty()) genres = comicInfo.genres
        }

        val grouping = LocalComicSupport.groupComic(
            folderId = folderId,
            relativePath = relativePath,
            fileName = displayFileName,
            fileContentHash = contentHash,
            comicInfo = comicInfo,
        )
        val seriesRemoteId = LocalComicSupport.stableRemoteId("series:${grouping.seriesKey}")
        val seriesId = mangaSeriesId(LOCAL_COMIC_SERVER_ID, seriesRemoteId)
        val chapterKey = if (folderId != null) {
            "chapter:$folderId:${comicFile.absolutePath}"
        } else {
            "chapter:single:$contentHash"
        }
        val chapterRemoteId = LocalComicSupport.stableRemoteId(chapterKey)
        val chapterId = mangaChapterId(LOCAL_COMIC_SERVER_ID, chapterRemoteId)

        val existingSeries = db.getMangaSeries(seriesId)
        val existingChapter = db.getMangaChapter(chapterId)
        val coverPath = existingSeries?.coverPath?.takeIf { File(it).isFile }
            ?: coverTarget.takeIf { coverExtracted && it.isFile }?.absolutePath
        val resolvedSeriesTitle = if (grouping.seriesKey.startsWith("single:")) {
            fallbackTitle.ifBlank { grouping.seriesTitle }
        } else {
            grouping.seriesTitle
        }
        val resolvedSourceName = buildString {
            append(LOCAL_COMIC_SOURCE_NAME)
            append(" · ")
            append(format.label)
        }
        val seriesEntity = MangaSeriesEntity(
            id = seriesId,
            serverId = LOCAL_COMIC_SERVER_ID,
            remoteId = seriesRemoteId,
            title = existingSeries?.title?.ifBlank { resolvedSeriesTitle } ?: resolvedSeriesTitle,
            author = existingSeries?.author?.ifBlank { author } ?: author,
            artist = existingSeries?.artist?.ifBlank { artist } ?: artist,
            description = existingSeries?.description?.ifBlank { description } ?: description,
            status = existingSeries?.status ?: "COMPLETED",
            genresJson = existingSeries?.genresJson?.takeIf { it != "[]" } ?: encodeGenresJson(genres),
            sourceId = LOCAL_COMIC_SOURCE_ID,
            sourceName = existingSeries?.sourceName?.ifBlank { resolvedSourceName } ?: resolvedSourceName,
            thumbnailUrl = null,
            coverPath = coverPath,
            inLibrary = true,
            unreadCount = existingSeries?.unreadCount ?: 1,
            downloadedCount = existingSeries?.downloadedCount ?: 1,
            totalChapters = existingSeries?.totalChapters ?: 1,
            lastReadAt = existingSeries?.lastReadAt ?: 0L,
            latestChapterAt = maxOf(existingSeries?.latestChapterAt ?: 0L, comicFile.lastModified().takeIf { it > 0L } ?: now),
            preferredReaderMode = existingSeries?.preferredReaderMode
                ?: when (comicInfo?.isManga) {
                    true -> MangaReaderMode.PAGED_RTL.name
                    false -> MangaReaderMode.PAGED_LTR.name
                    null -> null
                },
            searchText = buildMangaSearchText(
                resolvedSeriesTitle,
                author,
                artist,
                genres,
                "$resolvedSourceName ${format.extension}",
            ),
            remoteUrl = comicFile.parentFile?.absolutePath.orEmpty(),
        )
        db.upsertMangaSeries(listOf(seriesEntity))

        val scanlatorLabel = if (marker == LOCAL_COMIC_EPUB_TEXT_MARKER) "EPUB" else format.label
        val chapterEntity = MangaChapterEntity(
            id = chapterId,
            seriesId = seriesId,
            remoteId = chapterRemoteId,
            name = grouping.chapterName,
            chapterNumber = grouping.chapterNumber,
            scanlator = scanlatorLabel,
            uploadDate = comicFile.lastModified().takeIf { it > 0L } ?: now,
            fetchedAt = existingChapter?.fetchedAt?.takeIf { it > 0L } ?: now,
            pageCount = pageCount,
            isRead = existingChapter?.isRead ?: false,
            isBookmarked = existingChapter?.isBookmarked ?: false,
            lastPageRead = existingChapter?.lastPageRead ?: 0,
            lastReadAt = existingChapter?.lastReadAt ?: 0L,
            serverDownloaded = false,
            sourceOrder = existingChapter?.sourceOrder ?: 1,
            localState = MangaChapterEntity.READY,
            localPath = comicFile.absolutePath,
            localBytes = comicFile.length(),
            remoteUrl = marker,
        )
        db.upsertMangaChapters(listOf(chapterEntity))
        reindexLocalComicSeriesChapters(seriesId)
        val refreshedSeries = db.getMangaSeries(seriesId) ?: seriesEntity
        val refreshedChapter = db.getMangaChapter(chapterId) ?: chapterEntity
        return refreshedSeries to refreshedChapter
    }

    private fun reconcileComicChapterAfterFolderRemoval(chapterId: String, removedPaths: Set<String>): String? {
        val chapter = db.getMangaChapter(chapterId) ?: return null
        val remainingEntries = db.queryLocalFolderEntriesForBook(chapterId)
        if (remainingEntries.isNotEmpty()) {
            val currentPath = chapter.localPath
            if (currentPath == null || currentPath in removedPaths || !File(currentPath).isFile) {
                val replacement = remainingEntries.map { File(it.sourceUri) }.firstOrNull { it.isFile }
                if (replacement != null) {
                    db.upsertMangaChapters(listOf(chapter.copy(localPath = replacement.absolutePath, localBytes = replacement.length())))
                }
            }
            return null
        }
        val currentFile = chapter.localPath?.let(::File)
        if (currentFile != null && currentFile.absolutePath !in removedPaths && currentFile.isFile && isManagedLocalComicFile(currentFile)) {
            return null
        }
        File(paths.mangaTempCacheDir, "comic_${stableHash(chapterId).take(16)}").deleteRecursively()
        db.deleteMangaChapter(chapterId)
        return chapter.seriesId
    }

    private fun cleanupOrReindexLocalComicSeries(seriesId: String) {
        val remaining = db.queryMangaChapters(seriesId)
        if (remaining.isEmpty()) {
            db.getMangaSeries(seriesId)?.coverPath?.let(::File)?.let { f ->
                if (f.isFile && isManagedCoverFile(f)) f.delete()
            }
            db.deleteMangaSeries(seriesId)
        } else {
            reindexLocalComicSeriesChapters(seriesId)
        }
    }

    private fun reindexLocalComicSeriesChapters(seriesId: String) {
        val chapters = db.queryMangaChapters(seriesId)
        if (chapters.isEmpty()) return
        val ordered = chapters.sortedWith { a, b ->
            val numCmp = a.chapterNumber.compareTo(b.chapterNumber)
            if (numCmp != 0 && a.chapterNumber >= 0f && b.chapterNumber >= 0f) numCmp
            else LocalComicSupport.naturalCompare(a.name, b.name)
        }
        val updated = ordered.mapIndexedNotNull { idx, ch ->
            val order = idx + 1
            if (ch.sourceOrder == order) null else ch.copy(sourceOrder = order)
        }
        if (updated.isNotEmpty()) db.upsertMangaChapters(updated)
        db.recomputeMangaSeriesCounts(seriesId)
    }

    private fun enumerateDesktopComicFolder(rootDir: File): List<Pair<File, String>> {
        val results = ArrayList<Pair<File, String>>()
        val visitedDirs = HashSet<String>()
        val queue = ArrayDeque<Triple<File, String, Int>>()
        val canonicalRoot = runCatching { rootDir.canonicalFile }.getOrDefault(rootDir)
        visitedDirs += canonicalRoot.path
        queue.addLast(Triple(canonicalRoot, "", 0))

        while (queue.isNotEmpty() && results.size < LocalFolderSupport.MAX_FILES_PER_FOLDER) {
            val (dir, relPrefix, depth) = queue.removeFirst()
            val children = dir.listFiles()?.sortedWith { a, b -> LocalComicSupport.naturalCompare(a.name, b.name) } ?: continue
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
                    if (!LocalComicSupport.isSupportedComicFileName(child.name)) continue
                    val canonicalFile = runCatching { child.canonicalFile }.getOrDefault(child)
                    val childRel = LocalFolderSupport.normalizeRelativePath(relPrefix, child.name)
                    results += canonicalFile to childRel
                }
            }
        }
        return results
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
                val scopeId = if (isLocalMode) LOCAL_MANGA_SERVER_ID else connections.connection.value?.id ?: continue
                val before = db.queryRecentMangaUpdates(scopeId, 10).map { u -> u.chapter.id }.toSet()
                if (syncLibrary().isSuccess) {
                    val after = db.queryRecentMangaUpdates(scopeId, 10)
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
