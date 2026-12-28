package app.dandelion.reader.desktop

import app.dandelion.reader.data.*
import app.dandelion.reader.network.Connection
import app.dandelion.reader.ui.DesktopBookFilter
import app.dandelion.reader.ui.DesktopDestination
import app.dandelion.reader.ui.filterAndSortBooks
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DesktopV3130Test {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var server: MockWebServer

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
    fun `Desktop syncs CWA regular and magic shelves, filters books, and persists selected shelf across app restart`() = runBlocking {
        var includeShelf2 = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("Authorization") != Credentials.basic("reader", "secret")) {
                    return MockResponse().setResponseCode(401)
                }
                val xml = when (request.path) {
                    "/calibre/opds" -> """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <feed xmlns="http://www.w3.org/2005/Atom">
                          <title>Calibre-Web-Automated</title>
                          <entry><title>Alphabetical Books</title><id>/calibre/opds/books</id><link href="/calibre/opds/books" type="application/atom+xml;profile=opds-catalog"/></entry>
                          <entry><title>Shelves</title><id>/calibre/opds/shelfindex</id><link href="/calibre/opds/shelfindex" type="application/atom+xml;profile=opds-catalog"/></entry>
                          <entry><title>Magic Shelves</title><id>/calibre/opds/magicshelfindex</id><link href="/calibre/opds/magicshelfindex" type="application/atom+xml;profile=opds-catalog"/></entry>
                        </feed>
                    """.trimIndent()
                    "/calibre/opds/books" -> """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <feed xmlns="http://www.w3.org/2005/Atom">
                          <title>Books</title>
                          <entry><title>All</title><id>/calibre/opds/books/letter/00</id><link href="/calibre/opds/books/letter/00" type="application/atom+xml;profile=opds-catalog"/></entry>
                        </feed>
                    """.trimIndent()
                    "/calibre/opds/books/letter/00" -> """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <feed xmlns="http://www.w3.org/2005/Atom">
                          <title>All Books</title>
                          <entry>
                            <title>Field Notes</title>
                            <id>urn:uuid:11111111-1111-1111-1111-111111111111</id>
                            <author><name>Émilie Laurent</name></author>
                            <link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/1/pdf" type="application/pdf"/>
                          </entry>
                          <entry>
                            <title>The Quiet Atlas</title>
                            <id>urn:uuid:22222222-2222-2222-2222-222222222222</id>
                            <author><name>Martin North</name></author>
                            <link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/2/pdf" type="application/pdf"/>
                          </entry>
                          <entry>
                            <title>Wild Gardens</title>
                            <id>urn:uuid:33333333-3333-3333-3333-333333333333</id>
                            <author><name>José Wilder</name></author>
                            <link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/3/pdf" type="application/pdf"/>
                          </entry>
                        </feed>
                    """.trimIndent()
                    "/calibre/opds/shelfindex" -> buildString {
                        append("""<?xml version="1.0" encoding="UTF-8"?><feed xmlns="http://www.w3.org/2005/Atom"><title>Shelves</title>""")
                        append("""<entry><title>Field Research</title><id>/calibre/opds/shelf/1</id><link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/shelf/1"/></entry>""")
                        if (includeShelf2) {
                            append("""<entry><title>Cartography (Public)</title><id>/calibre/opds/shelf/2</id><link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/shelf/2"/></entry>""")
                        }
                        append("""</feed>""")
                    }
                    "/calibre/opds/magicshelfindex" -> """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <feed xmlns="http://www.w3.org/2005/Atom">
                          <title>Magic Shelves</title>
                          <entry><title>Botany Highlights (Magic)</title><id>/calibre/opds/magicshelf/1</id><link rel="subsection" type="application/atom+xml;profile=opds-catalog" href="/calibre/opds/magicshelf/1"/></entry>
                        </feed>
                    """.trimIndent()
                    "/calibre/opds/shelf/1" -> """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <feed xmlns="http://www.w3.org/2005/Atom">
                          <title>Field Research</title>
                          <entry><title>Field Notes</title><id>urn:uuid:11111111-1111-1111-1111-111111111111</id><link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/1/pdf" type="application/pdf"/></entry>
                        </feed>
                    """.trimIndent()
                    "/calibre/opds/shelf/2" -> """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <feed xmlns="http://www.w3.org/2005/Atom">
                          <title>Cartography (Public)</title>
                          <entry><title>The Quiet Atlas</title><id>urn:uuid:22222222-2222-2222-2222-222222222222</id><link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/2/pdf" type="application/pdf"/></entry>
                        </feed>
                    """.trimIndent()
                    "/calibre/opds/magicshelf/1" -> """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <feed xmlns="http://www.w3.org/2005/Atom">
                          <title>Botany Highlights (Magic)</title>
                          <entry><title>Field Notes</title><id>urn:uuid:11111111-1111-1111-1111-111111111111</id><link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/1/pdf" type="application/pdf"/></entry>
                          <entry><title>Wild Gardens</title><id>urn:uuid:33333333-3333-3333-3333-333333333333</id><link rel="http://opds-spec.org/acquisition" href="/calibre/opds/download/3/pdf" type="application/pdf"/></entry>
                        </feed>
                    """.trimIndent()
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setHeader("Content-Type", "application/atom+xml").setBody(xml)
            }
        }

        val paths = DesktopPaths(
            appDataDir = File(temp.root, "AppData"),
            downloadsRootDir = File(temp.root, "Documents"),
        )
        val conn = Connection(server.url("/calibre/opds").toString(), "reader", "secret", allowHttp = true, name = "CWA Test")

        // Session 1: Connect, sync books + shelves, select a shelf, then close the app completely.
        val firstSession = DesktopAppContainer(paths)
        try {
            firstSession.calibreStore.save(conn, makeActive = true)
            val syncResult = firstSession.libraryRepo.refresh(forceFull = true)
            assertTrue(syncResult.isSuccess)

            val shelves = firstSession.libraryRepo.shelves.first { it.isNotEmpty() }
            assertEquals(listOf("shelf:1", "shelf:2", "magicshelf:1"), shelves.map { it.id })
            assertTrue(shelves[2].isMagic)

            // User selects the Magic Shelf and closes the app
            firstSession.preferences.update { it.copy(bookSelectedShelfId = "magicshelf:1") }
            assertEquals("magicshelf:1", firstSession.preferences.current.bookSelectedShelfId)
        } finally {
            firstSession.close()
        }

        // Session 2: Fresh DesktopAppContainer (simulating closing & reopening the desktop app)
        val secondSession = DesktopAppContainer(paths)
        try {
            assertEquals("magicshelf:1", secondSession.preferences.current.bookSelectedShelfId)
            val restoredShelves = secondSession.libraryRepo.shelves.first { it.isNotEmpty() }
            val restoredRefs = secondSession.libraryRepo.shelfCrossRefs.first { it.isNotEmpty() }
            val restoredBooks = secondSession.libraryRepo.books.first { it.size == 3 }

            val activeShelfId = effectiveBookShelfId(restoredShelves, secondSession.preferences.current.bookSelectedShelfId)
            assertEquals("magicshelf:1", activeShelfId)

            val shelfBookIds = restoredRefs.filter { it.shelfId == activeShelfId }.mapTo(HashSet()) { it.bookId }
            val filtered = filterAndSortBooks(
                all = restoredBooks,
                destination = DesktopDestination.BOOKS_LIBRARY,
                filter = DesktopBookFilter(),
                prefs = secondSession.preferences.current,
                shelfBookIds = shelfBookIds,
            )
            assertEquals(listOf("Field Notes", "Wild Gardens"), filtered.map { it.book.title })

            // Now select shelf:2, delete shelf:2 on server, re-sync -> stale selection resets cleanly to null (All)
            secondSession.preferences.update { it.copy(bookSelectedShelfId = "shelf:2") }
            includeShelf2 = false
            assertTrue(secondSession.libraryRepo.refresh(forceFull = true).isSuccess)
            assertNull(secondSession.preferences.current.bookSelectedShelfId)
            assertEquals(listOf("shelf:1", "magicshelf:1"), secondSession.db.queryBookShelves(conn.libraryKey).map { it.id })
        } finally {
            secondSession.close()
        }
    }

    @Test
    fun `DesktopDatabase isolates shelves per server libraryKey`() {
        val db = DesktopDatabase(File(temp.root, "multi-server.db"))
        try {
            db.replaceBookShelves(
                "server-a",
                listOf(BookShelfEntity("server-a", "shelf:1", "Alpha", sortOrder = 0)),
                listOf(BookShelfCrossRef("server-a", "shelf:1", "book-a1")),
            )
            db.replaceBookShelves(
                "server-b",
                listOf(BookShelfEntity("server-b", "shelf:1", "Beta", sortOrder = 0)),
                listOf(BookShelfCrossRef("server-b", "shelf:1", "book-b1")),
            )
            assertEquals(listOf("Alpha"), db.queryBookShelves("server-a").map { it.name })
            assertEquals(listOf("Beta"), db.queryBookShelves("server-b").map { it.name })
            db.deleteBookShelvesForLibrary("server-a")
            assertTrue(db.queryBookShelves("server-a").isEmpty())
            assertTrue(db.queryBookShelfCrossRefs("server-a").isEmpty())
            assertEquals(listOf("Beta"), db.queryBookShelves("server-b").map { it.name })
        } finally {
            db.close()
        }
    }
}
