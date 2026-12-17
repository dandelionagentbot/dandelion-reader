package app.dandelion.reader

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.network.OpdsParser
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LibraryDatabaseTest {
    private lateinit var database: LibraryDatabase
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun open() = Room.databaseBuilder(context, LibraryDatabase::class.java, "test-library.db").allowMainThreadQueries().build()
    private val book = OpdsParser().parse(OpdsParserTest.fixture("books.xml"), "https://host/opds", "home").books[0]
    @Before fun setUp() { context.deleteDatabase("test-library.db"); database = open() }
    @After fun tearDown() { database.close(); context.deleteDatabase("test-library.db") }

    @Test fun `page offset mode and completion survive database close and reopen`() = runBlocking {
        database.library().upsertBooks(listOf(book))
        val progress = ReadingProgress(book.id, 137, 1000, .371f, ReadingMode.BOOK, true, false, 1234)
        database.library().saveProgress(progress)
        database.close(); database = open()
        assertEquals(progress, database.library().progress(book.id))
        assertEquals(progress, database.library().libraryBook(book.id)?.progress)
    }
    @Test fun `metadata refresh and removing download preserve progress`() = runBlocking {
        val dao = database.library()
        dao.upsertBooks(listOf(book))
        val progress = ReadingProgress(book.id, 3, 24, .7f)
        dao.saveProgress(progress)
        dao.putDownload(DownloadEntity(book.id, DownloadEntity.READY, 100, 100, "/private/pdf"))
        dao.upsertBooks(listOf(book.copy(title = "A revised title")))
        dao.deleteDownload(book.id)
        assertEquals(progress, dao.progress(book.id))
        assertEquals("A revised title", dao.libraryBook(book.id)?.book?.title)
        assertNull(dao.libraryBook(book.id)?.download)
    }
    @Test fun `delayed writes cannot overwrite a newer lifecycle checkpoint`() = runBlocking {
        val dao = database.library()
        dao.saveProgress(ReadingProgress(book.id, 50, 100, lastRead = 2000))
        dao.saveProgress(ReadingProgress(book.id, 2, 100, lastRead = 1000))
        assertEquals(50, dao.progress(book.id)?.page)
    }
    @Test fun `mark unread resets reading state explicitly while retaining book and download`() = runBlocking {
        val dao = database.library()
        dao.upsertBooks(listOf(book)); dao.saveProgress(ReadingProgress(book.id, 23, 24, finished = true))
        dao.putDownload(DownloadEntity(book.id, DownloadEntity.READY, path = "/pdf"))
        dao.markUnread(book.id)
        assertNull(dao.progress(book.id)); assertNotNull(dao.book(book.id)); assertNotNull(dao.download(book.id))
    }
    @Test fun `completion and progress percentage are bounded`() {
        assertEquals(1f, ReadingProgress(book.id, 23, 24, finished = true).fraction)
        assertEquals(0f, ReadingProgress(book.id, 0, 0).fraction)
        assertTrue(ReadingProgress(book.id, 10, 20, .5f).fraction in 0f..1f)
    }

    @Test fun `pdf bookmarks persist sorted by page and survive reopen`() = runBlocking {
        val dao = database.library()
        dao.putBookmark(PdfBookmarkEntity(book.id, 12, "Chapter 2", 200L))
        dao.putBookmark(PdfBookmarkEntity(book.id, 3, "Chapter 1", 100L))
        dao.putBookmark(PdfBookmarkEntity(book.id, 12, "Chapter 2 Updated", 300L))
        database.close(); database = open()
        val loaded = database.library().bookmarks(book.id)
        assertEquals(listOf(3, 12), loaded.map { it.page })
        assertEquals("Chapter 2 Updated", loaded[1].label)
        database.library().deleteBookmark(book.id, 3)
        assertEquals(listOf(12), database.library().bookmarks(book.id).map { it.page })
        database.library().deleteBookmarksForBook(book.id)
        assertTrue(database.library().bookmarks(book.id).isEmpty())
    }

    @Test fun `all app themes provide distinct palettes and light flag`() {
        val palettes = AppTheme.entries.map { it to app.dandelion.reader.ui.paletteFor(it) }
        assertEquals(6, palettes.size)
        assertEquals(
            setOf(AppTheme.GREEN, AppTheme.PURPLE, AppTheme.OLED_BLACK, AppTheme.DARK, AppTheme.OCEAN_DARK, AppTheme.LIGHT),
            AppTheme.entries.toSet(),
        )
        assertTrue(app.dandelion.reader.ui.paletteFor(AppTheme.LIGHT).isLight)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF000000), app.dandelion.reader.ui.paletteFor(AppTheme.OLED_BLACK).background)
        assertTrue(palettes.filter { it.first != AppTheme.LIGHT }.all { !it.second.isLight })
        assertEquals(6, palettes.map { it.second.background }.toSet().size)
    }

    @Test fun `new reading modes round trip through Room converters`() {
        val converters = Converters()
        ReadingMode.entries.forEach { mode ->
            assertEquals(mode, converters.decodeMode(converters.encodeMode(mode)))
        }
        assertEquals(ReadingMode.CONTINUOUS, converters.decodeMode("UNKNOWN"))
    }
}
