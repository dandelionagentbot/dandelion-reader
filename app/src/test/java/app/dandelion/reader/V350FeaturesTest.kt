package app.dandelion.reader

import android.app.Application
import android.content.Context
import android.view.View
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.reader.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class V350FeaturesTest {
    @get:Rule val temp = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: LibraryDatabase

    @Before fun setUp() {
        PdfDocumentTools.ensureInitialized(context)
        context.deleteDatabase("v350-test.db")
        database = Room.databaseBuilder(context, LibraryDatabase::class.java, "v350-test.db")
            .allowMainThreadQueries()
            .build()
    }

    @After fun tearDown() {
        database.close()
        context.deleteDatabase("v350-test.db")
    }

    // -------------------------------------------------------------------------
    // 1. PDF Highlighting: storage, colors, HSV math, preferences
    // -------------------------------------------------------------------------

    @Test fun `pdf highlights persist across database reopen and support recolor and delete`() = runBlocking {
        val dao = database.library()
        val rects = listOf(HighlightRect(0.10f, 0.20f, 0.85f, 0.24f), HighlightRect(0.10f, 0.25f, 0.55f, 0.29f))
        val h1 = PdfHighlightEntity(
            id = "hl-1",
            bookId = "book-1",
            page = 2,
            colorArgb = PdfHighlightColors.PRESETS[0].argb,
            text = "Important theorem statement",
            rectsJson = PdfHighlightCodec.encodeRects(rects),
            createdAt = 1000L,
        )
        val h2 = PdfHighlightEntity(
            id = "hl-2",
            bookId = "book-1",
            page = 0,
            colorArgb = PdfHighlightColors.PRESETS[2].argb,
            text = "Abstract insight",
            rectsJson = PdfHighlightCodec.encodeRects(listOf(HighlightRect(0.15f, 0.12f, 0.72f, 0.16f))),
            createdAt = 2000L,
        )
        dao.putHighlight(h1)
        dao.putHighlight(h2)
        dao.updateHighlightColor("hl-1", PdfHighlightColors.PRESETS[3].argb)

        database.close()
        database = Room.databaseBuilder(context, LibraryDatabase::class.java, "v350-test.db")
            .allowMainThreadQueries()
            .build()

        val loaded = database.library().highlights("book-1")
        assertEquals(2, loaded.size)
        // Ordered by page ASC
        assertEquals("hl-2", loaded[0].id)
        assertEquals("hl-1", loaded[1].id)
        assertEquals(PdfHighlightColors.PRESETS[3].argb, loaded[1].colorArgb)
        val decodedRects = PdfHighlightCodec.decodeRects(loaded[1].rectsJson)
        assertEquals(2, decodedRects.size)
        assertEquals(0.10f, decodedRects[0].left, 0.001f)
        assertEquals(0.85f, decodedRects[0].right, 0.001f)

        database.library().deleteHighlight("hl-2")
        assertEquals(listOf("hl-1"), database.library().highlights("book-1").map { it.id })

        database.library().deleteHighlightsForBook("book-1")
        assertTrue(database.library().highlights("book-1").isEmpty())
    }

    @Test fun `pdf highlight comments persist across reopen, update, clear, and Room v8 to v9 migration`() = runBlocking {
        // 1. Direct comment creation, update, and clear on v9 database
        val dao = database.library()
        val entity = PdfHighlightEntity(
            id = "hl-note-1",
            bookId = "book-notes",
            page = 1,
            colorArgb = PdfHighlightColors.PRESETS[0].argb,
            text = "Key hypothesis about column splits",
            comment = "Compare against baseline reading speed in section 4.",
            rectsJson = PdfHighlightCodec.encodeRects(listOf(HighlightRect(0.10f, 0.20f, 0.80f, 0.24f))),
            createdAt = 5000L,
        )
        dao.putHighlight(entity)
        assertEquals("Compare against baseline reading speed in section 4.", dao.highlights("book-notes").single().comment)

        dao.updateHighlightComment("hl-note-1", "Updated reflection after second read.")
        assertEquals("Updated reflection after second read.", dao.highlights("book-notes").single().comment)

        dao.updateHighlightComment("hl-note-1", "")
        assertEquals("", dao.highlights("book-notes").single().comment)

        // 2. Real SQLite v8 -> v9 migration preserves existing highlights with empty default comment
        val migName = "v8-to-v9-mig.db"
        context.deleteDatabase(migName)
        val dbPath = context.getDatabasePath(migName)
        dbPath.parentFile?.mkdirs()
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbPath, null).use { raw ->
            raw.version = 8
            raw.execSQL("CREATE TABLE `books` (`id` TEXT NOT NULL, `libraryKey` TEXT NOT NULL, `remoteId` TEXT NOT NULL, `title` TEXT NOT NULL, `authors` TEXT NOT NULL, `description` TEXT NOT NULL, `tags` TEXT NOT NULL, `series` TEXT NOT NULL, `coverUrl` TEXT, `coverPath` TEXT, `pdfUrl` TEXT, `pdfBytes` INTEGER NOT NULL, `revision` TEXT NOT NULL, `searchText` TEXT NOT NULL, `seenAt` INTEGER NOT NULL, `available` INTEGER NOT NULL, `publishedAt` INTEGER NOT NULL, `language` TEXT NOT NULL, `publisher` TEXT NOT NULL, `isbn` TEXT NOT NULL, `formats` TEXT NOT NULL, `epubUrl` TEXT, `epubBytes` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            raw.execSQL("CREATE INDEX `index_books_libraryKey` ON `books` (`libraryKey`)")
            raw.execSQL("CREATE TABLE `progress` (`bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `offset` REAL NOT NULL, `mode` TEXT NOT NULL, `started` INTEGER NOT NULL, `finished` INTEGER NOT NULL, `lastRead` INTEGER NOT NULL, PRIMARY KEY(`bookId`))")
            raw.execSQL("CREATE TABLE `downloads` (`bookId` TEXT NOT NULL, `state` TEXT NOT NULL, `bytes` INTEGER NOT NULL, `total` INTEGER NOT NULL, `path` TEXT, `error` TEXT, PRIMARY KEY(`bookId`))")
            raw.execSQL("CREATE TABLE `reading_sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `bookId` TEXT NOT NULL, `bookTitle` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `pagesRead` INTEGER NOT NULL, `startPage` INTEGER NOT NULL, `endPage` INTEGER NOT NULL, `dayKey` TEXT NOT NULL)")
            raw.execSQL("CREATE INDEX `index_reading_sessions_bookId` ON `reading_sessions` (`bookId`)")
            raw.execSQL("CREATE INDEX `index_reading_sessions_endedAt` ON `reading_sessions` (`endedAt`)")
            raw.execSQL("CREATE INDEX `index_reading_sessions_dayKey` ON `reading_sessions` (`dayKey`)")
            raw.execSQL("CREATE TABLE `pdf_page_cache` (`bookId` TEXT NOT NULL, `fileLength` INTEGER NOT NULL, `lastModified` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `dimensionsJson` TEXT NOT NULL, PRIMARY KEY(`bookId`))")
            raw.execSQL("CREATE TABLE `pdf_crop_cache` (`bookId` TEXT NOT NULL, `fileLength` INTEGER NOT NULL, `lastModified` INTEGER NOT NULL, `cropsJson` TEXT NOT NULL, PRIMARY KEY(`bookId`))")
            raw.execSQL("CREATE TABLE `pdf_bookmarks` (`bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `label` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`bookId`, `page`))")
            raw.execSQL("CREATE INDEX `index_pdf_bookmarks_bookId` ON `pdf_bookmarks` (`bookId`)")
            raw.execSQL("CREATE TABLE `pdf_highlights` (`id` TEXT NOT NULL, `bookId` TEXT NOT NULL, `page` INTEGER NOT NULL, `colorArgb` INTEGER NOT NULL, `text` TEXT NOT NULL, `rectsJson` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            raw.execSQL("CREATE INDEX `index_pdf_highlights_bookId` ON `pdf_highlights` (`bookId`)")
            raw.execSQL("CREATE INDEX `index_pdf_highlights_bookId_page` ON `pdf_highlights` (`bookId`, `page`)")
            raw.execSQL("CREATE TABLE `manga_categories` (`serverId` TEXT NOT NULL, `id` INTEGER NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL, `hidden` INTEGER NOT NULL, PRIMARY KEY(`serverId`, `id`))")
            raw.execSQL("CREATE INDEX `index_manga_categories_serverId` ON `manga_categories` (`serverId`)")
            raw.execSQL("CREATE TABLE `manga_series` (`id` TEXT NOT NULL, `serverId` TEXT NOT NULL, `remoteId` INTEGER NOT NULL, `title` TEXT NOT NULL, `author` TEXT NOT NULL, `artist` TEXT NOT NULL, `description` TEXT NOT NULL, `status` TEXT NOT NULL, `genresJson` TEXT NOT NULL, `sourceId` TEXT NOT NULL, `sourceName` TEXT NOT NULL, `thumbnailUrl` TEXT, `coverPath` TEXT, `inLibrary` INTEGER NOT NULL, `unreadCount` INTEGER NOT NULL, `downloadedCount` INTEGER NOT NULL, `totalChapters` INTEGER NOT NULL, `lastReadAt` INTEGER NOT NULL, `latestChapterAt` INTEGER NOT NULL, `preferredReaderMode` TEXT, `searchText` TEXT NOT NULL, PRIMARY KEY(`id`))")
            raw.execSQL("CREATE INDEX `index_manga_series_serverId` ON `manga_series` (`serverId`)")
            raw.execSQL("CREATE INDEX `index_manga_series_inLibrary` ON `manga_series` (`inLibrary`)")
            raw.execSQL("CREATE INDEX `index_manga_series_lastReadAt` ON `manga_series` (`lastReadAt`)")
            raw.execSQL("CREATE INDEX `index_manga_series_latestChapterAt` ON `manga_series` (`latestChapterAt`)")
            raw.execSQL("CREATE TABLE `manga_category_cross_ref` (`seriesId` TEXT NOT NULL, `categoryId` INTEGER NOT NULL, PRIMARY KEY(`seriesId`, `categoryId`))")
            raw.execSQL("CREATE INDEX `index_manga_category_cross_ref_seriesId` ON `manga_category_cross_ref` (`seriesId`)")
            raw.execSQL("CREATE INDEX `index_manga_category_cross_ref_categoryId` ON `manga_category_cross_ref` (`categoryId`)")
            raw.execSQL("CREATE TABLE `manga_chapters` (`id` TEXT NOT NULL, `seriesId` TEXT NOT NULL, `remoteId` INTEGER NOT NULL, `name` TEXT NOT NULL, `chapterNumber` REAL NOT NULL, `scanlator` TEXT NOT NULL, `uploadDate` INTEGER NOT NULL, `fetchedAt` INTEGER NOT NULL, `pageCount` INTEGER NOT NULL, `isRead` INTEGER NOT NULL, `isBookmarked` INTEGER NOT NULL, `lastPageRead` INTEGER NOT NULL, `lastReadAt` INTEGER NOT NULL, `localState` TEXT NOT NULL, `localPath` TEXT, `localBytes` INTEGER NOT NULL, `serverDownloaded` INTEGER NOT NULL, `sourceOrder` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            raw.execSQL("CREATE INDEX `index_manga_chapters_seriesId` ON `manga_chapters` (`seriesId`)")
            raw.execSQL("CREATE INDEX `index_manga_chapters_fetchedAt` ON `manga_chapters` (`fetchedAt`)")
            raw.execSQL("CREATE INDEX `index_manga_chapters_localState` ON `manga_chapters` (`localState`)")
            raw.execSQL("CREATE INDEX `index_manga_chapters_isBookmarked` ON `manga_chapters` (`isBookmarked`)")
            raw.execSQL("CREATE INDEX `index_manga_chapters_serverDownloaded` ON `manga_chapters` (`serverDownloaded`)")
            raw.execSQL("CREATE TABLE `pending_manga_sync` (`chapterId` TEXT NOT NULL, `serverId` TEXT NOT NULL, `remoteChapterId` INTEGER NOT NULL, `isRead` INTEGER, `lastPageRead` INTEGER, `isBookmarked` INTEGER, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`chapterId`))")
            raw.execSQL("CREATE INDEX `index_pending_manga_sync_serverId` ON `pending_manga_sync` (`serverId`)")
            raw.execSQL("INSERT INTO `pdf_highlights` VALUES ('legacy-hl', 'b1', 0, -3407872, 'Legacy passage', '[[0.1,0.2,0.5,0.25]]', 1234)")
        }
        val migrated = Room.databaseBuilder(context, LibraryDatabase::class.java, migName)
            .addMigrations(LibraryDatabase.MIGRATION_8_9, LibraryDatabase.MIGRATION_9_10, LibraryDatabase.MIGRATION_10_11, LibraryDatabase.MIGRATION_11_12, LibraryDatabase.MIGRATION_12_13)
            .allowMainThreadQueries()
            .build()
        try {
            val loaded = migrated.library().highlights("b1")
            assertEquals(1, loaded.size)
            assertEquals("Legacy passage", loaded[0].text)
            assertEquals("", loaded[0].comment)
            migrated.library().updateHighlightComment("legacy-hl", "Added after v9 upgrade")
            assertEquals("Added after v9 upgrade", migrated.library().highlights("b1").single().comment)
        } finally {
            migrated.close()
            context.deleteDatabase(migName)
        }
    }

    @Test fun `highlighter colors provide 6 distinct presets and accurate HSV round trip`() {
        assertEquals(6, PdfHighlightColors.PRESETS.size)
        assertEquals(6, PdfHighlightColors.PRESETS.map { it.argb }.toSet().size)
        for (preset in PdfHighlightColors.PRESETS) {
            val (h, s, v) = PdfHighlightColors.argbToHsv(preset.argb)
            val roundTrip = PdfHighlightColors.hsvToArgb(h, s, v)
            val dr = kotlin.math.abs(((preset.argb ushr 16) and 0xFF) - ((roundTrip ushr 16) and 0xFF))
            val dg = kotlin.math.abs(((preset.argb ushr 8) and 0xFF) - ((roundTrip ushr 8) and 0xFF))
            val db = kotlin.math.abs((preset.argb and 0xFF) - (roundTrip and 0xFF))
            assertTrue("HSV round trip drifted for ${preset.nameEn}", dr <= 2 && dg <= 2 && db <= 2)

            val hex = PdfHighlightColors.toHexRgb(preset.argb)
            assertEquals(preset.argb, PdfHighlightColors.parseHexRgb(hex))
        }
        val custom = PdfHighlightColors.hsvToArgb(195f, 0.68f, 0.92f)
        assertFalse(PdfHighlightColors.isPreset(custom))
        assertEquals(0xFF, (custom ushr 24) and 0xFF)
    }

    @Test fun `highlighter color preference persists in DataStore`() = runBlocking {
        val prefs = Preferences(context)
        val customArgb = 0xFF22D3EE.toInt()
        prefs.pdfHighlightColor(customArgb)
        assertEquals(customArgb, prefs.values.first().pdfHighlightColor)
        prefs.pdfHighlightColor(PdfHighlightColors.DEFAULT_COLOR)
        assertEquals(PdfHighlightColors.DEFAULT_COLOR, prefs.values.first().pdfHighlightColor)
    }

    // -------------------------------------------------------------------------
    // 2. Paper-Reading Mode (4-part column split replacing Paged RTL)
    // -------------------------------------------------------------------------

    @Test fun `paper reading layout splits pages into 4 column-ordered parts with seam overlap`() {
        assertEquals(4, PaperReadingLayout.PARTS_PER_PAGE)
        assertEquals(24, PaperReadingLayout.virtualPageCount(6))
        assertEquals(0, PaperReadingLayout.virtualSlot(0, 0))
        assertEquals(3, PaperReadingLayout.virtualSlot(0, 3))
        assertEquals(4, PaperReadingLayout.virtualSlot(1, 0))
        assertEquals(2, PaperReadingLayout.pdfPageForSlot(10))
        assertEquals(2, PaperReadingLayout.partForSlot(10))

        val p0 = PageCrop().quadrant(0) // left column, top
        val p1 = PageCrop().quadrant(1) // left column, bottom
        val p2 = PageCrop().quadrant(2) // right column, top
        val p3 = PageCrop().quadrant(3) // right column, bottom

        // Parts 1 & 2 share the left half; parts 3 & 4 share the right half
        assertEquals(0f, p0.left, 0.0001f)
        assertEquals(0f, p1.left, 0.0001f)
        assertEquals(p0.right, p1.right, 0.0001f)
        assertEquals(1f, p2.right, 0.0001f)
        assertEquals(1f, p3.right, 0.0001f)
        assertEquals(p2.left, p3.left, 0.0001f)

        // Small overlap around vertical midline and column gutter prevents slicing lines
        assertTrue("Top and bottom halves should overlap slightly", p0.bottom > p1.top)
        assertTrue("Left and right columns should overlap slightly", p0.right > p2.left)

        // Composes inside cropped margins
        val marginCrop = PageCrop(0.10f, 0.10f, 0.90f, 0.90f)
        val q2 = marginCrop.quadrant(2) // right column, top inside cropped area
        assertTrue(q2.left >= 0.45f && q2.left <= 0.52f)
        assertEquals(0.90f, q2.right, 0.001f)
        assertEquals(0.10f, q2.top, 0.001f)

        // Point-to-quadrant mapping
        assertEquals(0, PaperReadingLayout.bestPartForNormalizedPoint(0.25f, 0.25f))
        assertEquals(1, PaperReadingLayout.bestPartForNormalizedPoint(0.25f, 0.75f))
        assertEquals(2, PaperReadingLayout.bestPartForNormalizedPoint(0.75f, 0.25f))
        assertEquals(3, PaperReadingLayout.bestPartForNormalizedPoint(0.75f, 0.75f))

        // Legacy BOOK_RTL migrates cleanly to BOOK
        assertEquals(ReadingMode.BOOK, ReadingMode.fromStored("BOOK_RTL"))
        assertEquals(ReadingMode.PAPER, ReadingMode.fromStored("PAPER"))
    }

    @Test fun `PdfReaderView steps through all 4 parts per page in Paper mode`() {
        val view = PdfReaderView(context).apply {
            measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 1080, 1920)
            bindGeometryForTest(List(3) { PageSize(612f, 792f) }, readingMode = ReadingMode.PAPER)
        }

        // Start at page 0 part 0
        assertEquals(0, view.position().page)
        assertEquals(0f, view.position().fraction, 0.001f)

        // Step through parts 1, 2, 3 of page 0, then part 0 of page 1
        view.stepForward()
        assertEquals(0, view.position().page)
        assertEquals(0.25f, view.position().fraction, 0.001f)

        view.stepForward()
        assertEquals(0, view.position().page)
        assertEquals(0.50f, view.position().fraction, 0.001f)

        view.stepForward()
        assertEquals(0, view.position().page)
        assertEquals(0.75f, view.position().fraction, 0.001f)

        view.stepForward()
        assertEquals(1, view.position().page)
        assertEquals(0f, view.position().fraction, 0.001f)

        view.stepBackward()
        assertEquals(0, view.position().page)
        assertEquals(0.75f, view.position().fraction, 0.001f)
    }

    // -------------------------------------------------------------------------
    // 3. Zotero-Style Local File Title Extraction
    // -------------------------------------------------------------------------

    @Test fun `LocalTitleExtractor prefers valid XMP and Info metadata and rejects authoring junk`() {
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:dc="http://purl.org/dc/elements/1.1/">
                  <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Attention Is All You Need &amp; Beyond</rdf:li></rdf:Alt></dc:title>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()
        assertEquals("Attention Is All You Need & Beyond", LocalTitleExtractor.extractXmpTitle(xmp))
        assertEquals(
            "Attention Is All You Need & Beyond",
            LocalTitleExtractor.resolvePdfTitle(
                xmpTitle = LocalTitleExtractor.extractXmpTitle(xmp),
                infoTitle = "Microsoft Word - paper_final.docx",
                firstPageSpans = emptyList(),
                fallbackFileName = "1706.03762.pdf",
            ),
        )

        // Reject common boilerplate / file path / extension metadata titles
        val junk = listOf(
            "Microsoft Word - thesis_draft_v3.docx",
            "Untitled",
            "PowerPoint Presentation",
            "C:\\Users\\alice\\Downloads\\paper.pdf",
            "/home/alice/notes.pdf",
            "2301.00001.pdf",
            "arXiv:2301.00001v2",
            "Slide 1",
            "Document1",
        )
        for (bad in junk) {
            assertNull("Expected '$bad' to be rejected as junk metadata", LocalTitleExtractor.cleanMetadataTitle(bad))
        }

        // Mojibake repair
        assertEquals("Prólogo de la ciencia", LocalTitleExtractor.cleanMetadataTitle("PrÃ³logo de la ciencia"))
    }

    @Test fun `PdfDocumentTools extracts Zotero-style title from first-page typography when metadata is missing or junk`() {
        // Case A: Academic paper with junk metadata ("Microsoft Word - paper.docx") and prominent 2-line title
        val paperPdf = temp.newFile("2401.09876.pdf")
        PDDocument().use { doc ->
            doc.documentInformation.title = "Microsoft Word - paper_v2.docx"
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 8f)
                cs.newLineAtOffset(72f, 755f)
                cs.showText("Published as a conference paper at ICLR 2026")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 18f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("Scalable Sparse Attention for Long-")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 18f)
                cs.newLineAtOffset(72f, 678f)
                cs.showText("context Scientific Reading")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 10f)
                cs.newLineAtOffset(72f, 642f)
                cs.showText("Jane Doe, John Smith — University of Nowhere")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 10f)
                cs.newLineAtOffset(72f, 600f)
                cs.showText("Abstract: We study efficient reading layouts for multi-column scientific manuscripts.")
                cs.endText()
            }
            doc.save(paperPdf)
        }
        val info = PdfDocumentTools.readInfo(paperPdf, context)
        assertEquals("Scalable Sparse Attention for Longcontext Scientific Reading", info.title)

        // Case B: PDF with valid XMP title takes precedence over filename
        val xmpPdf = temp.newFile("scan_9912.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val xmpBytes = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
                <x:xmpmeta xmlns:x="adobe:ns:meta/">
                  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                    <rdf:Description xmlns:dc="http://purl.org/dc/elements/1.1/">
                      <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Alpine Botany Monograph</rdf:li></rdf:Alt></dc:title>
                    </rdf:Description>
                  </rdf:RDF>
                </x:xmpmeta>
                <?xpacket end="w"?>""".trimIndent().toByteArray(Charsets.UTF_8)
            doc.documentCatalog.metadata = PDMetadata(doc).apply { importXMPMetadata(xmpBytes) }
            doc.save(xmpPdf)
        }
        assertEquals("Alpine Botany Monograph", PdfDocumentTools.readInfo(xmpPdf, context).title)

        // Case C: Blank scanned PDF (no metadata, no text) returns null so import falls back to filename
        val blankPdf = temp.newFile("My_Scanned_Notes.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            doc.save(blankPdf)
        }
        val blankInfo = PdfDocumentTools.readInfo(blankPdf, context)
        assertNull(blankInfo.title)
        assertEquals("My Scanned Notes", LocalTitleExtractor.cleanFileNameFallback(blankPdf.name))
    }
}
