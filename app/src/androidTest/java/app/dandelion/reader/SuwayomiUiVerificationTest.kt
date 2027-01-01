package app.dandelion.reader

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.dandelion.reader.data.*
import app.dandelion.reader.network.RouteDraft
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.reader.MangaReaderActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * End-to-end on-device UI verification of v2.1.0 fixes and features:
 * - Single top-right mode switch button and zero-jitter header/search alignment between Books & Manga
 * - Removal of "Switch to Books mode" from Manga settings + New chapter notifications toggle
 * - Suwayomi v2.4 GraphQL shelves/library/entry detail (rejects undefined MangaType.lastReadAt)
 * - Fixed-height Reading Statistics sheet when toggling All / Books / Manga
 * - Series Download sheet (This device vs Suwayomi server + chapter selection)
 * - Browse -> Extensions (update outdated & install from repo) and Migrate flow
 */
@RunWith(AndroidJUnit4::class)
class SuwayomiUiVerificationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = ApplicationProvider.getApplicationContext<DandelionApplication>()
    private val device get() = UiDevice.getInstance(instrumentation)

    private fun asset(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun capture(name: String) {
        SystemClock.sleep(1000)
        val dir = File(app.filesDir, "verification_v210").apply { mkdirs() }
        assertTrue("Screenshot failed: $name", device.takeScreenshot(File(dir, "$name.png")))
    }

    @Test
    fun verifyModeSwitchAlignmentStatsExtensionsDownloadSheetAndMigration() = runBlocking {
        app.initialized.await()
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        device.executeShellCommand("settings put global hide_error_dialogs 1")
        device.executeShellCommand("settings put secure immersive_mode_confirmations confirmed")

        val cover1 = asset("cover-1.jpg")
        val cover2 = asset("cover-2.jpg")
        val cover3 = asset("cover-3.jpg")

        val server = MockWebServer()
        val markedReadChapterIds = mutableListOf<Int>()
        val extraCategories = mutableListOf<Pair<Int, String>>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/api/v1/manga/") && path.endsWith("/thumbnail")) {
                    val img = when {
                        path.contains("/2/") -> cover2
                        path.contains("/3/") -> cover3
                        else -> cover1
                    }
                    return MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(img))
                }
                if (path.startsWith("/api/v1/manga/") && path.contains("/page/")) {
                    val img = when {
                        path.contains("/104/") -> cover2
                        path.contains("/105/") -> cover3
                        else -> cover1
                    }
                    return MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(img))
                }
                if (path != "/api/graphql") return MockResponse().setResponseCode(404)
                val body = JSONObject(request.body.readUtf8())
                val query = body.getString("query")
                val vars = body.optJSONObject("variables") ?: JSONObject()

                // Enforce real Suwayomi v2.4 schema: reject bare MangaType.lastReadAt!
                if ((query.contains("GetLibraryMangas") || query.contains("GetManga") || query.contains("FetchManga")) &&
                    query.contains("lastReadAt") && !query.contains("lastReadChapter")
                ) {
                    return jsonResponse(
                        """{"errors":[{"message":"Validation error (FieldUndefined@[mangas/nodes/lastReadAt]) : Field 'lastReadAt' in type 'MangaType' is undefined"}]}""",
                    )
                }

                return when {
                    query.contains("aboutServer") -> jsonResponse(
                        """{"data":{"aboutServer":{"name":"Suwayomi-Server","version":"v2.4.2373","revision":"r2373","buildType":"Stable"}}}""",
                    )
                    query.contains("GetCategories") -> {
                        val extras = extraCategories.joinToString("") { (id, name) ->
                            """,{"id":$id,"name":"$name","order":$id,"default":false,"mangas":{"totalCount":0}}"""
                        }
                        jsonResponse(
                            """{"data":{"categories":{"nodes":[
                            {"id":0,"name":"Default","order":0,"default":true,"mangas":{"totalCount":0}},
                            {"id":1,"name":"Manga","order":1,"default":false,"mangas":{"totalCount":2}},
                            {"id":2,"name":"Manwha","order":2,"default":false,"mangas":{"totalCount":1}},
                            {"id":3,"name":"Manhua","order":3,"default":false,"mangas":{"totalCount":1}}$extras
                        ]}}}""",
                        )
                    }
                    query.contains("CreateCategory") -> {
                        val name = vars.optJSONObject("input")?.optString("name").orEmpty().ifBlank { "New Shelf" }
                        val newId = 10 + extraCategories.size
                        extraCategories += newId to name
                        jsonResponse("""{"data":{"createCategory":{"category":{"id":$newId,"name":"$name","order":$newId,"default":false,"mangas":{"totalCount":0}}}}}""")
                    }
                    query.contains("GetLibraryMangas") -> jsonResponse(
                        """{"data":{"mangas":{"pageInfo":{"hasNextPage":false},"nodes":[
                            {"id":1,"title":"Jujutsu Kaisen","author":"Gege Akutami","artist":"Gege Akutami","description":"Curse battles in modern Tokyo.","status":"COMPLETED","genre":["Action","Supernatural"],"sourceId":"101","source":{"id":"101","displayName":"MangaK (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":true,"unreadCount":3,"downloadCount":1,"lastReadChapter":{"lastReadAt":1765900000},"latestUploadedChapter":{"uploadDate":1765920000000},"chapters":{"totalCount":5},"categories":{"nodes":[{"id":1}]}},
                            {"id":2,"title":"Vagabond","author":"Takehiko Inoue","artist":"Takehiko Inoue","description":"Life of Miyamoto Musashi.","status":"ON_HIATUS","genre":["Historical","Seinen"],"sourceId":"102","source":{"id":"102","displayName":"MangaDex (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/2/thumbnail","inLibrary":true,"unreadCount":14,"downloadCount":0,"lastReadChapter":{"lastReadAt":1765890000},"latestUploadedChapter":{"uploadDate":1765800000000},"chapters":{"totalCount":16},"categories":{"nodes":[{"id":1}]}},
                            {"id":3,"title":"Omniscient Reader","author":"singNsong","artist":"Sleepy-C","description":"A web novel becomes reality.","status":"ONGOING","genre":["Fantasy","Action"],"sourceId":"103","source":{"id":"103","displayName":"Asura Scans (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/3/thumbnail","inLibrary":true,"unreadCount":4,"downloadCount":0,"lastReadChapter":{"lastReadAt":1765910000},"latestUploadedChapter":{"uploadDate":1765915000000},"chapters":{"totalCount":6},"categories":{"nodes":[{"id":2}]}},
                            {"id":4,"title":"Tales of Demons and Gods","author":"Mad Snail","artist":"Jiang Ruotai","description":"Reborn at age 13.","status":"ONGOING","genre":["Martial Arts"],"sourceId":"102","source":{"id":"102","displayName":"MangaDex (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":true,"unreadCount":5,"downloadCount":0,"lastReadChapter":null,"latestUploadedChapter":{"uploadDate":1765905000000},"chapters":{"totalCount":5},"categories":{"nodes":[{"id":3}]}}
                        ]}}}""",
                    )
                    query.contains("FetchChapterPages") -> {
                        val chId = vars.optJSONObject("input")?.optInt("chapterId", 103) ?: 103
                        jsonResponse(
                            """{"data":{"fetchChapterPages":{"pages":[
                                "/api/v1/manga/1/chapter/$chId/page/0",
                                "/api/v1/manga/1/chapter/$chId/page/1"
                            ]}}}""",
                        )
                    }
                    query.contains("UpdateChapter(") -> {
                        val input = vars.optJSONObject("input")
                        if (input != null && input.optJSONObject("patch")?.optBoolean("isRead", false) == true) {
                            markedReadChapterIds += input.optInt("id")
                        }
                        val id = input?.optInt("id") ?: 105
                        jsonResponse("""{"data":{"updateChapter":{"chapter":{"id":$id,"isRead":true,"lastPageRead":0,"isBookmarked":false}}}}""")
                    }
                    query.contains("UpdateChapters(") -> {
                        val input = vars.optJSONObject("input")
                        val ids = input?.optJSONArray("ids")
                        if (ids != null && input.optJSONObject("patch")?.optBoolean("isRead", false) == true) {
                            for (i in 0 until ids.length()) markedReadChapterIds += ids.getInt(i)
                        }
                        jsonResponse("""{"data":{"updateChapters":{"chapters":[]}}}""")
                    }
                    query.contains("FetchMangaAndChapters") -> {
                        val id = vars.optInt("id", 1)
                        val title = "Jujutsu Kaisen"
                        val srcName = if (id == 201) "MangaDex (EN)" else "MangaK (EN)"
                        val srcId = if (id == 201) "102" else "101"
                        jsonResponse(
                            """{"data":{"fetchMangaAndChapters":{"manga":{"id":$id,"title":"$title","author":"Gege Akutami","artist":"Gege Akutami","description":"Curse battles in modern Tokyo.","status":"COMPLETED","genre":["Action","Supernatural"],"sourceId":"$srcId","source":{"id":"$srcId","displayName":"$srcName","lang":"en"},"thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":true,"unreadCount":3,"downloadCount":1,"lastReadChapter":{"lastReadAt":1765900000},"latestUploadedChapter":{"uploadDate":1765920000000},"chapters":{"totalCount":5},"categories":{"nodes":[{"id":1}]}},"chapters":[
                                {"id":105,"mangaId":$id,"name":"Ch. 5 - Fearsome Womb","chapterNumber":5.0,"scanlator":"TCB","uploadDate":1765920000000,"fetchedAt":1765920100,"pageCount":2,"isRead":false,"isBookmarked":false,"lastPageRead":0,"lastReadAt":0,"isDownloaded":false},
                                {"id":104,"mangaId":$id,"name":"Ch. 4 - Steel Beam Girl","chapterNumber":4.0,"scanlator":"TCB","uploadDate":1765830000000,"fetchedAt":1765830100,"pageCount":2,"isRead":false,"isBookmarked":true,"lastPageRead":0,"lastReadAt":0,"isDownloaded":true},
                                {"id":103,"mangaId":$id,"name":"Ch. 3 - For Myself","chapterNumber":3.0,"scanlator":"TCB","uploadDate":1765740000000,"fetchedAt":1765740100,"pageCount":2,"isRead":false,"isBookmarked":false,"lastPageRead":0,"lastReadAt":1765900000,"isDownloaded":false},
                                {"id":102,"mangaId":$id,"name":"Ch. 2 - Secret Execution","chapterNumber":2.0,"scanlator":"TCB","uploadDate":1765650000000,"fetchedAt":1765650100,"pageCount":2,"isRead":true,"isBookmarked":false,"lastPageRead":1,"lastReadAt":1765895000,"isDownloaded":false},
                                {"id":101,"mangaId":$id,"name":"Ch. 1 - Ryomen Sukuna","chapterNumber":1.0,"scanlator":"TCB","uploadDate":1765560000000,"fetchedAt":1765560100,"pageCount":2,"isRead":true,"isBookmarked":false,"lastPageRead":1,"lastReadAt":1765890000,"isDownloaded":false}
                            ]}}}""",
                        )
                    }
                    query.contains("GetManga") -> jsonResponse(
                        """{"data":{"manga":{"id":1,"title":"Jujutsu Kaisen","author":"Gege Akutami","artist":"Gege Akutami","description":"Curse battles in modern Tokyo.","status":"COMPLETED","genre":["Action","Supernatural"],"sourceId":"101","source":{"id":"101","displayName":"MangaK (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":true,"unreadCount":3,"downloadCount":1,"lastReadChapter":{"lastReadAt":1765900000},"latestUploadedChapter":{"uploadDate":1765920000000},"chapters":{"totalCount":5},"categories":{"nodes":[{"id":1}]}}}}""",
                    )
                    query.contains("GetChapters") -> jsonResponse(
                        """{"data":{"chapters":{"nodes":[
                            {"id":105,"mangaId":1,"name":"Ch. 5 - Fearsome Womb","chapterNumber":5.0,"scanlator":"TCB","uploadDate":1765920000000,"fetchedAt":1765920100,"pageCount":2,"isRead":false,"isBookmarked":false,"lastPageRead":0,"lastReadAt":0,"isDownloaded":false},
                            {"id":104,"mangaId":1,"name":"Ch. 4 - Steel Beam Girl","chapterNumber":4.0,"scanlator":"TCB","uploadDate":1765830000000,"fetchedAt":1765830100,"pageCount":2,"isRead":false,"isBookmarked":true,"lastPageRead":0,"lastReadAt":0,"isDownloaded":true},
                            {"id":103,"mangaId":1,"name":"Ch. 3 - For Myself","chapterNumber":3.0,"scanlator":"TCB","uploadDate":1765740000000,"fetchedAt":1765740100,"pageCount":2,"isRead":false,"isBookmarked":false,"lastPageRead":0,"lastReadAt":1765900000,"isDownloaded":false},
                            {"id":102,"mangaId":1,"name":"Ch. 2 - Secret Execution","chapterNumber":2.0,"scanlator":"TCB","uploadDate":1765650000000,"fetchedAt":1765650100,"pageCount":2,"isRead":true,"isBookmarked":false,"lastPageRead":1,"lastReadAt":1765895000,"isDownloaded":false},
                            {"id":101,"mangaId":1,"name":"Ch. 1 - Ryomen Sukuna","chapterNumber":1.0,"scanlator":"TCB","uploadDate":1765560000000,"fetchedAt":1765560100,"pageCount":2,"isRead":true,"isBookmarked":false,"lastPageRead":1,"lastReadAt":1765890000,"isDownloaded":false}
                        ]}}}""",
                    )
                    query.contains("GetSources") -> jsonResponse(
                        """{"data":{"sources":{"nodes":[
                            {"id":"102","name":"MangaDex","displayName":"MangaDex (EN)","lang":"en","iconUrl":null,"supportsLatest":true},
                            {"id":"103","name":"Asura Scans","displayName":"Asura Scans (EN)","lang":"en","iconUrl":null,"supportsLatest":true}
                        ]}}}""",
                    )
                    query.contains("GetExtensions") || query.contains("FetchExtensions") -> {
                        val list = """[
                            {"pkgName":"eu.kanade.tachiyomi.extension.all.mangadex","name":"MangaDex Multi","lang":"all","versionName":"1.4.21","versionCode":421,"iconUrl":"","isInstalled":true,"hasUpdate":true,"isObsolete":false,"isNsfw":false,"repo":"https://repo.example/index.min.json"},
                            {"pkgName":"eu.kanade.tachiyomi.extension.en.mangak","name":"MangaK","lang":"en","versionName":"1.2.0","versionCode":120,"iconUrl":"","isInstalled":true,"hasUpdate":false,"isObsolete":true,"isNsfw":false,"repo":""},
                            {"pkgName":"eu.kanade.tachiyomi.extension.en.bato","name":"Bato.to","lang":"en","versionName":"1.4.30","versionCode":430,"iconUrl":"","isInstalled":false,"hasUpdate":false,"isObsolete":false,"isNsfw":false,"repo":"https://repo.example/index.min.json"},
                            {"pkgName":"eu.kanade.tachiyomi.extension.es.comick","name":"ComicK","lang":"es","versionName":"1.4.12","versionCode":412,"iconUrl":"","isInstalled":false,"hasUpdate":false,"isObsolete":false,"isNsfw":false,"repo":"https://repo.example/index.min.json"}
                        ]"""
                        if (query.contains("FetchExtensions")) jsonResponse("""{"data":{"fetchExtensions":{"extensions":$list}}}""")
                        else jsonResponse("""{"data":{"extensions":{"nodes":$list}}}""")
                    }
                    query.contains("FetchSourceManga") -> jsonResponse(
                        """{"data":{"fetchSourceManga":{"hasNextPage":false,"mangas":[
                            {"id":201,"title":"Jujutsu Kaisen","thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":false,"sourceId":"102","author":"Gege Akutami","artist":"Gege Akutami","status":"COMPLETED","source":{"id":"102","displayName":"MangaDex (EN)","lang":"en"}}
                        ]}}}""",
                    )
                    query.contains("EnqueueChapterDownloads") -> jsonResponse("""{"data":{"enqueueChapterDownloads":{"clientMutationId":null}}}""")
                    else -> jsonResponse("""{"data":{}}""")
                }
            }
        }
        server.start()
        try {
            // Seed a local book + Book & Manga reading sessions + 1 local downloaded manga chapter
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val today = localDayKey(now)
                val yesterday = localDayKey(now - 86_400_000L)
                app.database.library().upsertBooks(
                    listOf(
                        BookEntity(
                            id = "local:demo-1",
                            libraryKey = LOCAL_LIBRARY_KEY,
                            remoteId = "demo-1",
                            title = "Field Notes",
                            authors = listOf("Emilie Lin"),
                            searchText = "field notes emilie lin",
                            available = true,
                        ),
                    ),
                )
                app.database.library().clearSessions()
                app.database.library().upsertSession(
                    ReadingSessionEntity(bookId = "local:demo-1", bookTitle = "Field Notes", startedAt = now - 3_600_000L, endedAt = now - 1_200_000L, durationMs = 2_400_000L, pagesRead = 28, startPage = 0, endPage = 27, dayKey = today),
                )
                app.database.library().upsertSession(
                    ReadingSessionEntity(bookId = "local:demo-1", bookTitle = "Field Notes", startedAt = now - 90_000_000L, endedAt = now - 88_000_000L, durationMs = 2_000_000L, pagesRead = 20, startPage = 0, endPage = 19, dayKey = yesterday),
                )
                app.database.library().upsertSession(
                    ReadingSessionEntity(bookId = "manga:s:1", bookTitle = "Jujutsu Kaisen", startedAt = now - 600_000L, endedAt = now - 300_000L, durationMs = 300_000L, pagesRead = 19, startPage = 0, endPage = 18, dayKey = today),
                )

                val conn = app.mangaRepository.connect(
                    routes = listOf(RouteDraft(server.url("/").toString().trimEnd('/'), allowHttp = true)),
                    authMode = SuwayomiAuthMode.NONE,
                    username = "",
                    password = "",
                    bearerToken = "",
                    name = "Test Suwayomi",
                )
                app.mangaRepository.synchronizeLibrary(awaitCovers = true)
                val jjkId = mangaSeriesId(conn.id, 1)
                app.mangaRepository.refreshSeriesDetail(jjkId, refreshOnline = true)
                // Seed one locally downloaded chapter so the Downloaded tab shows a real cover grid entry
                val ch104Id = mangaChapterId(conn.id, 104)
                val ch104Dir = app.mangaRepository.chapterDirectory(jjkId, 104).apply { mkdirs() }
                File(ch104Dir, "0000.img").writeBytes(cover2)
                File(ch104Dir, "0001.img").writeBytes(cover2)
                File(ch104Dir, ".complete").writeText("ok")
                app.database.manga().updateChapterDownload(ch104Id, MangaChapterEntity.READY, ch104Dir.path, (cover2.size * 2).toLong())
                app.database.manga().updateSeriesCounts(
                    seriesId = jjkId,
                    unreadCount = 3,
                    downloadedCount = 1,
                    totalChapters = 5,
                    lastReadAt = 1765900000_000L,
                    latestChapterAt = 1765920000_000L,
                )
                app.preferences.mangaSelectedCategoryId(null)
                app.preferences.appMode(AppMode.BOOKS)
            }

            main {
                app.startActivity(
                    Intent(app, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
            }

            // 1. Books mode: check icon-only mode switch alongside Settings, no DANDELION READER title, no refresh icon
            val toMangaBtn = device.wait(Until.findObject(By.desc("Switch to Manga mode")), 15_000)
            assertNotNull("Top-right icon-only Manga switch button should exist in Books mode", toMangaBtn)
            assertNull("Top-left DANDELION READER title must be removed", device.findObject(By.text("DANDELION READER")))
            assertNull("Top-right Refresh library icon must be removed", device.findObject(By.desc("Refresh library")))
            val booksSearch = device.wait(Until.findObject(By.desc("Search your library")), 10_000)
            assertNotNull("Books search field should exist", booksSearch)
            val booksSettings = device.wait(Until.findObject(By.desc("Settings")), 10_000)
            assertNotNull("Books settings button should exist", booksSettings)
            val booksSwitchRect = toMangaBtn.visibleBounds
            val booksSearchRect = booksSearch.visibleBounds
            val booksSettingsRect = booksSettings.visibleBounds
            assertTrue("Mode icon should sit inline alongside Settings icon", abs(booksSwitchRect.top - booksSettingsRect.top) <= 6)
            capture("01_books_home")

            // Verify Books Settings removed redundant "Switch to Manga mode" & "Manage downloads"
            booksSettings.click()
            assertNotNull("Books Settings sheet should open", device.wait(Until.findObject(By.text("Settings")), 5_000))
            assertNull("Switch to Manga mode must be removed from Books Settings", device.findObject(By.text("Switch to Manga mode")))
            assertNull("Manage downloads must be removed from Books Settings", device.findObject(By.text("Manage downloads")))
            capture("01b_books_settings")
            device.pressBack()
            SystemClock.sleep(400)

            // 2. Switch to Manga mode: verify zero-jitter alignment, no Manage shelves button on home, circular/pill unread badges
            device.wait(Until.findObject(By.desc("Switch to Manga mode")), 10_000).click()
            val toBooksBtn = device.wait(Until.findObject(By.desc("Switch to Books mode")), 15_000)
            assertNotNull("Top-right icon-only Books switch button should exist in Manga mode", toBooksBtn)
            assertNull("Top-left DANDELION READER title must be removed in Manga mode", device.findObject(By.text("DANDELION READER")))
            assertNull("Top-right Sync Suwayomi library icon must be removed", device.findObject(By.desc("Sync Suwayomi library")))
            assertNull("Manage shelves button must be removed from home screen", device.findObject(By.desc("Manage shelves")))
            val mangaSearch = device.wait(Until.findObject(By.desc("Search title, author, genre…")), 10_000)
            assertNotNull("Manga search field should exist", mangaSearch)
            val mangaSettings = device.wait(Until.findObject(By.desc("Manga settings")), 10_000)
            assertNotNull("Manga settings button should exist", mangaSettings)
            val mangaSwitchRect = toBooksBtn.visibleBounds
            val mangaSearchRect = mangaSearch.visibleBounds
            val mangaSettingsRect = mangaSettings.visibleBounds

            assertTrue("Mode switch top Y must match (books=${booksSwitchRect.top}, manga=${mangaSwitchRect.top})", abs(booksSwitchRect.top - mangaSwitchRect.top) <= 6)
            assertTrue("Settings icon top Y must match (books=${booksSettingsRect.top}, manga=${mangaSettingsRect.top})", abs(booksSettingsRect.top - mangaSettingsRect.top) <= 6)
            assertTrue("Search bar top Y must match (books=${booksSearchRect.top}, manga=${mangaSearchRect.top})", abs(booksSearchRect.top - mangaSearchRect.top) <= 6)

            // Verify shelves loaded with ZERO Validation errors & open Continue reading style!
            assertNull("Must not show lastReadAt validation error", device.findObject(By.textContains("Validation error")))
            assertNotNull("Continue reading label should match Books style", device.wait(Until.findObject(By.text("Continue reading")), 5_000))
            assertNotNull("Manga shelf pill should be visible", device.wait(Until.findObject(By.text("Manga")), 5_000))
            assertNotNull("Manwha shelf pill should be visible", device.findObject(By.text("Manwha")))
            assertNotNull("Manhua shelf pill should be visible", device.findObject(By.text("Manhua")))
            assertNull("Empty Default shelf should be hidden", device.findObject(By.text("Default")))
            capture("02_manga_home")

            // Verify last opened shelf (Manwha) is persisted across mode switches!
            device.findObject(By.text("Manwha")).click()
            SystemClock.sleep(400)
            assertNotNull("Manwha shelf should show Omniscient Reader", device.wait(Until.findObject(By.text("Omniscient Reader")), 5_000))
            toBooksBtn.click()
            device.wait(Until.findObject(By.desc("Switch to Manga mode")), 10_000).click()
            assertNotNull("Manwha shelf must remain visible", device.wait(Until.findObject(By.text("Manwha")), 10_000))
            assertNotNull("Last opened shelf (Manwha) must be remembered", device.wait(Until.findObject(By.text("Omniscient Reader")), 5_000))
            device.findObject(By.text("All")).click()
            SystemClock.sleep(400)

            // 3. Manga Settings (Editorial Folio Hub): verify Reading sub-screen, Reading Statistics, and Remove all downloads
            device.wait(Until.findObject(By.desc("Manga settings")), 5_000).click()
            assertNotNull("Manga settings hub should open", device.wait(Until.findObject(By.text("Manga settings")), 5_000))
            assertNull("Manage extensions must be removed from Manga settings", device.findObject(By.text("Manage extensions")))
            assertNull("Sync library now must be removed from Manga settings", device.findObject(By.text("Sync library now")))
            assertNull("Switch to Books mode must be removed from Manga settings", device.findObject(By.text("Switch to Books mode")))
            capture("03_manga_settings_hub")

            device.wait(Until.findObject(By.text("Reading")), 5_000).click()
            assertNotNull("Double Page option in unified picker must be visible", device.wait(Until.findObject(By.text("Double Page")), 5_000))
            assertNotNull("New chapter notifications toggle must be visible", device.wait(Until.findObject(By.text("New chapter notifications")), 5_000))
            capture("03_manga_settings")
            device.pressBack()
            SystemClock.sleep(300)

            // 4. Reading Statistics sheet: verify ZERO vertical jump when toggling Manga -> Books!
            device.wait(Until.findObject(By.text("Reading statistics & history")), 5_000).click()
            val statsHeading = device.wait(Until.findObject(By.text("Reading history")), 5_000)
            assertNotNull("Reading history sheet should open", statsHeading)
            val booksChip = device.wait(Until.findObject(By.text("Books")), 5_000)
            val mangaChip = device.wait(Until.findObject(By.text("Manga")), 5_000)
            val thisWeekAll = device.wait(Until.findObject(By.text("This week")), 5_000).visibleBounds
            capture("04_stats_all")

            mangaChip.click()
            SystemClock.sleep(400)
            val thisWeekManga = device.findObject(By.text("This week")).visibleBounds
            capture("05_stats_manga")

            booksChip.click()
            SystemClock.sleep(400)
            val thisWeekBooks = device.findObject(By.text("This week")).visibleBounds
            capture("06_stats_books")

            assertTrue("Stats barplot top Y must stay fixed across All/Manga (all=${thisWeekAll.top}, manga=${thisWeekManga.top})", abs(thisWeekAll.top - thisWeekManga.top) <= 4)
            assertTrue("Stats barplot top Y must stay fixed across Manga/Books (manga=${thisWeekManga.top}, books=${thisWeekBooks.top})", abs(thisWeekManga.top - thisWeekBooks.top) <= 4)

            device.pressBack()
            SystemClock.sleep(500)

            // 4a. Reopen Manga Settings -> Local files & sources to verify "Remove all downloads" sheet (device + server)
            device.wait(Until.findObject(By.desc("Manga settings")), 5_000).click()
            assertNotNull("Manga settings should reopen", device.wait(Until.findObject(By.text("Local files & sources")), 5_000))
            device.findObject(By.text("Local files & sources")).click()
            val removeAllRow = device.wait(Until.findObject(By.text("Remove all downloads")), 5_000)
            assertNotNull("Remove all downloads option must exist in Manga settings", removeAllRow)
            removeAllRow.click()
            assertNotNull("Clear device downloads option must appear", device.wait(Until.findObject(By.text("Clear device downloads")), 5_000))
            assertNotNull("Clear server downloads option must appear", device.findObject(By.text("Clear server downloads")))
            capture("03b_manga_remove_downloads")
            device.pressBack()
            SystemClock.sleep(300)
            device.pressBack()
            SystemClock.sleep(300)
            device.pressBack()
            SystemClock.sleep(400)

            // 4b. Downloaded tab: verify Book-mode-matching cover grid & "On this device" layout
            device.wait(Until.findObject(By.text("Downloaded")), 5_000).click()
            assertNotNull("Downloaded tab should show 'On this device' header", device.wait(Until.findObject(By.text("On this device")), 5_000))
            assertNotNull("Downloaded series cover should render in grid", device.wait(Until.findObject(By.text("Jujutsu Kaisen")), 5_000))
            capture("06b_manga_downloaded")
            device.wait(Until.findObject(By.text("Library")), 5_000).click()
            assertNotNull("Library tab should settle", device.wait(Until.findObject(By.text("Continue reading")), 5_000))
            SystemClock.sleep(400)

            // 5. Open Jujutsu Kaisen entry detail -> verify refined pills, bottom-right Resume FAB & swipe-right mark read!
            val w = device.displayWidth
            val h = device.displayHeight
            val jjk = device.wait(Until.findObject(By.text("Jujutsu Kaisen")), 10_000)
            assertNotNull("Jujutsu Kaisen entry should be visible", jjk)
            val jjkBounds = jjk.visibleBounds
            device.click(jjkBounds.centerX(), jjkBounds.centerY())
            assertNotNull("Chapters should load on entry detail", device.wait(Until.findObject(By.text("5 chapters")), 10_000))
            assertNull("Must not show validation error on detail", device.findObject(By.textContains("Validation error")))
            assertNotNull("Refined In library pill should exist", device.findObject(By.text("In library")))
            val resumeFab = device.wait(Until.findObject(By.text("Resume")), 5_000)
            assertNotNull("Minimalist bottom-right Resume button should exist", resumeFab)
            assertTrue("Resume button must sit in lower half of screen", resumeFab.visibleBounds.top > h / 2)
            assertTrue("Resume button must sit on right side of screen", resumeFab.visibleBounds.left > w / 2)
            capture("07_series_detail")

            // Test swipe right on unread Ch. 5 to mark it as read and verify row snaps back cleanly
            val ch5 = device.wait(Until.findObject(By.text("Ch. 5 - Fearsome Womb")), 5_000)
            assertNotNull("Ch. 5 row should be visible", ch5)
            val ch5Rect = ch5.visibleBounds
            device.swipe((w * 0.15f).toInt(), ch5Rect.centerY(), (w * 0.75f).toInt(), ch5Rect.centerY(), 15)
            SystemClock.sleep(800)
            assertTrue("Swiping right on Ch. 5 should mark it as read", 105 in markedReadChapterIds)
            val ch5After = device.wait(Until.findObject(By.text("Ch. 5 - Fearsome Womb")), 5_000)
            assertNotNull("Ch. 5 row must snap back into place after swipe-to-read", ch5After)
            assertTrue("Ch. 5 row must return to original X position", abs(ch5After.visibleBounds.left - ch5Rect.left) <= 12)
            capture("07b_after_swipe_read")

            // Launch seamless reader via bottom-right Resume FAB (starts at Ch. 3 page 1 in Paged RTL!)
            resumeFab.click()
            SystemClock.sleep(1500)
            // In Paged RTL: tapping left edge advances forward: Ch. 3 p1 -> Ch. 3 p2 -> Next · Ch. 4 divider!
            device.click((w * 0.12f).toInt(), h / 2)
            SystemClock.sleep(700)
            device.click((w * 0.12f).toInt(), h / 2)
            assertNotNull(
                "Minimalist Next chapter transition should appear seamlessly after last page",
                device.wait(Until.findObject(By.text("Next · Ch. 4")), 6_000),
            )
            capture("07c_reader_transition_next")
            // Advance one more page with NO button press -> directly into Ch. 4!
            device.click((w * 0.12f).toInt(), h / 2)
            SystemClock.sleep(700)
            // Tap center to verify HUD updated to Ch. 4 seamlessly
            device.click(w / 2, h / 2)
            assertNotNull("Reader HUD should seamlessly advance to Ch. 4", device.wait(Until.findObject(By.textContains("Ch. 4")), 5_000))
            device.pressBack()
            SystemClock.sleep(500)

            // Open Download sheet
            val dlBtn = device.wait(Until.findObject(By.desc("Download chapters")), 5_000)
            assertNotNull("Download chapters button should exist", dlBtn)
            dlBtn.click()
            assertNotNull("This device option must appear", device.wait(Until.findObject(By.text("This device")), 5_000))
            assertNotNull("Suwayomi server option must appear", device.findObject(By.text("Suwayomi server")))
            assertNotNull("Custom range preset must appear", device.findObject(By.text("Custom range")))
            assertNotNull("Select chapters preset must appear", device.findObject(By.text("Select chapters")))
            capture("08_download_sheet")
            device.pressBack()
            SystemClock.sleep(400)

            // Open Migrate screen from series detail
            val migBtn = device.wait(Until.findObject(By.desc("Migrate series")), 5_000)
            assertNotNull("Migrate series button should exist", migBtn)
            migBtn.click()
            assertNotNull("Migrate entry screen should open", device.wait(Until.findObject(By.text("Migrate entry")), 5_000))
            assertNotNull("MangaDex candidate should load", device.wait(Until.findObject(By.text("MangaDex (EN)")), 10_000))
            capture("09_migrate_search")

            // Tap candidate to open Confirm Migration sheet
            device.findObjects(By.text("Jujutsu Kaisen")).last().click()
            assertNotNull("Confirm migration sheet should open", device.wait(Until.findObject(By.text("Confirm migration")), 10_000))
            assertNotNull("Copy reading progress option should appear", device.findObject(By.text("Copy reading progress")))
            capture("10_migrate_confirm")
            device.pressBack()
            SystemClock.sleep(300)
            device.pressBack()
            SystemClock.sleep(300)
            device.pressBack()
            SystemClock.sleep(400)

            // 6. Browse tab -> Sources (integrated inline Global search) + Extensions (lang="all" MULTI!) + Migrate
            // Verify zero-jitter switcher height, search bar Y alignment, and uniform entry row height across Sources / Extensions / Migrate!
            device.wait(Until.findObject(By.text("Browse")), 5_000).click()
            assertNotNull("Inline Global search button should be integrated in search bar", device.wait(Until.findObject(By.text("Global")), 5_000))
            assertNull("Separate bulky 'Search across all sources' button must be removed", device.findObject(By.text("Search across all sources")))
            val srcTabRect = device.wait(Until.findObject(By.text("Sources")), 5_000).visibleBounds
            val extTabObj = device.wait(Until.findObject(By.text("Extensions")), 5_000)
            val extTabRect = extTabObj.visibleBounds
            val migTabRect = device.wait(Until.findObject(By.text("Migrate")), 5_000).visibleBounds
            assertTrue("Sources and Extensions tab tops must align", abs(srcTabRect.top - extTabRect.top) <= 4)
            assertTrue("Sources and Migrate tab tops must align", abs(srcTabRect.top - migTabRect.top) <= 4)
            val srcSearchRect = device.wait(Until.findObject(By.desc("Search sources or titles…")), 5_000).visibleBounds
            val srcRowObj = device.wait(Until.findObject(By.text("Asura Scans (EN)")), 5_000)
            assertNotNull("First source row should render", srcRowObj)
            val srcRowTop = srcRowObj.visibleBounds.top
            capture("10b_browse_sources")

            val extTab = device.wait(Until.findObject(By.text("Extensions")), 5_000)
            assertNotNull("Extensions tab should appear in Browse", extTab)
            extTab.click()
            assertNotNull("Updates available section should show without crashing on lang=all", device.wait(Until.findObject(By.textContains("Updates available")), 10_000))
            assertNotNull("MULTI language chip should render for lang=all", device.findObject(By.text("MULTI")))
            assertNotNull("Update all button should show", device.findObject(By.text("Update all")))
            assertNotNull("Available in server repo should show", device.findObject(By.textContains("Available in server repo")))
            assertNull("Install button must be an icon, not a text pill", device.findObject(By.text("Install")))
            assertNull("Uninstall button must be an icon, not a text pill", device.findObject(By.text("Uninstall")))
            assertNotNull("Update icon button should exist", device.findObject(By.desc("Update MangaDex Multi")))
            assertNotNull("Uninstall icon button should exist", device.findObject(By.desc("Uninstall MangaK")))
            assertNotNull("Install icon button should exist", device.findObject(By.desc("Install Bato.to")))
            val extSearchRect = device.wait(Until.findObject(By.desc("Search providers from server repos…")), 5_000).visibleBounds
            assertTrue(
                "Browse search bar Y must stay fixed between Sources (${srcSearchRect.top}) and Extensions (${extSearchRect.top})",
                abs(srcSearchRect.top - extSearchRect.top) <= 6,
            )
            capture("11_browse_extensions")

            // 7. Manage shelves -> New shelf creation
            device.wait(Until.findObject(By.text("Library")), 5_000).click()
            assertNotNull("Library tab should settle", device.wait(Until.findObject(By.text("Continue reading")), 5_000))
            SystemClock.sleep(500)
            device.wait(Until.findObject(By.desc("Manga settings")), 5_000).click()
            assertNotNull("Manga settings should open", device.wait(Until.findObject(By.text("Manga settings")), 5_000))
            SystemClock.sleep(500)
            device.swipe(device.displayWidth / 2, (device.displayHeight * 0.78).toInt(), device.displayWidth / 2, (device.displayHeight * 0.35).toInt(), 18)
            SystemClock.sleep(400)
            val manageShelves = device.wait(Until.findObject(By.text("Manage shelves")), 5_000)
            assertNotNull("Manage shelves action should appear", manageShelves)
            manageShelves.click()
            assertNotNull("Shelves sheet should open", device.wait(Until.findObject(By.text("New shelf")), 5_000))
            capture("13_manage_shelves")
            device.findObject(By.text("New shelf")).click()
            val inputField = device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)
            assertNotNull("Shelf name input should appear", inputField)
            inputField.text = "Favorites"
            device.wait(Until.findObject(By.text("Create")), 5_000).click()
            assertNotNull("Created shelf 'Favorites' should appear in list", device.wait(Until.findObject(By.text("Favorites")), 8_000))
            capture("14_manage_shelves_created")
            device.pressBack()
            SystemClock.sleep(400)

            device.wait(Until.findObject(By.text("Browse")), 5_000).click()
            device.wait(Until.findObject(By.text("Migrate")), 5_000).click()
            val migSearchRect = device.wait(Until.findObject(By.desc("Search library providers or titles…")), 5_000).visibleBounds
            assertTrue(
                "Browse search bar Y must stay fixed between Sources (${srcSearchRect.top}) and Migrate (${migSearchRect.top})",
                abs(srcSearchRect.top - migSearchRect.top) <= 6,
            )
            val migRowObj = device.wait(Until.findObject(By.text("MangaK (EN)")), 5_000)
            assertNotNull("Migrate provider group should show", migRowObj)
            assertTrue(
                "First entry row top Y must stay aligned between Sources ($srcRowTop) and Migrate (${migRowObj.visibleBounds.top})",
                abs(srcRowTop - migRowObj.visibleBounds.top) <= 6,
            )
            capture("12_browse_migrate")
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun verifyWebtoonLastChapterWithManySmallImagesSavesAsRead() = runBlocking {
        app.initialized.await()
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        device.executeShellCommand("settings put global hide_error_dialogs 1")
        device.executeShellCommand("settings put secure immersive_mode_confirmations confirmed")

        // Generate a small 800x160 JPEG strip image (many fit on screen simultaneously at the bottom!)
        val smallStripBytes = ByteArrayOutputStream().use { out ->
            val bmp = Bitmap.createBitmap(800, 160, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.rgb(42, 54, 62))
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            bmp.recycle()
            out.toByteArray()
        }
        val pageCount = 18
        val markedReadIds = mutableListOf<Int>()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.contains("/page/")) {
                    return MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(smallStripBytes))
                }
                if (path != "/api/graphql") return MockResponse().setResponseCode(404)
                val body = JSONObject(request.body.readUtf8())
                val query = body.getString("query")
                val vars = body.optJSONObject("variables") ?: JSONObject()
                return when {
                    query.contains("aboutServer") -> jsonResponse(
                        """{"data":{"aboutServer":{"name":"Suwayomi-Server","version":"v2.4.2373","revision":"r2373","buildType":"Stable"}}}""",
                    )
                    query.contains("FetchChapterPages") -> {
                        val pages = JSONArray()
                        for (i in 0 until pageCount) pages.put("/api/v1/manga/30/chapter/301/page/$i")
                        jsonResponse("""{"data":{"fetchChapterPages":{"pages":$pages}}}""")
                    }
                    query.contains("UpdateChapter(") -> {
                        val input = vars.optJSONObject("input")
                        if (input != null && input.optJSONObject("patch")?.optBoolean("isRead", false) == true) {
                            markedReadIds += input.optInt("id")
                        }
                        val id = input?.optInt("id") ?: 301
                        jsonResponse("""{"data":{"updateChapter":{"chapter":{"id":$id,"isRead":true,"lastPageRead":${pageCount - 1},"isBookmarked":false}}}}""")
                    }
                    else -> jsonResponse("""{"data":{}}""")
                }
            }
        }
        server.start()
        try {
            val (seriesId, chapterId) = withContext(Dispatchers.IO) {
                val conn = app.mangaRepository.connect(
                    routes = listOf(RouteDraft(server.url("/").toString().trimEnd('/'), allowHttp = true)),
                    authMode = SuwayomiAuthMode.NONE,
                    username = "",
                    password = "",
                    bearerToken = "",
                    name = "Webtoon Small Slices Test",
                )
                val sid = mangaSeriesId(conn.id, 30)
                val cid = mangaChapterId(conn.id, 301)
                app.database.manga().upsertSingleSeries(
                    MangaSeriesEntity(
                        id = sid,
                        serverId = conn.id,
                        remoteId = 30,
                        title = "Small Slice Webtoon",
                        inLibrary = true,
                        unreadCount = 1,
                        totalChapters = 1,
                        preferredReaderMode = MangaReaderMode.WEBTOON.name,
                    ),
                )
                app.database.manga().upsertChapters(
                    listOf(
                        MangaChapterEntity(
                            id = cid,
                            seriesId = sid,
                            remoteId = 301,
                            name = "Ch. 1 - Final Chapter",
                            chapterNumber = 1f,
                            pageCount = pageCount,
                            isRead = false,
                            lastPageRead = 0,
                        ),
                    ),
                )
                app.preferences.mangaIncognito(false)
                sid to cid
            }

            main {
                app.startActivity(
                    Intent(app, MangaReaderActivity::class.java)
                        .putExtra("seriesId", seriesId)
                        .putExtra("chapterId", chapterId)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
            }

            // Wait for reader to load and scroll all the way to the bottom where many small images are on screen at once.
            SystemClock.sleep(2500)
            val w = device.displayWidth
            val h = device.displayHeight
            repeat(5) {
                device.swipe(w / 2, (h * 0.82f).toInt(), w / 2, (h * 0.18f).toInt(), 10)
                SystemClock.sleep(500)
            }
            assertNotNull("End boundary should be visible at bottom of last chapter", device.wait(Until.findObject(By.text("No next chapter")), 8_000))
            SystemClock.sleep(1200)

            val savedChapter = withContext(Dispatchers.IO) { app.database.manga().chapter(chapterId) }
            assertNotNull(savedChapter)
            assertTrue("Last chapter with many small images must be saved as read locally", savedChapter!!.isRead)
            assertTrue("Last chapter completion must be synced to Suwayomi (markedReadIds=$markedReadIds)", 301 in markedReadIds)
        } finally {
            server.shutdown()
        }
    }

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
