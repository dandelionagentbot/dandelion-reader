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
}

@Database(
    entities = [
        BookEntity::class,
        ReadingProgress::class,
        DownloadEntity::class,
        ReadingSessionEntity::class,
        PdfPageCacheEntity::class,
        PdfCropCacheEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao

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
    }
}
