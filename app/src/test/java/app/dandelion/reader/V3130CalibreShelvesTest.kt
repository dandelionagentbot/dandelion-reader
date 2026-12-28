package app.dandelion.reader

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.network.*
import app.dandelion.reader.ui.Destination
import app.dandelion.reader.ui.LibraryQuery
import app.dandelion.reader.ui.partitionBooksByDestination
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class V3130CalibreShelvesTest {
    private lateinit var server: MockWebServer
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `OpdsParser preserves entry titles on navigation links when link title attribute is absent`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <id>urn:uuid:shelves</id>
              <title>Shelves</title>
              <entry>
                <title>Sci-Fi &amp; Fantasy (Public)</title>
                <id>/calibre/opds/shelf/4</id>
                <link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/shelf/4"/>
              </entry>
              <entry>
                <title>Unread Classics (Magic)</title>
                <id>/calibre/opds/magicshelf/4</id>
                <link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/magicshelf/4"/>
              </entry>
            </feed>
        """.trimIndent()

        val feed = OpdsParser().parse(xml, "https://books.example/calibre/opds/shelfindex", "lib1")
        assertEquals(2, feed.navigation.size)
        assertEquals("Sci-Fi & Fantasy (Public)", feed.navigation[0].title)
        assertEquals("https://books.example/calibre/opds/shelf/4", feed.navigation[0].href)
        assertEquals("Unread Classics (Magic)", feed.navigation[1].title)
        assertEquals("https://books.example/calibre/opds/magicshelf/4", feed.navigation[1].href)
    }

    @Test
    fun `OpdsClient syncs regular shelves, magic shelves, pagination, empty shelves, and deduplicates root my_shelves`() = runBlocking {
        server.dispatcher = cwaDispatcher(
            advertiseIndexesOnRoot = true,
            includeRootDirectShelf = true,
        )
        val conn = Connection(server.url("/calibre/opds").toString(), "reader", "test-password", allowHttp = true)
        val books = ArrayList<BookEntity>()
        val result = OpdsClient(TrustedHttp(conn)).synchronizeIncremental(generation = 100L) { books += it }

        assertFalse(result.notModified)
        assertTrue(result.shelvesSynced)
        assertEquals(3, books.map { it.id }.distinct().size)

        // Regular shelves (2 pages: shelf:1, shelf:2, shelf:9 empty) + Magic shelf (magicshelf:1, distinct from shelf:1!)
        assertEquals(listOf("shelf:1", "shelf:2", "shelf:9", "magicshelf:1"), result.shelves.map { it.id })
        assertEquals("Field Research", result.shelves[0].name)
        assertFalse(result.shelves[0].isMagic)
        assertEquals("Travel & Maps (Public)", result.shelves[1].name)
        assertEquals("Empty Shelf", result.shelves[2].name)
        assertTrue(result.shelves[2].bookIds.isEmpty())
        assertEquals("Nature Picks (Magic)", result.shelves[3].name)
        assertTrue(result.shelves[3].isMagic)

        val byTitle = books.associateBy { it.title }
        val fieldNotesId = byTitle.getValue("Field Notes").id
        val quietAtlasId = byTitle.getValue("The Quiet Atlas").id
        val wildGardensId = byTitle.getValue("Wild Gardens").id

        // shelf:1 spans 2 pages -> Field Notes + Wild Gardens
        assertEquals(listOf(fieldNotesId, wildGardensId), result.shelves[0].bookIds)
        // shelf:2 -> The Quiet Atlas
        assertEquals(listOf(quietAtlasId), result.shelves[1].bookIds)
        // magicshelf:1 -> Field Notes + The Quiet Atlas
        assertEquals(listOf(fieldNotesId, quietAtlasId), result.shelves[3].bookIds)
    }

    @Test
    fun `OpdsClient discovers CWA shelves via sibling probe when user hid shelf entries from OPDS root`() = runBlocking {
        server.dispatcher = cwaDispatcher(
            advertiseIndexesOnRoot = false,
            includeRootDirectShelf = false,
        )
        val conn = Connection(server.url("/calibre/opds").toString(), "reader", "test-password", allowHttp = true)
        val books = ArrayList<BookEntity>()
        val result = OpdsClient(TrustedHttp(conn)).synchronizeIncremental(generation = 200L) { books += it }

        assertTrue(result.shelvesSynced)
        assertEquals(listOf("shelf:1", "shelf:2", "shelf:9", "magicshelf:1"), result.shelves.map { it.id })
    }

    @Test
    fun `OpdsClient aborts shelf replacement on transient server error to protect cached shelves`() = runBlocking {
        server.dispatcher = cwaDispatcher(
            advertiseIndexesOnRoot = true,
            includeRootDirectShelf = false,
            failShelf2With500 = true,
        )
        val conn = Connection(server.url("/calibre/opds").toString(), "reader", "test-password", allowHttp = true)
        val books = ArrayList<BookEntity>()
        val result = OpdsClient(TrustedHttp(conn)).synchronizeIncremental(generation = 300L) { books += it }

        assertEquals(3, books.size)
        assertFalse(result.shelvesSynced)
        assertTrue(result.shelves.isEmpty())
    }

    @Test
    fun `Room MIGRATION_11_12 creates shelf tables and preserves existing books across reopen`() = runBlocking {
        val dbName = "test-mig-11-12.db"
        context.deleteDatabase(dbName)
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()

        // Seed a minimal v11 database directly via SQLiteDatabase, then execute MIGRATION_11_12
        val raw = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        try {
            raw.version = 11
            raw.execSQL(
                """
                CREATE TABLE `books` (
                    `id` TEXT NOT NULL, `libraryKey` TEXT NOT NULL, `remoteId` TEXT NOT NULL,
                    `title` TEXT NOT NULL, `authors` TEXT NOT NULL, `description` TEXT NOT NULL,
                    `tags` TEXT NOT NULL, `series` TEXT NOT NULL, `coverUrl` TEXT, `coverPath` TEXT,
                    `pdfUrl` TEXT, `pdfBytes` INTEGER NOT NULL, `revision` TEXT NOT NULL,
                    `searchText` TEXT NOT NULL, `seenAt` INTEGER NOT NULL, `available` INTEGER NOT NULL,
                    `publishedAt` INTEGER NOT NULL, `language` TEXT NOT NULL, `publisher` TEXT NOT NULL,
                    `isbn` TEXT NOT NULL, `formats` TEXT NOT NULL, `epubUrl` TEXT, `epubBytes` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            raw.execSQL("INSERT INTO `books` VALUES ('b1','lib1','r1','Field Notes','[\"Ada\"]','','[]','',NULL,NULL,'http://x/1.pdf',100,'rev','field notes ada',10,1,0,'','','','[\"PDF\"]',NULL,0)")
        } finally {
            raw.close()
        }

        // Verify MIGRATION_11_12 executes cleanly on raw SupportSQLiteDatabase
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: SupportSQLiteDatabase) {}
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        LibraryDatabase.MIGRATION_11_12.migrate(db)
                    }
                })
                .build(),
        )
        try {
            val migrated = helper.writableDatabase
            migrated.query("SELECT name FROM sqlite_master WHERE type='table' AND name IN ('book_shelves','book_shelf_cross_ref')").use { c ->
                assertEquals(2, c.count)
            }
            migrated.query("SELECT title FROM books WHERE id='b1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Field Notes", c.getString(0))
            }
        } finally {
            helper.close()
            context.deleteDatabase(dbName)
        }

        // Also verify full Room v12 DAO round-trip across close & reopen
        val roomName = "test-shelves-v12.db"
        context.deleteDatabase(roomName)
        var db = Room.databaseBuilder(context, LibraryDatabase::class.java, roomName)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.library()
            val shelves = listOf(
                BookShelfEntity("lib1", "shelf:1", "Field Research", isMagic = false, sortOrder = 0),
                BookShelfEntity("lib1", "magicshelf:1", "Nature Picks (Magic)", isMagic = true, sortOrder = 1),
                BookShelfEntity("lib2", "shelf:1", "Other Server Shelf", isMagic = false, sortOrder = 0),
            )
            dao.replaceShelvesForLibrary(
                "lib1",
                shelves.filter { it.libraryKey == "lib1" },
                listOf(
                    BookShelfCrossRef("lib1", "shelf:1", "b1"),
                    BookShelfCrossRef("lib1", "magicshelf:1", "b1"),
                    BookShelfCrossRef("lib1", "magicshelf:1", "b2"),
                ),
            )
            dao.replaceShelvesForLibrary(
                "lib2",
                shelves.filter { it.libraryKey == "lib2" },
                listOf(BookShelfCrossRef("lib2", "shelf:1", "other-book")),
            )
            db.close()

            db = Room.databaseBuilder(context, LibraryDatabase::class.java, roomName)
                .allowMainThreadQueries()
                .build()
            val reloadedShelves = db.library().shelves("lib1")
            assertEquals(listOf("shelf:1", "magicshelf:1"), reloadedShelves.map { it.id })
            assertEquals(true, reloadedShelves[1].isMagic)
            assertEquals(3, db.library().shelfCrossRefs("lib1").size)
            assertEquals(1, db.library().shelves("lib2").size)

            // Deleting lib1 shelves leaves lib2 untouched
            db.library().deleteShelfCrossRefsForLibrary("lib1")
            db.library().deleteShelvesForLibrary("lib1")
            assertTrue(db.library().shelves("lib1").isEmpty())
            assertEquals(1, db.library().shelves("lib2").size)
        } finally {
            db.close()
            context.deleteDatabase(roomName)
        }
    }

    @Test
    fun `selected shelf persists in Preferences DataStore and filters across all book destinations`() = runBlocking {
        val prefs = Preferences(context)
        prefs.bookSelectedShelfId("magicshelf:1")
        assertEquals("magicshelf:1", prefs.values.first().bookSelectedShelfId)

        // Simulate reading from a fresh Preferences wrapper backed by the same DataStore
        val reopened = Preferences(context)
        assertEquals("magicshelf:1", reopened.values.first().bookSelectedShelfId)

        // Clear back to All (null)
        reopened.bookSelectedShelfId(null)
        assertNull(reopened.values.first().bookSelectedShelfId)

        // Verify effectiveBookShelfId resolution
        val shelves = listOf(
            BookShelfEntity("lib1", "shelf:1", "Field Research", sortOrder = 0),
            BookShelfEntity("lib1", "magicshelf:1", "Nature Picks (Magic)", isMagic = true, sortOrder = 1),
        )
        assertEquals("magicshelf:1", effectiveBookShelfId(shelves, "magicshelf:1"))
        assertNull(effectiveBookShelfId(shelves, "shelf:999"))
        assertNull(effectiveBookShelfId(emptyList(), "shelf:1"))
        assertNull(effectiveBookShelfId(shelves, null))

        // Verify partitionBooksByDestination filters Library, Reading, and Downloaded by shelf
        val b1 = LibraryBook(
            book = BookEntity("b1", "lib1", "r1", "Field Notes", listOf("Ada"), pdfUrl = "http://x/1.pdf", searchText = "field notes ada"),
            progress = ReadingProgress("b1", page = 2, pageCount = 10, lastRead = 2000L),
            download = DownloadEntity("b1", DownloadEntity.READY, 100, 100, "/tmp/1.pdf"),
        )
        val b2 = LibraryBook(
            book = BookEntity("b2", "lib1", "r2", "The Quiet Atlas", listOf("North"), pdfUrl = "http://x/2.pdf", searchText = "quiet atlas north"),
            progress = ReadingProgress("b2", page = 3, pageCount = 10, lastRead = 3000L),
            download = DownloadEntity("b2", DownloadEntity.READY, 100, 100, "/tmp/2.pdf"),
        )
        val local = LibraryBook(
            book = BookEntity("local:abc", LOCAL_LIBRARY_KEY, "local:abc", "Local Paper", listOf("Chen"), searchText = "local paper chen"),
            progress = null,
            download = DownloadEntity("local:abc", DownloadEntity.READY, 100, 100, "/tmp/local.pdf"),
        )

        val allTabs = partitionBooksByDestination(listOf(b1, b2, local), LibraryQuery(), shelfBookIds = null)
        assertEquals(3, allTabs[Destination.LIBRARY]?.size)

        val shelfTabs = partitionBooksByDestination(listOf(b1, b2, local), LibraryQuery(shelfId = "shelf:1"), shelfBookIds = setOf("b1"))
        assertEquals(listOf("b1"), shelfTabs[Destination.LIBRARY]?.map { it.book.id })
        assertEquals(listOf("b1"), shelfTabs[Destination.READING]?.map { it.book.id })
        assertEquals(listOf("b1"), shelfTabs[Destination.DOWNLOADED]?.map { it.book.id })
    }

    private fun cwaDispatcher(
        advertiseIndexesOnRoot: Boolean,
        includeRootDirectShelf: Boolean,
        failShelf2With500: Boolean = false,
    ): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.getHeader("Authorization") != Credentials.basic("reader", "test-password")) {
                return MockResponse().setResponseCode(401)
            }
            val xml = when (request.path) {
                "/calibre/opds" -> buildString {
                    append("""<?xml version="1.0" encoding="UTF-8"?><feed xmlns="http://www.w3.org/2005/Atom">""")
                    append("""<title>Calibre-Web-Automated</title>""")
                    if (includeRootDirectShelf) {
                        append("""<entry><title>Field Research</title><id>/calibre/opds/shelf/1</id><link href="/calibre/opds/shelf/1" type="application/atom+xml;profile=opds-catalog"/></entry>""")
                    }
                    append("""<entry><title>Alphabetical Books</title><id>/calibre/opds/books</id><link href="/calibre/opds/books" type="application/atom+xml;profile=opds-catalog"/></entry>""")
                    if (advertiseIndexesOnRoot) {
                        append("""<entry><title>Shelves</title><id>/calibre/opds/shelfindex</id><link href="/calibre/opds/shelfindex" type="application/atom+xml;profile=opds-catalog"/></entry>""")
                        append("""<entry><title>Magic Shelves</title><id>/calibre/opds/magicshelfindex</id><link href="/calibre/opds/magicshelfindex" type="application/atom+xml;profile=opds-catalog"/></entry>""")
                    }
                    append("""</feed>""")
                }
                "/calibre/opds/books" -> OpdsParserTest.fixture("alphabetical.xml")
                "/calibre/opds/books/letter/00" -> OpdsParserTest.fixture("books.xml")
                "/calibre/opds/books/letter/00?offset=2" -> OpdsParserTest.fixture("books-next.xml")
                "/calibre/opds/shelfindex" -> """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <feed xmlns="http://www.w3.org/2005/Atom">
                      <title>Shelves</title>
                      <link rel="next" href="/calibre/opds/shelfindex?offset=2" type="application/atom+xml;profile=opds-catalog"/>
                      <entry><title>Field Research</title><id>/calibre/opds/shelf/1</id><link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/shelf/1"/></entry>
                      <entry><title>Travel &amp; Maps (Public)</title><id>/calibre/opds/shelf/2</id><link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/shelf/2"/></entry>
                    </feed>
                """.trimIndent()
                "/calibre/opds/shelfindex?offset=2" -> """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <feed xmlns="http://www.w3.org/2005/Atom">
                      <title>Shelves</title>
                      <entry><title>Empty Shelf</title><id>/calibre/opds/shelf/9</id><link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/shelf/9"/></entry>
                    </feed>
                """.trimIndent()
                "/calibre/opds/magicshelfindex" -> """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <feed xmlns="http://www.w3.org/2005/Atom">
                      <title>Magic Shelves</title>
                      <entry><title>Nature Picks (Magic)</title><id>/calibre/opds/magicshelf/1</id><link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/magicshelf/1"/></entry>
                    </feed>
                """.trimIndent()
                "/calibre/opds/shelf/1" -> """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <feed xmlns="http://www.w3.org/2005/Atom">
                      <title>Field Research</title>
                      <link rel="next" href="/calibre/opds/shelf/1?offset=1" type="application/atom+xml;profile=opds-catalog"/>
                      <entry>
                        <title>Field Notes</title>
                        <id>urn:uuid:f015d244-59e8-42d4-b32d-bdbd6912a5aa</id>
                        <link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/1/pdf" type="application/pdf"/>
                      </entry>
                    </feed>
                """.trimIndent()
                "/calibre/opds/shelf/1?offset=1" -> OpdsParserTest.fixture("books-next.xml")
                "/calibre/opds/shelf/2" -> {
                    if (failShelf2With500) return MockResponse().setResponseCode(500)
                    """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <feed xmlns="http://www.w3.org/2005/Atom">
                          <title>Travel &amp; Maps (Public)</title>
                          <entry>
                            <title>The Quiet Atlas</title>
                            <id>urn:uuid:71b0b27b-aa61-4e56-a664-a262ced2bd1c</id>
                            <link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/2/epub" type="application/epub+zip"/>
                          </entry>
                        </feed>
                    """.trimIndent()
                }
                "/calibre/opds/shelf/9" -> """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <feed xmlns="http://www.w3.org/2005/Atom"><title>Empty Shelf</title></feed>
                """.trimIndent()
                "/calibre/opds/magicshelf/1" -> """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <feed xmlns="http://www.w3.org/2005/Atom">
                      <title>Nature Picks (Magic)</title>
                      <entry>
                        <title>Field Notes</title>
                        <id>urn:uuid:f015d244-59e8-42d4-b32d-bdbd6912a5aa</id>
                        <link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/1/pdf" type="application/pdf"/>
                      </entry>
                      <entry>
                        <title>The Quiet Atlas</title>
                        <id>urn:uuid:71b0b27b-aa61-4e56-a664-a262ced2bd1c</id>
                        <link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/2/epub" type="application/epub+zip"/>
                      </entry>
                    </feed>
                """.trimIndent()
                else -> return MockResponse().setResponseCode(404)
            }
            return MockResponse().setHeader("Content-Type", "application/atom+xml").setBody(xml)
        }
    }
}
