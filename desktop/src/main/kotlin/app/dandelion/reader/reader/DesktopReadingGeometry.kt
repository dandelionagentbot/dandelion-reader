package app.dandelion.reader.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import app.dandelion.reader.data.PageTheme
import app.dandelion.reader.data.PaperReadingLayout
import app.dandelion.reader.data.ReadingMode
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

data class PageSize(val width: Float, val height: Float)
data class ReadingAnchor(val page: Int, val fraction: Float = 0f)
data class PageRect(val left: Double, val top: Double, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
}

data class NormalizedRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

data class PageCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val widthFraction: Float get() = (right - left).coerceAtLeast(0.05f)
    val heightFraction: Float get() = (bottom - top).coerceAtLeast(0.05f)
    val isCropped: Boolean get() = left > 0.001f || top > 0.001f || right < 0.999f || bottom < 0.999f

    fun quadrant(part: Int): PageCrop {
        if (part !in 0 until PaperReadingLayout.PARTS_PER_PAGE) return this
        val q = PaperReadingLayout.quadrantBounds(left, top, right, bottom, part)
        return PageCrop(q.left, q.top, q.right, q.bottom)
    }

    fun project(bounds: NormalizedRect) = NormalizedRect(
        (bounds.left - left) / widthFraction, (bounds.top - top) / heightFraction,
        (bounds.right - left) / widthFraction, (bounds.bottom - top) / heightFraction,
    )
}

data class TocEntry(val title: String, val page: Int, val depth: Int)

sealed interface PdfLinkTarget {
    data class InternalPage(val page: Int) : PdfLinkTarget
    data class ExternalUri(val uri: String) : PdfLinkTarget
}

data class PdfLink(
    val page: Int,
    val bounds: NormalizedRect,
    val target: PdfLinkTarget,
)

data class PdfWord(
    val text: String,
    val bounds: NormalizedRect,
)

data class PdfSearchMatch(
    val page: Int,
    val snippet: String,
    val bounds: List<NormalizedRect>,
)

data class DoublePageSpread(val pageIndices: List<Int>, val part: Int = -1) {
    val primaryPage: Int get() = pageIndices.first()
}

data class ImageStripSlice(
    val pageIndex: Int,
    val sliceIndex: Int,
    val sliceCount: Int,
    val topPx: Int,
    val bottomPx: Int,
    val widthPx: Int,
    val fullHeightPx: Int,
) {
    val sliceHeightPx: Int get() = (bottomPx - topPx).coerceAtLeast(1)
    val aspectRatio: Float get() = widthPx.toFloat() / sliceHeightPx.toFloat()
    val key: String get() = "$pageIndex:$sliceIndex/$sliceCount"
}

object DesktopTilingMath {
    const val DEFAULT_MAX_TILE_HEIGHT_PX = 2048

    fun computeStripSlices(
        pageIndex: Int,
        widthPx: Int,
        heightPx: Int,
        maxTileHeightPx: Int = DEFAULT_MAX_TILE_HEIGHT_PX,
    ): List<ImageStripSlice> {
        val safeW = widthPx.coerceAtLeast(1)
        val safeH = heightPx.coerceAtLeast(1)
        val safeMax = maxTileHeightPx.coerceAtLeast(256)
        if (safeH <= safeMax) {
            return listOf(ImageStripSlice(pageIndex, 0, 1, 0, safeH, safeW, safeH))
        }
        val count = ceil(safeH.toDouble() / safeMax.toDouble()).toInt().coerceAtLeast(2)
        val baseH = safeH / count
        val out = ArrayList<ImageStripSlice>(count)
        var top = 0
        for (i in 0 until count) {
            val bottom = if (i == count - 1) safeH else (top + baseH).coerceAtMost(safeH)
            out += ImageStripSlice(pageIndex, i, count, top, bottom, safeW, safeH)
            top = bottom
        }
        return out
    }

    fun pairDoublePages(
        pageDimensions: List<Pair<Int, Int>>,
        wideAspectThreshold: Float = 1.15f,
    ): List<DoublePageSpread> {
        if (pageDimensions.isEmpty()) return emptyList()
        val spreads = ArrayList<DoublePageSpread>()
        var i = 0
        while (i < pageDimensions.size) {
            val (w, h) = pageDimensions[i]
            val isWide = w > 0 && h > 0 && (w.toFloat() / h.toFloat()) > wideAspectThreshold
            if (isWide || i == pageDimensions.lastIndex) {
                spreads += DoublePageSpread(listOf(i))
                i += 1
            } else {
                val (nw, nh) = pageDimensions[i + 1]
                val nextIsWide = nw > 0 && nh > 0 && (nw.toFloat() / nh.toFloat()) > wideAspectThreshold
                if (nextIsWide) {
                    spreads += DoublePageSpread(listOf(i))
                    i += 1
                } else {
                    spreads += DoublePageSpread(listOf(i, i + 1))
                    i += 2
                }
            }
        }
        return spreads
    }
}

