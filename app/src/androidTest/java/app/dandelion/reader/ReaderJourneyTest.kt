package app.dandelion.reader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.view.*
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import app.dandelion.reader.data.*
import app.dandelion.reader.reader.*
import kotlinx.coroutines.*
import okhttp3.Credentials
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Real app, native renderer, Room, WorkManager, Keystore and HTTP; only the remote server is local. */
@RunWith(AndroidJUnit4::class)
class ReaderJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = ApplicationProvider.getApplicationContext<DandelionApplication>()
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun asset(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private inline fun <reified T : Activity> resumed(): T? {
        var result: T? = null
        main { result = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<T>().firstOrNull() }
        return result
    }
    private fun waitFor(message: String, timeout: Long = 60_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < end) { if (condition()) return; SystemClock.sleep(100) }
        fail(message)
    }
    private fun pdfView(activity: ReaderActivity): PdfReaderView? {
        fun find(view: View): PdfReaderView? {
            if (view is PdfReaderView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        var result: PdfReaderView? = null
        main { result = find(activity.window.decorView) }
        return result
    }
    private fun capture(name: String) {
        SystemClock.sleep(1500) // Let image crossfades and the software renderer present their final frame.
        val directory = File(app.filesDir, "verification").apply { mkdirs() }
        assertTrue("Screenshot failed: $name", device.takeScreenshot(File(directory, "$name.png")))
    }

    @Test fun authenticCatalogDownloadBothModesZoomOfflineAndRestoration() = runBlocking {
        app.initialized.await()
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        // Software emulators can leave an unrelated System UI/launcher ANR over the test window.
        val priorDialogs = device.executeShellCommand("settings get global hide_error_dialogs").trim()
        val priorImmersive = device.executeShellCommand("settings get secure immersive_mode_confirmations").trim()
        device.executeShellCommand("settings put global hide_error_dialogs 1")
        device.executeShellCommand("settings put secure immersive_mode_confirmations confirmed")
        val osDialog = device.findObject(By.textContains("isn't responding"))
        if (osDialog != null && (osDialog.text.contains("System UI") || osDialog.text.contains("Quickstep")))
            device.findObject(By.text("Wait"))?.click()
        val pdf = asset("field-notes.pdf")
        val server = MockWebServer()
        val denied = AtomicInteger()
        val pdfRequests = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("Authorization") != Credentials.basic("reader", "test-password")) {
                    denied.incrementAndGet(); return MockResponse().setResponseCode(401)
                }
                val path = request.path.orEmpty()
                android.util.Log.i("DandelionFixture", path)
                val fixture = when (path) {
                    "/calibre/opds" -> "index.xml"
                    "/calibre/opds/books" -> "alphabetical.xml"
                    "/calibre/opds/books/letter/00" -> "books.xml"
                    "/calibre/opds/books/letter/00?offset=2" -> "books-next.xml"
                    else -> null
                }
                if (fixture != null) return MockResponse().setHeader("Content-Type", "application/atom+xml")
                    .setBody(String(asset(fixture)).replace("length=\"12345\"", "length=\"${pdf.size}\""))
                if (path.startsWith("/calibre/opds/cover/")) {
                    val index = path.substringAfterLast('/').toIntOrNull() ?: 1
                    return MockResponse().setHeader("Content-Type", "image/jpeg").setBody(Buffer().write(asset("cover-$index.jpg")))
                }
                if (path == "/calibre/opds/download/1/pdf" || path == "/calibre/opds/download/3/pdf") {
                    pdfRequests.incrementAndGet()
                    return MockResponse().setHeader("Content-Type", "application/pdf").setBody(Buffer().write(pdf))
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        var stopped = false
        try {
            withContext(Dispatchers.IO) {
                app.preferences.mode(ReadingMode.CONTINUOUS)
                app.repository.connect(server.url("/calibre").toString(), "reader", "test-password", true)
                app.repository.synchronize()
            }
            val books = app.repository.dao.books(app.connections.connection.value!!.libraryKey)
            assertEquals(3, books.size); assertEquals(2, books.count { it.pdfUrl != null })
            assertTrue(books.all { it.coverPath?.let(::File)?.isFile == true })
            val book = books.first { it.title == "Field Notes" }
            assertTrue(matchesSearch(book.searchText, "emilie nature"))
            assertNull(books.first { it.title == "The Quiet Atlas" }.pdfUrl)
            main { app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
            waitFor("Library did not open") { resumed<MainActivity>() != null }
            waitFor("Book title did not appear") { device.hasObject(By.descStartsWith("Field Notes")) }
            device.waitForIdle(3000)
            capture("library-portrait")
            device.findObject(By.descStartsWith("Field Notes")).click()
            waitFor("Downloaded PDF did not open", 120_000) { resumed<ReaderActivity>()?.let { pdfView(it)?.width?.let { width -> width > 0 } } == true }
            var reader = resumed<ReaderActivity>()!!
            var view = pdfView(reader)!!
            // Android's first fullscreen hint is a system window that would consume injected gestures.
            device.findObject(By.text(java.util.regex.Pattern.compile("(?i)got it")))?.click()
            val vm = ViewModelProvider(reader)[ReaderViewModel::class.java]
            assertEquals(1, pdfRequests.get())
            main { view.jumpTo(8); view.savePosition() }
            waitFor("Progress not saved") { runBlocking { app.repository.dao.progress(book.id)?.page == 8 } }
            waitFor("Current page preview did not render") { vm.document.value?.engine?.bitmap(RenderKey(8)) != null }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(300)
            capture("reader-continuous")
            main { vm.changeMode(ReadingMode.BOOK, view.position()) }
            waitFor("Mode did not change") { view.readingMode == ReadingMode.BOOK && view.position().page == 8 }
            SystemClock.sleep(300)
            pinch(view, 100f, 290f)
            waitFor("Pinch did not magnify") { view.zoom > 1.5f }
            val location = IntArray(2); main { view.getLocationOnScreen(location) }
            device.swipe(location[0] + view.width * 3 / 4, location[1] + view.height / 2, location[0] + view.width / 4, location[1] + view.height / 2, 20)
            assertEquals("Panning a zoomed page turned a page", 8, view.position().page)
            pinch(view, 290f, 60f)
            waitFor("Zoom did not return cleanly to fit") { view.zoom == 1f }
            device.swipe(location[0] + view.width / 2, location[1] + view.height * 3 / 4, location[0] + view.width / 2, location[1] + view.height / 4, 20)
            assertEquals("A vertical gesture turned a fitted book page", 8, view.position().page)
            device.swipe(location[0] + view.width * 4 / 5, location[1] + view.height / 2, location[0] + view.width / 5, location[1] + view.height / 2, 20)
            waitFor("Horizontal swipe did not turn page") { view.position().page == 9 }
            device.click(location[0] + view.width / 2, location[1] + view.height / 2)
            waitFor("Reader controls did not appear") { device.hasObject(By.desc("Back to library")) }
            assertEquals("Showing controls interrupted the page turn", 9, view.position().page)
            capture("reader-book")
            device.click(location[0] + view.width / 2, location[1] + view.height / 2)
            waitFor("Reader controls did not hide") { !device.hasObject(By.desc("Back to library")) }
            main { vm.changeMode(ReadingMode.CONTINUOUS, view.position()) }
            waitFor("Mode switch lost the page") { view.readingMode == ReadingMode.CONTINUOUS && view.position().page == 9 }
            pinch(view, 100f, 260f)
            waitFor("Continuous zoom failed") { view.zoom > 1.5f }
            pinch(view, 260f, 50f)
            waitFor("Continuous zoom failed to fit") { view.zoom == 1f }
            val beforeScroll = view.position()
            device.swipe(view.width / 2, view.height * 3 / 4, view.width / 2, view.height / 4, 25)
            waitFor("Continuous gesture did not scroll the document") {
                view.position().let { it.page > beforeScroll.page || it.page == beforeScroll.page && it.fraction > beforeScroll.fraction + .05f }
            }
            main { view.jumpTo(12); view.savePosition(); reader.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            waitFor("Landscape recreation failed", 90_000) { resumed<ReaderActivity>()?.let { activity -> pdfView(activity)?.let { it.width > it.height } } == true }
            reader = resumed<ReaderActivity>()!!; view = pdfView(reader)!!
            assertEquals(12, view.position().page)
            capture("reader-landscape")
            main { view.savePosition(); reader.finish() }
            waitFor("Reader did not return to library") { resumed<MainActivity>() != null }
            val saved = app.repository.dao.progress(book.id)!!
            val checkpoint = books.first { it.title == "Wild Gardens" }
            app.repository.enqueue(checkpoint)
            waitFor("Checkpoint PDF did not download", 120_000) { runBlocking { app.repository.localPdf(checkpoint.id) != null } }
            val downloadsBeforeOffline = pdfRequests.get()
            server.shutdown(); stopped = true
            val library = resumed<MainActivity>()!!
            main { library.startActivity(Intent(app, ReaderActivity::class.java).putExtra("bookId", book.id)) }
            waitFor("Offline reader failed to open") { resumed<ReaderActivity>()?.let { pdfView(it) } != null }
            reader = resumed<ReaderActivity>()!!; view = pdfView(reader)!!
            assertEquals(saved.page, view.position().page)
            assertEquals("Offline opening downloaded again", downloadsBeforeOffline, pdfRequests.get())
            main { view.jumpTo(23); view.savePosition() }
            assertEquals("The final page jump reported a preceding page", 23, view.position().page)
            waitFor("The final page was not marked finished") { runBlocking { app.repository.dao.progress(book.id)?.finished == true } }
            main { view.savePosition(); reader.finish() }
            waitFor("Return from offline reader failed") { resumed<MainActivity>() != null }
            val beforeRemoval = app.repository.dao.progress(book.id)!!
            app.repository.removeDownload(book.id)
            val afterRemoval = app.repository.dao.progress(book.id)!!
            // The exiting reader may flush a newer timestamp concurrently; every reading field
            // must survive removal and the last-read clock must never move backwards.
            assertEquals(beforeRemoval.copy(lastRead = afterRemoval.lastRead), afterRemoval)
            assertTrue(afterRemoval.lastRead >= beforeRemoval.lastRead)
            assertNull(app.repository.localPdf(book.id))
            assertEquals(0, denied.get())
            val mainActivity = resumed<MainActivity>()!!
            main { mainActivity.startActivity(Intent(app, ReaderActivity::class.java).putExtra("bookId", checkpoint.id)) }
            waitFor("Checkpoint reader did not open") { resumed<ReaderActivity>()?.let { pdfView(it)?.width?.let { width -> width > 0 } } == true }
            reader = resumed<ReaderActivity>()!!; view = pdfView(reader)!!
            main { view.jumpTo(17); view.savePosition(); reader.finish() }
            waitFor("Checkpoint did not persist") { runBlocking { app.repository.dao.progress(checkpoint.id)?.page == 17 } }
        } finally {
            if (!stopped) server.shutdown()
            if (priorDialogs == "null") device.executeShellCommand("settings delete global hide_error_dialogs")
            else device.executeShellCommand("settings put global hide_error_dialogs $priorDialogs")
            if (priorImmersive == "null") device.executeShellCommand("settings delete secure immersive_mode_confirmations")
            else device.executeShellCommand("settings put secure immersive_mode_confirmations $priorImmersive")
        }
    }

    private fun pinch(view: PdfReaderView, start: Float, finish: Float) {
        val origin = IntArray(2)
        main { view.getLocationOnScreen(origin) }
        val cx = origin[0] + view.width / 2
        val cy = origin[1] + view.height / 2
        val coordinateScale = view.width / 720f
        val observed = AtomicInteger()
        main { view.setOnTouchListener { _, _ ->
            observed.incrementAndGet()
            false
        } }
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, span: Float, pointers: Int) {
            val properties = Array(pointers) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coordinates = Array(pointers) { i -> MotionEvent.PointerCoords().apply { x = cx + (if (i == 0) -span else span) * coordinateScale; y = cy.toFloat(); pressure = 1f; size = 1f } }
            val motion = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, pointers, properties, coordinates, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { assertTrue("Two-finger injection failed", instrumentation.uiAutomation.injectInputEvent(motion, true)) }
            finally { motion.recycle() }
            // Wait for each sample to reach the view. An unaccelerated emulator otherwise batches
            // almost the whole gesture into one MOVE while uploading its first page textures.
            instrumentation.waitForIdleSync()
            SystemClock.sleep(60)
        }
        try {
            event(MotionEvent.ACTION_DOWN, start, 1)
            event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), start, 2)
            for (step in 1..16) event(MotionEvent.ACTION_MOVE, start + (finish - start) * step / 16, 2)
            event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), finish, 2)
            event(MotionEvent.ACTION_UP, finish, 1)
            assertTrue("The reader did not receive the injected touch events", observed.get() >= 16)
        } finally { main { view.setOnTouchListener(null) } }
    }
}
