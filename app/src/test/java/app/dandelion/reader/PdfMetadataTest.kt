package app.dandelion.reader

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.graphics.PointF
import androidx.test.core.app.ApplicationProvider
import app.dandelion.reader.reader.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.runBlocking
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
class PdfMetadataTest {
    @get:Rule val temp = TemporaryFolder()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun setUp() {
        PdfDocumentTools.ensureInitialized(context)
    }

    @Test fun `MarginCropDetector trims generous white margins with safe padding`() {
        val w = 200
        val h = 300
        val pixels = IntArray(w * h) { Color.WHITE }
        // Draw dark content inside [40..160, 60..240] (20% margins on all sides).
        for (y in 60 until 240) {
            for (x in 40 until 160) pixels[y * w + x] = Color.rgb(30, 30, 30)
        }
        val crop = MarginCropDetector.detect(w, h, pixels)
        assertTrue(crop.isCropped)
        assertEquals(0.18f, crop.left, 0.02f)
        assertEquals(0.82f, crop.right, 0.02f)
        assertEquals(0.18f, crop.top, 0.02f)
        assertEquals(0.82f, crop.bottom, 0.02f)
    }

    @Test fun `MarginCropDetector leaves blank and full-bleed pages uncropped`() {
        val blank = IntArray(100 * 150) { Color.WHITE }
        assertFalse(MarginCropDetector.detect(100, 150, blank).isCropped)

        val fullBleed = IntArray(100 * 150) { Color.rgb(40, 40, 40) }
        assertFalse(MarginCropDetector.detect(100, 150, fullBleed).isCropped)
    }

    @Test fun `MarginCropDetector enforces minimum span on sparse title pages`() {
        val w = 200
        val h = 300
        val pixels = IntArray(w * h) { Color.WHITE }
        // Tiny centered title box (10% x 5%).
        for (y in 140 until 155) {
            for (x in 90 until 110) pixels[y * w + x] = Color.BLACK
        }
        val crop = MarginCropDetector.detect(w, h, pixels)
        assertTrue("Width fraction should stay >= 0.50", crop.widthFraction >= 0.499f)
        assertTrue("Height fraction should stay >= 0.45", crop.heightFraction >= 0.449f)
    }

    @Test fun `PdfDocumentTools reads nested PDF table of contents and handles missing outlines`() {
        val outlined = createSamplePdf(withOutline = true)
        val entries = PdfDocumentTools.readOutline(outlined, pageCount = 3)
        assertEquals(3, entries.size)
        assertEquals(TocEntry("Chapter One", 0, 0), entries[0])
        assertEquals(TocEntry("Section 1.1", 1, 1), entries[1])
        assertEquals(TocEntry("Chapter Two", 2, 0), entries[2])

        val plain = createSamplePdf(withOutline = false)
        assertTrue(PdfDocumentTools.readOutline(plain, pageCount = 3).isEmpty())
    }

    @Test fun `PdfDocumentTools searches text and selects words with valid page bounds`() = runBlocking {
        val file = createSamplePdf(withOutline = false)
        val pages = List(3) { PageSize(612f, 792f) }

        val matches = PdfDocumentTools.searchText(file, pages, "dandelion")
        assertEquals(2, matches.size)
        assertEquals(0, matches[0].page)
        assertEquals(2, matches[1].page)
        assertTrue(matches.all { it.bounds.isNotEmpty() && it.bounds.first().width() > 0f })

        val matchRect = matches[0].bounds.first()
        val selectedWord = PdfDocumentTools.selectWordAt(
            file,
            pageIndex = 0,
            pageSize = pages[0],
            point = PointF(matchRect.centerX(), matchRect.centerY()),
        )
        assertNotNull(selectedWord)
        assertEquals("Dandelion", selectedWord!!.text)

        val range = PdfDocumentTools.selectRange(
            file,
            pageIndex = 0,
            pageSize = pages[0],
            start = PointF(60f, matchRect.centerY()),
            end = PointF(matchRect.right + 80f, matchRect.centerY()),
        )
        assertNotNull(range)
        assertTrue(range!!.text.contains("Dandelion"))
        assertTrue(range.text.contains("Reader"))
    }

