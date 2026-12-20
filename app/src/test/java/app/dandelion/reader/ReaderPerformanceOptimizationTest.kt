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

    @Test
    fun `PdfEngine 1_8-octave buckets tighten oversampling and support QHD single-pass rendering`() {
        assertTrue(PdfEngine.MAX_SINGLE_PASS_WIDTH >= 2048)
        assertTrue(PdfEngine.MAX_SINGLE_PASS_HEIGHT >= 3072)
        assertEquals(768, PdfEngine.TILE)
        for (requested in listOf(0.01f, 0.25f, 0.75f, 1f, 1.76f, 2.35f, 3.1f, 6f)) {
            val level = PdfEngine.levelForScale(requested)
            val actual = PdfEngine.scaleForLevel(level)
            assertTrue("actual $actual < requested $requested", actual >= requested - 1e-6f)
            assertTrue("oversampled too much: $requested -> $actual", actual < requested * 1.092f + 1e-6f)
        }
        assertTrue(PdfEngine.isAcceptableFullPageLevel(264, 264))
        assertTrue(PdfEngine.isAcceptableFullPageLevel(263, 264))
        assertTrue(PdfEngine.isAcceptableFullPageLevel(265, 264))
        assertTrue(PdfEngine.isAcceptableFullPageLevel(266, 264))
        assertFalse(PdfEngine.isAcceptableFullPageLevel(262, 264))
        assertFalse(PdfEngine.isAcceptableFullPageLevel(267, 264))
    }

    @Test
    fun `PdfEngine computeCacheBudgets never overflows 32-bit Int on largeHeap devices`() {
        val heapSizes = listOf(
            64L * 1024 * 1024,
            128L * 1024 * 1024,
            256L * 1024 * 1024,
            512L * 1024 * 1024,
            1024L * 1024 * 1024,
            4096L * 1024 * 1024,
            Long.MAX_VALUE,
        )
        for (heap in heapSizes) {
            val budgets = PdfEngine.computeCacheBudgets(heap)
            assertTrue("totalBytes must be > 0 for heap=$heap, got ${budgets.totalBytes}", budgets.totalBytes > 0)
            assertTrue("previewBytes must be > 0 for heap=$heap, got ${budgets.previewBytes}", budgets.previewBytes > 0)
            assertTrue("fullPageBytes must be > 0 for heap=$heap, got ${budgets.fullPageBytes}", budgets.fullPageBytes > 0)
            assertTrue("tileBytes must be > 0 for heap=$heap, got ${budgets.tileBytes}", budgets.tileBytes > 0)
            assertEquals(budgets.totalBytes, budgets.previewBytes + budgets.fullPageBytes + budgets.tileBytes)
        }
        val largeHeap = PdfEngine.computeCacheBudgets(512L * 1024 * 1024)
        assertEquals(160 * 1024 * 1024, largeHeap.totalBytes)
        assertEquals(16 * 1024 * 1024, largeHeap.previewBytes)
        assertEquals(88 * 1024 * 1024, largeHeap.fullPageBytes)
        assertEquals(56 * 1024 * 1024, largeHeap.tileBytes)
    }

    @Test
    fun `PdfRenderDiskCache round-trips lossless bitmaps, isolates crops, matches nearby levels, and prunes LRU`() {
        val cacheRoot = temp.newFolder("pdf-disk-cache")
        val pdfFile = temp.newFile("math-graphs.pdf").apply { writeBytes("%PDF-1.4\n1234567890".toByteArray()) }
        val cache = PdfRenderDiskCache(cacheRoot, maxBytes = 64 * 1024)
        val handle = cache.openDocument(pdfFile)

        // Create a crisp synthetic math/graph bitmap with dark ink and colored curve.
        val bmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        for (x in 10 until 110) bmp.setPixel(x, 80, Color.BLACK)
        for (y in 20 until 140) bmp.setPixel(60, y, Color.rgb(30, 90, 200))

        val key = RenderKey(page = 2, level = 264, x = PdfEngine.FULL_PAGE_TILE, y = PdfEngine.FULL_PAGE_TILE)
        val uncropped = PageCrop()
        val cropped = PageCrop(left = 0.08f, top = 0.06f, right = 0.92f, bottom = 0.94f)
        val fileName = handle.fileNameFor(key, uncropped)!!
        assertTrue(handle.storeBitmap(fileName, bmp))

        // Re-open handle to simulate cold process restart and verify in-memory index discovers it.
        val reopened = cache.openDocument(pdfFile)
        val exactMatch = reopened.findBestCached(key, uncropped)
        assertNotNull(exactMatch)
        assertEquals(key, exactMatch!!.first)

        // ±1 level tolerance catches minor display-cutout / inset shifts without re-rendering.
        val nearMatch = reopened.findBestCached(key.copy(level = 265), uncropped)
        assertNotNull(nearMatch)
        assertEquals(key, nearMatch!!.first)

        // Cropped lookup must NOT collide with uncropped bitmap.
        assertNull(reopened.findBestCached(key, cropped))

        // Verify pixel-perfect lossless fidelity (critical for math symbols & Dark mode inversion).
        val loaded = reopened.loadBitmap(exactMatch.second)
        assertNotNull(loaded)
        assertEquals(120, loaded!!.width)
        assertEquals(160, loaded.height)
        assertEquals(Color.BLACK, loaded.getPixel(50, 80))
        assertEquals(Color.rgb(30, 90, 200), loaded.getPixel(60, 40))

        // TOC persistence round-trip survives RAM cache clear.
        val toc = listOf(TocEntry("1. Differential Equations", 0, 0), TocEntry("1.1 Phase Plots", 2, 1))
        reopened.writeToc(toc)
        assertEquals(toc, reopened.readToc())

        // Modifying the PDF file invalidates stale cache directory automatically on next open.
        pdfFile.writeBytes("%PDF-1.4\nupdated-content-longer-length".toByteArray())
        val updatedHandle = cache.openDocument(pdfFile)
        assertNull(updatedHandle.findBestCached(key, uncropped))
        assertNull(updatedHandle.readToc())

        // LRU pruning enforces maxBytes on PNGs while retaining toc.json.
        val smallCache = PdfRenderDiskCache(temp.newFolder("pdf-disk-lru"), maxBytes = 1024)
        val h2 = smallCache.openDocument(pdfFile)
        h2.writeToc(toc)
        for (p in 0 until 8) {
            val b = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
            for (y in 0 until 80) for (x in 0 until 80) {
                b.setPixel(x, y, Color.rgb((x * 7 + p * 31) and 0xFF, (y * 11) and 0xFF, ((x xor y) * 5) and 0xFF))
            }
            val fn = h2.fileNameFor(RenderKey(p), PageCrop())!!
            assertTrue(h2.storeBitmap(fn, b))
            File(h2.docDir, fn).setLastModified(1_000_000L + p * 1000L)
            b.recycle()
        }
        smallCache.pruneNow()
        val remainingPngBytes = h2.docDir.listFiles()?.filter { it.name.endsWith(".png") }?.sumOf { it.length() } ?: 0L
        assertTrue("Expected PNGs pruned below cap, got $remainingPngBytes", remainingPngBytes <= 1024L)
        assertEquals("TOC cache should survive PNG LRU pruning", toc, h2.readToc())
        bmp.recycle()
    }

    @Test
    fun `PdfDocumentTools readOutline uses persistent disk TOC cache to skip PDFBox on reopen`() {
        val file = createPdfWithOutlineAndLinks()
        val cache = PdfRenderDiskCache(temp.newFolder("pdf-toc-disk"))
        val handle = cache.openDocument(file)

        // First call parses via PDFBox and populates both RAM and disk TOC cache.
        val first = PdfDocumentTools.readOutline(file, pageCount = 3, context = context, diskHandle = handle)
        assertEquals(2, first.size)
        assertEquals(first, handle.readToc())

        // Clear RAM caches to simulate cold app start; second call hydrates from disk TOC cache.
        PdfDocumentTools.clearSearchCaches()
        assertNull(PdfDocumentTools.cachedOutline(file))
        val second = PdfDocumentTools.readOutline(file, pageCount = 3, context = context, diskHandle = handle)
        assertEquals(first, second)
        assertEquals(first, PdfDocumentTools.cachedOutline(file))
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