/** Exact hue-preserving ColorMatrix filters matching Android `PageThemeFilter`. */
object DesktopPageThemeFilter {
    fun colorMatrix(theme: PageTheme): FloatArray? = when (theme) {
        PageTheme.ORIGINAL -> null
        PageTheme.SEPIA -> floatArrayOf(
            0.96f, 0f, 0f, 0f, 6f,
            0f, 0.91f, 0f, 0f, 3f,
            0f, 0f, 0.80f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
        PageTheme.DARK -> huePreservingInvertMatrix(
            bgR = 20f, bgG = 24f, bgB = 26f,
            fgR = 228f, fgG = 230f, fgB = 223f,
        )
        PageTheme.NIGHT -> huePreservingInvertMatrix(
            bgR = 10f, bgG = 11f, bgB = 12f,
            fgR = 216f, fgG = 200f, fgB = 168f,
        )
    }

    private fun huePreservingInvertMatrix(
        bgR: Float, bgG: Float, bgB: Float,
        fgR: Float, fgG: Float, fgB: Float,
    ): FloatArray {
        val sr = (fgR - bgR) / 255f
        val sg = (fgG - bgG) / 255f
        val sb = (fgB - bgB) / 255f
        return floatArrayOf(
            sr / 3f, -2f * sr / 3f, -2f * sr / 3f, 0f, fgR,
            -2f * sg / 3f, sg / 3f, -2f * sg / 3f, 0f, fgG,
            -2f * sb / 3f, -2f * sb / 3f, sb / 3f, 0f, fgB,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    fun colorFilter(theme: PageTheme): ColorFilter? =
        colorMatrix(theme)?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }

    fun backdropColor(theme: PageTheme): Color = when (theme) {
        PageTheme.ORIGINAL -> Color(0xFF090B0C)
        PageTheme.SEPIA -> Color(0xFF14120F)
        PageTheme.DARK -> Color(0xFF090B0C)
        PageTheme.NIGHT -> Color(0xFF050607)
    }

    fun pageFillColor(theme: PageTheme): Color = when (theme) {
        PageTheme.ORIGINAL -> Color.White
        PageTheme.SEPIA -> Color(0xFFF5E8CC)
        PageTheme.DARK -> Color(0xFF14181A)
        PageTheme.NIGHT -> Color(0xFF0A0B0C)
    }
}

object PdfCacheCodec {
    fun encodePageSizes(pages: List<PageSize>): String {
        val arr = JSONArray()
        for (p in pages) {
            arr.put(p.width.toDouble())
            arr.put(p.height.toDouble())
        }
        return arr.toString()
    }

    fun decodePageSizes(raw: String, expectedCount: Int): List<PageSize>? = runCatching {
        if (expectedCount <= 0 || raw.isBlank()) return null
        val arr = JSONArray(raw)
        if (arr.length() != expectedCount * 2) return null
        List(expectedCount) { i ->
            val w = arr.getDouble(i * 2).toFloat()
            val h = arr.getDouble(i * 2 + 1).toFloat()
            if (!w.isFinite() || !h.isFinite() || w <= 0f || h <= 0f) return null
            PageSize(w, h)
        }
    }.getOrNull()

    fun encodeCrops(crops: Map<Int, PageCrop>): String {
        val root = JSONObject()
        for ((page, c) in crops) {
            root.put(
                page.toString(),
                JSONArray().put(c.left.toDouble()).put(c.top.toDouble()).put(c.right.toDouble()).put(c.bottom.toDouble()),
            )
        }
        return root.toString()
    }

    fun decodeCrops(raw: String): Map<Int, PageCrop> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val map = HashMap<Int, PageCrop>()
            for (k in root.keys()) {
                val p = k.toIntOrNull() ?: continue
                val arr = root.optJSONArray(k) ?: continue
                if (arr.length() != 4) continue
                val l = arr.optDouble(0, 0.0).toFloat().coerceIn(0f, 0.45f)
                val t = arr.optDouble(1, 0.0).toFloat().coerceIn(0f, 0.45f)
                val r = arr.optDouble(2, 1.0).toFloat().coerceIn(l + 0.1f, 1f)
                val b = arr.optDouble(3, 1.0).toFloat().coerceIn(t + 0.1f, 1f)
                map[p] = PageCrop(l, t, r, b)
            }
            map
        }.getOrDefault(emptyMap())
    }
}

