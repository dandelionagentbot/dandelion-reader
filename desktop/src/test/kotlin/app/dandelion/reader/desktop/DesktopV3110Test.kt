package app.dandelion.reader.desktop

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.dandelion.reader.data.*
import app.dandelion.reader.epub.EpubBook
import app.dandelion.reader.reader.DesktopPdfEngine
import app.dandelion.reader.translate.TranslationPanel
import app.dandelion.reader.ui.DesktopDandelionTheme
import app.dandelion.reader.ui.DrawingColorPicker
import app.dandelion.reader.ui.ExportAnnotationsChoiceDialog
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationHighlight
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationInk
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class DesktopV3110Test {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun desktopDatabasePersistsDrawingsAndComputesAnnotationSummary() {
        val db = DesktopDatabase(File(temp.root, "v3110.db"))
        try {
            val book = BookEntity(
                id = "b-v3110",
                libraryKey = LOCAL_LIBRARY_KEY,
                remoteId = "local-1",
                title = "Annotated Notes",
                authors = listOf("Ada"),
            )
            db.upsertBooks(listOf(book))
            db.putHighlight(
                PdfHighlightEntity(
                    id = "h1",
                    bookId = book.id,
                    page = 0,
                    colorArgb = PdfHighlightColors.PRESETS[0].argb,
                    text = "Important line",
                    comment = "Check proof",
                    rectsJson = PdfHighlightCodec.encodeRects(listOf(HighlightRect(0.1f, 0.2f, 0.8f, 0.25f))),
                    createdAt = 100L,
                ),
            )
            db.putHighlight(
                PdfHighlightEntity(
                    id = "h2",
                    bookId = book.id,
                    page = 1,
                    colorArgb = PdfHighlightColors.PRESETS[1].argb,
                    text = "Second highlight",
                    comment = "",
                    rectsJson = PdfHighlightCodec.encodeRects(listOf(HighlightRect(0.1f, 0.4f, 0.7f, 0.45f))),
                    createdAt = 200L,
                ),
            )
            val stroke = PdfDrawingEntity(
                id = "d1",
                bookId = book.id,
                page = 0,
                colorArgb = DrawingColors.PRESETS[0].argb,
                strokeWidth = 0.0045f,
                pointsJson = DrawingCodec.encodePoints(listOf(DrawingPoint(0.2f, 0.6f), DrawingPoint(0.5f, 0.65f))),
                anchorFraction = 0.25f,
                createdAt = 300L,
            )
            db.putDrawing(stroke)

            val loaded = db.queryDrawings(book.id)
            assertEquals(1, loaded.size)
            assertEquals(stroke, loaded.first())

            val summary = db.queryAnnotationSummary(book.id)
            assertEquals(2, summary.highlightCount)
            assertEquals(1, summary.commentCount)
            assertEquals(1, summary.drawingCount)
            assertTrue(summary.hasAny)

            db.deleteBook(book.id)
            assertTrue(db.queryDrawings(book.id).isEmpty())
            assertFalse(db.queryAnnotationSummary(book.id).hasAny)
        } finally {
            db.close()
        }
    }

    @Test
    fun desktopPreferencesPersistDrawingAndTranslationSettings() {
        val prefsFile = File(temp.root, "prefs.json")
        val prefs = DesktopPreferences(prefsFile)
        assertEquals(DrawingColors.DEFAULT_COLOR, prefs.current.pdfDrawingColor)
        assertEquals("auto", prefs.current.translateSourceLang)

        prefs.update {
            it.copy(
                pdfDrawingColor = DrawingColors.PRESETS[3].argb,
                pdfDrawingStrokeWidth = DrawingColors.STROKE_PRESETS[2],
                translateSourceLang = "de",
                translateTargetLang = "es",
            )
        }

        val reloaded = DesktopPreferences(prefsFile).current
        assertEquals(DrawingColors.PRESETS[3].argb, reloaded.pdfDrawingColor)
        assertEquals(DrawingColors.STROKE_PRESETS[2], reloaded.pdfDrawingStrokeWidth, 0.0001f)
        assertEquals("de", reloaded.translateSourceLang)
        assertEquals("es", reloaded.translateTargetLang)
    }

    @Test
    fun desktopExportBookSupportsAnnotatedAndRawForPdfAndEpub() = runBlocking {
        val db = DesktopDatabase(File(temp.root, "export.db"))
        try {
            // 1. PDF export (annotated vs raw)
            val srcPdf = File(temp.root, "notes.pdf")
            createSamplePdf(srcPdf)
            val rawPdfBytes = srcPdf.readBytes()

            db.putHighlight(
                PdfHighlightEntity(
                    id = "ph1",
                    bookId = "pdf-book",
                    page = 0,
                    colorArgb = PdfHighlightColors.PRESETS[0].argb,
                    text = "Quiet meadow geometry",
                    comment = "Great section",
                    rectsJson = PdfHighlightCodec.encodeRects(listOf(HighlightRect(0.12f, 0.14f, 0.68f, 0.18f))),
                    createdAt = 100L,
                ),
            )
            db.putDrawing(
                PdfDrawingEntity(
                    id = "pd1",
                    bookId = "pdf-book",
                    page = 0,
                    colorArgb = DrawingColors.PRESETS[0].argb,
                    strokeWidth = 0.005f,
                    pointsJson = DrawingCodec.encodePoints(
                        listOf(DrawingPoint(0.2f, 0.4f), DrawingPoint(0.45f, 0.48f), DrawingPoint(0.7f, 0.42f)),
                    ),
                    createdAt = 200L,
                ),
            )

            val rawPdfOut = File(temp.root, "notes-raw.pdf")
            DesktopPdfAnnotationExporter.exportBook("pdf-book", srcPdf, rawPdfOut, includeAnnotations = false, db = db)
            assertArrayEquals("Raw PDF export must match original bytes", rawPdfBytes, rawPdfOut.readBytes())

            val annotatedPdfOut = File(temp.root, "notes-annotated.pdf")
            DesktopPdfAnnotationExporter.exportBook("pdf-book", srcPdf, annotatedPdfOut, includeAnnotations = true, db = db)
            assertTrue(annotatedPdfOut.isFile && annotatedPdfOut.length() > 0L)
            assertArrayEquals("Original PDF must remain unmodified", rawPdfBytes, srcPdf.readBytes())

            Loader.loadPDF(annotatedPdfOut).use { doc ->
                val annots = doc.getPage(0).annotations
                assertEquals(1, annots.filterIsInstance<PDAnnotationHighlight>().size)
                assertEquals("Great section", annots.filterIsInstance<PDAnnotationHighlight>().first().contents)
                assertEquals(1, annots.filterIsInstance<PDAnnotationPopup>().size)
                assertEquals(1, annots.filterIsInstance<PDAnnotationInk>().size)
            }
            // Confirm PDFium renders the exported annotated PDF cleanly without error
            DesktopPdfEngine.open("pdf-annotated-check", annotatedPdfOut, null).use { engine ->
                val bmp = engine.renderPage(0, targetDpi = 96, cropEnabled = false)
                assertTrue(bmp.width > 100 && bmp.height > 100)
            }

            // 2. EPUB export (annotated vs raw)
            val srcEpub = File(temp.root, "essays.epub")
            createSampleEpub(srcEpub)
            val rawEpubBytes = srcEpub.readBytes()

            db.putHighlight(
                PdfHighlightEntity(
                    id = "eh1",
                    bookId = "epub-book",
                    page = 0,
                    colorArgb = PdfHighlightColors.PRESETS[1].argb,
                    text = "morning fog over alpine ridges",
                    comment = "Key motif",
                    rectsJson = "[]",
                    createdAt = 300L,
                ),
            )
            db.putDrawing(
                PdfDrawingEntity(
                    id = "ed1",
                    bookId = "epub-book",
                    page = 0,
                    colorArgb = DrawingColors.PRESETS[2].argb,
                    strokeWidth = 0.0045f,
                    pointsJson = DrawingCodec.encodePoints(listOf(DrawingPoint(0.1f, 0.3f), DrawingPoint(0.8f, 0.4f))),
                    anchorFraction = 0.5f,
                    createdAt = 400L,
                ),
            )

            val rawEpubOut = File(temp.root, "essays-raw.epub")
            DesktopPdfAnnotationExporter.exportBook("epub-book", srcEpub, rawEpubOut, includeAnnotations = false, db = db)
            assertArrayEquals("Raw EPUB export must match original bytes", rawEpubBytes, rawEpubOut.readBytes())

            val annotatedEpubOut = File(temp.root, "essays-annotated.epub")
            DesktopPdfAnnotationExporter.exportBook("epub-book", srcEpub, annotatedEpubOut, includeAnnotations = true, db = db)
            assertTrue(annotatedEpubOut.isFile && annotatedEpubOut.length() > 0L)
            ZipFile(annotatedEpubOut).use { zip ->
                val first = zip.entries().nextElement()
                assertEquals("mimetype", first.name)
                assertEquals(ZipEntry.STORED, first.method)
                assertNotNull(zip.getEntry("META-INF/dandelion-annotations.json"))
                val ch = zip.getInputStream(zip.getEntry("OEBPS/ch1.xhtml")).bufferedReader().use { it.readText() }
                assertTrue(ch.contains("data-dandelion-highlight=\"eh1\""))
                assertTrue(ch.contains("Key motif"))
                assertTrue(ch.contains("<svg"))
            }
            EpubBook.open(annotatedEpubOut).use { parsed ->
                assertEquals(1, parsed.sectionCount)
                assertTrue(parsed.section(0).text.text.contains("morning fog over alpine ridges"))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun v3110UiComponentsRenderCleanlyOnSkiko() {
        val scene = ImageComposeScene(width = 760, height = 640, density = Density(1f)) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                TranslationPanel(
                    initialText = "Quiet field observations of meadow flora.",
                    sourceLang = "auto",
                    targetLang = "es",
                    onSourceLangChange = {},
                    onTargetLangChange = {},
                    onClose = {},
                    initialTranslatedOverride = "Observaciones silenciosas de campo de la flora de pradera.",
                    initialDetectedLangOverride = "en",
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        try {
            val png = scene.render(0L).encodeToData(EncodedImageFormat.PNG)?.bytes
            assertNotNull(png)
            assertTrue(png!!.size > 2048)
        } finally {
            scene.close()
        }

        val pickerScene = ImageComposeScene(width = 420, height = 420, density = Density(1f)) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                DrawingColorPicker(
                    selectedArgb = DrawingColors.DEFAULT_COLOR,
                    onColorSelected = {},
                    title = "Drawing pen",
                    initialExpanded = true,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        assertNotEquals(
            "Highlighter and Draw icons must be distinct",
            app.dandelion.reader.ui.Symbols.Highlighter,
            app.dandelion.reader.ui.Symbols.Draw,
        )
        assertNotEquals(
            "Highlighter and HighlightsList icons must be distinct",
            app.dandelion.reader.ui.Symbols.Highlighter,
            app.dandelion.reader.ui.Symbols.HighlightsList,
        )
        try {
            val png = pickerScene.render(0L).encodeToData(EncodedImageFormat.PNG)?.bytes
            assertNotNull(png)
            assertTrue(png!!.size > 1024)
        } finally {
            pickerScene.close()
        }

        val dialogScene = ImageComposeScene(width = 640, height = 480, density = Density(1f)) {
            DesktopDandelionTheme(theme = AppTheme.GREEN) {
                ExportAnnotationsChoiceDialog(
                    isShare = false,
                    format = BookFormat.PDF,
                    bookTitle = "Field Notes",
                    summary = BookAnnotationSummary(highlightCount = 3, commentCount = 2, drawingCount = 4),
                    onChooseWithAnnotations = {},
                    onChooseRawFile = {},
                    onDismiss = {},
                )
            }
        }
        try {
            val png = dialogScene.render(0L).encodeToData(EncodedImageFormat.PNG)?.bytes
            assertNotNull(png)
            assertTrue(png!!.size > 1024)
        } finally {
            dialogScene.close()
        }
    }

    private fun createSamplePdf(target: File) {
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 14f)
                cs.newLineAtOffset(72f, 680f)
                cs.showText("Quiet meadow geometry and botanical illustrations.")
                cs.endText()
            }
            doc.save(target)
        }
    }

    private fun createSampleEpub(target: File) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            val mime = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            zos.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mime.size.toLong()
                    compressedSize = mime.size.toLong()
                    crc = CRC32().apply { update(mime) }.value
                },
            )
            zos.write(mime)
            zos.closeEntry()
            fun put(name: String, body: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put(
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""",
            )
            put(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:uuid:desktop-epub</dc:identifier>
    <dc:title>Botanical Essays</dc:title>
    <dc:language>en</dc:language>
  </metadata>
  <manifest><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
  <spine><itemref idref="ch1"/></spine>
</package>""",
            )
            put(
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
  <head><title>Chapter 1</title></head>
  <body><h1>Morning Ridge</h1><p>Quiet morning fog over alpine ridges slowly lifts before noon.</p></body>
</html>""",
            )
        }
    }
}
