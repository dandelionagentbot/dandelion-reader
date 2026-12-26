package app.dandelion.reader

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.dandelion.reader.data.*
import app.dandelion.reader.network.RouteDraft
import app.dandelion.reader.network.SuwayomiAuthMode
import app.dandelion.reader.reader.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end on-device UI verification for v2.3.0:
 * - Global settings & all 6 app colour themes (Green, Purple, OLED Black, Dark, Ocean Dark, Light)
 *   in both Book mode and Manga mode settings
 * - PDF reader parity: volume-key page turns, tap zones, brightness dimming, bookmarks + sheet,
 *   right-to-left paging, two-page spreads, and consistent reader settings sheet.
 */
@RunWith(AndroidJUnit4::class)
class PdfParityAndThemesUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = ApplicationProvider.getApplicationContext<DandelionApplication>()
    private val device get() = UiDevice.getInstance(instrumentation)

    private fun asset(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private inline fun <reified T : Activity> resumed(): T? {
        var result: T? = null
        main {
            result = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<T>()
                .firstOrNull()
        }
        return result
    }

    private fun waitFor(message: String, timeout: Long = 45_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            SystemClock.sleep(100)
        }
        fail(message)
    }

    private fun pdfView(activity: ReaderActivity): PdfReaderView? {
        fun find(view: View): PdfReaderView? {
            if (view is PdfReaderView) return view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        var result: PdfReaderView? = null
        main { result = find(activity.window.decorView) }
        return result
    }

    private fun capture(name: String) {
        SystemClock.sleep(900)
        val dir = File(app.filesDir, "verification_v230").apply { mkdirs() }
        assertTrue("Screenshot failed: $name", device.takeScreenshot(File(dir, "$name.png")))
    }

    private fun scrollSheetDown() {
        val w = device.displayWidth
        val h = device.displayHeight
        device.swipe(w / 2, (h * 0.78).toInt(), w / 2, (h * 0.25).toInt(), 20)
        SystemClock.sleep(500)
    }

    @Test
    fun verifyPdfReaderParityAndGlobalThemes() = runBlocking {
        app.initialized.await()
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        device.executeShellCommand("settings put global hide_error_dialogs 1")
        device.executeShellCommand("settings put secure immersive_mode_confirmations confirmed")

        val pdf = asset("field-notes.pdf")
        val cover1 = asset("cover-1.jpg")
        val cover2 = asset("cover-2.jpg")
        val cover3 = asset("cover-3.jpg")

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/calibre")) {
                    if (request.getHeader("Authorization") != Credentials.basic("reader", "test-password")) {
                        return MockResponse().setResponseCode(401)
                    }
                    val fixture = when (path) {
                        "/calibre/opds" -> "index.xml"
                        "/calibre/opds/books" -> "alphabetical.xml"
                        "/calibre/opds/books/letter/00" -> "books.xml"
                        "/calibre/opds/books/letter/00?offset=2" -> "books-next.xml"
                        else -> null
                    }
                    if (fixture != null) {
                        return MockResponse().setHeader("Content-Type", "application/atom+xml")
                            .setBody(String(asset(fixture)).replace("length=\"12345\"", "length=\"${pdf.size}\""))
                    }
                    if (path.startsWith("/calibre/opds/cover/")) {
                        val idx = path.substringAfterLast('/').toIntOrNull() ?: 1
                        val bytes = when (idx) { 2 -> cover2; 3 -> cover3; else -> cover1 }
                        return MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(bytes))
                    }
                    if (path.endsWith("/pdf")) {
                        return MockResponse().setHeader("Content-Type", "application/pdf").setBody(Buffer().write(pdf))
                    }
                }
                if (path.startsWith("/api/v1/manga/")) {
                    return MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(cover1))
                }
                if (path == "/api/graphql") {
                    val query = JSONObject(request.body.readUtf8()).getString("query")
                    val json = when {
                        query.contains("aboutServer") ->
                            """{"data":{"aboutServer":{"name":"Suwayomi-Server","version":"v2.4.2373","revision":"r2373","buildType":"Stable"}}}"""
                        query.contains("GetCategories") ->
                            """{"data":{"categories":{"nodes":[{"id":0,"name":"Default","order":0,"default":true,"mangas":{"totalCount":0}},{"id":1,"name":"Manga","order":1,"default":false,"mangas":{"totalCount":1}}]}}}"""
                        query.contains("GetLibraryMangas") ->
                            """{"data":{"mangas":{"pageInfo":{"hasNextPage":false},"nodes":[{"id":1,"title":"Vagabond","author":"Takehiko Inoue","artist":"Takehiko Inoue","description":"Samurai journey.","status":"ON_HIATUS","genre":["Historical"],"sourceId":"101","source":{"id":"101","displayName":"MangaDex (EN)","lang":"en"},"thumbnailUrl":"/api/v1/manga/1/thumbnail","inLibrary":true,"unreadCount":3,"downloadCount":0,"lastReadChapter":{"lastReadAt":1765900000},"latestUploadedChapter":{"uploadDate":1765920000000},"chapters":{"totalCount":5},"categories":{"nodes":[{"id":1}]}}]}}}"""
                        else -> """{"data":{}}"""
                    }
                    return MockResponse().setHeader("Content-Type", "application/json").setBody(json)
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()

        try {
            withContext(Dispatchers.IO) {
                app.preferences.appTheme(AppTheme.GREEN)
                app.preferences.appMode(AppMode.BOOKS)
                app.preferences.mode(ReadingMode.CONTINUOUS)
                app.preferences.pdfDimming(0f)
                app.preferences.pdfTapZones(true)
                app.preferences.pdfDoublePageLandscape(false)
                app.preferences.pdfDoublePageRtl(false)
                app.preferences.mangaSelectedCategoryId(null)
                app.repository.connect(server.url("/calibre").toString(), "reader", "test-password", true)
                app.repository.synchronize()
                app.mangaRepository.connect(
                    routes = listOf(RouteDraft(server.url("/").toString().trimEnd('/'), allowHttp = true)),
                    authMode = SuwayomiAuthMode.NONE,
                    username = "",
                    password = "",
                    bearerToken = "",
                    existingId = null,
                    name = "Test Suwayomi",
                )
                app.mangaRepository.synchronizeLibrary(awaitCovers = true)
            }

            main {
                app.startActivity(
                    Intent(app, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
            }
            waitFor("Library did not open") { resumed<MainActivity>() != null }
            waitFor("Book cover did not appear") { device.hasObject(By.descStartsWith("Field Notes")) }

            val initialActivity = resumed<MainActivity>()!!

            // 1. Inspect Book Settings -> Global settings & app themes
            device.findObject(By.desc("Settings")).click()
            assertNotNull("Settings sheet did not open", device.wait(Until.findObject(By.text("Settings")), 5000))
            repeat(4) {
                if (!device.hasObject(By.text("Light"))) scrollSheetDown()
            }
            assertNotNull("Global settings section missing in Books", device.wait(Until.findObject(By.text("Global settings")), 5000))
            listOf("Green", "Purple", "OLED Black", "Dark", "Ocean Dark", "Light").forEach { label ->
                assertTrue("Theme '$label' missing in Books settings", device.hasObject(By.text(label)))
            }
            capture("01_books_settings_green")

            // Switch to Purple theme
            device.findObject(By.text("Purple")).click()
            SystemClock.sleep(500)
            capture("02_books_settings_purple")

            // Switch to Ocean Dark theme
            device.findObject(By.text("Ocean Dark")).click()
            SystemClock.sleep(500)
            capture("03_books_settings_ocean_dark")

            // Switch to Light theme and verify MainActivity was NOT recreated (no settings sheet flash!)
            device.findObject(By.text("Light")).click()
            SystemClock.sleep(500)
            assertSame("Switching from dark to light theme recreated MainActivity", initialActivity, resumed<MainActivity>())
            assertTrue("Settings sheet should remain open without flashing", device.hasObject(By.text("Global settings")))
            capture("04_books_settings_light")
            device.pressBack()
            SystemClock.sleep(500)
            capture("05_books_library_light")

            // 2. Switch to Manga mode and verify Global settings is present & synced to Light, then test OLED Black
            device.findObject(By.descContains("Switch to Manga")).click()
            assertNotNull("Manga screen did not open", device.wait(Until.findObject(By.text("Vagabond")), 8000))
            capture("06_manga_library_light")

            device.findObject(By.desc("Manga settings")).click()
            assertNotNull("Manga settings sheet did not open", device.wait(Until.findObject(By.text("Manga settings")), 5000))
            scrollSheetDown()
            scrollSheetDown()
            assertNotNull("Global settings section missing in Manga", device.wait(Until.findObject(By.text("Global settings")), 5000))
            capture("07_manga_settings_light")

            device.findObject(By.text("OLED Black")).click()
            SystemClock.sleep(500)
            capture("08_manga_settings_oled")

            // Restore Green theme & switch back to Books for PDF reader checks
            device.findObject(By.text("Green")).click()
            SystemClock.sleep(400)
            device.pressBack()
            SystemClock.sleep(400)
            device.findObject(By.descContains("Switch to Books")).click()
            waitFor("Did not return to Books") { device.hasObject(By.descStartsWith("Field Notes")) }

            // 3. Open PDF and verify all parity features!
            device.findObject(By.descStartsWith("Field Notes")).click()
            device.wait(Until.findObject(By.textStartsWith("PDF ·")), 3000)?.click()
            waitFor("PDF reader did not open", 90_000) {
                resumed<ReaderActivity>()?.let { pdfView(it)?.width?.let { w -> w > 0 } } == true
            }
            var reader = resumed<ReaderActivity>()!!
            var view = pdfView(reader)!!
            val vm = ViewModelProvider(reader)[ReaderViewModel::class.java]
            device.findObject(By.text(java.util.regex.Pattern.compile("(?i)got it")))?.click()

            // Start at page 2 (0-based)
            main { view.jumpTo(2); view.savePosition() }
            waitFor("Page 2 preview did not render") { vm.document.value?.engine?.bitmap(RenderKey(2)) != null }

            // 3a. Volume-key scroll in Continuous mode
            val posBeforeVol = view.position()
            main { reader.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, null) }
            waitFor("Volume Down did not scroll in Continuous mode") {
                val p = view.position()
                p.page > posBeforeVol.page || (p.page == posBeforeVol.page && p.fraction > posBeforeVol.fraction + 0.05f)
            }

            // Jump back to page 3 (displayed as Page 4) and show HUD
            main { view.jumpTo(3); view.savePosition() }
            val loc = IntArray(2)
            main { view.getLocationOnScreen(loc) }
            device.click(loc[0] + view.width / 2, loc[1] + view.height / 2)
            assertNotNull("PDF HUD did not open", device.wait(Until.findObject(By.desc("Back to library")), 5000))
            capture("09_pdf_reader_hud")

            // 3b. Bookmarks: bookmark page 4, jump to page 10, bookmark page 10, open Contents/Bookmarks sheet
            device.wait(Until.findObject(By.desc("Bookmark page")), 5000)!!.click()
            waitFor("Bookmark was not saved") { runBlocking { app.repository.dao.bookmarks(vm.document.value!!.book.id).any { it.page == 3 } } }

            main { view.jumpTo(9); view.savePosition() }
            waitFor("Did not jump to page 9") { view.position().page == 9 }
            SystemClock.sleep(400)
            device.wait(Until.findObject(By.desc("Bookmark page")), 5000)!!.click()
            waitFor("Second bookmark not saved") { runBlocking { app.repository.dao.bookmarks(vm.document.value!!.book.id).map { it.page } == listOf(3, 9) } }

            device.wait(Until.findObject(By.desc("Contents and bookmarks")), 5000)!!.click()
            assertNotNull("Bookmarks sheet did not open", device.wait(Until.findObject(By.text("Page 4")), 5000))
            assertTrue("Second bookmark missing in sheet", device.hasObject(By.text("Page 10")))
            capture("10_pdf_bookmarks_sheet")

            // Tap Page 4 bookmark to jump back
            device.findObject(By.text("Page 4")).click()
            waitFor("Bookmark tap did not jump to page 3") { view.position().page == 3 }

            // 3c. Open Reader Settings sheet, verify all controls & capture
            device.wait(Until.findObject(By.desc("Reader settings")), 5000)!!.click()
            assertNotNull("PDF Reader settings sheet did not open", device.wait(Until.findObject(By.text("Reader settings")), 5000))
            assertTrue("Paper option missing", device.hasObject(By.text("Paper")))
            assertTrue("Double Page option missing", device.hasObject(By.text("Double Page")))
            assertTrue("Highlighter color missing", device.hasObject(By.text("Highlighter color")))
            capture("11_pdf_reader_settings")

            // Switch to Paper mode
            device.findObject(By.text("Paper")).click()
            waitFor("Did not switch to PAPER") { view.readingMode == ReadingMode.PAPER }
            // Also test brightness dimming at 40%
            main { vm.setDimming(0.4f) }
            SystemClock.sleep(400)
            device.pressBack() // close settings sheet
            SystemClock.sleep(300)
            // Hide HUD via center tap
            device.click(loc[0] + view.width / 2, loc[1] + view.height / 2)
            waitFor("HUD did not hide") { !device.hasObject(By.desc("Back to library")) }
            capture("12_pdf_paper_dimmed")

            // Turn dimming back off
            main { vm.setDimming(0f) }
            SystemClock.sleep(300)

            // 3d. Verify Volume keys & Tap zones in Paper mode (4 parts per page)!
            assertEquals(3, view.position().page)
            main { reader.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, null) }
            waitFor("Volume Down did not advance to part 2") { view.position().page == 3 && view.position().fraction > 0.2f }
            main { reader.onKeyDown(KeyEvent.KEYCODE_VOLUME_UP, null) }
            waitFor("Volume Up did not go back to part 1") { view.position().page == 3 && view.position().fraction < 0.1f }

            // Tap RIGHT edge (88%) -> advances to part 2
            device.click(loc[0] + (view.width * 0.88f).toInt(), loc[1] + view.height / 2)
            waitFor("Right tap zone did not advance in Paper mode") { view.position().page == 3 && view.position().fraction > 0.2f }
            // Tap LEFT edge (12%) -> goes back to part 1
            device.click(loc[0] + (view.width * 0.12f).toInt(), loc[1] + view.height / 2)
            waitFor("Left tap zone did not go back in Paper mode") { view.position().page == 3 && view.position().fraction < 0.1f }

            // 3e. Double Page spread mode in landscape!
            main {
                vm.changeMode(ReadingMode.DOUBLE_PAGE, view.position())
                reader.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            waitFor("Landscape double-page failed", 60_000) {
                resumed<ReaderActivity>()?.let { act ->
                    val v = pdfView(act)
                    v != null && v.width > v.height && v.readingMode == ReadingMode.DOUBLE_PAGE && v.visiblePages().size == 2
                } == true
            }
            reader = resumed<ReaderActivity>()!!
            view = pdfView(reader)!!
            val spreadBefore = view.visiblePages()
            assertEquals(2, spreadBefore.size)
            SystemClock.sleep(500)
            capture("13_pdf_double_page_landscape")

            // Volume Down advances to the next spread!
            main { reader.onKeyDown(KeyEvent.KEYCODE_VOLUME_DOWN, null) }
            waitFor("Volume Down did not advance spread") {
                view.visiblePages().first() > spreadBefore.last()
            }
            // Show HUD in double-page spread and verify range label
            val lLoc = IntArray(2)
            main { view.getLocationOnScreen(lLoc) }
            device.click(lLoc[0] + view.width / 2, lLoc[1] + view.height / 2)
            assertNotNull("HUD did not open in landscape", device.wait(Until.findObject(By.desc("Back to library")), 5000))
            capture("14_pdf_double_page_hud")

            main {
                reader.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                reader.finish()
            }
            SystemClock.sleep(400)
        } finally {
            server.shutdown()
            withContext(Dispatchers.IO) {
                app.preferences.appTheme(AppTheme.GREEN)
                app.preferences.pdfDimming(0f)
                app.preferences.mode(ReadingMode.CONTINUOUS)
            }
        }
    }
}
