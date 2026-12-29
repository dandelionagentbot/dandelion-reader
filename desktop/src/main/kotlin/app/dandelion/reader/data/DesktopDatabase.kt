@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.dandelion.reader.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.sql.Connection as SqlConnection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/**
 * SQLite database matching Android Room `LibraryDatabase` v7 schema, backed by `sqlite-jdbc`
 * with WAL mode and reactive Flow invalidation.
 */
class DesktopDatabase(private val dbFile: File) : AutoCloseable {
    private val lock = Any()
    private val conn: SqlConnection
    @Volatile private var closed = false
    val isClosed: Boolean get() = closed
    private val booksSignal = MutableStateFlow(0L)
    private val shelvesSignal = MutableStateFlow(0L)
    private val localFoldersSignal = MutableStateFlow(0L)
    private val sessionsSignal = MutableStateFlow(0L)
    private val bookmarksSignal = MutableStateFlow(0L)
    private val highlightsSignal = MutableStateFlow(0L)
    private val drawingsSignal = MutableStateFlow(0L)
    private val mangaSignal = MutableStateFlow(0L)

    init {
        dbFile.parentFile?.mkdirs()
        conn = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        synchronized(lock) {
            conn.createStatement().use { st ->
                st.execute("PRAGMA journal_mode=WAL")
                st.execute("PRAGMA synchronous=NORMAL")
                st.execute("PRAGMA foreign_keys=ON")
                createSchema(st)
            }
        }
    }

