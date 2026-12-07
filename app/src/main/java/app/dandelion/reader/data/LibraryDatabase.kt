package app.dandelion.reader.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {
    @Transaction
    @Query("SELECT * FROM books WHERE libraryKey = :key AND (available = 1 OR id IN (SELECT bookId FROM downloads WHERE state = 'ready'))")
    fun observeBooks(key: String): Flow<List<LibraryBook>>
    @Transaction @Query("SELECT * FROM books WHERE id = :id")
    suspend fun libraryBook(id: String): LibraryBook?
    @Transaction @Query("SELECT * FROM books WHERE id = :id")
    fun observeBook(id: String): Flow<LibraryBook?>
    @Query("SELECT * FROM books WHERE id = :id") suspend fun book(id: String): BookEntity?
    @Query("SELECT * FROM books WHERE libraryKey = :key") suspend fun books(key: String): List<BookEntity>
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
}

@Database(entities = [BookEntity::class, ReadingProgress::class, DownloadEntity::class], version = 1, exportSchema = true)
@TypeConverters(Converters::class)
abstract class LibraryDatabase : RoomDatabase() { abstract fun library(): LibraryDao }
