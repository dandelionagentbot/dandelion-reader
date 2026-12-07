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
}