class DesktopReadingGeometry(
    val pages: List<PageSize>,
    val width: Float,
    val height: Float,
    val mode: ReadingMode,
    gap: Float = 10f,
    val rtl: Boolean = false,
) {
    val spreads: List<DoublePageSpread>
    val rects: List<PageRect>
    val documentHeight: Double

    init {
        if (pages.isEmpty()) {
            spreads = emptyList()
            rects = emptyList()
            documentHeight = 0.0
        } else if (mode == ReadingMode.CONTINUOUS) {
            spreads = pages.indices.map { DoublePageSpread(listOf(it)) }
            var top = 0.0
            rects = pages.map { page ->
                val scale = width / page.width
                val w = page.width * scale
                val h = page.height * scale
                PageRect(0.0, top, w, h).also { top += h + gap }
            }
            documentHeight = (top - gap).coerceAtLeast(0.0)
        } else if (mode == ReadingMode.PAPER) {
            val builtSpreads = ArrayList<DoublePageSpread>(pages.size * PaperReadingLayout.PARTS_PER_PAGE)
            val builtRects = arrayOfNulls<PageRect>(pages.size)
            val quadWFrac = PaperReadingLayout.LEFT_COL_END
            val quadHFrac = PaperReadingLayout.TOP_HALF_END
            for (pIdx in pages.indices) {
                val page = pages[pIdx]
                val qW = (page.width * quadWFrac).coerceAtLeast(1f)
                val qH = (page.height * quadHFrac).coerceAtLeast(1f)
                val scale = min(width / qW, height / qH)
                val w = qW * scale
                val h = qH * scale
                for (part in 0 until PaperReadingLayout.PARTS_PER_PAGE) {
                    val slotIdx = pIdx * PaperReadingLayout.PARTS_PER_PAGE + part
                    val slotLeft = slotIdx * width.toDouble()
                    val r = PageRect(slotLeft + (width - w) / 2.0, (height - h) / 2.0, w, h)
                    builtSpreads += DoublePageSpread(listOf(pIdx), part = part)
                    if (part == 0) builtRects[pIdx] = r
                }
            }
            spreads = builtSpreads
            rects = builtRects.map { it!! }
            documentHeight = height.toDouble()
        } else {
            spreads = if (mode == ReadingMode.DOUBLE_PAGE) {
                DesktopTilingMath.pairDoublePages(pages.map { it.width.roundToInt() to it.height.roundToInt() })
            } else {
                pages.indices.map { DoublePageSpread(listOf(it)) }
            }
            val builtRects = arrayOfNulls<PageRect>(pages.size)
            spreads.forEachIndexed { slotIdx, spread ->
                val visual = if (rtl) (spreads.lastIndex - slotIdx) else slotIdx
                val slotLeft = visual * width.toDouble()
                if (spread.pageIndices.size == 1) {
                    val pIdx = spread.pageIndices[0]
                    val page = pages[pIdx]
                    val scale = min(width / page.width, height / page.height)
                    val w = page.width * scale
                    val h = page.height * scale
                    builtRects[pIdx] = PageRect(slotLeft + (width - w) / 2.0, (height - h) / 2.0, w, h)
                } else {
                    val ordered = if (rtl) spread.pageIndices.asReversed() else spread.pageIndices
                    val leftIdx = ordered[0]
                    val rightIdx = ordered[1]
                    val pL = pages[leftIdx]
                    val pR = pages[rightIdx]
                    val halfW = ((width - gap) / 2f).coerceAtLeast(1f)
                    val sL = min(halfW / pL.width, height / pL.height)
                    val sR = min(halfW / pR.width, height / pR.height)
                    val wL = pL.width * sL
                    val hL = pL.height * sL
                    val wR = pR.width * sR
                    val hR = pR.height * sR
                    val totalW = wL + gap + wR
                    val startX = slotLeft + (width - totalW) / 2.0
                    builtRects[leftIdx] = PageRect(startX, (height - hL) / 2.0, wL, hL)
                    builtRects[rightIdx] = PageRect(startX + wL + gap, (height - hR) / 2.0, wR, hR)
                }
            }
            rects = builtRects.map { it!! }
            documentHeight = height.toDouble()
        }
    }

    fun slotForPage(page: Int): Int =
        spreads.indexOfFirst { page in it.pageIndices }.coerceAtLeast(0)
}
