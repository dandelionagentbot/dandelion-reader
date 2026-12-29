package app.dandelion.reader.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {
    @Transaction
    @Query(
        "SELECT * FROM books WHERE (libraryKey = :key OR libraryKey = '$LOCAL_LIBRARY_KEY') " +
            "AND (available = 1 OR id IN (SELECT bookId FROM downloads WHERE state = 'ready'))",
    )
    fun observeBooks(key: String): Flow<List<LibraryBook>>

    @Transaction
    @Query(
        "SELECT * FROM books WHERE libraryKey = '$LOCAL_LIBRARY_KEY' " +
            "AND (available = 1 OR id IN (SELECT bookId FROM downloads WHERE state = 'ready'))",
    )
    fun observeLocalBooks(): Flow<List<LibraryBook>>

    @Transaction @Query("SELECT * FROM books WHERE id = :id")
    suspend fun libraryBook(id: String): LibraryBook?
    @Transaction @Query("SELECT * FROM books WHERE id = :id")
    fun observeBook(id: String): Flow<LibraryBook?>
    @Query("SELECT * FROM books WHERE id = :id") suspend fun book(id: String): BookEntity?
    @Query("SELECT * FROM books WHERE libraryKey = :key") suspend fun books(key: String): List<BookEntity>
    @Query("DELETE FROM books WHERE id = :id") suspend fun deleteBook(id: String)
    @Query("DELETE FROM books WHERE libraryKey = :key") suspend fun deleteBooksForLibrary(key: String)
    @Upsert suspend fun upsertBooks(books: List<BookEntity>)
    @Query(
        "UPDATE books SET title = :title, authors = :authors, series = :series, tags = :tags, " +
            "description = :description, searchText = :searchText WHERE id = :id",
    )
    suspend fun updateLocalBookMetadata(
        id: String,
        title: String,
        authors: List<String>,
        series: String,
        tags: List<String>,
        description: String,
        searchText: String,
    )

    @Query(
        "UPDATE books SET title = :title, authors = :authors, series = :series, tags = :tags, " +
            "description = :description, publisher = :publisher, language = :language, isbn = :isbn, " +
            "publishedAt = :publishedAt, revision = :revision, searchText = :searchText WHERE id = :id",
    )
    suspend fun updateLocalBookFullMetadata(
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
        searchText: String,
    )
    @Query("UPDATE books SET coverPath = :path WHERE id = :id") suspend fun setCover(id: String, path: String?)
    @Query("UPDATE books SET available = 0 WHERE libraryKey = :key AND seenAt != :generation")
    suspend fun finishSync(key: String, generation: Long)
    @Upsert suspend fun putProgress(progress: ReadingProgress)
    @Query("SELECT * FROM progress WHERE bookId = :id") suspend fun progress(id: String): ReadingProgress?
    @Query("DELETE FROM progress WHERE bookId = :id") suspend fun markUnread(id: String)
    @Transaction
    suspend fun saveProgress(progress: ReadingProgress) {
        val old = progress(progress.bookId)
        if (old == null || progress.lastRead >= old.lastRead) putProgress(progress)
    }
    @Upsert suspend fun putDownload(download: DownloadEntity)
    @Query("SELECT * FROM downloads WHERE bookId = :id") suspend fun download(id: String): DownloadEntity?
    @Query("SELECT * FROM downloads") suspend fun downloads(): List<DownloadEntity>
    @Query("DELETE FROM downloads WHERE bookId = :id") suspend fun deleteDownload(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ReadingSessionEntity): Long
    @Query("SELECT * FROM reading_sessions ORDER BY endedAt DESC")
    fun observeAllSessions(): Flow<List<ReadingSessionEntity>>
    @Query("SELECT * FROM reading_sessions ORDER BY endedAt DESC")
    suspend fun allSessions(): List<ReadingSessionEntity>
    @Query("DELETE FROM reading_sessions")
    suspend fun clearSessions()

    @Query("SELECT * FROM pdf_page_cache WHERE bookId = :bookId")
    suspend fun pageCache(bookId: String): PdfPageCacheEntity?
    @Upsert suspend fun putPageCache(cache: PdfPageCacheEntity)
    @Query("DELETE FROM pdf_page_cache WHERE bookId = :bookId")
    suspend fun deletePageCache(bookId: String)

    @Query("SELECT * FROM pdf_crop_cache WHERE bookId = :bookId")
    suspend fun cropCache(bookId: String): PdfCropCacheEntity?
    @Upsert suspend fun putCropCache(cache: PdfCropCacheEntity)
    @Query("DELETE FROM pdf_crop_cache WHERE bookId = :bookId")
    suspend fun deleteCropCache(bookId: String)

    @Query("SELECT * FROM pdf_bookmarks WHERE bookId = :bookId ORDER BY page ASC")
    fun observeBookmarks(bookId: String): Flow<List<PdfBookmarkEntity>>
    @Query("SELECT * FROM pdf_bookmarks WHERE bookId = :bookId ORDER BY page ASC")
    suspend fun bookmarks(bookId: String): List<PdfBookmarkEntity>
    @Upsert suspend fun putBookmark(bookmark: PdfBookmarkEntity)
    @Query("DELETE FROM pdf_bookmarks WHERE bookId = :bookId AND page = :page")
    suspend fun deleteBookmark(bookId: String, page: Int)
    @Query("DELETE FROM pdf_bookmarks WHERE bookId = :bookId")
    suspend fun deleteBookmarksForBook(bookId: String)

    @Query("SELECT * FROM pdf_highlights WHERE bookId = :bookId ORDER BY page ASC, createdAt ASC")
    fun observeHighlights(bookId: String): Flow<List<PdfHighlightEntity>>
    @Query("SELECT * FROM pdf_highlights WHERE bookId = :bookId ORDER BY page ASC, createdAt ASC")
    suspend fun highlights(bookId: String): List<PdfHighlightEntity>
    @Upsert suspend fun putHighlight(highlight: PdfHighlightEntity)
    @Query("UPDATE pdf_highlights SET colorArgb = :colorArgb WHERE id = :id")
    suspend fun updateHighlightColor(id: String, colorArgb: Int)
    @Query("UPDATE pdf_highlights SET comment = :comment WHERE id = :id")
    suspend fun updateHighlightComment(id: String, comment: String)
    @Query("DELETE FROM pdf_highlights WHERE id = :id")
    suspend fun deleteHighlight(id: String)
    @Query("DELETE FROM pdf_highlights WHERE bookId = :bookId")
    suspend fun deleteHighlightsForBook(bookId: String)

    @Query("SELECT * FROM pdf_drawings WHERE bookId = :bookId ORDER BY page ASC, createdAt ASC")
    fun observeDrawings(bookId: String): Flow<List<PdfDrawingEntity>>
    @Query("SELECT * FROM pdf_drawings WHERE bookId = :bookId ORDER BY page ASC, createdAt ASC")
    suspend fun drawings(bookId: String): List<PdfDrawingEntity>
    @Upsert suspend fun putDrawing(drawing: PdfDrawingEntity)
    @Query("DELETE FROM pdf_drawings WHERE id = :id")
    suspend fun deleteDrawing(id: String)
    @Query("DELETE FROM pdf_drawings WHERE bookId = :bookId AND page = :page")
    suspend fun deleteDrawingsForPage(bookId: String, page: Int)
    @Query("DELETE FROM pdf_drawings WHERE bookId = :bookId")
    suspend fun deleteDrawingsForBook(bookId: String)

    // Calibre-Web / Calibre-Web-Automated shelves
    @Query("SELECT * FROM book_shelves WHERE libraryKey = :libraryKey ORDER BY sortOrder ASC, name COLLATE NOCASE ASC")
    fun observeShelves(libraryKey: String): Flow<List<BookShelfEntity>>

    @Query("SELECT * FROM book_shelves WHERE libraryKey = :libraryKey ORDER BY sortOrder ASC, name COLLATE NOCASE ASC")
    suspend fun shelves(libraryKey: String): List<BookShelfEntity>

    @Query("SELECT * FROM book_shelf_cross_ref WHERE libraryKey = :libraryKey")
    fun observeShelfCrossRefs(libraryKey: String): Flow<List<BookShelfCrossRef>>

    @Query("SELECT * FROM book_shelf_cross_ref WHERE libraryKey = :libraryKey")
    suspend fun shelfCrossRefs(libraryKey: String): List<BookShelfCrossRef>

    @Upsert suspend fun upsertShelves(shelves: List<BookShelfEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShelfCrossRefs(refs: List<BookShelfCrossRef>)

    @Query("DELETE FROM book_shelves WHERE libraryKey = :libraryKey")
    suspend fun deleteShelvesForLibrary(libraryKey: String)

    @Query("DELETE FROM book_shelf_cross_ref WHERE libraryKey = :libraryKey")
    suspend fun deleteShelfCrossRefsForLibrary(libraryKey: String)

    @Transaction
    suspend fun replaceShelvesForLibrary(
        libraryKey: String,
        shelves: List<BookShelfEntity>,
        refs: List<BookShelfCrossRef>,
    ) {
        deleteShelfCrossRefsForLibrary(libraryKey)
        deleteShelvesForLibrary(libraryKey)
        if (shelves.isNotEmpty()) upsertShelves(shelves)
        if (refs.isNotEmpty()) {
            refs.chunked(500).forEach { chunk -> upsertShelfCrossRefs(chunk) }
        }
    }

    // Local watched folders (scoped by "books" or "manga")
    @Query("SELECT * FROM local_folders WHERE scope = :scope ORDER BY addedAt ASC, displayName COLLATE NOCASE ASC")
    fun observeLocalFolders(scope: String = LOCAL_FOLDER_SCOPE_BOOKS): Flow<List<LocalFolderEntity>>

    @Query("SELECT * FROM local_folders WHERE scope = :scope ORDER BY addedAt ASC, displayName COLLATE NOCASE ASC")
    suspend fun localFolders(scope: String = LOCAL_FOLDER_SCOPE_BOOKS): List<LocalFolderEntity>

    @Query("SELECT * FROM local_folders WHERE id = :id")
    suspend fun localFolder(id: String): LocalFolderEntity?

    @Upsert suspend fun upsertLocalFolder(folder: LocalFolderEntity)

    @Query("DELETE FROM local_folders WHERE id = :id")
    suspend fun deleteLocalFolder(id: String)

    @Query("SELECT * FROM local_folder_entries")
    fun observeAllLocalFolderEntries(): Flow<List<LocalFolderEntryEntity>>

    @Query("SELECT * FROM local_folder_entries WHERE folderId = :folderId")
    suspend fun localFolderEntries(folderId: String): List<LocalFolderEntryEntity>

    @Query("SELECT * FROM local_folder_entries WHERE bookId = :bookId")
    suspend fun localFolderEntriesForBook(bookId: String): List<LocalFolderEntryEntity>

    @Query("SELECT COUNT(*) FROM local_folder_entries WHERE bookId = :bookId")
    suspend fun localFolderEntryCountForBook(bookId: String): Int

    @Upsert suspend fun upsertLocalFolderEntry(entry: LocalFolderEntryEntity)

    @Upsert suspend fun upsertLocalFolderEntries(entries: List<LocalFolderEntryEntity>)

    @Query("DELETE FROM local_folder_entries WHERE folderId = :folderId AND sourceUri = :sourceUri")
    suspend fun deleteLocalFolderEntry(folderId: String, sourceUri: String)

    @Query("DELETE FROM local_folder_entries WHERE folderId = :folderId")
    suspend fun deleteLocalFolderEntries(folderId: String)

    @Query("DELETE FROM local_folder_entries WHERE bookId = :bookId")
    suspend fun deleteLocalFolderEntriesForBook(bookId: String)
}

@Dao
interface MangaDao {
    // Categories / shelves
    @Query("SELECT * FROM manga_categories WHERE serverId = :serverId ORDER BY sortOrder ASC, id ASC")
    fun observeCategories(serverId: String): Flow<List<MangaCategoryEntity>>

    @Query("SELECT * FROM manga_categories WHERE serverId = :serverId ORDER BY sortOrder ASC, id ASC")
    suspend fun categories(serverId: String): List<MangaCategoryEntity>

    @Upsert suspend fun upsertCategories(categories: List<MangaCategoryEntity>)

    @Query("DELETE FROM manga_categories WHERE serverId = :serverId AND id NOT IN (:keepIds)")
    suspend fun pruneCategories(serverId: String, keepIds: List<Int>)

    @Transaction
    suspend fun pruneCategoriesSafe(serverId: String, keepIds: List<Int>) {
        if (keepIds.isEmpty()) {
            deleteCategoriesForServer(serverId)
            return
        }
        if (keepIds.size <= 900) {
            pruneCategories(serverId, keepIds)
            return
        }
        val keepSet = keepIds.toHashSet()
        val stale = categories(serverId).filter { it.id !in keepSet }.map { it.id }
        stale.chunked(500).forEach { chunk -> deleteCategoriesByIds(serverId, chunk) }
    }

    @Query("DELETE FROM manga_categories WHERE serverId = :serverId AND id IN (:ids)")
    suspend fun deleteCategoriesByIds(serverId: String, ids: List<Int>)

    @Query("DELETE FROM manga_categories WHERE serverId = :serverId")
    suspend fun deleteCategoriesForServer(serverId: String)

    @Query("UPDATE manga_categories SET hidden = :hidden WHERE serverId = :serverId AND id = :categoryId")
    suspend fun setCategoryHidden(serverId: String, categoryId: Int, hidden: Boolean)

    // Series
    @Query("SELECT * FROM manga_series WHERE (serverId = :serverId OR serverId = '$LOCAL_COMIC_SERVER_ID') AND inLibrary = 1")
    fun observeLibrarySeries(serverId: String): Flow<List<MangaSeriesEntity>>

    @Query("SELECT * FROM manga_series WHERE serverId = '$LOCAL_COMIC_SERVER_ID' AND inLibrary = 1")
    fun observeLocalComicSeries(): Flow<List<MangaSeriesEntity>>

    @Query("SELECT * FROM manga_series WHERE id = :seriesId")
    fun observeSeries(seriesId: String): Flow<MangaSeriesEntity?>

    @Query("SELECT * FROM manga_series WHERE id = :seriesId")
    suspend fun series(seriesId: String): MangaSeriesEntity?

    @Query("SELECT * FROM manga_series WHERE serverId = :serverId")
    suspend fun allSeriesForServer(serverId: String): List<MangaSeriesEntity>

    @Query("DELETE FROM manga_series WHERE id = :seriesId")
    suspend fun deleteSeries(seriesId: String)

    @Query("DELETE FROM manga_chapters WHERE seriesId = :seriesId")
    suspend fun deleteChaptersForSeries(seriesId: String)

    @Upsert suspend fun upsertSeries(series: List<MangaSeriesEntity>)

    @Upsert suspend fun upsertSingleSeries(series: MangaSeriesEntity)

    @Query("UPDATE manga_series SET coverPath = :coverPath WHERE id = :seriesId")
    suspend fun setSeriesCover(seriesId: String, coverPath: String?)

    @Query("UPDATE manga_series SET preferredReaderMode = :mode WHERE id = :seriesId")
    suspend fun setPreferredReaderMode(seriesId: String, mode: String?)

    @Query("UPDATE manga_series SET inLibrary = :inLibrary WHERE id = :seriesId")
    suspend fun setInLibrary(seriesId: String, inLibrary: Boolean)

    @Query("UPDATE manga_series SET inLibrary = 0 WHERE serverId = :serverId AND id NOT IN (:activeIds)")
    suspend fun markRemovedFromLibrary(serverId: String, activeIds: List<String>)

    @Transaction
    suspend fun markRemovedFromLibrarySafe(serverId: String, activeIds: List<String>) {
        if (activeIds.isEmpty()) {
            clearLibraryFlags(serverId)
            return
        }
        if (activeIds.size <= 900) {
            markRemovedFromLibrary(serverId, activeIds)
            return
        }
        val activeSet = activeIds.toHashSet()
        val removed = allSeriesForServer(serverId).filter { it.inLibrary && it.id !in activeSet }
        for (series in removed) {
            setInLibrary(series.id, false)
        }
    }

    @Query("UPDATE manga_series SET inLibrary = 0 WHERE serverId = :serverId")
    suspend fun clearLibraryFlags(serverId: String)

    @Query("UPDATE manga_series SET unreadCount = :unreadCount, downloadedCount = :downloadedCount, totalChapters = :totalChapters, lastReadAt = :lastReadAt, latestChapterAt = :latestChapterAt WHERE id = :seriesId")
    suspend fun updateSeriesCounts(
        seriesId: String,
        unreadCount: Int,
        downloadedCount: Int,
        totalChapters: Int,
        lastReadAt: Long,
        latestChapterAt: Long,
    )

    @Query("DELETE FROM manga_series WHERE serverId = :serverId")
    suspend fun deleteSeriesForServer(serverId: String)

    // Category cross refs
    @Query(
        "SELECT r.* FROM manga_category_cross_ref r " +
            "INNER JOIN manga_series s ON s.id = r.seriesId " +
            "WHERE s.serverId = :serverId OR s.serverId = '$LOCAL_COMIC_SERVER_ID'",
    )
    fun observeCategoryCrossRefs(serverId: String): Flow<List<MangaCategoryCrossRef>>

    @Query("SELECT categoryId FROM manga_category_cross_ref WHERE seriesId = :seriesId")
    fun observeSeriesCategoryIds(seriesId: String): Flow<List<Int>>

    @Query("SELECT categoryId FROM manga_category_cross_ref WHERE seriesId = :seriesId")
    suspend fun seriesCategoryIds(seriesId: String): List<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCategoryCrossRefs(refs: List<MangaCategoryCrossRef>)

    @Query("DELETE FROM manga_category_cross_ref WHERE seriesId = :seriesId")
    suspend fun deleteCrossRefsForSeries(seriesId: String)

    @Query("DELETE FROM manga_category_cross_ref WHERE seriesId IN (:seriesIds)")
    suspend fun deleteCrossRefsForSeriesBatch(seriesIds: List<String>)

    @Query("DELETE FROM manga_category_cross_ref WHERE seriesId IN (SELECT id FROM manga_series WHERE serverId = :serverId)")
    suspend fun deleteCrossRefsForServer(serverId: String)

    @Transaction
    suspend fun replaceSeriesCrossRefs(seriesIds: List<String>, refs: List<MangaCategoryCrossRef>) {
        seriesIds.chunked(500).forEach { chunk ->
            deleteCrossRefsForSeriesBatch(chunk)
        }
        if (refs.isNotEmpty()) {
            upsertCategoryCrossRefs(refs)
        }
    }

    // Chapters
    @Query("SELECT * FROM manga_chapters WHERE seriesId = :seriesId ORDER BY CASE WHEN sourceOrder > 0 THEN sourceOrder ELSE -1 END DESC, chapterNumber DESC, remoteId DESC")
    fun observeChapters(seriesId: String): Flow<List<MangaChapterEntity>>

    @Query("SELECT * FROM manga_chapters WHERE seriesId = :seriesId ORDER BY CASE WHEN sourceOrder > 0 THEN sourceOrder ELSE -1 END DESC, chapterNumber DESC, remoteId DESC")
    suspend fun chapters(seriesId: String): List<MangaChapterEntity>

    @Query("SELECT * FROM manga_chapters WHERE id = :chapterId")
    suspend fun chapter(chapterId: String): MangaChapterEntity?

    @Query("SELECT * FROM manga_chapters WHERE id = :chapterId")
    fun observeChapter(chapterId: String): Flow<MangaChapterEntity?>

    @Upsert suspend fun upsertChapters(chapters: List<MangaChapterEntity>)

    @Query("DELETE FROM manga_chapters WHERE id = :chapterId")
    suspend fun deleteChapter(chapterId: String)

    @Query("UPDATE manga_chapters SET isRead = :isRead, lastPageRead = :lastPageRead, lastReadAt = :lastReadAt WHERE id = :chapterId")
    suspend fun updateChapterReadProgress(chapterId: String, isRead: Boolean, lastPageRead: Int, lastReadAt: Long)

    @Query("UPDATE manga_chapters SET isRead = :isRead WHERE id IN (:chapterIds)")
    suspend fun updateChaptersRead(chapterIds: List<String>, isRead: Boolean)

    @Transaction
    suspend fun updateChaptersReadChunked(chapterIds: List<String>, isRead: Boolean) {
        chapterIds.chunked(500).forEach { chunk -> updateChaptersRead(chunk, isRead) }
    }

    @Query("UPDATE manga_chapters SET isBookmarked = :bookmarked WHERE id IN (:chapterIds)")
    suspend fun updateChaptersBookmarked(chapterIds: List<String>, bookmarked: Boolean)

    @Transaction
    suspend fun updateChaptersBookmarkedChunked(chapterIds: List<String>, bookmarked: Boolean) {
        chapterIds.chunked(500).forEach { chunk -> updateChaptersBookmarked(chunk, bookmarked) }
    }

    @Query("UPDATE manga_chapters SET localState = :state, localPath = :path, localBytes = :bytes WHERE id = :chapterId")
    suspend fun updateChapterDownload(chapterId: String, state: String, path: String?, bytes: Long)

    @Query("UPDATE manga_chapters SET serverDownloaded = :downloaded WHERE id IN (:chapterIds)")
    suspend fun updateChaptersServerDownloaded(chapterIds: List<String>, downloaded: Boolean)

    @Transaction
    suspend fun updateChaptersServerDownloadedChunked(chapterIds: List<String>, downloaded: Boolean) {
        chapterIds.chunked(500).forEach { chunk -> updateChaptersServerDownloaded(chunk, downloaded) }
    }

    @Query("UPDATE manga_chapters SET serverDownloaded = 0 WHERE seriesId IN (SELECT id FROM manga_series WHERE serverId = :serverId)")
    suspend fun clearAllServerDownloadedForServer(serverId: String)

    @Query(
        "SELECT COUNT(*) FROM manga_chapters c " +
            "INNER JOIN manga_series s ON s.id = c.seriesId " +
            "WHERE s.serverId = :serverId AND c.serverDownloaded = 1",
    )
    fun observeServerDownloadedCount(serverId: String): Flow<Int>

    @Query(
        "SELECT c.id FROM manga_chapters c " +
            "INNER JOIN manga_series s ON s.id = c.seriesId " +
            "WHERE s.serverId = :serverId",
    )
    suspend fun allChapterIdsForServer(serverId: String): List<String>

    @Query("SELECT DISTINCT seriesId FROM manga_chapters WHERE isBookmarked = 1 AND seriesId IN (SELECT id FROM manga_series WHERE serverId = :serverId OR serverId = '$LOCAL_COMIC_SERVER_ID')")
    fun observeBookmarkedSeriesIds(serverId: String): Flow<List<String>>

    @Transaction
    @Query(
        "SELECT c.* FROM manga_chapters c " +
            "INNER JOIN manga_series s ON s.id = c.seriesId " +
            "WHERE (s.serverId = :serverId OR s.serverId = '$LOCAL_COMIC_SERVER_ID') AND s.inLibrary = 1 " +
            "ORDER BY CASE WHEN c.fetchedAt > 0 THEN c.fetchedAt ELSE c.uploadDate END DESC, c.remoteId DESC " +
            "LIMIT :limit",
    )
    fun observeRecentUpdates(serverId: String, limit: Int = 150): Flow<List<MangaChapterWithSeries>>

    @Transaction
    @Query(
        "SELECT c.* FROM manga_chapters c " +
            "INNER JOIN manga_series s ON s.id = c.seriesId " +
            "WHERE (s.serverId = :serverId OR s.serverId = '$LOCAL_COMIC_SERVER_ID') AND c.localState != 'none' " +
            "ORDER BY CASE c.localState WHEN 'running' THEN 0 WHEN 'queued' THEN 1 WHEN 'failed' THEN 2 ELSE 3 END ASC, c.remoteId DESC",
    )
    fun observeDownloadedAndQueuedChapters(serverId: String): Flow<List<MangaChapterWithSeries>>

    @Query("SELECT * FROM manga_chapters WHERE localState != 'none'")
    suspend fun allLocalChapters(): List<MangaChapterEntity>

    @Query("DELETE FROM manga_chapters WHERE seriesId IN (SELECT id FROM manga_series WHERE serverId = :serverId)")
    suspend fun deleteChaptersForServer(serverId: String)

    // Pending offline sync queue
    @Upsert suspend fun upsertPendingSync(item: PendingMangaSyncEntity)

    @Query("SELECT * FROM pending_manga_sync WHERE chapterId = :chapterId")
    suspend fun pendingSync(chapterId: String): PendingMangaSyncEntity?

    @Query("SELECT * FROM pending_manga_sync WHERE serverId = :serverId ORDER BY updatedAt ASC")
    suspend fun pendingSyncs(serverId: String): List<PendingMangaSyncEntity>

    @Query("SELECT COUNT(*) FROM pending_manga_sync WHERE serverId = :serverId")
    fun observePendingSyncCount(serverId: String): Flow<Int>

    @Query("DELETE FROM pending_manga_sync WHERE chapterId = :chapterId")
    suspend fun deletePendingSync(chapterId: String)

    @Query("DELETE FROM pending_manga_sync WHERE chapterId = :chapterId AND updatedAt <= :expectedUpdatedAt")
    suspend fun deletePendingSyncIfUnchanged(chapterId: String, expectedUpdatedAt: Long)

    @Query("DELETE FROM pending_manga_sync WHERE serverId = :serverId")
    suspend fun deletePendingSyncsForServer(serverId: String)
}

@Database(
    entities = [
        BookEntity::class,
        ReadingProgress::class,
        DownloadEntity::class,
        ReadingSessionEntity::class,
        PdfPageCacheEntity::class,
        PdfCropCacheEntity::class,
        PdfBookmarkEntity::class,
        PdfHighlightEntity::class,
        PdfDrawingEntity::class,
        BookShelfEntity::class,
        BookShelfCrossRef::class,
        LocalFolderEntity::class,
        LocalFolderEntryEntity::class,
        MangaCategoryEntity::class,
        MangaSeriesEntity::class,
        MangaCategoryCrossRef::class,
        MangaChapterEntity::class,
        PendingMangaSyncEntity::class,
    ],
    version = 13,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao
    abstract fun manga(): MangaDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `reading_sessions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `bookId` TEXT NOT NULL,
                        `bookTitle` TEXT NOT NULL,
                        `startedAt` INTEGER NOT NULL,
                        `endedAt` INTEGER NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `pagesRead` INTEGER NOT NULL,
                        `startPage` INTEGER NOT NULL,
                        `endPage` INTEGER NOT NULL,
                        `dayKey` TEXT NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_reading_sessions_bookId` ON `reading_sessions` (`bookId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_reading_sessions_endedAt` ON `reading_sessions` (`endedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_reading_sessions_dayKey` ON `reading_sessions` (`dayKey`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pdf_page_cache` (
                        `bookId` TEXT NOT NULL,
                        `fileLength` INTEGER NOT NULL,
                        `lastModified` INTEGER NOT NULL,
                        `pageCount` INTEGER NOT NULL,
                        `dimensionsJson` TEXT NOT NULL,
                        PRIMARY KEY(`bookId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pdf_crop_cache` (
                        `bookId` TEXT NOT NULL,
                        `fileLength` INTEGER NOT NULL,
                        `lastModified` INTEGER NOT NULL,
                        `cropsJson` TEXT NOT NULL,
                        PRIMARY KEY(`bookId`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `manga_categories` (
                        `serverId` TEXT NOT NULL,
                        `id` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        `isDefault` INTEGER NOT NULL,
                        `hidden` INTEGER NOT NULL,
                        PRIMARY KEY(`serverId`, `id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_categories_serverId` ON `manga_categories` (`serverId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `manga_series` (
                        `id` TEXT NOT NULL,
                        `serverId` TEXT NOT NULL,
                        `remoteId` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `author` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `genresJson` TEXT NOT NULL,
                        `sourceId` TEXT NOT NULL,
                        `sourceName` TEXT NOT NULL,
                        `thumbnailUrl` TEXT,
                        `coverPath` TEXT,
                        `inLibrary` INTEGER NOT NULL,
                        `unreadCount` INTEGER NOT NULL,
                        `downloadedCount` INTEGER NOT NULL,
                        `totalChapters` INTEGER NOT NULL,
                        `lastReadAt` INTEGER NOT NULL,
                        `latestChapterAt` INTEGER NOT NULL,
                        `preferredReaderMode` TEXT,
                        `searchText` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_series_serverId` ON `manga_series` (`serverId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_series_inLibrary` ON `manga_series` (`inLibrary`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_series_lastReadAt` ON `manga_series` (`lastReadAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_series_latestChapterAt` ON `manga_series` (`latestChapterAt`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `manga_category_cross_ref` (
                        `seriesId` TEXT NOT NULL,
                        `categoryId` INTEGER NOT NULL,
                        PRIMARY KEY(`seriesId`, `categoryId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_category_cross_ref_seriesId` ON `manga_category_cross_ref` (`seriesId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_category_cross_ref_categoryId` ON `manga_category_cross_ref` (`categoryId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `manga_chapters` (
                        `id` TEXT NOT NULL,
                        `seriesId` TEXT NOT NULL,
                        `remoteId` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `chapterNumber` REAL NOT NULL,
                        `scanlator` TEXT NOT NULL,
                        `uploadDate` INTEGER NOT NULL,
                        `fetchedAt` INTEGER NOT NULL,
                        `pageCount` INTEGER NOT NULL,
                        `isRead` INTEGER NOT NULL,
                        `isBookmarked` INTEGER NOT NULL,
                        `lastPageRead` INTEGER NOT NULL,
                        `lastReadAt` INTEGER NOT NULL,
                        `localState` TEXT NOT NULL,
                        `localPath` TEXT,
                        `localBytes` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_chapters_seriesId` ON `manga_chapters` (`seriesId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_chapters_fetchedAt` ON `manga_chapters` (`fetchedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_chapters_localState` ON `manga_chapters` (`localState`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pending_manga_sync` (
                        `chapterId` TEXT NOT NULL,
                        `serverId` TEXT NOT NULL,
                        `remoteChapterId` INTEGER NOT NULL,
                        `isRead` INTEGER,
                        `lastPageRead` INTEGER,
                        `isBookmarked` INTEGER,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`chapterId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_manga_sync_serverId` ON `pending_manga_sync` (`serverId`)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `manga_chapters` ADD COLUMN `serverDownloaded` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pdf_bookmarks` (
                        `bookId` TEXT NOT NULL,
                        `page` INTEGER NOT NULL,
                        `label` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`bookId`, `page`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pdf_bookmarks_bookId` ON `pdf_bookmarks` (`bookId`)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN epubUrl TEXT")
                db.execSQL("ALTER TABLE books ADD COLUMN epubBytes INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pdf_highlights` (
                        `id` TEXT NOT NULL,
                        `bookId` TEXT NOT NULL,
                        `page` INTEGER NOT NULL,
                        `colorArgb` INTEGER NOT NULL,
                        `text` TEXT NOT NULL,
                        `rectsJson` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pdf_highlights_bookId` ON `pdf_highlights` (`bookId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pdf_highlights_bookId_page` ON `pdf_highlights` (`bookId`, `page`)")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `pdf_highlights` ADD COLUMN `comment` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `manga_series` ADD COLUMN `remoteUrl` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `manga_chapters` ADD COLUMN `remoteUrl` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pdf_drawings` (
                        `id` TEXT NOT NULL,
                        `bookId` TEXT NOT NULL,
                        `page` INTEGER NOT NULL,
                        `colorArgb` INTEGER NOT NULL,
                        `strokeWidth` REAL NOT NULL,
                        `pointsJson` TEXT NOT NULL,
                        `anchorFraction` REAL NOT NULL DEFAULT 0,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pdf_drawings_bookId` ON `pdf_drawings` (`bookId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pdf_drawings_bookId_page` ON `pdf_drawings` (`bookId`, `page`)")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `book_shelves` (
                        `libraryKey` TEXT NOT NULL,
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `isMagic` INTEGER NOT NULL DEFAULT 0,
                        `sortOrder` INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(`libraryKey`, `id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_shelves_libraryKey` ON `book_shelves` (`libraryKey`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `book_shelf_cross_ref` (
                        `libraryKey` TEXT NOT NULL,
                        `shelfId` TEXT NOT NULL,
                        `bookId` TEXT NOT NULL,
                        PRIMARY KEY(`libraryKey`, `shelfId`, `bookId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_shelf_cross_ref_libraryKey` ON `book_shelf_cross_ref` (`libraryKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_shelf_cross_ref_shelfId` ON `book_shelf_cross_ref` (`shelfId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_book_shelf_cross_ref_bookId` ON `book_shelf_cross_ref` (`bookId`)")
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `local_folders` (
                        `id` TEXT NOT NULL,
                        `uri` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `pathLabel` TEXT NOT NULL,
                        `addedAt` INTEGER NOT NULL,
                        `lastScannedAt` INTEGER NOT NULL,
                        `bookCount` INTEGER NOT NULL,
                        `lastError` TEXT,
                        `scope` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `local_folder_entries` (
                        `folderId` TEXT NOT NULL,
                        `sourceUri` TEXT NOT NULL,
                        `bookId` TEXT NOT NULL,
                        `relativePath` TEXT NOT NULL,
                        `fileSize` INTEGER NOT NULL,
                        `lastModified` INTEGER NOT NULL,
                        `scannedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`folderId`, `sourceUri`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_folder_entries_folderId` ON `local_folder_entries` (`folderId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_local_folder_entries_bookId` ON `local_folder_entries` (`bookId`)")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `books` ADD COLUMN `publishedAt` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `language` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `publisher` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `isbn` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `books` ADD COLUMN `formats` TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE `manga_chapters` ADD COLUMN `sourceOrder` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_chapters_isBookmarked` ON `manga_chapters` (`isBookmarked`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_manga_chapters_serverDownloaded` ON `manga_chapters` (`serverDownloaded`)")
            }
        }
    }
}
