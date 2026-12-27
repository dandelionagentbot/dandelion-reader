package app.dandelion.reader

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.data.*
import app.dandelion.reader.epub.EpubAnnotationExporter
import app.dandelion.reader.epub.EpubBook
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.translate.TranslationClient
import app.dandelion.reader.translate.TranslationLanguages
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class V3110FeaturesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context: Application get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
    }

    @After
    fun tearDown() {
        context.deleteDatabase("v3110-test.db")
        context.deleteDatabase("v3110-mig.db")
    }

    // -------------------------------------------------------------------------
    // Translation Client & Language Catalog
    // -------------------------------------------------------------------------

    @Test
    fun `translation client parses clients5 auto and explicit responses`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""[["Hola mundo","en"]]"""),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""["Bonjour le monde"]"""),
            )
            val base = server.url("/").toString().trimEnd('/')
            val client = TranslationClient(
                http = OkHttpClient(),
                clients5BaseUrl = "$base/clients5",
                gtxBaseUrl = "$base/gtx",
                myMemoryBaseUrl = "$base/mymemory",
            )

            val autoRes = client.translate("Hello world", "auto", "es").getOrThrow()
            assertEquals("Hola mundo", autoRes.translatedText)
            assertEquals("en", autoRes.detectedSourceCode)

            val explicitRes = client.translate("Hello world", "en", "fr").getOrThrow()
            assertEquals("Bonjour le monde", explicitRes.translatedText)
            assertEquals("en", explicitRes.detectedSourceCode)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `translation client falls back from clients5 to gtx and mymemory`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            // 1. Primary clients5 fails with 429 -> fallback to gtx succeeds
            server.enqueue(MockResponse().setResponseCode(429).setBody("Too Many Requests"))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""[[["La lectura silenciosa.","Quiet reading.",null,null,1]],null,"en"]"""),
            )
            val base = server.url("/").toString().trimEnd('/')
            val client = TranslationClient(
                http = OkHttpClient(),
                clients5BaseUrl = "$base/clients5",
                gtxBaseUrl = "$base/gtx",
                myMemoryBaseUrl = "$base/mymemory",
            )
            val gtxRes = client.translate("Quiet reading.", "auto", "es").getOrThrow()
            assertEquals("La lectura silenciosa.", gtxRes.translatedText)
            assertEquals("en", gtxRes.detectedSourceCode)

            // 2. Both Google endpoints fail -> fallback to MyMemory succeeds for explicit source
            server.enqueue(MockResponse().setResponseCode(503).setBody("Unavailable"))
            server.enqueue(MockResponse().setResponseCode(503).setBody("Unavailable"))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"responseStatus":200,"responseData":{"translatedText":"Buenos d\u00edas"}}"""),
            )
            val mmRes = client.translate("Good morning", "en", "es").getOrThrow()
            assertEquals("Buenos días", mmRes.translatedText)
            assertEquals("en", mmRes.detectedSourceCode)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `translation languages normalize defaults and support chunking`() {
        assertEquals("auto", TranslationLanguages.normalizeSource("invalid"))
        assertEquals("en", TranslationLanguages.normalizeSource("EN"))
        assertEquals("en", TranslationLanguages.normalizeTarget("unknown", AppLanguage.ENGLISH))
        assertEquals("es", TranslationLanguages.normalizeTarget("unknown", AppLanguage.SPANISH_ES))
        assertEquals("Detect language", TranslationLanguages.findByCode("auto")?.displayName(AppLanguage.ENGLISH))
        assertEquals("Detectar idioma", TranslationLanguages.findByCode("auto")?.displayName(AppLanguage.SPANISH_ES))

        val longText = (1..25).joinToString("\n\n") { "Paragraph $it: " + "dandelion ".repeat(30) }
        val chunks = TranslationClient.splitIntoChunks(longText, maxChars = 600)
        assertTrue("Expected multiple chunks for long input", chunks.size >= 4)
        assertTrue(chunks.all { it.length <= 600 })
    }

    // -------------------------------------------------------------------------
    // Drawing Codec, Colors & Preferences
    // -------------------------------------------------------------------------

    @Test
    fun `drawing codec encodes decodes simplifies and hit-tests strokes`() {
        val raw = listOf(
            DrawingPoint(0.10f, 0.20f),
            DrawingPoint(0.1002f, 0.2001f), // redundant near-duplicate
            DrawingPoint(0.30f, 0.20f),
            DrawingPoint(0.50f, 0.40f),
        )
        val json = DrawingCodec.encodePoints(raw)
        val decoded = DrawingCodec.decodePoints(json)
        assertEquals(3, decoded.size)
        assertEquals(0.10f, decoded.first().x, 0.001f)
        assertEquals(0.50f, decoded.last().x, 0.001f)

        // Point directly on first horizontal segment (0.20, 0.20)
        assertTrue(DrawingCodec.hitsStroke(decoded, 0.20f, 0.20f, 0.015f))
        // Point far away
        assertFalse(DrawingCodec.hitsStroke(decoded, 0.85f, 0.85f, 0.02f))

        // Dark charcoal ink adapts cleanly on dark pages
        val charcoal = DrawingColors.PRESETS.last().argb
        val darkDisplay = DrawingColors.displayColorForTheme(charcoal, darkPage = true)
        assertNotEquals(charcoal, darkDisplay)
        assertEquals(charcoal, DrawingColors.displayColorForTheme(charcoal, darkPage = false))
    }

    @Test
    fun `preferences persist drawing ink color width and translation languages`() = runBlocking {
        val prefs = Preferences(context)
        val customColor = DrawingColors.PRESETS[2].argb
        prefs.pdfDrawingColor(customColor)
        prefs.pdfDrawingStrokeWidth(DrawingColors.STROKE_PRESETS[2])
        prefs.translateSourceLang("fr")
        prefs.translateTargetLang("ja")

        val loaded = prefs.values.first()
        assertEquals(customColor, loaded.pdfDrawingColor)
        assertEquals(DrawingColors.STROKE_PRESETS[2], loaded.pdfDrawingStrokeWidth, 0.0001f)
        assertEquals("fr", loaded.translateSourceLang)
        assertEquals("ja", loaded.translateTargetLang)
    }

    // -------------------------------------------------------------------------
    // Room Database v10 -> v11 Migration & Drawing Persistence
    // -------------------------------------------------------------------------

    @Test
    fun `room database persists drawings and migrates cleanly from v10 to v11`() = runBlocking {
        // 1. Fresh DB CRUD persistence across close/reopen
        var db = Room.databaseBuilder(context, LibraryDatabase::class.java, "v3110-test.db")
            .allowMainThreadQueries()
            .build()
        val stroke = PdfDrawingEntity(
            id = "dr-1",
            bookId = "book-1",
            page = 2,
            colorArgb = DrawingColors.PRESETS[1].argb,
            strokeWidth = 0.005f,
            pointsJson = DrawingCodec.encodePoints(listOf(DrawingPoint(0.2f, 0.3f), DrawingPoint(0.6f, 0.7f))),
            anchorFraction = 0.42f,
            createdAt = 123456L,
        )
        db.library().putDrawing(stroke)
        db.close()

        db = Room.databaseBuilder(context, LibraryDatabase::class.java, "v3110-test.db")
            .allowMainThreadQueries()
            .build()
        val loaded = db.library().drawings("book-1")
        assertEquals(1, loaded.size)
        assertEquals(stroke, loaded.first())
        db.library().deleteDrawing("dr-1")
        assertTrue(db.library().drawings("book-1").isEmpty())
        db.close()

        // 2. Verify MIGRATION_10_11 executes cleanly on a live SQLite DB
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name("v3110-mig.db")
                .callback(
                    object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(10) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL("CREATE TABLE IF NOT EXISTS dummy_v10 (id TEXT PRIMARY KEY NOT NULL)")
                        }
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                    },
                )
                .build(),
        )
        val rawDb = helper.writableDatabase
        LibraryDatabase.MIGRATION_10_11.migrate(rawDb)
        rawDb.execSQL(
            """
            INSERT INTO pdf_drawings (id, bookId, page, colorArgb, strokeWidth, pointsJson, anchorFraction, createdAt)
            VALUES ('m1', 'b1', 0, -2024120, 0.004, '[[0.1,0.2],[0.3,0.4]]', 0.0, 999)
            """.trimIndent(),
        )
        rawDb.query("SELECT id, colorArgb FROM pdf_drawings WHERE bookId = 'b1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("m1", c.getString(0))
            assertEquals(-2024120, c.getInt(1))
        }
        helper.close()
    }

    // -------------------------------------------------------------------------
    // Annotated PDF & EPUB Export (vs Raw Unedited)
    // -------------------------------------------------------------------------

    @Test
    fun `pdf annotation exporter embeds highlights comments and drawings across rotations`() {
        // Rotation coordinate round-trip checks
        val box = PDRectangle(0f, 0f, 600f, 800f)
        val p0 = PdfAnnotationExporter.normalizedToPdfPoint(0f, 0f, box, 0)
        assertEquals(0f, p0.first, 0.01f)
        assertEquals(800f, p0.second, 0.01f)

        val p90 = PdfAnnotationExporter.normalizedToPdfPoint(0f, 0f, box, 90)
        assertEquals(0f, p90.first, 0.01f)
        assertEquals(0f, p90.second, 0.01f)

        val p180 = PdfAnnotationExporter.normalizedToPdfPoint(0f, 0f, box, 180)
        assertEquals(600f, p180.first, 0.01f)
        assertEquals(0f, p180.second, 0.01f)

        val p270 = PdfAnnotationExporter.normalizedToPdfPoint(0f, 0f, box, 270)
        assertEquals(600f, p270.first, 0.01f)
        assertEquals(800f, p270.second, 0.01f)

        // Create a real PDF and embed highlight + comment + ink drawing
        val srcPdf = temp.newFile("source.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.LETTER))
            doc.save(srcPdf)
        }
        val rawBytes = srcPdf.readBytes()

        val highlight = PdfHighlightEntity(
            id = "h1",
            bookId = "b1",
            page = 0,
            colorArgb = PdfHighlightColors.PRESETS[0].argb,
            text = "Key theorem",
            comment = "Remember to verify boundary cases",
            rectsJson = PdfHighlightCodec.encodeRects(listOf(HighlightRect(0.15f, 0.25f, 0.75f, 0.30f))),
            createdAt = 1000L,
        )
        val drawing = PdfDrawingEntity(
            id = "d1",
            bookId = "b1",
            page = 0,
            colorArgb = DrawingColors.PRESETS[0].argb,
            strokeWidth = 0.0045f,
            pointsJson = DrawingCodec.encodePoints(
                listOf(DrawingPoint(0.20f, 0.50f), DrawingPoint(0.40f, 0.55f), DrawingPoint(0.65f, 0.48f)),
            ),
            createdAt = 2000L,
        )

        val annotatedPdf = File(temp.root, "annotated.pdf")
        PdfAnnotationExporter.exportAnnotated(context, srcPdf, annotatedPdf, listOf(highlight), listOf(drawing))
        assertTrue(annotatedPdf.isFile && annotatedPdf.length() > 0L)
        // Source file must remain completely untouched
        assertArrayEquals(rawBytes, srcPdf.readBytes())

        PDDocument.load(annotatedPdf).use { doc ->
            val annots = doc.getPage(0).annotations
            val hlAnnots = annots.filterIsInstance<PDAnnotationTextMarkup>()
            val popupAnnots = annots.filterIsInstance<PDAnnotationPopup>()
            val inkAnnots = annots.filterIsInstance<PDAnnotationMarkup>().filter { it.subtype == PDAnnotationMarkup.SUB_TYPE_INK }

            assertEquals(1, hlAnnots.size)
            assertEquals("Remember to verify boundary cases", hlAnnots[0].contents)
            assertNotNull("Highlight must include an explicit /AP /N stream", hlAnnots[0].normalAppearanceStream)
            assertEquals(1, popupAnnots.size)
            assertEquals(1, inkAnnots.size)
            assertNotNull("Ink drawing must include an explicit /AP /N stream", inkAnnots[0].normalAppearanceStream)
        }
    }

    @Test
    fun `epub annotation exporter embeds highlights comments svg drawings and valid mimetype`() {
        val srcEpub = File(temp.root, "sample.epub")
        createMinimalEpub(srcEpub)
        val rawBytes = srcEpub.readBytes()

        val highlight = PdfHighlightEntity(
            id = "eh1",
            bookId = "epub-1",
            page = 0,
            colorArgb = PdfHighlightColors.PRESETS[2].argb,
            text = "alpine light gathered across four seasons",
            comment = "Beautiful imagery",
            rectsJson = "[]",
            createdAt = 1000L,
        )
        val drawing = PdfDrawingEntity(
            id = "ed1",
            bookId = "epub-1",
            page = 0,
            colorArgb = DrawingColors.PRESETS[1].argb,
            strokeWidth = 0.005f,
            pointsJson = DrawingCodec.encodePoints(
                listOf(DrawingPoint(0.15f, 0.25f), DrawingPoint(0.55f, 0.35f), DrawingPoint(0.80f, 0.20f)),
            ),
            anchorFraction = 0.3f,
            createdAt = 2000L,
        )

        val annotatedEpub = File(temp.root, "sample-annotated.epub")
        EpubAnnotationExporter.exportAnnotated(srcEpub, annotatedEpub, listOf(highlight), listOf(drawing))
        assertTrue(annotatedEpub.isFile && annotatedEpub.length() > 0L)
        assertArrayEquals(rawBytes, srcEpub.readBytes())

        // Verify EPUB ZIP compliance: mimetype is first and uncompressed (STORED)
        ZipFile(annotatedEpub).use { zip ->
            val entries = zip.entries().toList()
            assertEquals("mimetype", entries.first().name)
            assertEquals(ZipEntry.STORED, entries.first().method)

            val metaEntry = zip.getEntry("META-INF/dandelion-annotations.json")
            assertNotNull("Metadata manifest must be present", metaEntry)
            val metaText = zip.getInputStream(metaEntry).bufferedReader().use { it.readText() }
            assertTrue(metaText.contains("Beautiful imagery"))
            assertTrue(metaText.contains("ed1"))

            val chapterEntry = zip.getEntry("OEBPS/ch1.xhtml")
            assertNotNull(chapterEntry)
            val chapterHtml = zip.getInputStream(chapterEntry).bufferedReader().use { it.readText() }
            assertTrue("Highlight <mark> should be embedded", chapterHtml.contains("data-dandelion-highlight=\"eh1\""))
            assertTrue("Inline comment should be embedded", chapterHtml.contains("Beautiful imagery"))
            assertTrue("Inline SVG drawing should be embedded", chapterHtml.contains("<svg"))
        }

        // Confirm Dandelion's own EpubBook parser opens the exported EPUB cleanly!
        EpubBook.open(annotatedEpub).use { parsed ->
            assertEquals("Field Essays", parsed.title)
            assertEquals(1, parsed.sectionCount)
            val sec = parsed.section(0)
            assertTrue(sec.text.text.contains("alpine light gathered across four seasons"))
        }
    }

    private fun createMinimalEpub(target: File) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                crc = CRC32().apply { update(mimeBytes) }.value
            }
            zos.putNextEntry(mimeEntry)
            zos.write(mimeBytes)
            zos.closeEntry()

            fun addText(name: String, content: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            addText(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>""",
            )
            addText(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:test-epub-1</dc:identifier>
    <dc:title>Field Essays</dc:title>
    <dc:creator>Clara Lindqvist</dc:creator>
    <dc:language>en</dc:language>
  </metadata>
  <manifest>
    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="ch1"/>
  </spine>
</package>""",
            )
            addText(
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <head><title>Chapter 1</title></head>
  <body>
    <h1>Meadow Notes</h1>
    <p>Quiet field observations of meadow flora and alpine light gathered across four seasons.</p>
  </body>
</html>""",
            )
        }
    }
}
