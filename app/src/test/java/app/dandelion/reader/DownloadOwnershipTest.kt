package app.dandelion.reader

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DownloadOwnershipTest {
    private lateinit var db: LibraryDatabase
    private lateinit var repository: LibraryRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()
        repository = LibraryRepository(context, db.library(), SecureConnectionStore(context), Preferences(context), scope)
    }
    @After fun tearDown() { scope.cancel(); db.close(); repository.pdfFile("book").delete() }

    @Test fun `cancelled attempt cannot erase or replace a newer retry`() = runBlocking {
        db.library().putDownload(DownloadEntity("book"))
        repository.beginDownload("book", "old")
        repository.beginDownload("book", "new")
        repository.cleanupCancelledDownload("book", "old")
        assertEquals(DownloadEntity.RUNNING, db.library().download("book")?.state)
        assertTrue(runCatching { repository.downloadProgress("book", "old", 100, 200) }.exceptionOrNull() is CancellationException)
        repository.failDownload("book", "old", DownloadEntity("book", DownloadEntity.FAILED))
        assertEquals(DownloadEntity.RUNNING, db.library().download("book")?.state)
        val partial = File(context.cacheDir, "new-attempt.part").apply { writeText("validated PDF bytes") }
        try {
            assertTrue(runCatching { repository.commitPdf("book", "old", partial, repository.pdfFile("book")) }.exceptionOrNull() is CancellationException)
            assertTrue(partial.isFile)
            repository.commitPdf("book", "new", partial, repository.pdfFile("book"))
            assertEquals(DownloadEntity.READY, db.library().download("book")?.state)
            assertEquals("validated PDF bytes", repository.pdfFile("book").readText())
            repository.cleanupCancelledDownload("book", "old")
            assertEquals(DownloadEntity.READY, db.library().download("book")?.state)
        } finally { partial.delete() }
    }

    @Test fun `invalidating a corrupt PDF deletes the file so retry cancellation cannot resurrect it`() = runBlocking {
        val file = repository.pdfFile("book").apply { parentFile?.mkdirs(); writeText("corrupt bytes") }
        db.library().putDownload(DownloadEntity("book", DownloadEntity.READY, file.length(), file.length(), file.path))
        repository.invalidatePdf("book")
        assertFalse(file.exists())
        val failed = db.library().download("book")
        assertEquals(DownloadEntity.FAILED, failed?.state)
        assertNull(failed?.path)
        db.library().putDownload(DownloadEntity("book", DownloadEntity.QUEUED))
        repository.beginDownload("book", "retry-1")
        repository.cleanupCancelledDownload("book", "retry-1")
        assertNull(db.library().download("book"))
    }
}
