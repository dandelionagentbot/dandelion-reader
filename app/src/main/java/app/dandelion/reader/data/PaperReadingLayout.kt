package app.dandelion.reader.data

import kotlin.math.floor

/**
 * Shared geometry and pagination rules for Paper-reading mode.
 *
 * Each PDF page is split into 4 sequential parts following 2-column academic paper reading order:
 * - Part 0 (1/4): Left column, top half
 * - Part 1 (2/4): Left column, bottom half
 * - Part 2 (3/4): Right column, top half
 * - Part 3 (4/4): Right column, bottom half
 *
 * Small overlaps around the vertical midline and column gutter ensure lines straddling a split
 * boundary remain completely legible in both adjacent views.
 */
data class NormalizedCropBox(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val widthFraction: Float get() = (right - left).coerceAtLeast(0.05f)
    val heightFraction: Float get() = (bottom - top).coerceAtLeast(0.05f)
}

object PaperReadingLayout {
    const val PARTS_PER_PAGE = 4

    // Slight overlap at the gutter (0.5% each side) and vertical midline (3.5% each side) so
    // lines crossing the vertical split are never sliced in half while adjacent columns stay crisp.
    const val LEFT_COL_END = 0.505f
    const val RIGHT_COL_START = 0.495f
    const val TOP_HALF_END = 0.535f
    const val BOTTOM_HALF_START = 0.465f

    fun virtualPageCount(pdfPageCount: Int): Int = pdfPageCount.coerceAtLeast(0) * PARTS_PER_PAGE

    fun virtualSlot(pdfPage: Int, part: Int): Int =
        pdfPage.coerceAtLeast(0) * PARTS_PER_PAGE + part.coerceIn(0, PARTS_PER_PAGE - 1)

    fun pdfPageForSlot(slot: Int): Int = slot.coerceAtLeast(0) / PARTS_PER_PAGE

    fun partForSlot(slot: Int): Int = slot.coerceAtLeast(0) % PARTS_PER_PAGE

    fun fractionForPart(part: Int): Float = part.coerceIn(0, PARTS_PER_PAGE - 1) / PARTS_PER_PAGE.toFloat()

    fun partFromFraction(fraction: Float): Int =
        floor(fraction.coerceIn(0f, 0.9999f) * PARTS_PER_PAGE).toInt().coerceIn(0, PARTS_PER_PAGE - 1)

    /**
     * Composes a quadrant slice inside an optional base crop rectangle (e.g. detected white margins).
     */
    fun quadrantBounds(
        baseLeft: Float = 0f,
        baseTop: Float = 0f,
        baseRight: Float = 1f,
        baseBottom: Float = 1f,
        part: Int,
    ): NormalizedCropBox {
        val bw = (baseRight - baseLeft).coerceAtLeast(0.05f)
        val bh = (baseBottom - baseTop).coerceAtLeast(0.05f)
        val safePart = part.coerceIn(0, PARTS_PER_PAGE - 1)
        val qx0 = if (safePart < 2) 0f else RIGHT_COL_START
        val qx1 = if (safePart < 2) LEFT_COL_END else 1f
        val qy0 = if (safePart % 2 == 0) 0f else BOTTOM_HALF_START
        val qy1 = if (safePart % 2 == 0) TOP_HALF_END else 1f
        val l = (baseLeft + bw * qx0).coerceIn(0f, 0.95f)
        val t = (baseTop + bh * qy0).coerceIn(0f, 0.95f)
        val r = (baseLeft + bw * qx1).coerceIn(l + 0.05f, 1f)
        val b = (baseTop + bh * qy1).coerceIn(t + 0.05f, 1f)
        return NormalizedCropBox(l, t, r, b)
    }

    /**
     * Returns the quadrant index (0..3) containing normalized PDF page coordinates ([normX], [normY])
     * relative to the optional base crop box.
     */
    fun bestPartForNormalizedPoint(
        normX: Float,
        normY: Float,
        baseLeft: Float = 0f,
        baseTop: Float = 0f,
        baseRight: Float = 1f,
        baseBottom: Float = 1f,
    ): Int {
        val bw = (baseRight - baseLeft).coerceAtLeast(0.05f)
        val bh = (baseBottom - baseTop).coerceAtLeast(0.05f)
        val rx = ((normX - baseLeft) / bw).coerceIn(0f, 1f)
        val ry = ((normY - baseTop) / bh).coerceIn(0f, 1f)
        val col = if (rx < 0.5f) 0 else 1
        val row = if (ry < 0.5f) 0 else 1
        return col * 2 + row
    }
}