    private fun createSchema(st: java.sql.Statement) {
        st.execute(
            """
            CREATE TABLE IF NOT EXISTS books (
                id TEXT PRIMARY KEY NOT NULL,
                libraryKey TEXT NOT NULL,
                remoteId TEXT NOT NULL,
                title TEXT NOT NULL,
                authors TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '[]',
                series TEXT NOT NULL DEFAULT '',
                coverUrl TEXT,
                coverPath TEXT,
                pdfUrl TEXT,
                pdfBytes INTEGER NOT NULL DEFAULT 0,
                revision TEXT NOT NULL DEFAULT '',
                searchText TEXT NOT NULL DEFAULT '',
                seenAt INTEGER NOT NULL DEFAULT 0,
                available INTEGER NOT NULL DEFAULT 1,
                publishedAt INTEGER NOT NULL DEFAULT 0,
                language TEXT NOT NULL DEFAULT '',
                publisher TEXT NOT NULL DEFAULT '',
                isbn TEXT NOT NULL DEFAULT '',
                formats TEXT NOT NULL DEFAULT '[]'
            )
            """.trimIndent(),
        )
        val columns = st.executeQuery("PRAGMA table_info(books)").use { rows ->
            buildSet { while (rows.next()) add(rows.getString("name")) }
        }
        if ("epubUrl" !in columns) st.execute("ALTER TABLE books ADD COLUMN epubUrl TEXT")
        if ("epubBytes" !in columns) st.execute("ALTER TABLE books ADD COLUMN epubBytes INTEGER NOT NULL DEFAULT 0")
        st.execute("CREATE INDEX IF NOT EXISTS idx_books_libraryKey ON books(libraryKey)")

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS progress (
                bookId TEXT PRIMARY KEY NOT NULL,
                page INTEGER NOT NULL DEFAULT 0,
                pageCount INTEGER NOT NULL DEFAULT 0,
                offset REAL NOT NULL DEFAULT 0,
                mode TEXT NOT NULL DEFAULT 'CONTINUOUS',
                started INTEGER NOT NULL DEFAULT 1,
                finished INTEGER NOT NULL DEFAULT 0,
                lastRead INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS downloads (
                bookId TEXT PRIMARY KEY NOT NULL,
                state TEXT NOT NULL,
                bytes INTEGER NOT NULL DEFAULT 0,
                total INTEGER NOT NULL DEFAULT 0,
                path TEXT,
                error TEXT
            )
            """.trimIndent(),
        )

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS reading_sessions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                bookId TEXT NOT NULL,
                bookTitle TEXT NOT NULL,
                startedAt INTEGER NOT NULL,
                endedAt INTEGER NOT NULL,
                durationMs INTEGER NOT NULL,
                pagesRead INTEGER NOT NULL,
                startPage INTEGER NOT NULL,
                endPage INTEGER NOT NULL,
                dayKey TEXT NOT NULL
            )
            """.trimIndent(),
        )
        st.execute("CREATE INDEX IF NOT EXISTS idx_sessions_endedAt ON reading_sessions(endedAt)")

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS pdf_page_cache (
                bookId TEXT PRIMARY KEY NOT NULL,
                fileLength INTEGER NOT NULL,
                lastModified INTEGER NOT NULL,
                pageCount INTEGER NOT NULL,
                dimensionsJson TEXT NOT NULL
            )
            """.trimIndent(),
        )

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS pdf_crop_cache (
                bookId TEXT PRIMARY KEY NOT NULL,
                fileLength INTEGER NOT NULL,
                lastModified INTEGER NOT NULL,
                cropsJson TEXT NOT NULL
            )
            """.trimIndent(),
        )

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS pdf_bookmarks (
                bookId TEXT NOT NULL,
                page INTEGER NOT NULL,
                label TEXT NOT NULL DEFAULT '',
                createdAt INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (bookId, page)
            )
            """.trimIndent(),
        )

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS pdf_highlights (
                id TEXT PRIMARY KEY NOT NULL,
                bookId TEXT NOT NULL,
                page INTEGER NOT NULL,
                colorArgb INTEGER NOT NULL,
                text TEXT NOT NULL DEFAULT '',
                comment TEXT NOT NULL DEFAULT '',
                rectsJson TEXT NOT NULL,
                createdAt INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        val highlightColumns = st.executeQuery("PRAGMA table_info(pdf_highlights)").use { rows ->
            buildSet { while (rows.next()) add(rows.getString("name")) }
        }
        if ("comment" !in highlightColumns) {
            st.execute("ALTER TABLE pdf_highlights ADD COLUMN comment TEXT NOT NULL DEFAULT ''")
        }
        st.execute("CREATE INDEX IF NOT EXISTS index_pdf_highlights_bookId ON pdf_highlights(bookId)")
        st.execute("CREATE INDEX IF NOT EXISTS index_pdf_highlights_bookId_page ON pdf_highlights(bookId, page)")

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS pdf_drawings (
                id TEXT PRIMARY KEY NOT NULL,
                bookId TEXT NOT NULL,
                page INTEGER NOT NULL,
                colorArgb INTEGER NOT NULL,
                strokeWidth REAL NOT NULL DEFAULT 0.004,
                pointsJson TEXT NOT NULL,
                anchorFraction REAL NOT NULL DEFAULT 0,
                createdAt INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        st.execute("CREATE INDEX IF NOT EXISTS index_pdf_drawings_bookId ON pdf_drawings(bookId)")
        st.execute("CREATE INDEX IF NOT EXISTS index_pdf_drawings_bookId_page ON pdf_drawings(bookId, page)")

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS book_shelves (
                libraryKey TEXT NOT NULL,
                id TEXT NOT NULL,
                name TEXT NOT NULL,
                isMagic INTEGER NOT NULL DEFAULT 0,
                sortOrder INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (libraryKey, id)
            )
            """.trimIndent(),
        )
        st.execute("CREATE INDEX IF NOT EXISTS index_book_shelves_libraryKey ON book_shelves(libraryKey)")

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS book_shelf_cross_ref (
                libraryKey TEXT NOT NULL,
                shelfId TEXT NOT NULL,
                bookId TEXT NOT NULL,
                PRIMARY KEY (libraryKey, shelfId, bookId)
            )
            """.trimIndent(),
        )
        st.execute("CREATE INDEX IF NOT EXISTS index_book_shelf_cross_ref_libraryKey ON book_shelf_cross_ref(libraryKey)")
        st.execute("CREATE INDEX IF NOT EXISTS index_book_shelf_cross_ref_shelfId ON book_shelf_cross_ref(shelfId)")
        st.execute("CREATE INDEX IF NOT EXISTS index_book_shelf_cross_ref_bookId ON book_shelf_cross_ref(bookId)")

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS local_folders (
                id TEXT PRIMARY KEY NOT NULL,
                uri TEXT NOT NULL,
                displayName TEXT NOT NULL,
                pathLabel TEXT NOT NULL DEFAULT '',
                addedAt INTEGER NOT NULL DEFAULT 0,
                lastScannedAt INTEGER NOT NULL DEFAULT 0,
                bookCount INTEGER NOT NULL DEFAULT 0,
                lastError TEXT,
                scope TEXT NOT NULL DEFAULT 'books'
            )
            """.trimIndent(),
        )
        val localFolderCols = st.executeQuery("PRAGMA table_info(local_folders)").use { rows ->
            buildSet { while (rows.next()) add(rows.getString("name")) }
        }
        if ("scope" !in localFolderCols) {
            st.execute("ALTER TABLE local_folders ADD COLUMN scope TEXT NOT NULL DEFAULT 'books'")
        }

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS local_folder_entries (
                folderId TEXT NOT NULL,
                sourceUri TEXT NOT NULL,
                bookId TEXT NOT NULL,
                relativePath TEXT NOT NULL DEFAULT '',
                fileSize INTEGER NOT NULL DEFAULT 0,
                lastModified INTEGER NOT NULL DEFAULT 0,
                scannedAt INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (folderId, sourceUri)
            )
            """.trimIndent(),
        )
        st.execute("CREATE INDEX IF NOT EXISTS index_local_folder_entries_folderId ON local_folder_entries(folderId)")
        st.execute("CREATE INDEX IF NOT EXISTS index_local_folder_entries_bookId ON local_folder_entries(bookId)")

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS manga_categories (
                serverId TEXT NOT NULL,
                id INTEGER NOT NULL,
                name TEXT NOT NULL,
                sortOrder INTEGER NOT NULL DEFAULT 0,
                isDefault INTEGER NOT NULL DEFAULT 0,
                hidden INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (serverId, id)
            )
            """.trimIndent(),
        )

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS manga_series (
                id TEXT PRIMARY KEY NOT NULL,
                serverId TEXT NOT NULL,
                remoteId INTEGER NOT NULL,
                title TEXT NOT NULL,
                author TEXT NOT NULL DEFAULT '',
                artist TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'UNKNOWN',
                genresJson TEXT NOT NULL DEFAULT '[]',
                sourceId TEXT NOT NULL DEFAULT '',
                sourceName TEXT NOT NULL DEFAULT '',
                thumbnailUrl TEXT,
                coverPath TEXT,
                inLibrary INTEGER NOT NULL DEFAULT 0,
                unreadCount INTEGER NOT NULL DEFAULT 0,
                downloadedCount INTEGER NOT NULL DEFAULT 0,
                totalChapters INTEGER NOT NULL DEFAULT 0,
                lastReadAt INTEGER NOT NULL DEFAULT 0,
                latestChapterAt INTEGER NOT NULL DEFAULT 0,
                preferredReaderMode TEXT,
                searchText TEXT NOT NULL DEFAULT '',
                remoteUrl TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        val mangaSeriesCols = st.executeQuery("PRAGMA table_info(manga_series)").use { rows ->
            buildSet { while (rows.next()) add(rows.getString("name")) }
        }
        if ("remoteUrl" !in mangaSeriesCols) {
            st.execute("ALTER TABLE manga_series ADD COLUMN remoteUrl TEXT NOT NULL DEFAULT ''")
        }
        st.execute("CREATE INDEX IF NOT EXISTS idx_manga_series_server ON manga_series(serverId)")

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS manga_category_cross_ref (
                seriesId TEXT NOT NULL,
                categoryId INTEGER NOT NULL,
                PRIMARY KEY (seriesId, categoryId)
            )
            """.trimIndent(),
        )

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS manga_chapters (
                id TEXT PRIMARY KEY NOT NULL,
                seriesId TEXT NOT NULL,
                remoteId INTEGER NOT NULL,
                name TEXT NOT NULL,
                chapterNumber REAL NOT NULL DEFAULT -1,
                scanlator TEXT NOT NULL DEFAULT '',
                uploadDate INTEGER NOT NULL DEFAULT 0,
                fetchedAt INTEGER NOT NULL DEFAULT 0,
                pageCount INTEGER NOT NULL DEFAULT 0,
                isRead INTEGER NOT NULL DEFAULT 0,
                isBookmarked INTEGER NOT NULL DEFAULT 0,
                lastPageRead INTEGER NOT NULL DEFAULT 0,
                lastReadAt INTEGER NOT NULL DEFAULT 0,
                localState TEXT NOT NULL DEFAULT 'none',
                localPath TEXT,
                localBytes INTEGER NOT NULL DEFAULT 0,
                serverDownloaded INTEGER NOT NULL DEFAULT 0,
                sourceOrder INTEGER NOT NULL DEFAULT 0,
                remoteUrl TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        val mangaChapterCols = st.executeQuery("PRAGMA table_info(manga_chapters)").use { rows ->
            buildSet { while (rows.next()) add(rows.getString("name")) }
        }
        if ("remoteUrl" !in mangaChapterCols) {
            st.execute("ALTER TABLE manga_chapters ADD COLUMN remoteUrl TEXT NOT NULL DEFAULT ''")
        }
        st.execute("CREATE INDEX IF NOT EXISTS idx_manga_chapters_series ON manga_chapters(seriesId)")

        st.execute(
            """
            CREATE TABLE IF NOT EXISTS pending_manga_sync (
                chapterId TEXT PRIMARY KEY NOT NULL,
                serverId TEXT NOT NULL,
                remoteChapterId INTEGER NOT NULL,
                isRead INTEGER,
                lastPageRead INTEGER,
                isBookmarked INTEGER,
                updatedAt INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
    }

    private class QuerySnapshot<T>(val value: T)

    private fun <T> observeQuery(signal: StateFlow<Long>, query: () -> T): Flow<T> = signal
        .transformLatest {
            if (closed) return@transformLatest
            val snapshot = withContext(Dispatchers.IO) {
                synchronized(lock) {
                    if (closed || conn.isClosed) null else QuerySnapshot(query())
                }
            }
            if (snapshot != null) emit(snapshot.value)
        }

    private fun <T> dbRead(closedDefault: T, block: () -> T): T = synchronized(lock) {
        if (closed || conn.isClosed) return closedDefault
        block()
    }

    private fun <T> dbWriteValue(signal: MutableStateFlow<Long>? = null, closedDefault: T, block: () -> T): T {
        var wrote = false
        val result = synchronized(lock) {
            if (closed || conn.isClosed) return@synchronized closedDefault
            wrote = true
            block()
        }
        if (wrote && signal != null && !closed) signal.value = signal.value + 1L
        return result
    }

    private fun dbWrite(signal: MutableStateFlow<Long>? = null, block: () -> Unit) {
        dbWriteValue(signal, Unit) {
            block()
            Unit
        }
    }

    // -------------------------------------------------------------------------
    // Books, Progress, Downloads
    // -------------------------------------------------------------------------

    fun observeBooks(libraryKey: String?): Flow<List<LibraryBook>> =
        observeQuery(booksSignal) { queryLibraryBooks(libraryKey) }

    fun queryLibraryBooks(libraryKey: String?): List<LibraryBook> = dbRead(emptyList()) {
        val sql = if (libraryKey.isNullOrBlank()) {
            """
            SELECT b.*, p.page AS p_page, p.pageCount AS p_pageCount, p.offset AS p_offset,
                   p.mode AS p_mode, p.started AS p_started, p.finished AS p_finished, p.lastRead AS p_lastRead,
                   d.state AS d_state, d.bytes AS d_bytes, d.total AS d_total, d.path AS d_path, d.error AS d_error
            FROM books b
            LEFT JOIN progress p ON b.id = p.bookId
            LEFT JOIN downloads d ON b.id = d.bookId
            WHERE b.libraryKey = ? AND (b.available = 1 OR d.state = 'ready')
            """.trimIndent()
        } else {
            """
            SELECT b.*, p.page AS p_page, p.pageCount AS p_pageCount, p.offset AS p_offset,
                   p.mode AS p_mode, p.started AS p_started, p.finished AS p_finished, p.lastRead AS p_lastRead,
                   d.state AS d_state, d.bytes AS d_bytes, d.total AS d_total, d.path AS d_path, d.error AS d_error
            FROM books b
            LEFT JOIN progress p ON b.id = p.bookId
            LEFT JOIN downloads d ON b.id = d.bookId
            WHERE (b.libraryKey = ? OR b.libraryKey = ?) AND (b.available = 1 OR d.state = 'ready')
            """.trimIndent()
        }
        conn.prepareStatement(sql).use { ps ->
            if (libraryKey.isNullOrBlank()) {
                ps.setString(1, LOCAL_LIBRARY_KEY)
            } else {
                ps.setString(1, libraryKey)
                ps.setString(2, LOCAL_LIBRARY_KEY)
            }
            ps.executeQuery().use { rs ->
                val list = ArrayList<LibraryBook>()
                while (rs.next()) list += readLibraryBook(rs)
                list
            }
        }
    }

    fun needsEpubSync(libraryKey: String): Boolean = dbRead(false) {
        conn.prepareStatement("SELECT 1 FROM books WHERE libraryKey=? AND available=1 AND epubUrl IS NULL AND formats LIKE '%EPUB%' LIMIT 1").use { ps ->
            ps.setString(1, libraryKey)
            ps.executeQuery().use { it.next() }
        }
    }

    fun getLibraryBook(bookId: String): LibraryBook? = dbRead(null) {
        val sql = """
            SELECT b.*, p.page AS p_page, p.pageCount AS p_pageCount, p.offset AS p_offset,
                   p.mode AS p_mode, p.started AS p_started, p.finished AS p_finished, p.lastRead AS p_lastRead,
                   d.state AS d_state, d.bytes AS d_bytes, d.total AS d_total, d.path AS d_path, d.error AS d_error
            FROM books b
            LEFT JOIN progress p ON b.id = p.bookId
            LEFT JOIN downloads d ON b.id = d.bookId
            WHERE b.id = ?
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, bookId)
            ps.executeQuery().use { rs -> if (rs.next()) readLibraryBook(rs) else null }
        }
    }

    fun getBooksForLibrary(libraryKey: String): List<BookEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM books WHERE libraryKey = ?").use { ps ->
            ps.setString(1, libraryKey)
            ps.executeQuery().use { rs ->
                val out = ArrayList<BookEntity>()
                while (rs.next()) out += readBook(rs)
                out
            }
        }
    }

    fun upsertBooks(books: List<BookEntity>) {
        if (books.isEmpty()) return
        dbWrite(booksSignal) {
            val prevAuto = conn.autoCommit
            conn.autoCommit = false
            try {
                val sql = """
                    INSERT INTO books (
                        id, libraryKey, remoteId, title, authors, description, tags, series,
                        coverUrl, coverPath, pdfUrl, pdfBytes, revision, searchText, seenAt,
                        available, publishedAt, language, publisher, isbn, formats, epubUrl, epubBytes
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        libraryKey=excluded.libraryKey, remoteId=excluded.remoteId, title=excluded.title,
                        authors=excluded.authors, description=excluded.description, tags=excluded.tags,
                        series=excluded.series, coverUrl=excluded.coverUrl,
                        coverPath=COALESCE(excluded.coverPath, books.coverPath),
                        pdfUrl=excluded.pdfUrl, pdfBytes=excluded.pdfBytes, revision=excluded.revision,
                        epubUrl=excluded.epubUrl, epubBytes=excluded.epubBytes,
                        searchText=excluded.searchText, seenAt=excluded.seenAt, available=excluded.available,
                        publishedAt=excluded.publishedAt, language=excluded.language,
                        publisher=excluded.publisher, isbn=excluded.isbn, formats=excluded.formats
                """.trimIndent()
                conn.prepareStatement(sql).use { ps ->
                    for (b in books) {
                        ps.setString(1, b.id)
                        ps.setString(2, b.libraryKey)
                        ps.setString(3, b.remoteId)
                        ps.setString(4, b.title)
                        ps.setString(5, encodeList(b.authors))
                        ps.setString(6, b.description)
                        ps.setString(7, encodeList(b.tags))
                        ps.setString(8, b.series)
                        ps.setString(9, b.coverUrl)
                        ps.setString(10, b.coverPath)
                        ps.setString(11, b.pdfUrl)
                        ps.setLong(12, b.pdfBytes)
                        ps.setString(13, b.revision)
                        ps.setString(14, b.searchText)
                        ps.setLong(15, b.seenAt)
                        ps.setInt(16, if (b.available) 1 else 0)
                        ps.setLong(17, b.publishedAt)
                        ps.setString(18, b.language)
                        ps.setString(19, b.publisher)
                        ps.setString(20, b.isbn)
                        ps.setString(21, encodeList(b.formats))
                        ps.setString(22, b.epubUrl)
                        ps.setLong(23, b.epubBytes)
                        ps.addBatch()
                    }
                    ps.executeBatch()
                }
                conn.commit()
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = prevAuto }
            }
        }
    }

    fun finishSync(libraryKey: String, generation: Long) = dbWrite(booksSignal) {
        conn.prepareStatement("UPDATE books SET available = 0 WHERE libraryKey = ? AND seenAt != ?").use { ps ->
            ps.setString(1, libraryKey)
            ps.setLong(2, generation)
            ps.executeUpdate()
        }
    }

    fun setBookCover(bookId: String, coverPath: String?, notify: Boolean = true) = dbWrite(if (notify) booksSignal else null) {
        conn.prepareStatement("UPDATE books SET coverPath = ? WHERE id = ?").use { ps ->
            ps.setString(1, coverPath)
            ps.setString(2, bookId)
            ps.executeUpdate()
        }
    }

    fun notifyBooksChanged() {
        if (!closed) booksSignal.value = booksSignal.value + 1L
    }

    fun updateLocalBookMetadata(
        id: String,
        title: String,
        authors: List<String>,
        series: String,
        tags: List<String>,
        description: String,
        publisher: String? = null,
    ) = dbWrite(booksSignal) {
        val current = getLibraryBook(id)?.book
        val effectivePublisher = publisher ?: current?.publisher.orEmpty()
        val searchText = LocalBookMetadataExtractor.buildSearchText(
            title = title,
            authors = authors,
            tags = tags,
            series = series,
            publisher = effectivePublisher,
            isbn = current?.isbn.orEmpty(),
            language = current?.language.orEmpty(),
            description = description,
            includeLocalToken = true,
        )
        val nextRevision = "edited:${System.currentTimeMillis()}"
        conn.prepareStatement(
            "UPDATE books SET title=?, authors=?, series=?, tags=?, description=?, publisher=?, revision=?, searchText=? WHERE id=?",
        ).use { ps ->
            ps.setString(1, title)
            ps.setString(2, encodeList(authors))
            ps.setString(3, series)
            ps.setString(4, encodeList(tags))
            ps.setString(5, description)
            ps.setString(6, effectivePublisher)
            ps.setString(7, nextRevision)
            ps.setString(8, searchText)
            ps.setString(9, id)
            ps.executeUpdate()
        }
    }

    fun updateLocalBookFullMetadata(
        id: String,
        title: String,
        authors: List<String>,
        series: String,
        tags: List<String>,
        description: String,
        publisher: String,
        language: String,
        isbn: String,
        publishedAt: Long,
        revision: String,
        coverPath: String? = null,
    ) = dbWrite(booksSignal) {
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
        conn.prepareStatement(
            """
            UPDATE books SET title=?, authors=?, series=?, tags=?, description=?, publisher=?,
                language=?, isbn=?, publishedAt=?, revision=?, coverPath=COALESCE(?, coverPath), searchText=?
            WHERE id=?
            """.trimIndent(),
        ).use { ps ->
            ps.setString(1, title)
            ps.setString(2, encodeList(authors))
            ps.setString(3, series)
            ps.setString(4, encodeList(tags))
            ps.setString(5, description)
            ps.setString(6, publisher)
            ps.setString(7, language)
            ps.setString(8, isbn)
            ps.setLong(9, publishedAt)
            ps.setString(10, revision)
            ps.setString(11, coverPath)
            ps.setString(12, searchText)
            ps.setString(13, id)
            ps.executeUpdate()
        }
    }

    fun deleteBook(bookId: String) = dbWrite(booksSignal) {
        conn.prepareStatement("DELETE FROM books WHERE id = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM progress WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM downloads WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM pdf_bookmarks WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM pdf_highlights WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM pdf_drawings WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM pdf_page_cache WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM pdf_crop_cache WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM local_folder_entries WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        if (!closed) localFoldersSignal.value = localFoldersSignal.value + 1L
    }

    /**
     * Removes a folder-indexed book entry & its download/cache rows without deleting
     * user reading progress, bookmarks, highlights, or drawings (so moving a file to
     * another folder preserves all user annotations and reading position).
     */
    fun deleteBookCatalogOnly(bookId: String) = dbWrite(booksSignal) {
        conn.prepareStatement("DELETE FROM books WHERE id = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM downloads WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM pdf_page_cache WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
        conn.prepareStatement("DELETE FROM pdf_crop_cache WHERE bookId = ?").use { it.setString(1, bookId); it.executeUpdate() }
    }

    fun getProgress(bookId: String): ReadingProgress? = dbRead(null) {
        conn.prepareStatement(
            "SELECT bookId, page, pageCount, offset, mode, started, finished, lastRead FROM progress WHERE bookId = ?",
        ).use { ps ->
            ps.setString(1, bookId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) return@use null
                ReadingProgress(
                    bookId = rs.getString(1),
                    page = rs.getInt(2),
                    pageCount = rs.getInt(3),
                    offset = rs.getFloat(4),
                    mode = runCatching { ReadingMode.valueOf(rs.getString(5)) }.getOrDefault(ReadingMode.CONTINUOUS),
                    started = rs.getInt(6) != 0,
                    finished = rs.getInt(7) != 0,
                    lastRead = rs.getLong(8),
                )
            }
        }
    }

    fun saveProgress(progress: ReadingProgress) = dbWrite(booksSignal) {
        val existingLastRead = conn.prepareStatement("SELECT lastRead FROM progress WHERE bookId = ?").use { ps ->
            ps.setString(1, progress.bookId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else -1L }
        }
        if (existingLastRead > progress.lastRead) return@dbWrite
        val sql = """
            INSERT INTO progress (bookId, page, pageCount, offset, mode, started, finished, lastRead)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(bookId) DO UPDATE SET
                page=excluded.page, pageCount=excluded.pageCount, offset=excluded.offset,
                mode=excluded.mode, started=excluded.started, finished=excluded.finished, lastRead=excluded.lastRead
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, progress.bookId)
            ps.setInt(2, progress.page)
            ps.setInt(3, progress.pageCount)
            ps.setFloat(4, progress.offset)
            ps.setString(5, progress.mode.name)
            ps.setInt(6, if (progress.started) 1 else 0)
            ps.setInt(7, if (progress.finished) 1 else 0)
            ps.setLong(8, progress.lastRead)
            ps.executeUpdate()
        }
    }

    fun markBookUnread(bookId: String) = dbWrite(booksSignal) {
        conn.prepareStatement("DELETE FROM progress WHERE bookId = ?").use { ps ->
            ps.setString(1, bookId)
            ps.executeUpdate()
        }
    }

    fun putDownload(download: DownloadEntity) = dbWrite(booksSignal) {
        val sql = """
            INSERT INTO downloads (bookId, state, bytes, total, path, error)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT(bookId) DO UPDATE SET
                state=excluded.state, bytes=excluded.bytes, total=excluded.total,
                path=excluded.path, error=excluded.error
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, download.bookId)
            ps.setString(2, download.state)
            ps.setLong(3, download.bytes)
            ps.setLong(4, download.total)
            ps.setString(5, download.path)
            ps.setString(6, download.error)
            ps.executeUpdate()
        }
    }

    fun getDownload(bookId: String): DownloadEntity? = dbRead(null) {
        conn.prepareStatement("SELECT * FROM downloads WHERE bookId = ?").use { ps ->
            ps.setString(1, bookId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null
                else DownloadEntity(
                    bookId = rs.getString("bookId"),
                    state = rs.getString("state"),
                    bytes = rs.getLong("bytes"),
                    total = rs.getLong("total"),
                    path = rs.getString("path"),
                    error = rs.getString("error"),
                )
            }
        }
    }

    fun getAllDownloads(): List<DownloadEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM downloads").use { ps ->
            ps.executeQuery().use { rs ->
                val out = ArrayList<DownloadEntity>()
                while (rs.next()) {
                    out += DownloadEntity(
                        bookId = rs.getString("bookId"),
                        state = rs.getString("state"),
                        bytes = rs.getLong("bytes"),
                        total = rs.getLong("total"),
                        path = rs.getString("path"),
                        error = rs.getString("error"),
                    )
                }
                out
            }
        }
    }

    fun deleteDownload(bookId: String) = dbWrite(booksSignal) {
        conn.prepareStatement("DELETE FROM downloads WHERE bookId = ?").use { ps ->
            ps.setString(1, bookId)
            ps.executeUpdate()
        }
    }

    // -------------------------------------------------------------------------
    // Calibre-Web / Calibre-Web-Automated Book Shelves
    // -------------------------------------------------------------------------

    fun observeBookShelves(libraryKey: String?): Flow<List<BookShelfEntity>> =
        if (libraryKey.isNullOrBlank()) flowOf(emptyList())
        else observeQuery(shelvesSignal) { queryBookShelves(libraryKey) }

    fun queryBookShelves(libraryKey: String?): List<BookShelfEntity> = dbRead(emptyList()) {
        if (libraryKey.isNullOrBlank()) return@dbRead emptyList()
        conn.prepareStatement(
            "SELECT libraryKey, id, name, isMagic, sortOrder FROM book_shelves WHERE libraryKey = ? ORDER BY sortOrder ASC, name COLLATE NOCASE ASC",
        ).use { ps ->
            ps.setString(1, libraryKey)
            ps.executeQuery().use { rs ->
                val out = ArrayList<BookShelfEntity>()
                while (rs.next()) {
                    out += BookShelfEntity(
                        libraryKey = rs.getString("libraryKey"),
                        id = rs.getString("id"),
                        name = rs.getString("name"),
                        isMagic = rs.getInt("isMagic") != 0,
                        sortOrder = rs.getInt("sortOrder"),
                    )
                }
                out
            }
        }
    }

    fun observeBookShelfCrossRefs(libraryKey: String?): Flow<List<BookShelfCrossRef>> =
        if (libraryKey.isNullOrBlank()) flowOf(emptyList())
        else observeQuery(shelvesSignal) { queryBookShelfCrossRefs(libraryKey) }

    fun queryBookShelfCrossRefs(libraryKey: String?): List<BookShelfCrossRef> = dbRead(emptyList()) {
        if (libraryKey.isNullOrBlank()) return@dbRead emptyList()
        conn.prepareStatement(
            "SELECT libraryKey, shelfId, bookId FROM book_shelf_cross_ref WHERE libraryKey = ?",
        ).use { ps ->
            ps.setString(1, libraryKey)
            ps.executeQuery().use { rs ->
                val out = ArrayList<BookShelfCrossRef>()
                while (rs.next()) {
                    out += BookShelfCrossRef(
                        libraryKey = rs.getString("libraryKey"),
                        shelfId = rs.getString("shelfId"),
                        bookId = rs.getString("bookId"),
                    )
                }
                out
            }
        }
    }

    fun replaceBookShelves(
        libraryKey: String,
        shelves: List<BookShelfEntity>,
        refs: List<BookShelfCrossRef>,
    ) = dbWrite(shelvesSignal) {
        val prevAuto = conn.autoCommit
        conn.autoCommit = false
        try {
            conn.prepareStatement("DELETE FROM book_shelf_cross_ref WHERE libraryKey = ?").use {
                it.setString(1, libraryKey)
                it.executeUpdate()
            }
            conn.prepareStatement("DELETE FROM book_shelves WHERE libraryKey = ?").use {
                it.setString(1, libraryKey)
                it.executeUpdate()
            }
            if (shelves.isNotEmpty()) {
                conn.prepareStatement(
                    "INSERT OR REPLACE INTO book_shelves (libraryKey, id, name, isMagic, sortOrder) VALUES (?, ?, ?, ?, ?)",
                ).use { ps ->
                    for (s in shelves) {
                        ps.setString(1, libraryKey)
                        ps.setString(2, s.id)
                        ps.setString(3, s.name)
                        ps.setInt(4, if (s.isMagic) 1 else 0)
                        ps.setInt(5, s.sortOrder)
                        ps.addBatch()
                    }
                    ps.executeBatch()
                }
            }
            if (refs.isNotEmpty()) {
                conn.prepareStatement(
                    "INSERT OR REPLACE INTO book_shelf_cross_ref (libraryKey, shelfId, bookId) VALUES (?, ?, ?)",
                ).use { ps ->
                    for (r in refs) {
                        ps.setString(1, libraryKey)
                        ps.setString(2, r.shelfId)
                        ps.setString(3, r.bookId)
                        ps.addBatch()
                    }
                    ps.executeBatch()
                }
            }
            conn.commit()
        } catch (e: Throwable) {
            runCatching { conn.rollback() }
            throw e
        } finally {
            runCatching { conn.autoCommit = prevAuto }
        }
    }

    fun deleteBookShelvesForLibrary(libraryKey: String) = dbWrite(shelvesSignal) {
        conn.prepareStatement("DELETE FROM book_shelf_cross_ref WHERE libraryKey = ?").use {
            it.setString(1, libraryKey)
            it.executeUpdate()
        }
        conn.prepareStatement("DELETE FROM book_shelves WHERE libraryKey = ?").use {
            it.setString(1, libraryKey)
            it.executeUpdate()
        }
    }

    // -------------------------------------------------------------------------
    // Local Watched Folders & Folder Entries
    // -------------------------------------------------------------------------

    fun observeLocalFolders(scope: String = LOCAL_FOLDER_SCOPE_BOOKS): Flow<List<LocalFolderEntity>> =
        observeQuery(localFoldersSignal) { queryLocalFolders(scope) }

    fun queryLocalFolders(scope: String = LOCAL_FOLDER_SCOPE_BOOKS): List<LocalFolderEntity> = dbRead(emptyList()) {
        conn.prepareStatement(
            "SELECT id, uri, displayName, pathLabel, addedAt, lastScannedAt, bookCount, lastError, scope FROM local_folders WHERE scope = ? ORDER BY addedAt ASC, displayName COLLATE NOCASE ASC",
        ).use { ps ->
            ps.setString(1, scope)
            ps.executeQuery().use { rs ->
                val out = ArrayList<LocalFolderEntity>()
                while (rs.next()) {
                    out += LocalFolderEntity(
                        id = rs.getString("id"),
                        uri = rs.getString("uri"),
                        displayName = rs.getString("displayName"),
                        pathLabel = rs.getString("pathLabel"),
                        addedAt = rs.getLong("addedAt"),
                        lastScannedAt = rs.getLong("lastScannedAt"),
                        bookCount = rs.getInt("bookCount"),
                        lastError = rs.getString("lastError"),
                        scope = rs.getString("scope").ifBlank { LOCAL_FOLDER_SCOPE_BOOKS },
                    )
                }
                out
            }
        }
    }

    fun getLocalFolder(id: String): LocalFolderEntity? = dbRead(null) {
        conn.prepareStatement(
            "SELECT id, uri, displayName, pathLabel, addedAt, lastScannedAt, bookCount, lastError, scope FROM local_folders WHERE id = ?",
        ).use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null
                else LocalFolderEntity(
                    id = rs.getString("id"),
                    uri = rs.getString("uri"),
                    displayName = rs.getString("displayName"),
                    pathLabel = rs.getString("pathLabel"),
                    addedAt = rs.getLong("addedAt"),
                    lastScannedAt = rs.getLong("lastScannedAt"),
                    bookCount = rs.getInt("bookCount"),
                    lastError = rs.getString("lastError"),
                    scope = rs.getString("scope").ifBlank { LOCAL_FOLDER_SCOPE_BOOKS },
                )
            }
        }
    }

    fun upsertLocalFolder(folder: LocalFolderEntity) = dbWrite(localFoldersSignal) {
        val sql = """
            INSERT INTO local_folders (id, uri, displayName, pathLabel, addedAt, lastScannedAt, bookCount, lastError, scope)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                uri=excluded.uri, displayName=excluded.displayName, pathLabel=excluded.pathLabel,
                addedAt=excluded.addedAt, lastScannedAt=excluded.lastScannedAt,
                bookCount=excluded.bookCount, lastError=excluded.lastError, scope=excluded.scope
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, folder.id)
            ps.setString(2, folder.uri)
            ps.setString(3, folder.displayName)
            ps.setString(4, folder.pathLabel)
            ps.setLong(5, folder.addedAt)
            ps.setLong(6, folder.lastScannedAt)
            ps.setInt(7, folder.bookCount)
            ps.setString(8, folder.lastError)
            ps.setString(9, folder.scope)
            ps.executeUpdate()
        }
    }

    fun deleteLocalFolder(id: String) = dbWrite(localFoldersSignal) {
        conn.prepareStatement("DELETE FROM local_folder_entries WHERE folderId = ?").use {
            it.setString(1, id)
            it.executeUpdate()
        }
        conn.prepareStatement("DELETE FROM local_folders WHERE id = ?").use {
            it.setString(1, id)
            it.executeUpdate()
        }
    }

    fun observeAllLocalFolderEntries(): Flow<List<LocalFolderEntryEntity>> =
        observeQuery(localFoldersSignal) { queryAllLocalFolderEntries() }

    fun queryAllLocalFolderEntries(): List<LocalFolderEntryEntity> = dbRead(emptyList()) {
        conn.prepareStatement(
            "SELECT folderId, sourceUri, bookId, relativePath, fileSize, lastModified, scannedAt FROM local_folder_entries",
        ).use { ps ->
            ps.executeQuery().use { rs -> readLocalFolderEntries(rs) }
        }
    }

    fun queryLocalFolderEntries(folderId: String): List<LocalFolderEntryEntity> = dbRead(emptyList()) {
        conn.prepareStatement(
            "SELECT folderId, sourceUri, bookId, relativePath, fileSize, lastModified, scannedAt FROM local_folder_entries WHERE folderId = ?",
        ).use { ps ->
            ps.setString(1, folderId)
            ps.executeQuery().use { rs -> readLocalFolderEntries(rs) }
        }
    }

    fun queryLocalFolderEntriesForBook(bookId: String): List<LocalFolderEntryEntity> = dbRead(emptyList()) {
        conn.prepareStatement(
            "SELECT folderId, sourceUri, bookId, relativePath, fileSize, lastModified, scannedAt FROM local_folder_entries WHERE bookId = ?",
        ).use { ps ->
            ps.setString(1, bookId)
            ps.executeQuery().use { rs -> readLocalFolderEntries(rs) }
        }
    }

    fun upsertLocalFolderEntry(entry: LocalFolderEntryEntity) = dbWrite(localFoldersSignal) {
        val sql = """
            INSERT INTO local_folder_entries (folderId, sourceUri, bookId, relativePath, fileSize, lastModified, scannedAt)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(folderId, sourceUri) DO UPDATE SET
                bookId=excluded.bookId, relativePath=excluded.relativePath,
                fileSize=excluded.fileSize, lastModified=excluded.lastModified,
                scannedAt=excluded.scannedAt
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, entry.folderId)
            ps.setString(2, entry.sourceUri)
            ps.setString(3, entry.bookId)
            ps.setString(4, entry.relativePath)
            ps.setLong(5, entry.fileSize)
            ps.setLong(6, entry.lastModified)
            ps.setLong(7, entry.scannedAt)
            ps.executeUpdate()
        }
    }

    fun deleteLocalFolderEntry(folderId: String, sourceUri: String) = dbWrite(localFoldersSignal) {
        conn.prepareStatement("DELETE FROM local_folder_entries WHERE folderId = ? AND sourceUri = ?").use { ps ->
            ps.setString(1, folderId)
            ps.setString(2, sourceUri)
            ps.executeUpdate()
        }
    }

    fun deleteLocalFolderEntriesForBook(bookId: String) = dbWrite(localFoldersSignal) {
        conn.prepareStatement("DELETE FROM local_folder_entries WHERE bookId = ?").use { ps ->
            ps.setString(1, bookId)
            ps.executeUpdate()
        }
    }

    private fun readLocalFolderEntries(rs: ResultSet): List<LocalFolderEntryEntity> {
        val out = ArrayList<LocalFolderEntryEntity>()
        while (rs.next()) {
            out += LocalFolderEntryEntity(
                folderId = rs.getString("folderId"),
                sourceUri = rs.getString("sourceUri"),
                bookId = rs.getString("bookId"),
                relativePath = rs.getString("relativePath"),
                fileSize = rs.getLong("fileSize"),
                lastModified = rs.getLong("lastModified"),
                scannedAt = rs.getLong("scannedAt"),
            )
        }
        return out
    }

    // -------------------------------------------------------------------------
    // Reading Sessions, PDF Page/Crop Caches, Bookmarks
    // -------------------------------------------------------------------------

    fun observeAllSessions(): Flow<List<ReadingSessionEntity>> =
        observeQuery(sessionsSignal) { queryAllSessions() }

    fun queryAllSessions(): List<ReadingSessionEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM reading_sessions ORDER BY endedAt DESC").use { ps ->
            ps.executeQuery().use { rs ->
                val out = ArrayList<ReadingSessionEntity>()
                while (rs.next()) {
                    out += ReadingSessionEntity(
                        id = rs.getLong("id"),
                        bookId = rs.getString("bookId"),
                        bookTitle = rs.getString("bookTitle"),
                        startedAt = rs.getLong("startedAt"),
                        endedAt = rs.getLong("endedAt"),
                        durationMs = rs.getLong("durationMs"),
                        pagesRead = rs.getInt("pagesRead"),
                        startPage = rs.getInt("startPage"),
                        endPage = rs.getInt("endPage"),
                        dayKey = rs.getString("dayKey"),
                    )
                }
                out
            }
        }
    }

    fun recordSession(session: ReadingSessionEntity): Long = dbWriteValue(sessionsSignal, 0L) {
        val sql = """
            INSERT INTO reading_sessions (bookId, bookTitle, startedAt, endedAt, durationMs, pagesRead, startPage, endPage, dayKey)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent()
        conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS).use { ps ->
            ps.setString(1, session.bookId)
            ps.setString(2, session.bookTitle)
            ps.setLong(3, session.startedAt)
            ps.setLong(4, session.endedAt)
            ps.setLong(5, session.durationMs)
            ps.setInt(6, session.pagesRead)
            ps.setInt(7, session.startPage)
            ps.setInt(8, session.endPage)
            ps.setString(9, session.dayKey)
            ps.executeUpdate()
            ps.generatedKeys.use { keys -> if (keys.next()) keys.getLong(1) else 0L }
        }
    }

    fun clearSessions() = dbWrite(sessionsSignal) {
        conn.createStatement().use { it.executeUpdate("DELETE FROM reading_sessions") }
    }

    fun observeBookmarks(bookId: String): Flow<List<PdfBookmarkEntity>> =
        observeQuery(bookmarksSignal) { queryBookmarks(bookId) }

    fun queryBookmarks(bookId: String): List<PdfBookmarkEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM pdf_bookmarks WHERE bookId = ? ORDER BY page ASC").use { ps ->
            ps.setString(1, bookId)
            ps.executeQuery().use { rs ->
                val out = ArrayList<PdfBookmarkEntity>()
                while (rs.next()) {
                    out += PdfBookmarkEntity(
                        bookId = rs.getString("bookId"),
                        page = rs.getInt("page"),
                        label = rs.getString("label"),
                        createdAt = rs.getLong("createdAt"),
                    )
                }
                out
            }
        }
    }

    fun putBookmark(bookmark: PdfBookmarkEntity) = dbWrite(bookmarksSignal) {
        val sql = """
            INSERT INTO pdf_bookmarks (bookId, page, label, createdAt) VALUES (?, ?, ?, ?)
            ON CONFLICT(bookId, page) DO UPDATE SET label=excluded.label, createdAt=excluded.createdAt
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, bookmark.bookId)
            ps.setInt(2, bookmark.page)
            ps.setString(3, bookmark.label)
            ps.setLong(4, bookmark.createdAt)
            ps.executeUpdate()
        }
    }

    fun deleteBookmark(bookId: String, page: Int) = dbWrite(bookmarksSignal) {
        conn.prepareStatement("DELETE FROM pdf_bookmarks WHERE bookId = ? AND page = ?").use { ps ->
            ps.setString(1, bookId)
            ps.setInt(2, page)
            ps.executeUpdate()
        }
    }

    fun observeHighlights(bookId: String): Flow<List<PdfHighlightEntity>> =
        observeQuery(highlightsSignal) { queryHighlights(bookId) }

    fun queryHighlights(bookId: String): List<PdfHighlightEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM pdf_highlights WHERE bookId = ? ORDER BY page ASC, createdAt ASC").use { ps ->
            ps.setString(1, bookId)
            ps.executeQuery().use { rs ->
                val out = ArrayList<PdfHighlightEntity>()
                while (rs.next()) {
                    out += PdfHighlightEntity(
                        id = rs.getString("id"),
                        bookId = rs.getString("bookId"),
                        page = rs.getInt("page"),
                        colorArgb = rs.getInt("colorArgb"),
                        text = rs.getString("text"),
                        comment = rs.getString("comment").orEmpty(),
                        rectsJson = rs.getString("rectsJson"),
                        createdAt = rs.getLong("createdAt"),
                    )
                }
                out
            }
        }
    }

    fun putHighlight(highlight: PdfHighlightEntity) = dbWrite(highlightsSignal) {
        val sql = """
            INSERT INTO pdf_highlights (id, bookId, page, colorArgb, text, comment, rectsJson, createdAt)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                colorArgb=excluded.colorArgb, text=excluded.text, comment=excluded.comment, rectsJson=excluded.rectsJson
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, highlight.id)
            ps.setString(2, highlight.bookId)
            ps.setInt(3, highlight.page)
            ps.setInt(4, highlight.colorArgb)
            ps.setString(5, highlight.text)
            ps.setString(6, highlight.comment)
            ps.setString(7, highlight.rectsJson)
            ps.setLong(8, highlight.createdAt)
            ps.executeUpdate()
        }
    }

    fun updateHighlightColor(id: String, colorArgb: Int) = dbWrite(highlightsSignal) {
        conn.prepareStatement("UPDATE pdf_highlights SET colorArgb = ? WHERE id = ?").use { ps ->
            ps.setInt(1, colorArgb)
            ps.setString(2, id)
            ps.executeUpdate()
        }
    }

    fun updateHighlightComment(id: String, comment: String) = dbWrite(highlightsSignal) {
        conn.prepareStatement("UPDATE pdf_highlights SET comment = ? WHERE id = ?").use { ps ->
            ps.setString(1, comment)
            ps.setString(2, id)
            ps.executeUpdate()
        }
    }

    fun deleteHighlight(id: String) = dbWrite(highlightsSignal) {
        conn.prepareStatement("DELETE FROM pdf_highlights WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
    }

    fun deleteHighlightsForBook(bookId: String) = dbWrite(highlightsSignal) {
        conn.prepareStatement("DELETE FROM pdf_highlights WHERE bookId = ?").use { ps ->
            ps.setString(1, bookId)
            ps.executeUpdate()
        }
    }

    fun observeDrawings(bookId: String): Flow<List<PdfDrawingEntity>> =
        observeQuery(drawingsSignal) { queryDrawings(bookId) }

    fun queryDrawings(bookId: String): List<PdfDrawingEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM pdf_drawings WHERE bookId = ? ORDER BY page ASC, createdAt ASC").use { ps ->
            ps.setString(1, bookId)
            ps.executeQuery().use { rs ->
                val out = ArrayList<PdfDrawingEntity>()
                while (rs.next()) {
                    out += PdfDrawingEntity(
                        id = rs.getString("id"),
                        bookId = rs.getString("bookId"),
                        page = rs.getInt("page"),
                        colorArgb = rs.getInt("colorArgb"),
                        strokeWidth = rs.getFloat("strokeWidth"),
                        pointsJson = rs.getString("pointsJson"),
                        anchorFraction = rs.getFloat("anchorFraction"),
                        createdAt = rs.getLong("createdAt"),
                    )
                }
                out
            }
        }
    }

    fun putDrawing(drawing: PdfDrawingEntity) = dbWrite(drawingsSignal) {
        val sql = """
            INSERT INTO pdf_drawings (id, bookId, page, colorArgb, strokeWidth, pointsJson, anchorFraction, createdAt)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                colorArgb=excluded.colorArgb, strokeWidth=excluded.strokeWidth,
                pointsJson=excluded.pointsJson, anchorFraction=excluded.anchorFraction
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, drawing.id)
            ps.setString(2, drawing.bookId)
            ps.setInt(3, drawing.page)
            ps.setInt(4, drawing.colorArgb)
            ps.setFloat(5, drawing.strokeWidth)
            ps.setString(6, drawing.pointsJson)
            ps.setFloat(7, drawing.anchorFraction)
            ps.setLong(8, drawing.createdAt)
            ps.executeUpdate()
        }
    }

    fun deleteDrawing(id: String) = dbWrite(drawingsSignal) {
        conn.prepareStatement("DELETE FROM pdf_drawings WHERE id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeUpdate()
        }
    }

    fun deleteDrawingsForPage(bookId: String, page: Int) = dbWrite(drawingsSignal) {
        conn.prepareStatement("DELETE FROM pdf_drawings WHERE bookId = ? AND page = ?").use { ps ->
            ps.setString(1, bookId)
            ps.setInt(2, page)
            ps.executeUpdate()
        }
    }

    fun deleteDrawingsForBook(bookId: String) = dbWrite(drawingsSignal) {
        conn.prepareStatement("DELETE FROM pdf_drawings WHERE bookId = ?").use { ps ->
            ps.setString(1, bookId)
            ps.executeUpdate()
        }
    }

    fun queryAnnotationSummary(bookId: String): BookAnnotationSummary = dbRead(BookAnnotationSummary()) {
        val hls = queryHighlights(bookId)
        val drs = queryDrawings(bookId)
        BookAnnotationSummary(
            highlightCount = hls.size,
            commentCount = hls.count { it.comment.isNotBlank() },
            drawingCount = drs.size,
        )
    }

    fun getPageCache(bookId: String): PdfPageCacheEntity? = dbRead(null) {
        conn.prepareStatement("SELECT * FROM pdf_page_cache WHERE bookId = ?").use { ps ->
            ps.setString(1, bookId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null
                else PdfPageCacheEntity(
                    bookId = rs.getString("bookId"),
                    fileLength = rs.getLong("fileLength"),
                    lastModified = rs.getLong("lastModified"),
                    pageCount = rs.getInt("pageCount"),
                    dimensionsJson = rs.getString("dimensionsJson"),
                )
            }
        }
    }

    fun putPageCache(cache: PdfPageCacheEntity) = dbWrite {
        val sql = """
            INSERT INTO pdf_page_cache (bookId, fileLength, lastModified, pageCount, dimensionsJson)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT(bookId) DO UPDATE SET
                fileLength=excluded.fileLength, lastModified=excluded.lastModified,
                pageCount=excluded.pageCount, dimensionsJson=excluded.dimensionsJson
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, cache.bookId)
            ps.setLong(2, cache.fileLength)
            ps.setLong(3, cache.lastModified)
            ps.setInt(4, cache.pageCount)
            ps.setString(5, cache.dimensionsJson)
            ps.executeUpdate()
        }
    }

    fun getCropCache(bookId: String): PdfCropCacheEntity? = dbRead(null) {
        conn.prepareStatement("SELECT * FROM pdf_crop_cache WHERE bookId = ?").use { ps ->
            ps.setString(1, bookId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null
                else PdfCropCacheEntity(
                    bookId = rs.getString("bookId"),
                    fileLength = rs.getLong("fileLength"),
                    lastModified = rs.getLong("lastModified"),
                    cropsJson = rs.getString("cropsJson"),
                )
            }
        }
    }

    fun putCropCache(cache: PdfCropCacheEntity) = dbWrite {
        val sql = """
            INSERT INTO pdf_crop_cache (bookId, fileLength, lastModified, cropsJson)
            VALUES (?, ?, ?, ?)
            ON CONFLICT(bookId) DO UPDATE SET
                fileLength=excluded.fileLength, lastModified=excluded.lastModified, cropsJson=excluded.cropsJson
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, cache.bookId)
            ps.setLong(2, cache.fileLength)
            ps.setLong(3, cache.lastModified)
            ps.setString(4, cache.cropsJson)
            ps.executeUpdate()
        }
    }

    // -------------------------------------------------------------------------
    // Manga Categories, Series, Chapters, Pending Sync
    // -------------------------------------------------------------------------

    fun observeMangaCategories(serverId: String): Flow<List<MangaCategoryEntity>> =
        observeQuery(mangaSignal) { queryMangaCategories(serverId) }

    fun queryMangaCategories(serverId: String): List<MangaCategoryEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM manga_categories WHERE serverId = ? ORDER BY sortOrder ASC, id ASC").use { ps ->
            ps.setString(1, serverId)
            ps.executeQuery().use { rs ->
                val out = ArrayList<MangaCategoryEntity>()
                while (rs.next()) {
                    out += MangaCategoryEntity(
                        serverId = rs.getString("serverId"),
                        id = rs.getInt("id"),
                        name = rs.getString("name"),
                        sortOrder = rs.getInt("sortOrder"),
                        isDefault = rs.getInt("isDefault") != 0,
                        hidden = rs.getInt("hidden") != 0,
                    )
                }
                out
            }
        }
    }

    fun replaceMangaCategories(serverId: String, categories: List<MangaCategoryEntity>) = dbWrite(mangaSignal) {
        val existingHidden = queryMangaCategories(serverId).associate { it.id to it.hidden }
        val prevAuto = conn.autoCommit
        conn.autoCommit = false
        try {
            conn.prepareStatement("DELETE FROM manga_categories WHERE serverId = ?").use { ps ->
                ps.setString(1, serverId)
                ps.executeUpdate()
            }
            val sql = "INSERT INTO manga_categories (serverId, id, name, sortOrder, isDefault, hidden) VALUES (?, ?, ?, ?, ?, ?)"
            conn.prepareStatement(sql).use { ps ->
                for (c in categories) {
                    ps.setString(1, c.serverId)
                    ps.setInt(2, c.id)
                    ps.setString(3, c.name)
                    ps.setInt(4, c.sortOrder)
                    ps.setInt(5, if (c.isDefault) 1 else 0)
                    ps.setInt(6, if (existingHidden[c.id] ?: c.hidden) 1 else 0)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
            conn.commit()
        } catch (e: Throwable) {
            runCatching { conn.rollback() }
            throw e
        } finally {
            runCatching { conn.autoCommit = prevAuto }
        }
    }

    fun setMangaCategoryHidden(serverId: String, categoryId: Int, hidden: Boolean) = dbWrite(mangaSignal) {
        conn.prepareStatement("UPDATE manga_categories SET hidden = ? WHERE serverId = ? AND id = ?").use { ps ->
            ps.setInt(1, if (hidden) 1 else 0)
            ps.setString(2, serverId)
            ps.setInt(3, categoryId)
            ps.executeUpdate()
        }
    }

    fun observeMangaLibrary(serverId: String?): Flow<List<MangaSeriesWithCategories>> =
        observeQuery(mangaSignal) { queryMangaLibrary(serverId) }

    fun queryMangaLibrary(serverId: String?): List<MangaSeriesWithCategories> = dbRead(emptyList()) {
        val seriesList = if (serverId.isNullOrBlank()) {
            conn.prepareStatement("SELECT * FROM manga_series WHERE serverId = ? AND inLibrary = 1").use { ps ->
                ps.setString(1, LOCAL_COMIC_SERVER_ID)
                ps.executeQuery().use { rs ->
                    val out = ArrayList<MangaSeriesEntity>()
                    while (rs.next()) out += readMangaSeries(rs)
                    out
                }
            }
        } else {
            conn.prepareStatement("SELECT * FROM manga_series WHERE (serverId = ? OR serverId = ?) AND inLibrary = 1").use { ps ->
                ps.setString(1, serverId)
                ps.setString(2, LOCAL_COMIC_SERVER_ID)
                ps.executeQuery().use { rs ->
                    val out = ArrayList<MangaSeriesEntity>()
                    while (rs.next()) out += readMangaSeries(rs)
                    out
                }
            }
        }
        val refs = HashMap<String, MutableSet<Int>>()
        conn.prepareStatement("SELECT seriesId, categoryId FROM manga_category_cross_ref").use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    refs.getOrPut(rs.getString(1)) { HashSet() }.add(rs.getInt(2))
                }
            }
        }
        val bookmarkedSeries = HashSet<String>()
        conn.prepareStatement("SELECT DISTINCT seriesId FROM manga_chapters WHERE isBookmarked = 1").use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) bookmarkedSeries += rs.getString(1)
            }
        }
        seriesList.map { s ->
            MangaSeriesWithCategories(
                series = s,
                categoryIds = refs[s.id].orEmpty(),
                hasBookmarkedChapters = s.id in bookmarkedSeries,
            )
        }
    }

    fun queryMangaSeriesForServer(serverId: String): List<MangaSeriesEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM manga_series WHERE serverId = ?").use { ps ->
            ps.setString(1, serverId)
            ps.executeQuery().use { rs ->
                val out = ArrayList<MangaSeriesEntity>()
                while (rs.next()) out += readMangaSeries(rs)
                out
            }
        }
    }

    fun getMangaChapter(chapterId: String): MangaChapterEntity? = dbRead(null) {
        conn.prepareStatement("SELECT * FROM manga_chapters WHERE id = ?").use { ps ->
            ps.setString(1, chapterId)
            ps.executeQuery().use { rs -> if (rs.next()) readMangaChapter(rs) else null }
        }
    }

    fun deleteMangaChapter(chapterId: String) = dbWrite(mangaSignal) {
        val seriesId = conn.prepareStatement("SELECT seriesId FROM manga_chapters WHERE id = ?").use { ps ->
            ps.setString(1, chapterId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }
        conn.prepareStatement("DELETE FROM manga_chapters WHERE id = ?").use { ps ->
            ps.setString(1, chapterId)
            ps.executeUpdate()
        }
        if (seriesId != null) recomputeSeriesCounts(seriesId)
    }

    fun deleteMangaSeries(seriesId: String) = dbWrite(mangaSignal) {
        conn.prepareStatement("DELETE FROM manga_chapters WHERE seriesId = ?").use { ps ->
            ps.setString(1, seriesId)
            ps.executeUpdate()
        }
        conn.prepareStatement("DELETE FROM manga_category_cross_ref WHERE seriesId = ?").use { ps ->
            ps.setString(1, seriesId)
            ps.executeUpdate()
        }
        conn.prepareStatement("DELETE FROM manga_series WHERE id = ?").use { ps ->
            ps.setString(1, seriesId)
            ps.executeUpdate()
        }
    }

    fun getMangaSeries(seriesId: String): MangaSeriesEntity? = dbRead(null) {
        conn.prepareStatement("SELECT * FROM manga_series WHERE id = ?").use { ps ->
            ps.setString(1, seriesId)
            ps.executeQuery().use { rs -> if (rs.next()) readMangaSeries(rs) else null }
        }
    }

    fun observeMangaSeries(seriesId: String): Flow<MangaSeriesEntity?> =
        observeQuery(mangaSignal) { getMangaSeries(seriesId) }

    fun upsertMangaSeries(list: List<MangaSeriesEntity>) {
        if (list.isEmpty()) return
        dbWrite(mangaSignal) {
            val prevAuto = conn.autoCommit
            conn.autoCommit = false
            try {
                val sql = """
                    INSERT INTO manga_series (
                        id, serverId, remoteId, title, author, artist, description, status, genresJson,
                        sourceId, sourceName, thumbnailUrl, coverPath, inLibrary, unreadCount,
                        downloadedCount, totalChapters, lastReadAt, latestChapterAt, preferredReaderMode, searchText, remoteUrl
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        title=excluded.title, author=excluded.author, artist=excluded.artist,
                        description=CASE WHEN excluded.description != '' THEN excluded.description ELSE manga_series.description END,
                        status=excluded.status, genresJson=excluded.genresJson,
                        sourceId=excluded.sourceId, sourceName=excluded.sourceName,
                        thumbnailUrl=excluded.thumbnailUrl,
                        coverPath=COALESCE(excluded.coverPath, manga_series.coverPath),
                        inLibrary=excluded.inLibrary, unreadCount=excluded.unreadCount,
                        downloadedCount=MAX(excluded.downloadedCount, manga_series.downloadedCount),
                        totalChapters=excluded.totalChapters,
                        lastReadAt=MAX(excluded.lastReadAt, manga_series.lastReadAt),
                        latestChapterAt=MAX(excluded.latestChapterAt, manga_series.latestChapterAt),
                        preferredReaderMode=COALESCE(excluded.preferredReaderMode, manga_series.preferredReaderMode),
                        searchText=excluded.searchText,
                        remoteUrl=CASE WHEN excluded.remoteUrl != '' THEN excluded.remoteUrl ELSE manga_series.remoteUrl END
                """.trimIndent()
                conn.prepareStatement(sql).use { ps ->
                    for (s in list) {
                        ps.setString(1, s.id)
                        ps.setString(2, s.serverId)
                        ps.setInt(3, s.remoteId)
                        ps.setString(4, s.title)
                        ps.setString(5, s.author)
                        ps.setString(6, s.artist)
                        ps.setString(7, s.description)
                        ps.setString(8, s.status)
                        ps.setString(9, s.genresJson)
                        ps.setString(10, s.sourceId)
                        ps.setString(11, s.sourceName)
                        ps.setString(12, s.thumbnailUrl)
                        ps.setString(13, s.coverPath)
                        ps.setInt(14, if (s.inLibrary) 1 else 0)
                        ps.setInt(15, s.unreadCount)
                        ps.setInt(16, s.downloadedCount)
                        ps.setInt(17, s.totalChapters)
                        ps.setLong(18, s.lastReadAt)
                        ps.setLong(19, s.latestChapterAt)
                        ps.setString(20, s.preferredReaderMode)
                        ps.setString(21, s.searchText)
                        ps.setString(22, s.remoteUrl)
                        ps.addBatch()
                    }
                    ps.executeBatch()
                }
                conn.commit()
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = prevAuto }
            }
        }
    }

    fun replaceSeriesCategories(seriesId: String, categoryIds: Collection<Int>) = dbWrite(mangaSignal) {
        val prevAuto = conn.autoCommit
        conn.autoCommit = false
        try {
            conn.prepareStatement("DELETE FROM manga_category_cross_ref WHERE seriesId = ?").use { ps ->
                ps.setString(1, seriesId)
                ps.executeUpdate()
            }
            conn.prepareStatement("INSERT OR IGNORE INTO manga_category_cross_ref (seriesId, categoryId) VALUES (?, ?)").use { ps ->
                for (cid in categoryIds) {
                    ps.setString(1, seriesId)
                    ps.setInt(2, cid)
                    ps.addBatch()
                }
                ps.executeBatch()
            }
            conn.commit()
        } catch (e: Throwable) {
            runCatching { conn.rollback() }
            throw e
        } finally {
            runCatching { conn.autoCommit = prevAuto }
        }
    }

    fun setMangaCover(seriesId: String, coverPath: String?, notify: Boolean = true) = dbWrite(if (notify) mangaSignal else null) {
        conn.prepareStatement("UPDATE manga_series SET coverPath = ? WHERE id = ?").use { ps ->
            ps.setString(1, coverPath)
            ps.setString(2, seriesId)
            ps.executeUpdate()
        }
    }

    fun notifyMangaChanged() {
        if (!closed) mangaSignal.value = mangaSignal.value + 1L
    }

    fun setMangaReaderModeOverride(seriesId: String, mode: MangaReaderMode?) = dbWrite(mangaSignal) {
        conn.prepareStatement("UPDATE manga_series SET preferredReaderMode = ? WHERE id = ?").use { ps ->
            ps.setString(1, mode?.name)
            ps.setString(2, seriesId)
            ps.executeUpdate()
        }
    }

    fun observeMangaChapters(seriesId: String): Flow<List<MangaChapterEntity>> =
        observeQuery(mangaSignal) { queryMangaChapters(seriesId) }

    fun localMangaDownloads(serverId: String): List<MangaChapterEntity> = dbRead(emptyList()) {
        conn.prepareStatement("""
            SELECT c.* FROM manga_chapters c JOIN manga_series s ON s.id = c.seriesId
            WHERE s.serverId = ? AND c.localState = ? AND c.localPath IS NOT NULL
        """.trimIndent()).use { ps ->
            ps.setString(1, serverId)
            ps.setString(2, MangaChapterEntity.READY)
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(readMangaChapter(rs)) } }
        }
    }

    fun clearServerDownloads(serverId: String) = dbWrite(mangaSignal) {
        conn.prepareStatement("UPDATE manga_chapters SET serverDownloaded=0 WHERE seriesId IN (SELECT id FROM manga_series WHERE serverId=?)").use { ps ->
            ps.setString(1, serverId)
            ps.executeUpdate()
        }
        conn.prepareStatement("""
            UPDATE manga_series SET downloadedCount=(SELECT COUNT(*) FROM manga_chapters c
                WHERE c.seriesId=manga_series.id AND c.localState=?) WHERE serverId=?
        """.trimIndent()).use { ps ->
            ps.setString(1, MangaChapterEntity.READY)
            ps.setString(2, serverId)
            ps.executeUpdate()
        }
    }

    fun queryMangaChapters(seriesId: String): List<MangaChapterEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM manga_chapters WHERE seriesId = ?").use { ps ->
            ps.setString(1, seriesId)
            ps.executeQuery().use { rs ->
                val out = ArrayList<MangaChapterEntity>()
                while (rs.next()) out += readMangaChapter(rs)
                out
            }
        }
    }

    fun observeRecentMangaUpdates(serverId: String?, limit: Int = 120): Flow<List<MangaChapterWithSeries>> =
        observeQuery(mangaSignal) { queryRecentMangaUpdates(serverId, limit) }

    fun queryRecentMangaUpdates(serverId: String?, limit: Int = 120): List<MangaChapterWithSeries> = dbRead(emptyList()) {
        val sql = if (serverId.isNullOrBlank()) {
            """
            SELECT c.*, s.id AS s_id, s.serverId AS s_serverId, s.remoteId AS s_remoteId, s.title AS s_title,
                   s.author AS s_author, s.artist AS s_artist, s.description AS s_description, s.status AS s_status,
                   s.genresJson AS s_genresJson, s.sourceId AS s_sourceId, s.sourceName AS s_sourceName,
                   s.thumbnailUrl AS s_thumbnailUrl, s.coverPath AS s_coverPath, s.inLibrary AS s_inLibrary,
                   s.unreadCount AS s_unreadCount, s.downloadedCount AS s_downloadedCount,
                   s.totalChapters AS s_totalChapters, s.lastReadAt AS s_lastReadAt,
                   s.latestChapterAt AS s_latestChapterAt, s.preferredReaderMode AS s_preferredReaderMode,
                   s.searchText AS s_searchText, s.remoteUrl AS s_remoteUrl
            FROM manga_chapters c
            INNER JOIN manga_series s ON c.seriesId = s.id
            WHERE s.serverId = ? AND s.inLibrary = 1
            ORDER BY c.fetchedAt DESC, c.uploadDate DESC
            LIMIT ?
            """.trimIndent()
        } else {
            """
            SELECT c.*, s.id AS s_id, s.serverId AS s_serverId, s.remoteId AS s_remoteId, s.title AS s_title,
                   s.author AS s_author, s.artist AS s_artist, s.description AS s_description, s.status AS s_status,
                   s.genresJson AS s_genresJson, s.sourceId AS s_sourceId, s.sourceName AS s_sourceName,
                   s.thumbnailUrl AS s_thumbnailUrl, s.coverPath AS s_coverPath, s.inLibrary AS s_inLibrary,
                   s.unreadCount AS s_unreadCount, s.downloadedCount AS s_downloadedCount,
                   s.totalChapters AS s_totalChapters, s.lastReadAt AS s_lastReadAt,
                   s.latestChapterAt AS s_latestChapterAt, s.preferredReaderMode AS s_preferredReaderMode,
                   s.searchText AS s_searchText, s.remoteUrl AS s_remoteUrl
            FROM manga_chapters c
            INNER JOIN manga_series s ON c.seriesId = s.id
            WHERE (s.serverId = ? OR s.serverId = ?) AND s.inLibrary = 1
            ORDER BY c.fetchedAt DESC, c.uploadDate DESC
            LIMIT ?
            """.trimIndent()
        }
        conn.prepareStatement(sql).use { ps ->
            if (serverId.isNullOrBlank()) {
                ps.setString(1, LOCAL_COMIC_SERVER_ID)
                ps.setInt(2, limit)
            } else {
                ps.setString(1, serverId)
                ps.setString(2, LOCAL_COMIC_SERVER_ID)
                ps.setInt(3, limit)
            }
            ps.executeQuery().use { rs ->
                val out = ArrayList<MangaChapterWithSeries>()
                while (rs.next()) {
                    val ch = readMangaChapter(rs)
                    val series = MangaSeriesEntity(
                        id = rs.getString("s_id"),
                        serverId = rs.getString("s_serverId"),
                        remoteId = rs.getInt("s_remoteId"),
                        title = rs.getString("s_title"),
                        author = rs.getString("s_author"),
                        artist = rs.getString("s_artist"),
                        description = rs.getString("s_description"),
                        status = rs.getString("s_status"),
                        genresJson = rs.getString("s_genresJson"),
                        sourceId = rs.getString("s_sourceId"),
                        sourceName = rs.getString("s_sourceName"),
                        thumbnailUrl = rs.getString("s_thumbnailUrl"),
                        coverPath = rs.getString("s_coverPath"),
                        inLibrary = rs.getInt("s_inLibrary") != 0,
                        unreadCount = rs.getInt("s_unreadCount"),
                        downloadedCount = rs.getInt("s_downloadedCount"),
                        totalChapters = rs.getInt("s_totalChapters"),
                        lastReadAt = rs.getLong("s_lastReadAt"),
                        latestChapterAt = rs.getLong("s_latestChapterAt"),
                        preferredReaderMode = rs.getString("s_preferredReaderMode"),
                        searchText = rs.getString("s_searchText"),
                        remoteUrl = rs.getString("s_remoteUrl").orEmpty(),
                    )
                    out += MangaChapterWithSeries(ch, series)
                }
                out
            }
        }
    }

    fun upsertMangaChapters(chapters: List<MangaChapterEntity>) {
        if (chapters.isEmpty()) return
        dbWrite(mangaSignal) {
            val prevAuto = conn.autoCommit
            conn.autoCommit = false
            try {
                val sql = """
                    INSERT INTO manga_chapters (
                        id, seriesId, remoteId, name, chapterNumber, scanlator, uploadDate, fetchedAt,
                        pageCount, isRead, isBookmarked, lastPageRead, lastReadAt,
                        localState, localPath, localBytes, serverDownloaded, sourceOrder, remoteUrl
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        name=excluded.name, chapterNumber=excluded.chapterNumber, scanlator=excluded.scanlator,
                        uploadDate=excluded.uploadDate, fetchedAt=excluded.fetchedAt,
                        pageCount=CASE WHEN excluded.pageCount > 0 THEN excluded.pageCount ELSE manga_chapters.pageCount END,
                        isRead=excluded.isRead, isBookmarked=excluded.isBookmarked,
                        lastPageRead=excluded.lastPageRead, lastReadAt=MAX(excluded.lastReadAt, manga_chapters.lastReadAt),
                        localState=CASE WHEN excluded.localState != 'none' THEN excluded.localState ELSE manga_chapters.localState END,
                        localPath=COALESCE(excluded.localPath, manga_chapters.localPath),
                        localBytes=CASE WHEN excluded.localBytes > 0 THEN excluded.localBytes ELSE manga_chapters.localBytes END,
                        serverDownloaded=excluded.serverDownloaded, sourceOrder=excluded.sourceOrder,
                        remoteUrl=CASE WHEN excluded.remoteUrl != '' THEN excluded.remoteUrl ELSE manga_chapters.remoteUrl END
                """.trimIndent()
                conn.prepareStatement(sql).use { ps ->
                    for (c in chapters) {
                        ps.setString(1, c.id)
                        ps.setString(2, c.seriesId)
                        ps.setInt(3, c.remoteId)
                        ps.setString(4, c.name)
                        ps.setFloat(5, c.chapterNumber)
                        ps.setString(6, c.scanlator)
                        ps.setLong(7, c.uploadDate)
                        ps.setLong(8, c.fetchedAt)
                        ps.setInt(9, c.pageCount)
                        ps.setInt(10, if (c.isRead) 1 else 0)
                        ps.setInt(11, if (c.isBookmarked) 1 else 0)
                        ps.setInt(12, c.lastPageRead)
                        ps.setLong(13, c.lastReadAt)
                        ps.setString(14, c.localState)
                        ps.setString(15, c.localPath)
                        ps.setLong(16, c.localBytes)
                        ps.setInt(17, if (c.serverDownloaded) 1 else 0)
                        ps.setInt(18, c.sourceOrder)
                        ps.setString(19, c.remoteUrl)
                        ps.addBatch()
                    }
                    ps.executeBatch()
                }
                conn.commit()
            } catch (e: Throwable) {
                runCatching { conn.rollback() }
                throw e
            } finally {
                runCatching { conn.autoCommit = prevAuto }
            }
        }
    }

    fun updateMangaChapterLocalDownload(
        chapterId: String,
        state: String,
        localPath: String?,
        localBytes: Long,
    ) = dbWrite(mangaSignal) {
        conn.prepareStatement(
            "UPDATE manga_chapters SET localState=?, localPath=?, localBytes=? WHERE id=?",
        ).use { ps ->
            ps.setString(1, state)
            ps.setString(2, localPath)
            ps.setLong(3, localBytes)
            ps.setString(4, chapterId)
            ps.executeUpdate()
        }
        val seriesId = conn.prepareStatement("SELECT seriesId FROM manga_chapters WHERE id = ?").use { ps ->
            ps.setString(1, chapterId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }
        if (seriesId != null) {
            recomputeSeriesCounts(seriesId)
        }
    }

    fun updateMangaChapterProgress(
        chapterId: String,
        isRead: Boolean?,
        lastPageRead: Int?,
        isBookmarked: Boolean?,
        lastReadAt: Long = System.currentTimeMillis(),
    ) = dbWrite(mangaSignal) {
        val current = conn.prepareStatement("SELECT * FROM manga_chapters WHERE id = ?").use { ps ->
            ps.setString(1, chapterId)
            ps.executeQuery().use { rs -> if (rs.next()) readMangaChapter(rs) else null }
        } ?: return@dbWrite
        val nextRead = isRead ?: current.isRead
        val nextPage = lastPageRead ?: current.lastPageRead
        val nextBookmark = isBookmarked ?: current.isBookmarked
        conn.prepareStatement(
            "UPDATE manga_chapters SET isRead=?, lastPageRead=?, isBookmarked=?, lastReadAt=? WHERE id=?",
        ).use { ps ->
            ps.setInt(1, if (nextRead) 1 else 0)
            ps.setInt(2, nextPage)
            ps.setInt(3, if (nextBookmark) 1 else 0)
            ps.setLong(4, lastReadAt)
            ps.setString(5, chapterId)
            ps.executeUpdate()
        }
        recomputeSeriesCounts(current.seriesId, lastReadAt)
    }

    private fun recomputeSeriesCounts(seriesId: String, lastReadAt: Long? = null) {
        var total = 0
        var unread = 0
        var downloaded = 0
        conn.prepareStatement("SELECT isRead, localState, serverDownloaded FROM manga_chapters WHERE seriesId = ?").use { ps ->
            ps.setString(1, seriesId)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    total++
                    if (rs.getInt(1) == 0) unread++
                    if (rs.getString(2) == MangaChapterEntity.READY || rs.getInt(3) != 0) downloaded++
                }
            }
        }
        if (lastReadAt != null) {
            conn.prepareStatement(
                "UPDATE manga_series SET totalChapters=?, unreadCount=?, downloadedCount=?, lastReadAt=MAX(lastReadAt, ?) WHERE id=?",
            ).use { ps ->
                ps.setInt(1, total)
                ps.setInt(2, unread)
                ps.setInt(3, downloaded)
                ps.setLong(4, lastReadAt)
                ps.setString(5, seriesId)
                ps.executeUpdate()
            }
        } else {
            conn.prepareStatement(
                "UPDATE manga_series SET totalChapters=?, unreadCount=?, downloadedCount=? WHERE id=?",
            ).use { ps ->
                ps.setInt(1, total)
                ps.setInt(2, unread)
                ps.setInt(3, downloaded)
                ps.setString(4, seriesId)
                ps.executeUpdate()
            }
        }
    }

    fun putPendingMangaSync(item: PendingMangaSyncEntity) = dbWrite {
        val sql = """
            INSERT INTO pending_manga_sync (chapterId, serverId, remoteChapterId, isRead, lastPageRead, isBookmarked, updatedAt)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(chapterId) DO UPDATE SET
                isRead=COALESCE(excluded.isRead, pending_manga_sync.isRead),
                lastPageRead=COALESCE(excluded.lastPageRead, pending_manga_sync.lastPageRead),
                isBookmarked=COALESCE(excluded.isBookmarked, pending_manga_sync.isBookmarked),
                updatedAt=excluded.updatedAt
        """.trimIndent()
        conn.prepareStatement(sql).use { ps ->
            ps.setString(1, item.chapterId)
            ps.setString(2, item.serverId)
            ps.setInt(3, item.remoteChapterId)
            if (item.isRead == null) ps.setNull(4, java.sql.Types.INTEGER) else ps.setInt(4, if (item.isRead) 1 else 0)
            if (item.lastPageRead == null) ps.setNull(5, java.sql.Types.INTEGER) else ps.setInt(5, item.lastPageRead)
            if (item.isBookmarked == null) ps.setNull(6, java.sql.Types.INTEGER) else ps.setInt(6, if (item.isBookmarked) 1 else 0)
            ps.setLong(7, item.updatedAt)
            ps.executeUpdate()
        }
    }

    fun getPendingMangaSync(serverId: String): List<PendingMangaSyncEntity> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT * FROM pending_manga_sync WHERE serverId = ? ORDER BY updatedAt ASC").use { ps ->
            ps.setString(1, serverId)
            ps.executeQuery().use { rs ->
                val out = ArrayList<PendingMangaSyncEntity>()
                while (rs.next()) {
                    out += PendingMangaSyncEntity(
                        chapterId = rs.getString("chapterId"),
                        serverId = rs.getString("serverId"),
                        remoteChapterId = rs.getInt("remoteChapterId"),
                        isRead = rs.getObject("isRead")?.let { (it as Number).toInt() != 0 },
                        lastPageRead = rs.getObject("lastPageRead")?.let { (it as Number).toInt() },
                        isBookmarked = rs.getObject("isBookmarked")?.let { (it as Number).toInt() != 0 },
                        updatedAt = rs.getLong("updatedAt"),
                    )
                }
                out
            }
        }
    }

    fun deletePendingMangaSync(chapterId: String) = dbWrite {
        conn.prepareStatement("DELETE FROM pending_manga_sync WHERE chapterId = ?").use { ps ->
            ps.setString(1, chapterId)
            ps.executeUpdate()
        }
    }

    private fun readBook(rs: ResultSet): BookEntity = BookEntity(
        id = rs.getString("id"),
        libraryKey = rs.getString("libraryKey"),
        remoteId = rs.getString("remoteId"),
        title = rs.getString("title"),
        authors = decodeList(rs.getString("authors")),
        description = rs.getString("description"),
        tags = decodeList(rs.getString("tags")),
        series = rs.getString("series"),
        coverUrl = rs.getString("coverUrl"),
        coverPath = rs.getString("coverPath"),
        pdfUrl = rs.getString("pdfUrl"),
        pdfBytes = rs.getLong("pdfBytes"),
        epubUrl = rs.getString("epubUrl"),
        epubBytes = rs.getLong("epubBytes"),
        revision = rs.getString("revision"),
        searchText = rs.getString("searchText"),
        seenAt = rs.getLong("seenAt"),
        available = rs.getInt("available") != 0,
        publishedAt = rs.getLong("publishedAt"),
        language = rs.getString("language"),
        publisher = rs.getString("publisher"),
        isbn = rs.getString("isbn"),
        formats = decodeList(rs.getString("formats")),
    )

    private fun readLibraryBook(rs: ResultSet): LibraryBook {
        val book = readBook(rs)
        val progress = if (rs.getObject("p_page") != null) {
            ReadingProgress(
                bookId = book.id,
                page = rs.getInt("p_page"),
                pageCount = rs.getInt("p_pageCount"),
                offset = rs.getFloat("p_offset"),
                mode = ReadingMode.fromStored(rs.getString("p_mode"), ReadingMode.CONTINUOUS),
                started = rs.getInt("p_started") != 0,
                finished = rs.getInt("p_finished") != 0,
                lastRead = rs.getLong("p_lastRead"),
            )
        } else null
        val download = if (rs.getObject("d_state") != null) {
            DownloadEntity(
                bookId = book.id,
                state = rs.getString("d_state"),
                bytes = rs.getLong("d_bytes"),
                total = rs.getLong("d_total"),
                path = rs.getString("d_path"),
                error = rs.getString("d_error"),
            )
        } else null
        return LibraryBook(book, progress, download)
    }

    private fun readMangaSeries(rs: ResultSet) = MangaSeriesEntity(
        id = rs.getString("id"),
        serverId = rs.getString("serverId"),
        remoteId = rs.getInt("remoteId"),
        title = rs.getString("title"),
        author = rs.getString("author"),
        artist = rs.getString("artist"),
        description = rs.getString("description"),
        status = rs.getString("status"),
        genresJson = rs.getString("genresJson"),
        sourceId = rs.getString("sourceId"),
        sourceName = rs.getString("sourceName"),
        thumbnailUrl = rs.getString("thumbnailUrl"),
        coverPath = rs.getString("coverPath"),
        inLibrary = rs.getInt("inLibrary") != 0,
        unreadCount = rs.getInt("unreadCount"),
        downloadedCount = rs.getInt("downloadedCount"),
        totalChapters = rs.getInt("totalChapters"),
        lastReadAt = rs.getLong("lastReadAt"),
        latestChapterAt = rs.getLong("latestChapterAt"),
        preferredReaderMode = rs.getString("preferredReaderMode"),
        searchText = rs.getString("searchText"),
        remoteUrl = rs.getString("remoteUrl").orEmpty(),
    )

    private fun readMangaChapter(rs: ResultSet) = MangaChapterEntity(
        id = rs.getString("id"),
        seriesId = rs.getString("seriesId"),
        remoteId = rs.getInt("remoteId"),
        name = rs.getString("name"),
        chapterNumber = rs.getFloat("chapterNumber"),
        scanlator = rs.getString("scanlator"),
        uploadDate = rs.getLong("uploadDate"),
        fetchedAt = rs.getLong("fetchedAt"),
        pageCount = rs.getInt("pageCount"),
        isRead = rs.getInt("isRead") != 0,
        isBookmarked = rs.getInt("isBookmarked") != 0,
        lastPageRead = rs.getInt("lastPageRead"),
        lastReadAt = rs.getLong("lastReadAt"),
        localState = rs.getString("localState"),
        localPath = rs.getString("localPath"),
        localBytes = rs.getLong("localBytes"),
        serverDownloaded = rs.getInt("serverDownloaded") != 0,
        sourceOrder = rs.getInt("sourceOrder"),
        remoteUrl = rs.getString("remoteUrl").orEmpty(),
    )

    fun querySeriesCategoryIds(seriesId: String): List<Int> = dbRead(emptyList()) {
        conn.prepareStatement("SELECT categoryId FROM manga_category_cross_ref WHERE seriesId = ?").use { ps ->
            ps.setString(1, seriesId)
            ps.executeQuery().use { rs ->
                val out = ArrayList<Int>()
                while (rs.next()) out += rs.getInt(1)
                out
            }
        }
    }

    fun recomputeMangaSeriesCounts(seriesId: String, lastReadAt: Long? = null) = dbWrite(mangaSignal) {
        recomputeSeriesCounts(seriesId, lastReadAt)
    }

    private fun encodeList(values: List<String>): String = JSONArray(values).toString()

    private fun decodeList(raw: String?): List<String> {
        if (raw.isNullOrBlank() || raw == "[]") return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.optString(it) }
        }.getOrDefault(emptyList())
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching {
                if (!conn.isClosed) {
                    conn.createStatement().use { it.execute("PRAGMA wal_checkpoint(PASSIVE)") }
                }
            }
            runCatching { conn.close() }
        }
    }
}
