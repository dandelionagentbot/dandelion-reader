package app.dandelion.reader

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.graphics.RectF
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.network.*
import app.dandelion.reader.reader.ExtractedPageText
import app.dandelion.reader.reader.PdfDocumentTools
import app.dandelion.reader.reader.VisibleWebtoonRow
import app.dandelion.reader.reader.WebtoonRowMeta
import app.dandelion.reader.reader.evaluateWebtoonViewport
import app.dandelion.reader.ui.Destination
import app.dandelion.reader.ui.LibraryQuery
import app.dandelion.reader.ui.partitionBooksByDestination
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class V290FeaturesTest {

    @Test
    fun opdsParserExtractsRichMetadataAndAvoidsUrnNavigationMisclassification() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/terms/">
              <title>Library</title>
              <entry>
                <id>urn:uuid:11111111-2222-3333-4444-555555555555</id>
                <title>The Pragmatic Programmer</title>
                <author><name>David Thomas</name></author>
                <author><name>Andrew Hunt</name></author>
                <published>2019-09-13T00:00:00Z</published>
                <updated>2024-01-10T12:00:00Z</updated>
                <dc:publisher>Addison-Wesley</dc:publisher>
                <dc:language>en</dc:language>
                <dc:identifier>urn:isbn:9780135957059</dc:identifier>
                <link rel="http://opds-spec.org/acquisition" href="/download/1/pdf" type="application/pdf" length="5120000"/>
                <link rel="http://opds-spec.org/acquisition" href="/download/1/epub" type="application/epub+zip"/>
              </entry>
              <entry>
                <id>urn:uuid:aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee</id>
                <title>EPUB Only Book</title>
                <author><name>Ada Lovelace</name></author>
                <link rel="http://opds-spec.org/acquisition" href="/download/2/epub" type="application/epub+zip"/>
              </entry>
            </feed>
        """.trimIndent()

        val feed = OpdsParser().parse(xml, "https://books.example.com/opds", "lib-1")
        assertEquals(0, feed.navigation.size)
        assertEquals(2, feed.books.size)

        val pragmatic = feed.books[0]
        assertTrue(pragmatic.publishedAt > 0L)
        assertEquals("Addison-Wesley", pragmatic.publisher)
        assertEquals("en", pragmatic.language)
        assertEquals("9780135957059", pragmatic.isbn)
        assertEquals(listOf("PDF", "EPUB"), pragmatic.formats)
        assertTrue(pragmatic.hasPdf)

        val epubOnly = feed.books[1]
        assertEquals(listOf("EPUB"), epubOnly.formats)
        assertFalse(epubOnly.hasPdf)
    }

    @Test
    fun findMatchingLibraryBookRejectsConflictingAuthors() {
        val duneHerbert = LibraryBook(
            book = BookEntity(
                id = "b1",
                libraryKey = "lib",
                remoteId = "r1",
                title = "Dune",
                authors = listOf("Frank Herbert"),
                pdfUrl = "https://example.com/1.pdf",
                available = true,
            ),
            progress = null,
            download = null,
        )
        val sameAuthor = findMatchingLibraryBook("Dune", listOf("Frank Herbert"), listOf(duneHerbert))
        assertNotNull(sameAuthor)
        assertEquals("b1", sameAuthor?.book?.id)

        val conflictingAuthor = findMatchingLibraryBook("Dune", listOf("Completely Different Person"), listOf(duneHerbert))
        assertNull(conflictingAuthor)

        val blankAuthor = findMatchingLibraryBook("Dune", emptyList(), listOf(duneHerbert))
        assertNotNull(blankAuthor)
    }

    @Test
    fun bookSortRecentlyAddedUsesPublishedAtAndKeepsBlankAuthorAtBottomInDesc() {
        val oldPublished = LibraryBook(
            book = BookEntity(
                id = "b-old",
                libraryKey = "lib",
                remoteId = "1",
                title = "Alpha",
                authors = listOf("Zoe"),
                publishedAt = 1_000L,
                seenAt = 9_999L,
                available = true,
            ),
            progress = null,
            download = null,
        )
        val newPublished = LibraryBook(
            book = BookEntity(
                id = "b-new",
                libraryKey = "lib",
                remoteId = "2",
                title = "Beta",
                authors = emptyList(),
                publishedAt = 5_000L,
                seenAt = 1_000L,
                available = true,
            ),
            progress = null,
            download = null,
        )

        val byRecent = partitionBooksByDestination(
            listOf(oldPublished, newPublished),
            LibraryQuery(sort = BookSort.RECENTLY_ADDED, ascending = false),
        )[Destination.LIBRARY]!!
        assertEquals(listOf("b-new", "b-old"), byRecent.map { it.book.id })

        val byAuthorDesc = partitionBooksByDestination(
            listOf(newPublished, oldPublished),
            LibraryQuery(sort = BookSort.AUTHOR, ascending = false),
        )[Destination.LIBRARY]!!
        assertEquals(listOf("b-old", "b-new"), byAuthorDesc.map { it.book.id })
    }

    @Test
    fun shelfmarkCodecMigratesV1AndRoundTripsMultiRouteAndPayloadIncludesProvider() {
        val v1Json = """{"endpoint":"http://192.168.1.20:8084","apiKey":"","allowHttp":true,"name":"LAN"}"""
        val migrated = ShelfmarkConnectionCodec.decode(v1Json)
        assertEquals("http://192.168.1.20:8084", migrated.normalizedEndpoint)
        assertEquals("", migrated.apiKey)
        assertEquals(1, migrated.allRoutes.size)
        assertTrue(migrated.allowHttp)

        val multi = ShelfmarkConnection(
            endpoint = "https://shelf.example.com",
            apiKey = "",
            allowHttp = false,
            name = "Dual",
            routes = listOf(
                ServerRoute("https://shelf.example.com", allowHttp = false),
                ServerRoute("http://192.168.1.20:8084", allowHttp = true),
            ),
        )
        val decoded = ShelfmarkConnectionCodec.decode(ShelfmarkConnectionCodec.encode(multi))
        assertEquals(2, decoded.allRoutes.size)
        assertEquals("http://192.168.1.20:8084", decoded.allRoutes[1].endpoint)
        assertTrue(decoded.allRoutes[1].allowHttp)

        val book = ShelfmarkBook(
            provider = "hardcover",
            providerDisplayName = "Hardcover",
            providerId = "hc-99",
            title = "Hyperion",
            authors = listOf("Dan Simmons"),
        )
        val release = ShelfmarkRelease(
            source = "prowlarr",
            sourceId = "rel-7",
            title = "Hyperion (PDF)",
            format = "pdf",
        )
        val payload = ShelfmarkClient.buildDownloadPayload(book, release)
        assertEquals("hardcover", payload.optString("provider"))
        assertEquals("hc-99", payload.optString("provider_id"))
        assertEquals("rel-7", payload.optString("source_id"))
    }

    @Test
    fun shelfmarkClientSupportsDirectSearchModeAnd404Exception() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""[{"id":"d1","title":"Direct Result","author":"A. Author","format":"pdf","size":"2 MB","source":"direct"}]"""),
            )
            // /api/activity/snapshot returns 404 -> getStatus() falls back to /api/status
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"Not found"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"queued":{},"downloading":{},"complete":{},"error":{}}"""))

            val conn = ShelfmarkConnection(
                endpoint = server.url("/").toString().trimEnd('/'),
                apiKey = "",
                allowHttp = true,
            )
            val client = ShelfmarkClient(conn)
            val page = client.searchBooks(query = "Direct", directMode = true)
            assertEquals(1, page.books.size)
            assertEquals("Direct Result", page.books[0].title)
            val req = server.takeRequest()
            assertTrue(req.path.orEmpty().startsWith("/api/search"))
            assertNull(req.getHeader("X-API-Key"))

            val snap = client.getStatus()
            assertTrue(snap.active.isEmpty())
            assertEquals("/api/activity/snapshot", server.takeRequest().path)
            assertEquals("/api/status", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun trustedHttpOmitsBasicHeaderWhenCredentialsAreBlank() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody("<feed/>"))
            val conn = Connection(
                endpoint = server.url("/opds").toString(),
                username = "",
                password = "",
                allowHttp = true,
            )
            TrustedHttp(conn).text(conn.endpoint)
            val req = server.takeRequest()
            assertNull(req.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun suwayomiClientThrowsOnNullDataErrorsSupportsCookieLoginAndParsesStatusAndSourceOrder() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            // 1) Cookie login: POST /login.html -> 302 with Set-Cookie, then GraphQL aboutServer
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .addHeader("Set-Cookie", "JSESSIONID=abc123; Path=/; HttpOnly")
                    .addHeader("Location", "/"),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"data":{"aboutServer":{"name":"Suwayomi","version":"v1.1.1"}}}"""),
            )
            // 2) GraphQL error with null data field must throw instead of silently succeeding
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"data":{"libraryUpdateStatus":null},"errors":[{"message":"Forbidden"}]}"""),
            )
            // 3) Library update status & download status parsing
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"data":{"libraryUpdateStatus":{"jobsInfo":{"isRunning":true,"totalJobs":10,"finishedJobs":4},"failedJobs":{"mangas":{"totalCount":1}},"skippedJobs":{"mangas":{"totalCount":0}}}}}""",
                    ),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"data":{"downloadStatus":{"state":"STARTED","queue":[{"chapter":{"id":77,"name":"Ch 77"},"manga":{"id":5,"title":"Witch Hat Atelier"},"state":"DOWNLOADING","progress":0.6,"tries":1}]}}}""",
                    ),
            )

            val conn = SuwayomiConnection(
                endpoint = server.url("/").toString().trimEnd('/'),
                authMode = SuwayomiAuthMode.COOKIE_LOGIN,
                username = "admin",
                password = "secret",
                allowHttp = true,
            )
            val client = SuwayomiClient(conn)
            val about = client.aboutServer()
            assertEquals("Suwayomi", about.name)

            val loginReq = server.takeRequest()
            assertEquals("/login.html", loginReq.path)
            val gqlReq = server.takeRequest()
            assertTrue(gqlReq.getHeader("Cookie").orEmpty().contains("JSESSIONID=abc123"))

            try {
                client.fetchLibraryUpdateStatus()
                fail("Expected CatalogException when all data fields are null with errors")
            } catch (e: CatalogException) {
                assertTrue(e.message.orEmpty().contains("Forbidden"))
            }

            val updateStatus = client.fetchLibraryUpdateStatus()
            assertTrue(updateStatus.isRunning)
            assertEquals(10, updateStatus.totalJobs)
            assertEquals(4, updateStatus.finishedJobs)
            assertEquals(1, updateStatus.failedJobs)

            val dlStatus = client.fetchDownloadStatus()
            assertTrue(dlStatus.isRunning)
            assertEquals(1, dlStatus.queue.size)
            assertEquals(77, dlStatus.queue[0].chapterRemoteId)
            assertEquals("Witch Hat Atelier", dlStatus.queue[0].mangaTitle)
            assertEquals(0.6f, dlStatus.queue[0].progress, 0.001f)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sortMangaChaptersPreservesSourceOrderWhenChapterNumbersTie() {
        val chA = MangaChapterEntity(id = "c1", seriesId = "s", remoteId = 200, name = "Special B", chapterNumber = -1f, sourceOrder = 2)
        val chB = MangaChapterEntity(id = "c2", seriesId = "s", remoteId = 100, name = "Special A", chapterNumber = -1f, sourceOrder = 1)
        val chC = MangaChapterEntity(id = "c3", seriesId = "s", remoteId = 300, name = "Ch 1", chapterNumber = 1f, sourceOrder = 3)

        val asc = sortMangaChaptersAscending(listOf(chC, chA, chB))
        assertEquals(listOf("c2", "c1", "c3"), asc.map { it.id })
    }

    @Test
    fun mangaFilterPushCaughtUpToBottomMovesZeroUnreadSeriesLast() {
        val caughtUp = MangaSeriesWithCategories(
            series = MangaSeriesEntity(id = "s1", serverId = "srv", remoteId = 1, title = "Alpha", unreadCount = 0, totalChapters = 10),
            categoryIds = emptySet(),
        )
        val unread = MangaSeriesWithCategories(
            series = MangaSeriesEntity(id = "s2", serverId = "srv", remoteId = 2, title = "Zeta", unreadCount = 3, totalChapters = 10),
            categoryIds = emptySet(),
        )

        val normal = filterAndSortMangaLibrary(
            listOf(caughtUp, unread),
            MangaLibraryFilter(sort = MangaSort.ALPHABETICAL, ascending = true, pushCaughtUpToBottom = false),
        )
        assertEquals(listOf("s1", "s2"), normal.map { it.series.id })

        val pushed = filterAndSortMangaLibrary(
            listOf(caughtUp, unread),
            MangaLibraryFilter(sort = MangaSort.ALPHABETICAL, ascending = true, pushCaughtUpToBottom = true),
        )
        assertEquals(listOf("s2", "s1"), pushed.map { it.series.id })
    }

    @Test
    fun webtoonPartialLoadDoesNotPrematurelyMarkMultiPageChapterComplete() {
        val rows = listOf(
            WebtoonRowMeta(), // start boundary
            WebtoonRowMeta("ch1", pageIndex = 0, chapterPageCount = 10, isLastRowOfChapter = false, isPageReady = true),
            WebtoonRowMeta("ch1", pageIndex = 1, chapterPageCount = 10, isLastRowOfChapter = false, isPageReady = false),
            WebtoonRowMeta(isEndBoundary = true),
        )
        val visible = listOf(
            VisibleWebtoonRow(index = 1, offset = 0, size = 400),
            VisibleWebtoonRow(index = 2, offset = 400, size = 380),
        )
        val result = evaluateWebtoonViewport(
            rows = rows,
            loadedChapterOrder = listOf("ch1"),
            visibleRows = visible,
            firstVisibleIndex = 1,
            viewportStartOffset = 0,
            viewportEndOffset = 1000,
            canScrollForward = false,
            hasUserScrolled = false,
            hasMoreStreamChapters = false,
            loadingNextChapter = false,
            hasNextChapterError = false,
            bottomTolerancePx = 12,
        )
        assertNotNull(result)
        assertFalse("ch1" in result!!.completedChapterIds)
    }

    @Test
    fun pdfFindMatchesHandlesAsciiDiacriticsAndEmojisCleanly() {
        fun extracted(text: String) = ExtractedPageText(
            text = text,
            rects = text.indices.map { idx -> RectF(idx * 10f, 0f, (idx + 1) * 10f, 12f) },
        )
        val asciiMatches = PdfDocumentTools.findMatches(extracted("Test body test"), pageIndex = 0, normalizedNeedle = "test")
        assertEquals(2, asciiMatches.size)
        assertEquals(0f, asciiMatches[0].bounds.first().left, 0.01f)
        assertEquals(100f, asciiMatches[1].bounds.first().left, 0.01f)

        val diacriticMatches = PdfDocumentTools.findMatches(extracted("Café society"), pageIndex = 0, normalizedNeedle = "cafe")
        assertEquals(1, diacriticMatches.size)
        assertEquals(0f, diacriticMatches[0].bounds.first().left, 0.01f)

        val withEmoji = "Hello 🌍 world"
        val emojiMatches = PdfDocumentTools.findMatches(extracted(withEmoji), pageIndex = 0, normalizedNeedle = "world")
        assertEquals(1, emojiMatches.size)
        assertEquals(withEmoji.indexOf("world") * 10f, emojiMatches[0].bounds.first().left, 0.01f)
    }

    @Test
    fun roomMigration5To6PreservesDataAndAddsNewMetadataAndSourceOrderColumns() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val dbName = "migration-5-6-${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create the exact v5 schema from schemas/5.json and migrate to v6.
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { raw ->
            raw.version = 5
            listOf(
                "CREATE TABLE IF NOT EXISTS `books` (`id` TEXT NOT NULL, `libraryKey` TEXT NOT NULL, `remoteId` TEXT NOT NULL, `title` TEXT NOT NULL, `authors` TEXT NOT NULL, `description` TEXT NOT NULL, `tags` TEXT NOT NULL, `series` TEXT NOT NULL, `coverUrl` TEXT, `coverPath` TEXT, `pdfUrl` TEXT, `pdfBytes` INTEGER NOT NULL, `revision` TEXT NOT NULL, `searchText` TEXT NOT NULL, `seenAt` INTEGER NOT NULL, `available` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                "CREATE INDEX IF NOT EXISTS `index_books_libraryKey` ON `books` (`libraryKey`)",
                "CREATE TABLE IF NOT EXISTS `progress` (`bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `offset` REAL NOT NULL, `mode` TEXT NOT NULL, `started` INTEGER NOT NULL, `finished` INTEGER NOT NULL, `lastRead` INTEGER NOT NULL, PRIMARY KEY(`bookId`))",
                "CREATE TABLE IF NOT EXISTS `downloads` (`bookId` TEXT NOT NULL, `state` TEXT NOT NULL, `bytes` INTEGER NOT NULL, `total` INTEGER NOT NULL, `path` TEXT, `error` TEXT, PRIMARY KEY(`bookId`))",
                "CREATE TABLE IF NOT EXISTS `reading_sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, `bookTitle` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `pagesRead` INTEGER NOT NULL, `startPage` INTEGER NOT NULL, `endPage` INTEGER NOT NULL, `dayKey` TEXT NOT NULL)",
                "CREATE INDEX IF NOT EXISTS `index_reading_sessions_bookId` ON `reading_sessions` (`bookId`)",
                "CREATE INDEX IF NOT EXISTS `index_reading_sessions_endedAt` ON `reading_sessions` (`endedAt`)",
                "CREATE INDEX IF NOT EXISTS `index_reading_sessions_dayKey` ON `reading_sessions` (`dayKey`)",
                "CREATE TABLE IF NOT EXISTS `pdf_page_cache` (`bookId` TEXT NOT NULL, `fileLength` INTEGER NOT NULL, `lastModified` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `dimensionsJson` TEXT NOT NULL, PRIMARY KEY(`bookId`))",
                "CREATE TABLE IF NOT EXISTS `pdf_crop_cache` (`bookId` TEXT NOT NULL, `fileLength` INTEGER NOT NULL, `lastModified` INTEGER NOT NULL, `cropsJson` TEXT NOT NULL, PRIMARY KEY(`bookId`))",
                "CREATE TABLE IF NOT EXISTS `pdf_bookmarks` (`bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `label` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`bookId`, `page`))",
                "CREATE INDEX IF NOT EXISTS `index_pdf_bookmarks_bookId` ON `pdf_bookmarks` (`bookId`)",
                "CREATE TABLE IF NOT EXISTS `manga_categories` (`serverId` TEXT NOT NULL, `id` INTEGER NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, PRIMARY KEY(`serverId`, `id`))",
                "CREATE INDEX IF NOT EXISTS `index_manga_categories_serverId` ON `manga_categories` (`serverId`)",
                "CREATE TABLE IF NOT EXISTS `manga_series` (`id` TEXT NOT NULL, `serverId` TEXT NOT NULL, `remoteId` INTEGER NOT NULL, `title` TEXT NOT NULL, `author` TEXT NOT NULL, `artist` TEXT NOT NULL, `description` TEXT NOT NULL, `status` TEXT NOT NULL, `genresJson` TEXT NOT NULL, `sourceId` TEXT NOT NULL, `sourceName` TEXT NOT NULL, `thumbnailUrl` TEXT, `coverPath` TEXT, `inLibrary` INTEGER NOT NULL, `unreadCount` INTEGER NOT NULL, `downloadedCount` INTEGER NOT NULL, `totalChapters` INTEGER NOT NULL, `lastReadAt` INTEGER NOT NULL, `latestChapterAt` INTEGER NOT NULL, `preferredReaderMode` TEXT, `searchText` TEXT NOT NULL, PRIMARY KEY(`id`))",
                "CREATE INDEX IF NOT EXISTS `index_manga_series_serverId` ON `manga_series` (`serverId`)",
                "CREATE INDEX IF NOT EXISTS `index_manga_series_inLibrary` ON `manga_series` (`inLibrary`)",
                "CREATE INDEX IF NOT EXISTS `index_manga_series_lastReadAt` ON `manga_series` (`lastReadAt`)",
                "CREATE INDEX IF NOT EXISTS `index_manga_series_latestChapterAt` ON `manga_series` (`latestChapterAt`)",
                "CREATE TABLE IF NOT EXISTS `manga_category_cross_ref` (`seriesId` TEXT NOT NULL, `categoryId` INTEGER NOT NULL, PRIMARY KEY(`seriesId`, `categoryId`))",
                "CREATE INDEX IF NOT EXISTS `index_manga_category_cross_ref_seriesId` ON `manga_category_cross_ref` (`seriesId`)",
                "CREATE INDEX IF NOT EXISTS `index_manga_category_cross_ref_categoryId` ON `manga_category_cross_ref` (`categoryId`)",
                "CREATE TABLE IF NOT EXISTS `manga_chapters` (`id` TEXT NOT NULL, `seriesId` TEXT NOT NULL, `remoteId` INTEGER NOT NULL, `name` TEXT NOT NULL, `chapterNumber` REAL NOT NULL, `scanlator` TEXT NOT NULL, `uploadDate` INTEGER NOT NULL, `fetchedAt` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `isRead` INTEGER NOT NULL, `isBookmarked` INTEGER NOT NULL, `lastPageRead` INTEGER NOT NULL, `lastReadAt` INTEGER NOT NULL, `localState` TEXT NOT NULL, `localPath` TEXT, `localBytes` INTEGER NOT NULL, `serverDownloaded` INTEGER NOT NULL, PRIMARY KEY(`id`))",
                "CREATE INDEX IF NOT EXISTS `index_manga_chapters_seriesId` ON `manga_chapters` (`seriesId`)",
                "CREATE INDEX IF NOT EXISTS `index_manga_chapters_fetchedAt` ON `manga_chapters` (`fetchedAt`)",
                "CREATE INDEX IF NOT EXISTS `index_manga_chapters_localState` ON `manga_chapters` (`localState`)",
                "CREATE TABLE IF NOT EXISTS `pending_manga_sync` (`chapterId` TEXT NOT NULL, `serverId` TEXT NOT NULL, `remoteChapterId` INTEGER NOT NULL, `isRead` INTEGER, `lastPageRead` INTEGER, `isBookmarked` INTEGER, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`chapterId`))",
                "CREATE INDEX IF NOT EXISTS `index_pending_manga_sync_serverId` ON `pending_manga_sync` (`serverId`)",
            ).forEach(raw::execSQL)
            raw.execSQL(
                """
                INSERT INTO `books` VALUES (
                    'local:1', '__local__', 'local:1', 'Local Notes', '[]', '', '[]', '',
                    NULL, NULL, NULL, 1234, 'v1', 'local notes', 100, 1
                )
                """.trimIndent(),
            )
            raw.execSQL(
                """
                INSERT INTO `manga_chapters` VALUES (
                    'ch:1', 's:1', 10, 'Ch 1', 1.0, '', 0, 0, 12, 0, 0, 0, 0, 'none', NULL, 0, 0
                )
                """.trimIndent(),
            )
        }

        val db = Room.databaseBuilder(context, LibraryDatabase::class.java, dbName)
            .addMigrations(LibraryDatabase.MIGRATION_5_6, LibraryDatabase.MIGRATION_6_7, LibraryDatabase.MIGRATION_7_8, LibraryDatabase.MIGRATION_8_9, LibraryDatabase.MIGRATION_9_10, LibraryDatabase.MIGRATION_10_11, LibraryDatabase.MIGRATION_11_12, LibraryDatabase.MIGRATION_12_13)
            .allowMainThreadQueries()
            .build()
        try {
            val libDao = db.library()
            val book = libDao.book("local:1")
            assertNotNull(book)
            assertEquals("", book!!.publisher)
            libDao.updateLocalBookMetadata(
                id = "local:1",
                title = "Edited Notes",
                authors = listOf("Me"),
                series = "Study",
                tags = listOf("math"),
                description = "Notes",
                searchText = "edited notes me study math",
            )
            assertEquals("Edited Notes", libDao.book("local:1")?.title)

            val mangaDao = db.manga()
            assertEquals(0, mangaDao.chapter("ch:1")?.sourceOrder)
            mangaDao.upsertPendingSync(PendingMangaSyncEntity("ch:1", "srv", 10, isRead = true, updatedAt = 500L))
            // Unchanged timestamp deletes; newer timestamp preserves.
            mangaDao.deletePendingSyncIfUnchanged("ch:1", expectedUpdatedAt = 400L)
            assertNotNull(mangaDao.pendingSync("ch:1"))
            mangaDao.deletePendingSyncIfUnchanged("ch:1", expectedUpdatedAt = 500L)
            assertNull(mangaDao.pendingSync("ch:1"))
        } finally {
            db.close()
            dbFile.delete()
        }
    }

    @Test
    fun suwayomiParsingHandlesMalformedNodesNaNProgressAndUnencodedMediaUrls() = runBlocking {
        // Malformed nodes without id are skipped instead of throwing JSONException
        val mangaNodes = org.json.JSONArray(
            """[{"title":"Missing Id"},{"id":7,"title":"Valid Manga"}]""",
        )
        val parsedMangas = SuwayomiClient.parseMangaList(mangaNodes)
        assertEquals(1, parsedMangas.size)
        assertEquals(7, parsedMangas[0].remoteId)

        val chapterNodes = org.json.JSONArray(
            """[{"name":"Broken"},{"id":11,"mangaId":7,"name":"Ch 1"}]""",
        )
        val parsedChapters = SuwayomiClient.parseChapterList(chapterNodes)
        assertEquals(1, parsedChapters.size)
        assertEquals(11, parsedChapters[0].remoteId)

        // Unencoded spaces in relative thumbnail URLs do not throw IllegalArgumentException
        val conn = SuwayomiConnection(
            endpoint = "http://127.0.0.1:4567",
            authMode = SuwayomiAuthMode.NONE,
            allowHttp = true,
        )
        val resolved = conn.resolveMediaUrl("/api/v1/manga/7/thumbnail with spaces.jpg?v=1")
        assertTrue(resolved.startsWith("http://127.0.0.1:4567/"))

        // Download queue NaN progress and duplicate chapter IDs are sanitized
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """{"data":{"downloadStatus":{"state":"STARTED","queue":[
                        {"state":"DOWNLOADING","progress":"NaN","tries":0,"chapter":{"id":42,"mangaId":7,"name":"Ch 42"},"manga":{"id":7,"title":"Valid Manga"}},
                        {"state":"QUEUED","progress":0.5,"tries":0,"chapter":{"id":42,"mangaId":7,"name":"Ch 42 dup"},"manga":{"id":7,"title":"Valid Manga"}}
                    ]}}}""",
                ),
            )
            val client = SuwayomiClient(
                SuwayomiConnection(
                    endpoint = server.url("").toString().trimEnd('/'),
                    authMode = SuwayomiAuthMode.BEARER,
                    bearerToken = "tok\u0000en\u00e9",
                    allowHttp = true,
                ),
            )
            val dlStatus = client.fetchDownloadStatus()
            assertEquals(1, dlStatus.queue.size)
            assertEquals(0f, dlStatus.queue[0].progress, 0.001f)
            assertTrue(dlStatus.queue[0].progress.isFinite())
        } finally {
            server.shutdown()
        }
    }
}
