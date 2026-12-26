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

    @Test fun `paper reading geometry splits every page into 4 sequential column parts`() {
        val g = ReadingGeometry(pages, 400f, 800f, ReadingMode.PAPER)
        assertEquals(pages.size * 4, g.spreads.size)
        assertEquals(pages.size * 4, g.slotBounds.size)
        for (p in pages.indices) {
            for (part in 0..3) {
                val slot = p * 4 + part
                assertEquals(listOf(p), g.spreads[slot].pageIndices)
                assertEquals(part, g.spreads[slot].part)
                assertEquals(slot * 400.0, g.scrollFor(ReadingAnchor(p, part / 4f)), 0.01)
                val restored = g.anchor(slot * 400.0, 0.0, 1f, p, slot)
                assertEquals(p, restored.page)
                assertEquals(part / 4f, restored.fraction, 0.001f)
            }
        }
    }

    @Test fun `double page geometry pairs portrait pages and keeps wide pages solo`() {
        // pages: [0: 600x900 portrait, 1: 900x600 wide, 2: 600x1200 portrait, 3: 600x900 portrait]
        val g = ReadingGeometry(pages, 1000f, 700f, ReadingMode.DOUBLE_PAGE, gap = 8f, rtl = false)
        assertEquals(3, g.spreads.size)
        assertEquals(listOf(0), g.spreads[0].pageIndices)
        assertEquals(listOf(1), g.spreads[1].pageIndices)
        assertEquals(listOf(2, 3), g.spreads[2].pageIndices)
        assertEquals(2, g.slotForPage(2))
        assertEquals(2, g.slotForPage(3))
        // In LTR spread [2, 3], page 2 is on the left and page 3 is on the right.
        assertTrue(g.rects[2].right < g.rects[3].left)
        assertEquals(2000.0, g.scrollFor(ReadingAnchor(2)), 0.01)
        assertEquals(2000.0, g.scrollFor(ReadingAnchor(3)), 0.01)
    }

    @Test fun `rtl double page geometry orders paired pages right to left and slots right to left`() {
        val portraitPages = List(4) { PageSize(600f, 900f) }
        val g = ReadingGeometry(portraitPages, 1000f, 700f, ReadingMode.DOUBLE_PAGE, gap = 8f, rtl = true)
        assertEquals(2, g.spreads.size)
        assertEquals(listOf(0, 1), g.spreads[0].pageIndices)
        assertEquals(listOf(2, 3), g.spreads[1].pageIndices)
        // Spread 0 is visually on the right (visual slot 1 -> x = 1000..2000)
        assertEquals(1000.0, g.scrollFor(ReadingAnchor(0)), 0.01)
        assertEquals(0.0, g.scrollFor(ReadingAnchor(2)), 0.01)
        // Inside spread 0 (RTL), page 0 is on the right and page 1 is on the left.
        assertTrue(g.rects[1].right < g.rects[0].left)
        // Inside spread 1 (RTL), page 2 is on the right and page 3 is on the left.
        assertTrue(g.rects[3].right < g.rects[2].left)
    }
}
