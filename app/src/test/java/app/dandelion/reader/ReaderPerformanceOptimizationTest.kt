package app.dandelion.reader

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.network.*
import app.dandelion.reader.reader.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReaderPerformanceOptimizationTest {
    @get:Rule val temp = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        PdfDocumentTools.ensureInitialized(context)
        PdfDocumentTools.clearSearchCaches()
    }

    @Test
    fun `MarginCropDetector 4-edge inward scan matches exact asymmetric content bounds`() {
        val w = 240
        val h = 320
        val pixels = IntArray(w * h) { Color.WHITE }
        // Asymmetric content: left=24 (10%), right=192 (80%), top=64 (20%), bottom=288 (90%)
        for (y in 64 until 288) {
            for (x in 24 until 192) {
                pixels[y * w + x] = Color.rgb(20, 20, 20)
            }
        }
        val crop = MarginCropDetector.detect(w, h, pixels)
        assertTrue(crop.isCropped)
        assertEquals(0.08f, crop.left, 0.015f)
        assertEquals(0.82f, crop.right, 0.015f)
        assertEquals(0.18f, crop.top, 0.015f)
        assertEquals(0.92f, crop.bottom, 0.015f)
    }

    @Test
    fun `PdfDocumentTools readOutlineAndLinks loads outline and multi-page links in one pass and caches outline`() {
        val file = createPdfWithOutlineAndLinks()
        val pages = List(3) { PageSize(612f, 792f) }

        assertNull(PdfDocumentTools.cachedOutline(file))
        val (toc, linksByPage) = PdfDocumentTools.readOutlineAndLinks(
            file = file,
            linkPages = listOf(0, 1, 2),
            pageSizes = pages,
            pageCount = 3,
            context = context,
        )
        assertEquals(2, toc.size)
        assertEquals("Intro", toc[0].title)
        assertEquals("Appendix", toc[1].title)
        assertEquals(2, linksByPage[0]?.size)
        assertTrue(linksByPage[1].orEmpty().isEmpty())
        assertEquals(1, linksByPage[2]?.size)

        // Outline is now cached in memory for instant reopen.
        assertEquals(toc, PdfDocumentTools.cachedOutline(file))
    }

    @Test
    fun `MangaImageTiling trimSolidBorders trims white and black borders cleanly with batched pixels`() {
        val w = 200
        val h = 300
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        // Paint colorful artwork inside [16..184, 18..282] (8% left/right, 6% top/bottom)
        val artPixels = IntArray((184 - 16) * (282 - 18)) { Color.rgb(120, 80, 190) }
        bmp.setPixels(artPixels, 0, 184 - 16, 16, 18, 184 - 16, 282 - 18)

        val trimmed = MangaImageTiling.trimSolidBorders(bmp)
        assertTrue("Expected horizontal trim: ${trimmed.width} < $w", trimmed.width in 164..174)
        assertTrue("Expected vertical trim: ${trimmed.height} < $h", trimmed.height in 260..270)
        if (trimmed !== bmp) trimmed.recycle()
        bmp.recycle()
    }

    @Test
    fun `MangaBitmapCache getOrDecode coalesces concurrent decodes into a single invocation`() = runBlocking {
        val cache = MangaBitmapCache(maxBytes = 16 * 1024 * 1024)
        val decodeCalls = AtomicInteger(0)
        val key = MangaBitmapCache.pageKey("ch-1", 0, cropBorders = false)

        val results = coroutineScope {
            List(5) {
                async(Dispatchers.Default) {
                    cache.getOrDecode(key, Dispatchers.Default) {
                        decodeCalls.incrementAndGet()
                        Thread.sleep(40)
                        Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    }
                }
            }.awaitAll()
        }

        assertEquals("Concurrent requests for the same key must decode exactly once", 1, decodeCalls.get())
        assertTrue(results.all { it != null && it === results.first() })
        assertSame(results.first(), cache.get(key))
    }

    @Test
    fun `MangaRepository caches chapter page URLs, invalidates cleanly, and detects disk-cached pages`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = SecureSuwayomiStore(context)
        val prefs = Preferences(context)
        val repo = MangaRepository(context, db.manga(), db.library(), store, prefs, scope)

        val fetchPagesHits = AtomicInteger(0)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/graphql") {
                    val body = JSONObject(request.body.readUtf8())
                    val query = body.getString("query")
                    return when {
                        query.contains("aboutServer") -> MockResponse()
                            .setHeader("Content-Type", "application/json")
                            .setBody("""{"data":{"aboutServer":{"name":"Suwayomi","version":"2.4"}}}""")
                        query.contains("FetchChapterPages") -> {
                            fetchPagesHits.incrementAndGet()
                            MockResponse()
                                .setHeader("Content-Type", "application/json")
                                .setBody("""{"data":{"fetchChapterPages":{"pages":["/api/v1/chapter/900/page/0","/api/v1/chapter/900/page/1"]}}}""")
                        }
                        else -> MockResponse().setResponseCode(400)
                    }
                }
                if (request.path == "/api/v1/chapter/900/page/0") {
                    return MockResponse().setHeader("Content-Type", "image/jpeg").setBody("fake-image-bytes")
                }
                return MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val base = server.url("/").toString().trimEnd('/')
            val conn = SuwayomiConnection(
                endpoint = base,
                authMode = SuwayomiAuthMode.NONE,
                allowHttp = true,
                id = "suw-perf-test",
            )
            store.setInMemoryForTest(conn)
            val sid = mangaSeriesId(conn.id, 9)
            val cid = mangaChapterId(conn.id, 900)
            val chapter = MangaChapterEntity(id = cid, seriesId = sid, remoteId = 900, name = "Ch. 1", chapterNumber = 1f)

            // First resolve hits network; second resolve hits in-memory URL cache (0 extra network calls).
            val first = repo.resolveChapterPages(chapter) as MangaPageSource.Remote
            val second = repo.resolveChapterPages(chapter) as MangaPageSource.Remote
            assertEquals(2, first.urls.size)
            assertEquals(first.urls, second.urls)
            assertEquals("Chapter page URLs should be cached across repeated resolves", 1, fetchPagesHits.get())

            // Invalidation forces fresh fetch on next resolve.
            repo.invalidateChapterPageUrls(chapter)
            repo.resolveChapterPages(chapter)
            assertEquals(2, fetchPagesHits.get())

            // Disk cache lookup detects downloaded remote page synchronously.
            assertNull(repo.cachedRemotePage(cid, 0))
            val downloaded = repo.loadRemotePageToCache(cid, 0, first.urls[0])
            assertTrue(downloaded.isFile && downloaded.length() > 0L)
            assertEquals(downloaded.path, repo.cachedRemotePage(cid, 0)?.path)
        } finally {
            server.shutdown()
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun `TrustedHttp baseClient permits high per-host concurrency for parallel page and cover loads`() {
        assertTrue(TrustedHttp.baseClient.dispatcher.maxRequestsPerHost >= 16)
        assertTrue(TrustedHttp.baseClient.dispatcher.maxRequests >= 64)
    }

    private fun createPdfWithOutlineAndLinks(): File {
        val file = temp.newFile("perf-outline-links.pdf")
        PDDocument().use { doc ->
            val p0 = PDPage(PDRectangle.LETTER)
            val p1 = PDPage(PDRectangle.LETTER)
            val p2 = PDPage(PDRectangle.LETTER)
            listOf(p0, p1, p2).forEach(doc::addPage)
            listOf(p0, p1, p2).forEachIndexed { idx, page ->
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Page ${idx + 1}")
                    cs.endText()
                }
            }
            p0.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(72f, 680f, 100f, 20f)
                action = PDActionGoTo().apply { destination = PDPageFitDestination().apply { page = p2 } }
            })
            p0.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(72f, 640f, 100f, 20f)
                action = PDActionURI().apply { uri = "https://example.org/p0" }
            })
            p2.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(72f, 680f, 100f, 20f)
                action = PDActionGoTo().apply { destination = PDPageFitDestination().apply { page = p0 } }
            })
            val outline = PDDocumentOutline()
            doc.documentCatalog.documentOutline = outline
            outline.addLast(PDOutlineItem().apply {
                title = "Intro"
                destination = PDPageFitDestination().apply { page = p0 }
            })
            outline.addLast(PDOutlineItem().apply {
                title = "Appendix"
                destination = PDPageFitDestination().apply { page = p2 }
            })
            doc.save(file)
        }
        return file
    }
}
