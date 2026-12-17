package app.dandelion.reader.reader

import app.dandelion.reader.data.ReadingMode
import kotlin.math.*

data class PageSize(val width: Float, val height: Float)
data class ReadingAnchor(val page: Int, val fraction: Float = 0f)
data class PageRect(val left: Double, val top: Double, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
}

/** Document coordinates are independent of zoom; normalized anchors survive density and rotation. */
class ReadingGeometry(
    val pages: List<PageSize>,
    val width: Float,
    val height: Float,
    val mode: ReadingMode,
    gap: Float = 4f,
    val rtl: Boolean = mode == ReadingMode.BOOK_RTL,
) {
    val spreads: List<DoublePageSpread>
    val rects: List<PageRect>
    val slotBounds: List<PageRect>
    private val pageToSlot: IntArray
    val documentHeight: Double

    init {
        if (pages.isEmpty()) {
            spreads = emptyList()
            rects = emptyList()
            slotBounds = emptyList()
            pageToSlot = IntArray(0)
            documentHeight = 0.0
        } else if (mode == ReadingMode.CONTINUOUS) {
            spreads = pages.indices.map { DoublePageSpread(listOf(it)) }
            pageToSlot = IntArray(pages.size) { it }
            var top = 0.0
            rects = pages.map { page ->
                val scale = width / page.width
                val w = page.width * scale
                val h = page.height * scale
                PageRect(0.0, top, w, h).also { top += h + gap }
            }
            slotBounds = rects
            documentHeight = (top - gap).coerceAtLeast(0.0)
        } else {
            spreads = if (mode == ReadingMode.DOUBLE_PAGE) {
                MangaImageTiling.pairDoublePages(pages.map { it.width.roundToInt() to it.height.roundToInt() })
            } else {
                pages.indices.map { DoublePageSpread(listOf(it)) }
            }
            val builtRects = arrayOfNulls<PageRect>(pages.size)
            val builtBounds = ArrayList<PageRect>(spreads.size)
            val pToSlot = IntArray(pages.size)
            val spreadGap = gap.coerceAtLeast(0f)
            spreads.forEachIndexed { slotIdx, spread ->
                val visual = if (rtl) (spreads.lastIndex - slotIdx) else slotIdx
                val slotLeft = visual * width.toDouble()
                if (spread.pageIndices.size == 1) {
                    val pIdx = spread.pageIndices[0]
                    val page = pages[pIdx]
                    val scale = min(width / page.width, height / page.height)
                    val w = page.width * scale
                    val h = page.height * scale
                    val r = PageRect(slotLeft + (width - w) / 2.0, (height - h) / 2.0, w, h)
                    builtRects[pIdx] = r
                    pToSlot[pIdx] = slotIdx
                    builtBounds += r
                } else {
                    val ordered = if (rtl) spread.pageIndices.asReversed() else spread.pageIndices
                    val leftIdx = ordered[0]
                    val rightIdx = ordered[1]
                    val pL = pages[leftIdx]
                    val pR = pages[rightIdx]
                    val halfW = ((width - spreadGap) / 2f).coerceAtLeast(1f)
                    val sL = min(halfW / pL.width, height / pL.height)
                    val sR = min(halfW / pR.width, height / pR.height)
                    val wL = pL.width * sL
                    val hL = pL.height * sL
                    val wR = pR.width * sR
                    val hR = pR.height * sR
                    val totalW = wL + spreadGap + wR
                    val startX = slotLeft + (width - totalW) / 2.0
                    val rL = PageRect(startX, (height - hL) / 2.0, wL, hL)
                    val rR = PageRect(startX + wL + spreadGap, (height - hR) / 2.0, wR, hR)
                    builtRects[leftIdx] = rL
                    builtRects[rightIdx] = rR
                    pToSlot[leftIdx] = slotIdx
                    pToSlot[rightIdx] = slotIdx
                    val unionTop = min(rL.top, rR.top)
                    val unionBottom = max(rL.bottom, rR.bottom)
                    builtBounds += PageRect(startX, unionTop, totalW, (unionBottom - unionTop).toFloat())
                }
            }
            rects = builtRects.map { it!! }
            slotBounds = builtBounds
            pageToSlot = pToSlot
            documentHeight = height.toDouble()
        }
    }

    fun visualSlotFor(slot: Int): Int {
        if (spreads.isEmpty()) return 0
        val clamped = slot.coerceIn(spreads.indices)
        return if (rtl && mode.isPaged) spreads.lastIndex - clamped else clamped
    }

    fun slotForVisual(visual: Int): Int {
        if (spreads.isEmpty()) return 0
        val clamped = visual.coerceIn(spreads.indices)
        return if (rtl && mode.isPaged) spreads.lastIndex - clamped else clamped
    }

    fun slotForPage(page: Int): Int {
        if (pageToSlot.isEmpty()) return 0
        return pageToSlot[page.coerceIn(pageToSlot.indices)]
    }

    fun spreadBounds(slot: Int): PageRect {
        if (slotBounds.isEmpty()) return PageRect(0.0, 0.0, width, height)
        return slotBounds[slot.coerceIn(slotBounds.indices)]
    }

    fun pageAt(y: Double): Int {
        if (rects.isEmpty()) return 0
        var low = 0
        var high = rects.lastIndex
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (rects[mid].top <= y) low = mid else high = mid - 1
        }
        return low
    }

    fun anchor(scrollX: Double, scrollY: Double, zoom: Float, bookPage: Int): ReadingAnchor {
        if (rects.isEmpty()) return ReadingAnchor(0)
        if (mode.isPaged) return ReadingAnchor(bookPage.coerceIn(rects.indices))
        val y = scrollY / zoom
        val maximumScroll = (documentHeight * zoom - height).coerceAtLeast(0.0)
        // A short final page shares the viewport with its predecessor. At the document bottom,
        // identify that final page; scrollFor still restores the same clamped viewport exactly.
        val page = if (maximumScroll > 0 && scrollY >= maximumScroll - .5) rects.lastIndex else pageAt(y)
        return ReadingAnchor(page, ((y - rects[page].top) / rects[page].height).toFloat().coerceIn(0f, 1f))
    }

    fun scrollFor(anchor: ReadingAnchor): Double {
        if (rects.isEmpty()) return 0.0
        val page = anchor.page.coerceIn(rects.indices)
        return if (mode.isPaged) visualSlotFor(slotForPage(page)) * width.toDouble()
        else (rects[page].top + rects[page].height * anchor.fraction.coerceIn(0f, 1f))
            .coerceIn(0.0, (documentHeight - height).coerceAtLeast(0.0))
    }

    companion object {
        fun zoomOffset(scroll: Double, focus: Float, oldZoom: Float, newZoom: Float, previousFocus: Float = focus): Double =
            (scroll + previousFocus) * (newZoom / oldZoom) - focus

        fun clampAxis(value: Double, start: Double, length: Double, viewport: Float): Double {
            val min = if (length < viewport) start - (viewport - length) / 2 else start
            val max = if (length < viewport) min else start + length - viewport
            return value.coerceIn(min, max)
        }
    }
}
