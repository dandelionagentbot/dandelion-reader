package app.dandelion.reader

import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.reader.*
import org.junit.Assert.*
import org.junit.Test

class ReadingGeometryTest {
    private val pages = listOf(PageSize(600f, 900f), PageSize(900f, 600f), PageSize(600f, 1200f), PageSize(600f, 900f))
    @Test fun `continuous pages have equal widths and mixed aspect ratios are preserved`() {
        val g = ReadingGeometry(pages, 400f, 800f, ReadingMode.CONTINUOUS)
        assertTrue(g.rects.all { it.width == 400f })
        assertEquals(600f, g.rects[0].height, .01f)
        assertEquals(400f * 600 / 900, g.rects[1].height, .01f)
    }
    @Test fun `normalized anchor restores exact intra page position after rotation`() {
        val portrait = ReadingGeometry(pages, 400f, 800f, ReadingMode.CONTINUOUS)
        val original = ReadingAnchor(1, .42f)
        val y = portrait.scrollFor(original)
        val saved = portrait.anchor(0.0, y, 1f, 0)
        val landscape = ReadingGeometry(pages, 800f, 400f, ReadingMode.CONTINUOUS)
        val restored = landscape.anchor(0.0, landscape.scrollFor(saved), 1f, 0)
        assertEquals(original.page, restored.page); assertEquals(original.fraction, restored.fraction, .0001f)
    }
    @Test fun `book pages fit and center in both orientations`() {
        listOf(400f to 800f, 800f to 400f).forEach { (w,h) ->
            val g = ReadingGeometry(pages, w, h, ReadingMode.BOOK)
            g.rects.forEachIndexed { index, rect ->
                assertTrue(rect.width <= w + .01); assertTrue(rect.height <= h + .01)
                assertEquals(index * w + w / 2.0, rect.left + rect.width / 2, .01)
                assertEquals(h / 2.0, rect.top + rect.height / 2, .01)
            }
        }
    }
    @Test fun `mode switch uses page anchor rather than document pixel offset`() {
        val book = ReadingGeometry(pages, 400f, 800f, ReadingMode.BOOK)
        assertEquals(800.0, book.scrollFor(ReadingAnchor(2, .8f)), .01)
        assertEquals(ReadingAnchor(2), book.anchor(800.0, 0.0, 1f, 2))
    }
    @Test fun `pinch keeps content under finger midpoint invariant`() {
        val before = (300.0 + 125f) / 1.5f
        val offset = ReadingGeometry.zoomOffset(300.0, 125f, 1.5f, 3f)
        assertEquals(before, (offset + 125f) / 3f, .00001)
    }
    @Test fun `translating the pinch midpoint carries the same document point with the fingers`() {
        val originalPoint = (300.0 + 125f) / 1.5f
        val offset = ReadingGeometry.zoomOffset(300.0, 175f, 1.5f, 3f, previousFocus = 125f)
        assertEquals(originalPoint, (offset + 175f) / 3f, .00001)
        assertEquals(250.0, ReadingGeometry.zoomOffset(300.0, 175f, 1.5f, 1.5f, previousFocus = 125f), .00001)
    }
    @Test fun `zoom returning to fit leaves no horizontal displacement`() {
        assertEquals(0.0, ReadingGeometry.clampAxis(57.0, 0.0, 400.0, 400f), 0.0)
        assertEquals(400.0, ReadingGeometry.clampAxis(543.0, 450.0, 300.0, 400f), 0.0)
    }
    @Test fun `thousands of pages require geometry only and support binary lookup`() {
        val g = ReadingGeometry(List(10_000) { PageSize(600f, 840f) }, 400f, 800f, ReadingMode.CONTINUOUS)
        val expected = ReadingAnchor(8573, .371f)
        val anchor = g.anchor(0.0, g.scrollFor(expected), 1f, 0)
        assertEquals(expected.page, anchor.page); assertEquals(expected.fraction, anchor.fraction, .0001f)
    }
    @Test fun `out of bounds and changed page counts clamp saved positions`() {
        val g = ReadingGeometry(pages, 400f, 800f, ReadingMode.CONTINUOUS)
        assertEquals(0, g.pageAt(-100.0)); assertEquals(3, g.pageAt(1e20))
        assertTrue(g.scrollFor(ReadingAnchor(8000, 4f)) <= g.documentHeight - 800)
    }
    @Test fun `document bottom identifies the final page even when a preceding page remains visible`() {
        val g = ReadingGeometry(pages, 400f, 800f, ReadingMode.CONTINUOUS)
        val bottom = g.documentHeight - g.height
        val saved = g.anchor(0.0, bottom, 1f, 0)
        assertEquals(pages.lastIndex, saved.page)
        assertEquals(bottom, g.scrollFor(saved), .0001)
        assertEquals(pages.lastIndex, g.anchor(0.0, g.scrollFor(ReadingAnchor(pages.lastIndex)), 1f, 0).page)
    }
    @Test fun `density buckets preserve sharpness without oversampling large format PDF sheets`() {
        for (requested in listOf(.001f, .05f, .125f, .3f, .8f, 1f, 1.5f, 6f, 16f)) {
            val level = PdfEngine.levelForScale(requested)
            val actual = PdfEngine.scaleForLevel(level)
            assertTrue(level > 0); assertTrue(actual >= requested - 1e-6)
            assertTrue("$requested became $actual", actual < requested * 1.19f + 1e-6)
        }
    }
}
