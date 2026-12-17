package app.dandelion.reader

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.dandelion.reader.data.*
import app.dandelion.reader.network.RouteDraft
import app.dandelion.reader.network.SuwayomiAuthMode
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
                    query.contains("GetCategories") -> jsonResponse(
                        """{"data":{"categories":{"nodes":[
                            {"id":0,"name":"Default","order":0,"default":true,"mangas":{"totalCount":0}},
                            {"id":1,"name":"Manga","order":1,"default":false,"mangas":{"totalCount":2}},
                            {"id":2,"name":"Manwha","order":2,"default":false,"mangas":{"totalCount":1}},
                            {"id":3,"name":"Manhua","order":3,"default":false,"mangas":{"totalCount":1}}
                        ]}}}""",
                    )
                    query.contains("GetLibraryMangas") -> jsonResponse(
                        """{"data":{"mangas":{"pageInfo":{"hasNextPage":false},"nodes":[
                            {"id":1,"title":"Jujutsu Kaisen","author":"Gege Akutami","artist":"Gege Akutami","description":"Curse battles in modern Tokyo.","status":"COMPLETED","genre":["Action","Supernatural"],"sourceId":"101","source":{"id":"101","displayName":"MangaK (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":true,"unreadCount":3,"downloadCount":1,"lastReadChapter":{"lastReadAt":1765900000},"latestUploadedChapter":{"uploadDate":1765920000000},"chapters":{"totalCount":5},"categories":{"nodes":[{"id":1}]}},
                            {"id":2,"title":"Vagabond","author":"Takehiko Inoue","artist":"Takehiko Inoue","description":"Life of Miyamoto Musashi.","status":"ON_HIATUS","genre":["Historical","Seinen"],"sourceId":"102","source":{"id":"102","displayName":"MangaDex (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/2/thumbnail","inLibrary":true,"unreadCount":2,"downloadCount":0,"lastReadChapter":{"lastReadAt":1765890000},"latestUploadedChapter":{"uploadDate":1765800000000},"chapters":{"totalCount":4},"categories":{"nodes":[{"id":1}]}},
                            {"id":3,"title":"Omniscient Reader","author":"singNsong","artist":"Sleepy-C","description":"A web novel becomes reality.","status":"ONGOING","genre":["Fantasy","Action"],"sourceId":"103","source":{"id":"103","displayName":"Asura Scans (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/3/thumbnail","inLibrary":true,"unreadCount":4,"downloadCount":0,"lastReadChapter":{"lastReadAt":1765910000},"latestUploadedChapter":{"uploadDate":1765915000000},"chapters":{"totalCount":6},"categories":{"nodes":[{"id":2}]}},
                            {"id":4,"title":"Tales of Demons and Gods","author":"Mad Snail","artist":"Jiang Ruotai","description":"Reborn at age 13.","status":"ONGOING","genre":["Martial Arts"],"sourceId":"102","source":{"id":"102","displayName":"MangaDex (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":true,"unreadCount":5,"downloadCount":0,"lastReadChapter":null,"latestUploadedChapter":{"uploadDate":1765905000000},"chapters":{"totalCount":5},"categories":{"nodes":[{"id":3}]}}
                        ]}}}""",
                    )
                    query.contains("FetchMangaAndChapters") -> {
                        val id = vars.optInt("id", 1)
                        val title = if (id == 201) "Jujutsu Kaisen" else "Jujutsu Kaisen"
                        val srcName = if (id == 201) "MangaDex (EN)" else "MangaK (EN)"
                        val srcId = if (id == 201) "102" else "101"
                        jsonResponse(
                            """{"data":{"fetchMangaAndChapters":{"manga":{"id":$id,"title":"$title","author":"Gege Akutami","artist":"Gege Akutami","description":"Curse battles in modern Tokyo.","status":"COMPLETED","genre":["Action","Supernatural"],"sourceId":"$srcId","source":{"id":"$srcId","displayName":"$srcName","lang":"en"},"thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":true,"unreadCount":3,"downloadCount":1,"lastReadChapter":{"lastReadAt":1765900000},"latestUploadedChapter":{"uploadDate":1765920000000},"chapters":{"totalCount":5},"categories":{"nodes":[{"id":1}]}},"chapters":[
                                {"id":105,"mangaId":$id,"name":"Ch. 5 - Fearsome Womb","chapterNumber":5.0,"scanlator":"TCB","uploadDate":1765920000000,"fetchedAt":1765920100,"pageCount":19,"isRead":false,"isBookmarked":false,"lastPageRead":0,"lastReadAt":0,"isDownloaded":false},
                                {"id":104,"mangaId":$id,"name":"Ch. 4 - Steel Beam Girl","chapterNumber":4.0,"scanlator":"TCB","uploadDate":1765830000000,"fetchedAt":1765830100,"pageCount":18,"isRead":false,"isBookmarked":true,"lastPageRead":0,"lastReadAt":0,"isDownloaded":true},
                                {"id":103,"mangaId":$id,"name":"Ch. 3 - For Myself","chapterNumber":3.0,"scanlator":"TCB","uploadDate":1765740000000,"fetchedAt":1765740100,"pageCount":20,"isRead":false,"isBookmarked":false,"lastPageRead":4,"lastReadAt":1765900000,"isDownloaded":false},
                                {"id":102,"mangaId":$id,"name":"Ch. 2 - Secret Execution","chapterNumber":2.0,"scanlator":"TCB","uploadDate":1765650000000,"fetchedAt":1765650100,"pageCount":21,"isRead":true,"isBookmarked":false,"lastPageRead":20,"lastReadAt":1765895000,"isDownloaded":false},
                                {"id":101,"mangaId":$id,"name":"Ch. 1 - Ryomen Sukuna","chapterNumber":1.0,"scanlator":"TCB","uploadDate":1765560000000,"fetchedAt":1765560100,"pageCount":54,"isRead":true,"isBookmarked":false,"lastPageRead":53,"lastReadAt":1765890000,"isDownloaded":false}
                            ]}}}""",
                        )
                    }
                    query.contains("GetManga") -> jsonResponse(
                        """{"data":{"manga":{"id":1,"title":"Jujutsu Kaisen","author":"Gege Akutami","artist":"Gege Akutami","description":"Curse battles in modern Tokyo.","status":"COMPLETED","genre":["Action","Supernatural"],"sourceId":"101","source":{"id":"101","displayName":"MangaK (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":true,"unreadCount":3,"downloadCount":1,"lastReadChapter":{"lastReadAt":1765900000},"latestUploadedChapter":{"uploadDate":1765920000000},"chapters":{"totalCount":5},"categories":{"nodes":[{"id":1}]}}}}""",
                    )
                    query.contains("GetChapters") -> jsonResponse(
                        """{"data":{"chapters":{"nodes":[
                            {"id":105,"mangaId":1,"name":"Ch. 5 - Fearsome Womb","chapterNumber":5.0,"scanlator":"TCB","uploadDate":1765920000000,"fetchedAt":1765920100,"pageCount":19,"isRead":false,"isBookmarked":false,"lastPageRead":0,"lastReadAt":0,"isDownloaded":false},
                            {"id":104,"mangaId":1,"name":"Ch. 4 - Steel Beam Girl","chapterNumber":4.0,"scanlator":"TCB","uploadDate":1765830000000,"fetchedAt":1765830100,"pageCount":18,"isRead":false,"isBookmarked":true,"lastPageRead":0,"lastReadAt":0,"isDownloaded":true},
                            {"id":103,"mangaId":1,"name":"Ch. 3 - For Myself","chapterNumber":3.0,"scanlator":"TCB","uploadDate":1765740000000,"fetchedAt":1765740100,"pageCount":20,"isRead":false,"isBookmarked":false,"lastPageRead":4,"lastReadAt":1765900000,"isDownloaded":false},
                            {"id":102,"mangaId":1,"name":"Ch. 2 - Secret Execution","chapterNumber":2.0,"scanlator":"TCB","uploadDate":1765650000000,"fetchedAt":1765650100,"pageCount":21,"isRead":true,"isBookmarked":false,"lastPageRead":20,"lastReadAt":1765895000,"isDownloaded":false},
                            {"id":101,"mangaId":1,"name":"Ch. 1 - Ryomen Sukuna","chapterNumber":1.0,"scanlator":"TCB","uploadDate":1765560000000,"fetchedAt":1765560100,"pageCount":54,"isRead":true,"isBookmarked":false,"lastPageRead":53,"lastReadAt":1765890000,"isDownloaded":false}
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
            // Seed a local book + Book & Manga reading sessions so Books mode and Reading Stats are populated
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

                app.mangaRepository.connect(
                    routes = listOf(RouteDraft(server.url("/").toString().trimEnd('/'), allowHttp = true)),
                    authMode = SuwayomiAuthMode.NONE,
                    username = "",
                    password = "",
                    bearerToken = "",
                    name = "Test Suwayomi",
                )
                app.mangaRepository.synchronizeLibrary(awaitCovers = true)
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

            // 2. Switch to Manga mode: verify zero-jitter alignment of header, settings button & search bar!
            toMangaBtn.click()
            val toBooksBtn = device.wait(Until.findObject(By.desc("Switch to Books mode")), 15_000)
            assertNotNull("Top-right icon-only Books switch button should exist in Manga mode", toBooksBtn)
            assertNull("Top-left DANDELION READER title must be removed in Manga mode", device.findObject(By.text("DANDELION READER")))
            assertNull("Top-right Sync Suwayomi library icon must be removed", device.findObject(By.desc("Sync Suwayomi library")))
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
            val manwhaAfterSwitch = device.wait(Until.findObject(By.text("Manwha")), 10_000)
            assertNotNull("Manwha shelf must remain visible", manwhaAfterSwitch)
            assertNotNull("Last opened shelf (Manwha) must be remembered", device.wait(Until.findObject(By.text("Omniscient Reader")), 5_000))
            // Return to All shelf for subsequent series detail checks
            device.findObject(By.text("All")).click()
            SystemClock.sleep(400)

            // 3. Manga Settings: verify "Switch to Books mode", "Manage extensions", and "Sync library now" are GONE; unified reader picker & notifications ARE present
            device.wait(Until.findObject(By.desc("Manga settings")), 5_000).click()
            assertNotNull("New chapter notifications toggle must be visible", device.wait(Until.findObject(By.text("New chapter notifications")), 5_000))
            assertNotNull("Double Page option in unified picker must be visible", device.findObject(By.text("Double Page")))
            assertNull("Manage extensions must be removed from Manga settings", device.findObject(By.text("Manage extensions")))
            assertNull("Sync library now must be removed from Manga settings", device.findObject(By.text("Sync library now")))
            assertNull("Switch to Books mode must be removed from Manga settings", device.findObject(By.text("Switch to Books mode")))
            capture("03_manga_settings")

            // 4. Reading Statistics sheet: verify ZERO vertical jump when toggling Manga -> Books!
            device.findObject(By.text("Reading statistics & history")).click()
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

            // 5. Open Jujutsu Kaisen entry detail -> verify chapters load without error, open Download sheet & Migrate screen!
            val jjk = device.wait(Until.findObject(By.text("Jujutsu Kaisen")), 10_000)
            assertNotNull("Jujutsu Kaisen entry should be visible", jjk)
            jjk.click()
            assertNotNull("Chapters should load on entry detail", device.wait(Until.findObject(By.text("5 chapters")), 10_000))
            assertNull("Must not show validation error on detail", device.findObject(By.textContains("Validation error")))
            capture("07_series_detail")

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

            // 6. Browse tab -> Extensions (including lang="all" MULTI!) & Migrate sections
            device.wait(Until.findObject(By.text("Browse")), 5_000).click()
            val extTab = device.wait(Until.findObject(By.text("Extensions")), 5_000)
            assertNotNull("Extensions tab should appear in Browse", extTab)
            extTab.click()
            assertNotNull("Updates available section should show without crashing on lang=all", device.wait(Until.findObject(By.textContains("Updates available")), 10_000))
            assertNotNull("MULTI language chip should render for lang=all", device.findObject(By.text("MULTI")))
            assertNotNull("Update all button should show", device.findObject(By.text("Update all")))
            assertNotNull("Available in server repo should show", device.findObject(By.textContains("Available in server repo")))
            capture("11_browse_extensions")

            device.findObject(By.text("Migrate")).click()
            assertNotNull("Migrate provider group should show", device.wait(Until.findObject(By.text("MangaK (EN)")), 5_000))
            capture("12_browse_migrate")
        } finally {
            server.shutdown()
        }
    }

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}
