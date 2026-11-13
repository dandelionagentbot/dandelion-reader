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
class ReadingGeometry(val pages: List<PageSize>, val width: Float, val height: Float, val mode: ReadingMode, gap: Float = 4f) {
    val rects: List<PageRect>
    val documentHeight: Double
    init {
        var top = 0.0
        rects = pages.mapIndexed { index, page ->
            val scale = if (mode == ReadingMode.CONTINUOUS) width / page.width else min(width / page.width, height / page.height)
            val w = page.width * scale
            val h = page.height * scale
            if (mode == ReadingMode.CONTINUOUS) PageRect(0.0, top, w, h).also { top += h + gap }
            else PageRect(index * width.toDouble() + (width - w) / 2, (height - h) / 2.0, w, h)
        }
        documentHeight = if (mode == ReadingMode.CONTINUOUS) (top - gap).coerceAtLeast(0.0) else height.toDouble()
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
        if (mode == ReadingMode.BOOK) return ReadingAnchor(bookPage.coerceIn(rects.indices))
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
        return if (mode == ReadingMode.BOOK) page * width.toDouble()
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
