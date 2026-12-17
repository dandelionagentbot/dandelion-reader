package app.dandelion.reader

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.network.*
import app.dandelion.reader.reader.MangaImageTiling
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SuwayomiMangaTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `SuwayomiClient parses categories, 125 paginated library entries, chapters, pages, updates, and sources`(): Unit = runBlocking {
        val server = MockWebServer()
        var libraryRequests = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/api/graphql") return MockResponse().setResponseCode(404)
                val body = JSONObject(request.body.readUtf8())
                val query = body.getString("query")
                val vars = body.optJSONObject("variables") ?: JSONObject()
                return when {
                    query.contains("aboutServer") -> jsonResponse(
                        """{"data":{"aboutServer":{"name":"Suwayomi-Server","version":"v1.1.1","revision":"r1580","buildType":"Stable"}}}""",
                    )
                    query.contains("GetCategories") -> jsonResponse(
                        """{"data":{"categories":{"nodes":[
                            {"id":0,"name":"Default","order":0,"default":true,"mangas":{"totalCount":0}},
                            {"id":1,"name":"Manga","order":1,"default":false,"mangas":{"totalCount":60}},
                            {"id":2,"name":"Manhwa","order":2,"default":false,"mangas":{"totalCount":45}},
                            {"id":3,"name":"Manhua","order":3,"default":false,"mangas":{"totalCount":20}}
                        ]}}}""",
                    )
                    query.contains("GetLibraryMangas") -> {
                        libraryRequests++
                        val first = vars.optInt("first", 50)
                        val offset = vars.optInt("offset", 0)
                        val total = 125
                        val end = (offset + first).coerceAtMost(total)
                        val nodes = JSONArray()
                        for (i in offset until end) {
                            val catId = when {
                                i < 60 -> 1
                                i < 105 -> 2
                                else -> 3
                            }
                            nodes.put(
                                JSONObject()
                                    .put("id", i + 1)
                                    .put("title", "Series #${i + 1}")
                                    .put("author", "Author ${i % 10}")
                                    .put("artist", "Artist ${i % 5}")
                                    .put("description", "Synopsis for series ${i + 1}")
                                    .put("status", if (i % 3 == 0) "COMPLETED" else "ONGOING")
                                    .put("genre", JSONArray(listOf("Action", if (catId == 2) "Fantasy" else "Slice of Life")))
                                    .put("sourceId", "src-${i % 4}")
                                    .put("source", JSONObject().put("id", "src-${i % 4}").put("displayName", "Source ${i % 4}").put("lang", "en"))
                                    .put("thumbnailUrl", "/api/v1/manga/${i + 1}/thumbnail")
                                    .put("inLibrary", true)
                                    .put("unreadCount", i % 15)
                                    .put("downloadCount", i % 4)
                                    .put("lastReadAt", 1700000000L + i) // epoch seconds -> should normalize to ms!
                                    .put("latestUploadedChapter", JSONObject().put("uploadDate", 1700000000000L + i * 1000L))
                                    .put("chapters", JSONObject().put("totalCount", 40 + (i % 20)))
                                    .put("categories", JSONObject().put("nodes", JSONArray().put(JSONObject().put("id", catId)))),
                            )
                        }
                        val payload = JSONObject().put(
                            "data",
                            JSONObject().put(
                                "mangas",
                                JSONObject()
                                    .put("pageInfo", JSONObject().put("hasNextPage", end < total))
                                    .put("nodes", nodes),
                            ),
                        )
                        jsonResponse(payload.toString())
                    }
                    query.contains("GetChapters") -> jsonResponse(
                        """{"data":{"chapters":{"nodes":[
                            {"id":502,"mangaId":1,"name":"Ch. 2","chapterNumber":2.0,"scanlator":"TeamA","uploadDate":1734000000000,"fetchedAt":1734000100,"pageCount":18,"isRead":false,"isBookmarked":true,"lastPageRead":4,"lastReadAt":1734000500},
                            {"id":501,"mangaId":1,"name":"Ch. 1","chapterNumber":1.0,"scanlator":"TeamA","uploadDate":1733000000000,"fetchedAt":1733000100,"pageCount":22,"isRead":true,"isBookmarked":false,"lastPageRead":21,"lastReadAt":1733000500}
                        ]}}}""",
                    )
                    query.contains("FetchChapterPages") -> jsonResponse(
                        """{"data":{"fetchChapterPages":{"pages":["/api/v1/chapter/502/page/0","/api/v1/chapter/502/page/1","/api/v1/chapter/502/page/2"]}}}""",
                    )
                    query.contains("GetRecentUpdates") -> jsonResponse(
                        """{"data":{"chapters":{"nodes":[
                            {"id":502,"mangaId":1,"name":"Ch. 2","chapterNumber":2.0,"scanlator":"TeamA","uploadDate":1734000000000,"fetchedAt":1734000100,"pageCount":18,"isRead":false,"isBookmarked":false,"lastPageRead":0,"lastReadAt":0,"manga":{"id":1,"title":"Series #1","thumbnailUrl":"/api/v1/manga/1/thumbnail","source":{"displayName":"Source 0"}}}
                        ]}}}""",
                    )
                    query.contains("GetSources") -> jsonResponse(
                        """{"data":{"sources":{"nodes":[
                            {"id":"101","name":"MangaDex","displayName":"MangaDex (EN)","lang":"en","iconUrl":"/icon/101","supportsLatest":true},
                            {"id":"202","name":"Asura","displayName":"Asura Scans","lang":"en","iconUrl":"/icon/202","supportsLatest":false}
                        ]}}}""",
                    )
                    query.contains("FetchSourceManga") -> jsonResponse(
                        """{"data":{"fetchSourceManga":{"hasNextPage":true,"mangas":[
                            {"id":999,"title":"Solo Climbing","thumbnailUrl":"/api/v1/manga/999/thumbnail","inLibrary":false,"sourceId":"101","author":"Kim","artist":"Park","status":"ONGOING"}
                        ]}}}""",
                    )
                    else -> MockResponse().setResponseCode(400)
                }
            }
        }
        server.start()
        try {
            val conn = SuwayomiConnection(
                endpoint = server.url("/").toString().trimEnd('/'),
                authMode = SuwayomiAuthMode.NONE,
                allowHttp = true,
            )
            assertEquals("SuwayomiConnection([redacted])", conn.toString())
            val client = SuwayomiClient(conn)

            val info = client.aboutServer()
            assertEquals("Suwayomi-Server", info.name)
            assertEquals("v1.1.1", info.version)

            val cats = client.fetchCategories()
            assertEquals(listOf("Default", "Manga", "Manhwa", "Manhua"), cats.map { it.name })

            val library = client.fetchLibraryMangas(pageSize = 50)
            assertEquals(125, library.size)
            assertEquals("125 entries with pageSize=50 should take 3 batched GraphQL queries", 3, libraryRequests)
            assertEquals(listOf(1), library[0].categoryIds)
            assertEquals(listOf(2), library[60].categoryIds)
            assertEquals(listOf(3), library[110].categoryIds)
            // Epoch seconds normalized to epoch milliseconds
            assertEquals(1700000000_000L, library[0].lastReadAt)

            val chapters = client.fetchChapters(1, refreshOnline = false)
            assertEquals(2, chapters.size)
            assertEquals(502, chapters[0].remoteId)
            assertTrue(chapters[0].isBookmarked)
            assertEquals(1734000100_000L, chapters[0].fetchedAt)

            val pages = client.fetchChapterPages(502)
            assertEquals(3, pages.size)
            assertEquals(server.url("/api/v1/chapter/502/page/0").toString(), conn.resolveMediaUrl(pages[0]))

            val updates = client.fetchRecentUpdates(20)
            assertEquals(1, updates.size)
            assertEquals("Series #1", updates[0].mangaTitle)

            val sources = client.fetchSources()
            assertEquals(2, sources.size)
            assertTrue(sources[0].supportsLatest)

            val browse = client.fetchSourceManga("101", SourceFetchType.SEARCH, page = 1, query = "Solo")
            assertTrue(browse.hasNextPage)
            assertEquals("Solo Climbing", browse.mangas.single().title)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `SuwayomiClient supports Basic, Bearer, Simple Login refresh, and origin safety`(): Unit = runBlocking {
        val server = MockWebServer()
        var refreshCalled = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                val query = body.getString("query")
                val auth = request.getHeader("Authorization")
                return when {
                    query.contains("mutation Login") -> jsonResponse(
                        """{"data":{"login":{"accessToken":"access-1","refreshToken":"refresh-1"}}}""",
                    )
                    query.contains("mutation RefreshToken") -> {
                        refreshCalled = true
                        jsonResponse("""{"data":{"refreshToken":{"accessToken":"access-2"}}}""")
                    }
                    auth == "Bearer access-1" -> MockResponse().setResponseCode(401)
                    auth == "Bearer access-2" -> jsonResponse("""{"data":{"aboutServer":{"name":"Suwayomi","version":"2.0"}}}""")
                    auth?.startsWith("Basic ") == true -> jsonResponse("""{"data":{"aboutServer":{"name":"BasicOK","version":"1.0"}}}""")
                    auth == "Bearer static-tok" -> jsonResponse("""{"data":{"aboutServer":{"name":"BearerOK","version":"1.0"}}}""")
                    else -> MockResponse().setResponseCode(401)
                }
            }
        }
        server.start()
        try {
            val base = server.url("/").toString().trimEnd('/')

            // Basic Auth
            val basicClient = SuwayomiClient(SuwayomiConnection(base, SuwayomiAuthMode.BASIC, "reader", "secret", allowHttp = true))
            assertEquals("BasicOK", basicClient.aboutServer().name)

            // Static Bearer
            val bearerClient = SuwayomiClient(SuwayomiConnection(base, SuwayomiAuthMode.BEARER, bearerToken = "static-tok", allowHttp = true))
            assertEquals("BearerOK", bearerClient.aboutServer().name)

            // Simple Login -> gets access-1 -> gets 401 -> refreshes via refresh-1 -> succeeds with access-2
            var savedAccess = ""
            val simpleClient = SuwayomiClient(
                SuwayomiConnection(base, SuwayomiAuthMode.SIMPLE_LOGIN, "reader", "secret", allowHttp = true),
                onTokensRefreshed = { access, _ -> savedAccess = access },
            )
            val info = simpleClient.aboutServer()
            assertEquals("Suwayomi", info.name)
            assertTrue("Expected automatic token refresh on 401", refreshCalled)
            assertEquals("access-2", savedAccess)

            // Origin safety: third-party URL must be rejected
            try {
                simpleClient.checkedUrl("https://evil.example.com/steal-token")
                fail("Should reject third-party origin")
            } catch (_: CatalogException) {
                // expected
            }

            // Address normalization strips /api/graphql and rejects unapproved http://
            val normalized = SuwayomiAddress.normalize("http://192.168.1.50:4567/api/graphql", allowHttp = true)
            assertEquals("http://192.168.1.50:4567/", normalized.toString())
            try {
                SuwayomiAddress.normalize("http://192.168.1.50:4567", allowHttp = false)
                fail("Should require explicit HTTP approval")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `Room MIGRATION_2_3 preserves existing v2 PDF data and creates all 5 manga tables`(): Unit = runBlocking {
        val dbName = "migration-2-3-test.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create an authentic Room v2 SQLite database manually with existing books, progress, sessions, and caches.
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { raw ->
            raw.version = 2
            raw.execSQL(
                """
                CREATE TABLE `books` (
                    `id` TEXT NOT NULL, `libraryKey` TEXT NOT NULL, `remoteId` TEXT NOT NULL,
                    `title` TEXT NOT NULL, `authors` TEXT NOT NULL, `description` TEXT NOT NULL,
                    `tags` TEXT NOT NULL, `series` TEXT NOT NULL, `coverUrl` TEXT, `coverPath` TEXT,
                    `pdfUrl` TEXT, `pdfBytes` INTEGER NOT NULL, `revision` TEXT NOT NULL,
                    `searchText` TEXT NOT NULL, `seenAt` INTEGER NOT NULL, `available` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            raw.execSQL("CREATE INDEX `index_books_libraryKey` ON `books` (`libraryKey`)")
            raw.execSQL(
                """
                CREATE TABLE `progress` (
                    `bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL,
                    `offset` REAL NOT NULL, `mode` TEXT NOT NULL, `started` INTEGER NOT NULL,
                    `finished` INTEGER NOT NULL, `lastRead` INTEGER NOT NULL, PRIMARY KEY(`bookId`)
                )
                """.trimIndent(),
            )
            raw.execSQL(
                """
                CREATE TABLE `downloads` (
                    `bookId` TEXT NOT NULL, `state` TEXT NOT NULL, `bytes` INTEGER NOT NULL,
                    `total` INTEGER NOT NULL, `path` TEXT, `error` TEXT, PRIMARY KEY(`bookId`)
                )
                """.trimIndent(),
            )
            raw.execSQL(
                """
                CREATE TABLE `reading_sessions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL,
                    `bookTitle` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL,
                    `durationMs` INTEGER NOT NULL, `pagesRead` INTEGER NOT NULL, `startPage` INTEGER NOT NULL,
                    `endPage` INTEGER NOT NULL, `dayKey` TEXT NOT NULL
                )
                """.trimIndent(),
            )
            raw.execSQL("CREATE INDEX `index_reading_sessions_bookId` ON `reading_sessions` (`bookId`)")
            raw.execSQL("CREATE INDEX `index_reading_sessions_endedAt` ON `reading_sessions` (`endedAt`)")
            raw.execSQL("CREATE INDEX `index_reading_sessions_dayKey` ON `reading_sessions` (`dayKey`)")
            raw.execSQL(
                """
                CREATE TABLE `pdf_page_cache` (
                    `bookId` TEXT NOT NULL, `fileLength` INTEGER NOT NULL, `lastModified` INTEGER NOT NULL,
                    `pageCount` INTEGER NOT NULL, `dimensionsJson` TEXT NOT NULL, PRIMARY KEY(`bookId`)
                )
                """.trimIndent(),
            )
            raw.execSQL(
                """
                CREATE TABLE `pdf_crop_cache` (
                    `bookId` TEXT NOT NULL, `fileLength` INTEGER NOT NULL, `lastModified` INTEGER NOT NULL,
                    `cropsJson` TEXT NOT NULL, PRIMARY KEY(`bookId`)
                )
                """.trimIndent(),
            )
            raw.execSQL(
                """
                INSERT INTO `books` VALUES (
                    'pdf-1', 'calibre-main', 'r1', 'Deep Work', '["Cal Newport"]', '', '["focus"]', '',
                    NULL, NULL, 'https://calibre.local/1.pdf', 20480, 'rev1', 'deep work cal newport', 100, 1
                )
                """.trimIndent(),
            )
            raw.execSQL("INSERT INTO `progress` VALUES ('pdf-1', 42, 200, 0.25, 'BOOK', 1, 0, 9999)")
            raw.execSQL("INSERT INTO `downloads` VALUES ('pdf-1', 'ready', 20480, 20480, '/tmp/pdf-1.pdf', NULL)")
            raw.execSQL("INSERT INTO `reading_sessions` VALUES (1, 'pdf-1', 'Deep Work', 1000, 70000, 69000, 5, 38, 42, '2026-12-16')")
            raw.execSQL("INSERT INTO `pdf_page_cache` VALUES ('pdf-1', 20480, 500, 200, '[]')")
            raw.execSQL("INSERT INTO `pdf_crop_cache` VALUES ('pdf-1', 20480, 500, '{}')")
        }

        val db = Room.databaseBuilder(context, LibraryDatabase::class.java, dbName)
            .addMigrations(LibraryDatabase.MIGRATION_1_2, LibraryDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            // Existing v2 PDF data preserved 100%
            val libDao = db.library()
            assertEquals("Deep Work", libDao.book("pdf-1")?.title)
            assertEquals(42, libDao.progress("pdf-1")?.page)
            assertEquals(DownloadEntity.READY, libDao.download("pdf-1")?.state)
            assertEquals(1, libDao.allSessions().size)
            assertEquals(200, libDao.pageCache("pdf-1")?.pageCount)
            assertNotNull(libDao.cropCache("pdf-1"))

            // New v3 manga tables operate cleanly
            val mangaDao = db.manga()
            mangaDao.upsertCategories(
                listOf(
                    MangaCategoryEntity("suw-1", 1, "Manga", 1, isDefault = false, hidden = false),
                    MangaCategoryEntity("suw-1", 2, "Manhwa", 2, isDefault = false, hidden = false),
                ),
            )
            val sid = mangaSeriesId("suw-1", 10)
            mangaDao.upsertSeries(
                listOf(
                    MangaSeriesEntity(
                        id = sid,
                        serverId = "suw-1",
                        remoteId = 10,
                        title = "Vagabond",
                        author = "Takehiko Inoue",
                        inLibrary = true,
                        unreadCount = 5,
                        searchText = buildMangaSearchText("Vagabond", "Takehiko Inoue", "", listOf("Seinen")),
                    ),
                ),
            )
            mangaDao.upsertCategoryCrossRefs(listOf(MangaCategoryCrossRef(sid, 1)))
            val cid = mangaChapterId("suw-1", 1001)
            mangaDao.upsertChapters(
                listOf(
                    MangaChapterEntity(
                        id = cid,
                        seriesId = sid,
                        remoteId = 1001,
                        name = "Chapter 1",
                        chapterNumber = 1f,
                        fetchedAt = 1734000000000L,
                    ),
                ),
            )
            mangaDao.upsertPendingSync(PendingMangaSyncEntity(cid, "suw-1", 1001, isRead = true, lastPageRead = 19, updatedAt = 5000L))

            assertEquals(2, mangaDao.categories("suw-1").size)
            assertEquals("Vagabond", mangaDao.series(sid)?.title)
            assertEquals(listOf(1), mangaDao.seriesCategoryIds(sid))
            assertEquals(1, mangaDao.observeRecentUpdates("suw-1").first().size)
            assertEquals(1, mangaDao.pendingSyncs("suw-1").size)
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `Shelf filtering, sorting, search, and smart reader mode defaults work across 120 series`() {
        // Smart reader-mode defaults by shelf name
        assertEquals(MangaReaderMode.WEBTOON, defaultMangaReaderModeForShelves(listOf("Manhwa")))
        assertEquals(MangaReaderMode.WEBTOON, defaultMangaReaderModeForShelves(listOf("Action", "Manhua")))
        assertEquals(MangaReaderMode.PAGED_RTL, defaultMangaReaderModeForShelves(listOf("Manga")))
        assertEquals(MangaReaderMode.PAGED_LTR, defaultMangaReaderModeForShelves(listOf("Western Comics")))
        assertEquals(MangaReaderMode.DOUBLE_PAGE, defaultMangaReaderModeForShelves(listOf("Favorites"), fallback = MangaReaderMode.DOUBLE_PAGE))

        val items = (1..120).map { i ->
            val catId = when {
                i <= 50 -> 1 // Manga
                i <= 95 -> 2 // Manhwa
                else -> 3 // Manhua
            }
            val title = if (i == 77) "Omniscient Reader's Viewpoint" else "Title %03d".format(i)
            val status = if (i % 4 == 0) "COMPLETED" else "ONGOING"
            val src = if (i % 2 == 0) "MangaDex" else "Asura"
            MangaSeriesWithCategories(
                series = MangaSeriesEntity(
                    id = "s:$i",
                    serverId = "s",
                    remoteId = i,
                    title = title,
                    author = "Author $i",
                    status = status,
                    sourceName = src,
                    inLibrary = true,
                    unreadCount = if (i % 5 == 0) 0 else i % 12,
                    downloadedCount = if (i % 10 == 0) 3 else 0,
                    totalChapters = i * 2,
                    lastReadAt = i * 1000L,
                    latestChapterAt = (200 - i) * 1000L,
                    searchText = buildMangaSearchText(title, "Author $i", "", listOf("Fantasy"), src),
                ),
                categoryIds = setOf(catId),
                hasBookmarkedChapters = i % 15 == 0,
            )
        }

        // Shelf filter: Manhwa has 45 items (51..95)
        val manhwa = filterAndSortMangaLibrary(items, MangaLibraryFilter(categoryId = 2, sort = MangaSort.LAST_READ, ascending = false))
        assertEquals(45, manhwa.size)
        assertEquals(95, manhwa.first().series.remoteId)

        // Search across All shelf
        val searched = filterAndSortMangaLibrary(items, MangaLibraryFilter(categoryId = null, query = "omniscient viewpoint"))
        assertEquals(1, searched.size)
        assertEquals(77, searched.single().series.remoteId)

        // Combined filters: Downloaded + Completed + Bookmarked + Source
        val filtered = filterAndSortMangaLibrary(
            items,
            MangaLibraryFilter(
                downloadedOnly = true,
                bookmarkedOnly = true,
                status = MangaStatusFilter.COMPLETED,
                sourceName = "MangaDex",
                sort = MangaSort.TOTAL_CHAPTERS,
                ascending = false,
            ),
        )
        // Must be divisible by 10 (downloaded), 15 (bookmarked), 4 (completed), 2 (MangaDex) -> LCM(10,15,4) = 60 -> {60, 120}
        assertEquals(listOf(120, 60), filtered.map { it.series.remoteId })
    }

    @Test
    fun `Offline progress sync queue flushes cleanly, respects incognito, and supports route failover`(): Unit = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SecureSuwayomiStore(context)
        val prefs = Preferences(context)
        val repo = MangaRepository(context, db.manga(), db.library(), store, prefs, scope)

        val backupServer = MockWebServer()
        val updatedChapterIds = mutableListOf<Int>()
        backupServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                val vars = body.optJSONObject("variables")
                val input = vars?.optJSONObject("input")
                if (body.getString("query").contains("UpdateChapter") && input != null) {
                    updatedChapterIds += input.getInt("id")
                    return jsonResponse("""{"data":{"updateChapter":{"chapter":{"id":${input.getInt("id")},"isRead":true,"lastPageRead":12,"isBookmarked":false}}}}""")
                }
                return jsonResponse("""{"data":{"aboutServer":{"name":"Backup","version":"1.0"}}}""")
            }
        }
        backupServer.start()
        try {
            val serverId = "suw-offline-test"
            val sid = mangaSeriesId(serverId, 42)
            val cid = mangaChapterId(serverId, 4201)
            db.manga().upsertSingleSeries(MangaSeriesEntity(id = sid, serverId = serverId, remoteId = 42, title = "Offline Test", inLibrary = true, unreadCount = 1, totalChapters = 1))
            db.manga().upsertChapters(listOf(MangaChapterEntity(id = cid, seriesId = sid, remoteId = 4201, name = "Ch. 1", chapterNumber = 1f, pageCount = 15)))

            // Incognito update must NOT modify chapter or queue sync
            repo.updateChapterProgress(cid, isRead = true, lastPageRead = 14, incognito = true)
            assertFalse(db.manga().chapter(cid)!!.isRead)
            assertEquals(0, db.manga().pendingSyncs(serverId).size)

            // Offline update (no server connected in store yet) updates local Room & enqueues pending sync
            repo.updateChapterProgress(cid, isRead = null, lastPageRead = 8, incognito = false)
            repo.updateChapterProgress(cid, isRead = true, lastPageRead = 14, incognito = false)
            assertTrue(db.manga().chapter(cid)!!.isRead)
            assertEquals(14, db.manga().chapter(cid)!!.lastPageRead)
            assertEquals(0, db.manga().series(sid)!!.unreadCount)
            val queued = db.manga().pendingSyncs(serverId)
            assertEquals("Coalesced into 1 pending sync entry", 1, queued.size)
            assertEquals(true, queued.single().isRead)
            assertEquals(14, queued.single().lastPageRead)

            // Reconnect with a dead primary route + live backup route -> failover flushes queue cleanly!
            val deadPrimary = "http://127.0.0.1:1"
            val liveBackup = backupServer.url("/").toString().trimEnd('/')
            val conn = SuwayomiConnection(
                endpoint = deadPrimary,
                authMode = SuwayomiAuthMode.NONE,
                allowHttp = true,
                id = serverId,
                routes = listOf(ServerRoute(deadPrimary, true), ServerRoute(liveBackup, true)),
            )
            val flushed = repo.flushPendingSyncInternal(conn)
            assertEquals(1, flushed)
            assertEquals(listOf(4201), updatedChapterIds)
            assertTrue("Pending queue should be empty after flush", db.manga().pendingSyncs(serverId).isEmpty())

            // Offline chapter page resolution fallback (no network required!)
            val dir = repo.chapterDirectory(sid, 4201).apply { mkdirs() }
            File(dir, "0000.img").writeBytes(byteArrayOf(1, 2, 3, 4))
            File(dir, "0001.img").writeBytes(byteArrayOf(5, 6, 7, 8))
            File(dir, ".complete").writeText("ok")
            db.manga().updateChapterDownload(cid, MangaChapterEntity.READY, dir.path, 8L)
            val resolved = repo.resolveChapterPages(db.manga().chapter(cid)!!)
            assertTrue(resolved is MangaPageSource.Local)
            assertEquals(2, (resolved as MangaPageSource.Local).files.size)
            dir.deleteRecursively()
        } finally {
            backupServer.shutdown()
            db.close()
        }
    }

    @Test
    fun `MangaImageTiling splits tall strips under GPU texture cap and pairs double-page spreads`() {
        // Normal page <= 2048px stays 1 slice
        val single = MangaImageTiling.computeStripSlices(pageIndex = 0, widthPx = 800, heightPx = 1400)
        assertEquals(1, single.size)
        assertEquals(0, single[0].topPx)
        assertEquals(1400, single[0].bottomPx)

        // Very tall Manhwa webtoon strip (12,500px tall — well above Android's 4096px GL_MAX_TEXTURE_SIZE!)
        val tall = MangaImageTiling.computeStripSlices(pageIndex = 3, widthPx = 800, heightPx = 12_500, maxTileHeightPx = 2048)
        assertEquals(7, tall.size)
        assertEquals(0, tall.first().topPx)
        assertEquals(12_500, tall.last().bottomPx)
        for (i in tall.indices) {
            assertTrue("Slice height must be <= 2048px", tall[i].sliceHeightPx <= 2048)
            assertTrue("Slice height must be positive", tall[i].sliceHeightPx > 0)
            if (i > 0) assertEquals("Slices must be contiguous with zero gap/overlap", tall[i - 1].bottomPx, tall[i].topPx)
        }

        // Double-page spread pairing: portrait pages pair up, wide splash pages stay standalone full-width
        val dims = listOf(
            800 to 1200, // 0: portrait
            800 to 1200, // 1: portrait -> paired [0, 1]
            1600 to 1100, // 2: wide splash -> standalone [2]
            800 to 1200, // 3: portrait (followed by wide) -> standalone [3]
            1800 to 1200, // 4: wide splash -> standalone [4]
            800 to 1200, // 5: portrait
            800 to 1200, // 6: portrait -> paired [5, 6]
            800 to 1200, // 7: trailing portrait -> standalone [7]
        )
        val spreads = MangaImageTiling.pairDoublePages(dims)
        assertEquals(
            listOf(listOf(0, 1), listOf(2), listOf(3), listOf(4), listOf(5, 6), listOf(7)),
            spreads.map { it.pageIndices },
        )

        // Codec round-trip for SuwayomiConnection with multiple routes & auth modes
        val catalog = StoredSuwayomiCatalog(
            activeId = "s1",
            servers = listOf(
                SuwayomiConnection(
                    endpoint = "http://192.168.1.5:4567",
                    authMode = SuwayomiAuthMode.SIMPLE_LOGIN,
                    username = "kai",
                    password = "pw",
                    bearerToken = "acc",
                    refreshToken = "ref",
                    allowHttp = true,
                    id = "s1",
                    name = "Home Suwayomi",
                    routes = listOf(
                        ServerRoute("http://192.168.1.5:4567", true),
                        ServerRoute("https://suwayomi.ts.net", false),
                    ),
                ),
            ),
        )
        val decoded = SuwayomiConnectionCodec.decode(SuwayomiConnectionCodec.encode(catalog))
        assertEquals("s1", decoded.activeId)
        val restored = decoded.active!!
        assertEquals("Home Suwayomi", restored.name)
        assertEquals(SuwayomiAuthMode.SIMPLE_LOGIN, restored.authMode)
        assertEquals("acc", restored.bearerToken)
        assertEquals("ref", restored.refreshToken)
        assertEquals(2, restored.allRoutes.size)
    }

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