    private fun createSamplePdf(withOutline: Boolean): File {
        val file = temp.newFile(if (withOutline) "outlined.pdf" else "plain.pdf")
        PDDocument().use { doc ->
            val texts = listOf(
                "Hello Dandelion Reader world",
                "Second page with quiet notes",
                "Closing thoughts on dandelion seeds",
            )
            val pages = texts.map { line ->
                val page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText(line)
                    cs.endText()
                }
                page
            }
            if (withOutline) {
                val outline = PDDocumentOutline()
                doc.documentCatalog.documentOutline = outline
                val ch1 = PDOutlineItem().apply {
                    title = "Chapter One"
                    destination = PDPageFitDestination().apply { page = pages[0] }
                }
                val sec11 = PDOutlineItem().apply {
                    title = "Section 1.1"
                    destination = PDPageFitDestination().apply { page = pages[1] }
                }
                ch1.addLast(sec11)
                val ch2 = PDOutlineItem().apply {
                    title = "Chapter Two"
                    destination = PDPageFitDestination().apply { page = pages[2] }
                }
                outline.addLast(ch1)
                outline.addLast(ch2)
            }
            doc.save(file)
        }
        return file
    }

    @Test fun `extractPageTextForReadAloud reads full single-column page without splitting at midline`() {
        val fixture = File("src/test/resources/fixtures/valid.pdf")
        assertTrue("Expected fixture PDF at ${fixture.absolutePath}", fixture.isFile)
        val extracted = PdfDocumentTools.extractPageTextForReadAloud(fixture, pageIndex = 0, context = context)
        val seedIdx = extracted.indexOf("A seed travels lightly, carried by the air.")
        val betweenIdx = extracted.indexOf("Between the pages, a new landscape takes shape.")
        val lookIdx = extracted.indexOf("Look closely. There is always something to discover.")
        val booksIdx = extracted.indexOf("The books we keep become places we return to.")
        assertTrue("Expected intact first sentence:\n$extracted", seedIdx >= 0)
        assertTrue("Expected intact second sentence after first:\n$extracted", betweenIdx > seedIdx)
        assertTrue("Expected intact third sentence after second:\n$extracted", lookIdx > betweenIdx)
        assertTrue("Expected intact fourth sentence after third:\n$extracted", booksIdx > lookIdx)
    }

    @Test fun `extractPageTextForReadAloud handles two-column paper and two-up cropBox cleanly`() {
        val twoCol = temp.newFile("two-col-android.pdf")
        val leftLines = (1..8).map { "Left column sentence $it continues smoothly." }
        val rightLines = (1..8).map { "Right column sentence $it follows after left." }
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 16f)
                cs.newLineAtOffset(90f, 780f)
                cs.showText("Full Width Paper Title Spanning Both Columns")
                cs.endText()
                leftLines.forEachIndexed { idx, line ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 10f)
                    cs.newLineAtOffset(46f, 700f - idx * 20f)
                    cs.showText(line)
                    cs.endText()
                }
                rightLines.forEachIndexed { idx, line ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 10f)
                    cs.newLineAtOffset(320f, 700f - idx * 20f)
                    cs.showText(line)
                    cs.endText()
                }
            }
            doc.save(twoCol)
        }
        val twoColText = PdfDocumentTools.extractPageTextForReadAloud(twoCol, pageIndex = 0, context = context)
        val titlePos = twoColText.indexOf("Full Width Paper Title Spanning Both Columns")
        val leftLastPos = twoColText.indexOf(leftLines.last())
        val rightFirstPos = twoColText.indexOf(rightLines.first())
        assertTrue("Expected intact title before columns:\n$twoColText", titlePos >= 0)
        assertTrue("Expected full left column before right column:\n$twoColText", leftLastPos in (titlePos + 1) until rightFirstPos)

        val twoUp = temp.newFile("two-up-cropbox-android.pdf")
        PDDocument().use { doc ->
            fun addCroppedHalf(cropX: Float) {
                val page = PDPage(PDRectangle(1000f, 700f))
                page.cropBox = PDRectangle(cropX, 0f, 500f, 700f)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    for (i in 0 until 6) {
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 11f)
                        cs.newLineAtOffset(40f, 600f - i * 24f)
                        cs.showText("Left spread page line $i spanning across the entire left half.")
                        cs.endText()
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 11f)
                        cs.newLineAtOffset(540f, 600f - i * 24f)
                        cs.showText("Right spread page line $i spanning across the entire right half.")
                        cs.endText()
                    }
                }
            }
            addCroppedHalf(0f)
            addCroppedHalf(500f)
            doc.save(twoUp)
        }
        val p0 = PdfDocumentTools.extractPageTextForReadAloud(twoUp, pageIndex = 0, context = context)
        val p1 = PdfDocumentTools.extractPageTextForReadAloud(twoUp, pageIndex = 1, context = context)
        assertTrue("Page 0 should read left half intact:\n$p0", p0.contains("Left spread page line 0 spanning across the entire left half."))
        assertFalse("Page 0 should exclude cropped-out right half:\n$p0", p0.contains("Right spread page"))
        assertTrue("Page 1 should read right half intact:\n$p1", p1.contains("Right spread page line 0 spanning across the entire right half."))
        assertFalse("Page 1 should exclude cropped-out left half:\n$p1", p1.contains("Left spread page"))
    }
}
