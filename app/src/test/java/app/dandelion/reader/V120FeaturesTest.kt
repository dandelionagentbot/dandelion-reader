package app.dandelion.reader

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.network.Connection
import app.dandelion.reader.network.OpdsClient
import app.dandelion.reader.network.TrustedHttp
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class V120FeaturesTest {
    @get:Rule val temp = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        PdfDocumentTools.ensureInitialized(context)
        PdfDocumentTools.clearSearchCaches()
    }

    private fun applyColorMatrix(matrix: FloatArray, r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        val nr = (matrix[0] * r + matrix[1] * g + matrix[2] * b + matrix[4]).coerceIn(0f, 255f)
        val ng = (matrix[5] * r + matrix[6] * g + matrix[7] * b + matrix[9]).coerceIn(0f, 255f)
        val nb = (matrix[10] * r + matrix[11] * g + matrix[12] * b + matrix[14]).coerceIn(0f, 255f)
        return Triple(nr, ng, nb)
    }

    @Test fun `PageThemeFilter maps dark and night modes with hue preservation`() {
        assertNull(PageThemeFilter.colorMatrix(PageTheme.ORIGINAL))
        assertEquals(Color.WHITE, PageThemeFilter.pageFillColor(PageTheme.ORIGINAL))

        val sepia = PageThemeFilter.colorMatrix(PageTheme.SEPIA)!!
        val (sr, sg, sb) = applyColorMatrix(sepia, 255f, 255f, 255f)
        assertTrue("Sepia should warm white paper (R > G > B)", sr > sg && sg > sb)

        val dark = PageThemeFilter.colorMatrix(PageTheme.DARK)!!
        val (dwR, dwG, dwB) = applyColorMatrix(dark, 255f, 255f, 255f)
        assertEquals(20f, dwR, 1f)
        assertEquals(24f, dwG, 1f)
        assertEquals(26f, dwB, 1f)

        val (dbR, dbG, dbB) = applyColorMatrix(dark, 0f, 0f, 0f)
        assertEquals(228f, dbR, 1f)
        assertEquals(230f, dbG, 1f)
        assertEquals(223f, dbB, 1f)

        // Pure blue link text must remain blue-dominant (not invert to yellow).
        val (blueR, blueG, blueB) = applyColorMatrix(dark, 0f, 0f, 255f)
        assertTrue("Hue-preserving inversion must keep blue dominant", blueB > blueR && blueB > blueG)

        val night = PageThemeFilter.colorMatrix(PageTheme.NIGHT)!!
        val (nwR, nwG, nwB) = applyColorMatrix(night, 255f, 255f, 255f)
        assertEquals(10f, nwR, 1f)
        assertEquals(11f, nwG, 1f)
        assertEquals(12f, nwB, 1f)
        val (nbR, nbG, nbB) = applyColorMatrix(night, 0f, 0f, 0f)
        assertTrue("Night text should be warm low-blue amber", nbR > nbG && nbG > nbB)
    }

    @Test fun `PdfDocumentTools extracts internal and safe external links and rejects unsafe schemes`() {
        val file = createPdfWithLinks()
        val links = PdfDocumentTools.readLinks(file, pageIndex = 0, pageSize = PageSize(612f, 792f), pageCount = 3)
        assertEquals(2, links.size)

        val internal = links.firstOrNull { it.target is PdfLinkTarget.InternalPage }
        assertNotNull(internal)
        assertEquals(2, (internal!!.target as PdfLinkTarget.InternalPage).page)
        assertTrue(internal.bounds.width() > 50f && internal.bounds.height() > 10f)

        val external = links.firstOrNull { it.target is PdfLinkTarget.ExternalUri }
        assertNotNull(external)
        assertEquals("https://example.org/docs", (external!!.target as PdfLinkTarget.ExternalUri).uri)

        assertTrue(isSafeExternalLinkUri("https://example.org"))
        assertTrue(isSafeExternalLinkUri("mailto:reader@example.org"))
        assertFalse(isSafeExternalLinkUri("javascript:alert(1)"))
        assertFalse(isSafeExternalLinkUri("file:///etc/passwd"))
    }

    @Test fun `PdfDocumentTools two-phase search works across cold and cached queries`() = runBlocking {
        val file = createPdfWithLinks()
        val pages = List(3) { PageSize(612f, 792f) }

        val first = PdfDocumentTools.searchText(file, pages, "chapter")
        assertEquals(2, first.size)
        assertEquals(listOf(0, 2), first.map { it.page })

        // Second search reuses the plain-text cache and still returns accurate bounds.
        val second = PdfDocumentTools.searchText(file, pages, "reference")
        assertEquals(1, second.size)
        assertEquals(1, second[0].page)
        assertTrue(second[0].bounds.isNotEmpty())
    }

    @Test fun `PdfCacheCodec round-trips page sizes and crop bounds safely`() {
        val pages = listOf(PageSize(612f, 792f), PageSize(842f, 595f), PageSize(600f, 900f))
        val encodedPages = PdfCacheCodec.encodePageSizes(pages)
        assertEquals(pages, PdfCacheCodec.decodePageSizes(encodedPages, 3))
        assertNull(PdfCacheCodec.decodePageSizes(encodedPages, 2))
        assertNull(PdfCacheCodec.decodePageSizes("not-json", 3))

        val crops = mapOf(
            0 to PageCrop(0.1f, 0.08f, 0.9f, 0.92f),
            1 to PageCrop(),
        )
        val encodedCrops = PdfCacheCodec.encodeCrops(crops)
        val decodedCrops = PdfCacheCodec.decodeCrops(encodedCrops)
        assertEquals(2, decodedCrops.size)
        assertEquals(0.1f, decodedCrops[0]!!.left, 0.001f)
        assertEquals(0.92f, decodedCrops[0]!!.bottom, 0.001f)
        assertFalse(decodedCrops[1]!!.isCropped)
    }

    @Test fun `summarizeReadingHistory computes totals, streak, and 7-day buckets`() {
        val today = LocalDate.of(2026, 12, 16)
        val sessions = listOf(
            ReadingSessionEntity(1, "b1", "Book One", 1000L, 2000L, 30 * 60_000L, 12, 0, 11, "2026-12-16"),
            ReadingSessionEntity(2, "b2", "Book Two", 3000L, 4000L, 45 * 60_000L, 20, 5, 24, "2026-12-15"),
            ReadingSessionEntity(3, "b1", "Book One", 5000L, 6000L, 15 * 60_000L, 8, 12, 19, "2026-12-14"),
            // Gap on Dec 13 -> streak must be 3 days (Dec 16, 15, 14).
            ReadingSessionEntity(4, "b1", "Book One", 7000L, 8000L, 60 * 60_000L, 30, 0, 29, "2026-12-12"),
        )
        val summary = summarizeReadingHistory(sessions, today = today)
        assertEquals(150 * 60_000L, summary.totalDurationMs)
        assertEquals(150 * 60_000L, summary.weekDurationMs)
        assertEquals(70, summary.totalPagesRead)
        assertEquals(3, summary.streakDays)
        assertEquals(7, summary.daily.size)
        assertEquals("2026-12-16", summary.daily.last().dayKey)
        assertEquals(30 * 60_000L, summary.daily.last().durationMs)
        assertEquals(listOf(4L, 3L, 2L, 1L), summary.recentSessions.map { it.id })

        assertEquals("0m", formatReadingDuration(0L))
        assertEquals("<1m", formatReadingDuration(25_000L))
        assertEquals("45m", formatReadingDuration(45 * 60_000L))
        assertEquals("2h", formatReadingDuration(120 * 60_000L))
        assertEquals("2h 15m", formatReadingDuration(135 * 60_000L))
    }

    @Test fun `Room MIGRATION_1_2 preserves existing books and enables caches and sessions`() = runBlocking {
        val dbName = "migration-1-2-test.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create an authentic v1 database manually before opening with Room v2 + MIGRATION_1_2.
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { raw ->
            raw.version = 1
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
                INSERT INTO `books` VALUES (
                    'b1', 'server-a', 'r1', 'Migrated Book', '["Author"]', '', '[]', '',
                    NULL, NULL, 'https://example/1.pdf', 1000, 'rev1', 'migrated book', 100, 1
                )
                """.trimIndent(),
            )
        }

        val db = Room.databaseBuilder(context, LibraryDatabase::class.java, dbName)
            .addMigrations(
                LibraryDatabase.MIGRATION_1_2,
                LibraryDatabase.MIGRATION_2_3,
                LibraryDatabase.MIGRATION_3_4,
                LibraryDatabase.MIGRATION_4_5,
                LibraryDatabase.MIGRATION_5_6,
                LibraryDatabase.MIGRATION_6_7,
                LibraryDatabase.MIGRATION_7_8,
                LibraryDatabase.MIGRATION_8_9,
                LibraryDatabase.MIGRATION_9_10,
                LibraryDatabase.MIGRATION_10_11,
                LibraryDatabase.MIGRATION_11_12,
                LibraryDatabase.MIGRATION_12_13,
            )
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.library()
            assertEquals("Migrated Book", dao.book("b1")?.title)

            // Local PDFs are visible both standalone and alongside any active server.
            val localBook = BookEntity(
                id = "local:abc",
                libraryKey = LOCAL_LIBRARY_KEY,
                remoteId = "local:abc",
                title = "Device Notes",
                authors = emptyList(),
                pdfBytes = 500,
                available = true,
            )
            dao.upsertBooks(listOf(localBook))
            assertEquals(listOf("local:abc"), dao.observeLocalBooks().first().map { it.book.id })
            assertEquals(setOf("b1", "local:abc"), dao.observeBooks("server-a").first().map { it.book.id }.toSet())

            // New tables work cleanly after migration.
            dao.putPageCache(PdfPageCacheEntity("b1", 1000L, 2000L, 2, PdfCacheCodec.encodePageSizes(listOf(PageSize(600f, 800f), PageSize(600f, 800f)))))
            assertEquals(2, dao.pageCache("b1")?.pageCount)

            dao.putCropCache(PdfCropCacheEntity("b1", 1000L, 2000L, PdfCacheCodec.encodeCrops(mapOf(0 to PageCrop(0.1f, 0.1f, 0.9f, 0.9f)))))
            assertTrue(PdfCacheCodec.decodeCrops(dao.cropCache("b1")!!.cropsJson)[0]!!.isCropped)

            val sid = dao.upsertSession(ReadingSessionEntity(0, "b1", "Migrated Book", 100L, 200L, 60_000L, 3, 0, 2, "2026-12-16"))
            assertTrue(sid > 0L)
            assertEquals(1, dao.allSessions().size)
        } finally {
            db.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test fun `OpdsClient synchronizeIncremental honors 304 Not Modified with ETag`() = runBlocking {
        val server = MockWebServer()
        var requests = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests++
                if (request.path == "/opds" && request.getHeader("If-None-Match") == "\"etag-42\"") {
                    return MockResponse().setResponseCode(304)
                }
                return when (request.path) {
                    "/opds" -> MockResponse()
                        .setHeader("Content-Type", "application/atom+xml")
                        .setHeader("ETag", "\"etag-42\"")
                        .setBody(OpdsParserTest.fixture("books-next.xml"))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val connection = Connection(server.url("/opds").toString(), "user", "pass", allowHttp = true)
            val client = OpdsClient(TrustedHttp(connection))

            var firstBatches = 0
            val first = client.synchronizeIncremental(1L, validator = null) { firstBatches += it.size }
            assertFalse(first.notModified)
            assertEquals("\"etag-42\"", first.validator?.etag)
            assertEquals(1, firstBatches)
            assertEquals(1, requests)

            var secondBatches = 0
            val second = client.synchronizeIncremental(2L, validator = first.validator) { secondBatches += it.size }
            assertTrue(second.notModified)
            assertEquals(0, secondBatches)
            assertEquals(2, requests)

            val encoded = Preferences.encodeValidators(mapOf("k1" to SyncValidator("\"etag-42\"", "Wed, 16 Dec 2026 10:00:00 GMT")))
            val decoded = Preferences.decodeValidators(encoded)
            assertEquals("\"etag-42\"", decoded["k1"]?.etag)
            assertEquals("Wed, 16 Dec 2026 10:00:00 GMT", decoded["k1"]?.lastModified)
        } finally {
            server.shutdown()
        }
    }

    private fun createPdfWithLinks(): File {
        val file = temp.newFile("links-and-search.pdf")
        PDDocument().use { doc ->
            val p0 = PDPage(PDRectangle.LETTER)
            val p1 = PDPage(PDRectangle.LETTER)
            val p2 = PDPage(PDRectangle.LETTER)
            listOf(p0, p1, p2).forEach(doc::addPage)

            val lines = listOf(
                "Chapter One intro link page",
                "Middle reference appendix notes",
                "Chapter Two destination page",
            )
            listOf(p0, p1, p2).forEachIndexed { idx, page ->
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText(lines[idx])
                    cs.endText()
                }
            }

            // Internal GoTo link on page 0 -> page 2
            p0.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(72f, 690f, 120f, 20f)
                action = PDActionGoTo().apply {
                    destination = PDPageFitDestination().apply { page = p2 }
                }
            })
            // Safe external HTTPS link on page 0
            p0.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(72f, 640f, 150f, 20f)
                action = PDActionURI().apply { uri = "https://example.org/docs" }
            })
            // Unsafe javascript: link on page 0 (must be filtered out)
            p0.annotations.add(PDAnnotationLink().apply {
                rectangle = PDRectangle(72f, 590f, 100f, 20f)
                action = PDActionURI().apply { uri = "javascript:alert(1)" }
            })

            doc.save(file)
        }
        return file
    }
}
