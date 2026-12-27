package app.dandelion.reader.data

import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Normalized point in uncropped PDF page coordinates ([0f..1f] along width & height),
 * or viewport-relative coordinates for EPUB sections.
 */
data class DrawingPoint(
    val x: Float,
    val y: Float,
)

data class DrawingColorPreset(
    val nameEn: String,
    val nameEs: String,
    val argb: Int,
)

/**
 * Curated drawing pen ink presets and stroke widths shared identically by Android and Desktop.
 */
object DrawingColors {
    const val DEFAULT_COLOR: Int = 0xFFE11D48.toInt() // Crisp crimson ink
    const val DEFAULT_STROKE_WIDTH: Float = 0.0040f
    const val MIN_STROKE_WIDTH: Float = 0.0016f
    const val MAX_STROKE_WIDTH: Float = 0.0160f

    val STROKE_PRESETS: List<Float> = listOf(0.0022f, 0.0040f, 0.0076f)

    val PRESETS: List<DrawingColorPreset> = listOf(
        DrawingColorPreset("Crimson", "Carmesí", 0xFFE11D48.toInt()),
        DrawingColorPreset("Cobalt", "Azul cobalto", 0xFF2563EB.toInt()),
        DrawingColorPreset("Emerald", "Esmeralda", 0xFF16A34A.toInt()),
        DrawingColorPreset("Amber", "Ámbar", 0xFFEA580C.toInt()),
        DrawingColorPreset("Violet", "Violeta", 0xFF9333EA.toInt()),
        DrawingColorPreset("Ink", "Tinta", 0xFF1F2937.toInt()),
    )

    fun sanitizeColor(argb: Int): Int = PdfHighlightColors.sanitizeColor(argb)

    fun sanitizeStrokeWidth(width: Float): Float =
        if (width.isFinite()) width.coerceIn(MIN_STROKE_WIDTH, MAX_STROKE_WIDTH) else DEFAULT_STROKE_WIDTH

    /**
     * Adjusts very dark ink strokes slightly on Dark/Night reading themes so black/charcoal ink
     * remains clearly legible without mutating the saved underlying ink color.
     */
    fun displayColorForTheme(argb: Int, darkPage: Boolean): Int {
        val clean = sanitizeColor(argb)
        if (!darkPage) return clean
        val r = (clean ushr 16) and 0xFF
        val g = (clean ushr 8) and 0xFF
        val b = clean and 0xFF
        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
        if (luma >= 72f) return clean
        val nr = (255 - r).coerceIn(180, 240)
        val ng = (255 - g).coerceIn(180, 240)
        val nb = (255 - b).coerceIn(180, 240)
        return (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
    }
}

object DrawingCodec {
    /**
     * Encodes points as a compact JSON array of `[x, y]` rounded to 4 decimals.
     * Applies lightweight distance decimation to keep SQLite rows small and rendering fast.
     */
    fun encodePoints(points: List<DrawingPoint>, minDelta: Float = 0.0012f): String {
        if (points.isEmpty()) return "[]"
        val simplified = simplify(points, minDelta)
        val arr = JSONArray()
        for (p in simplified) {
            arr.put(
                JSONArray()
                    .put(round4(p.x.coerceIn(0f, 1f)))
                    .put(round4(p.y.coerceIn(0f, 1f))),
            )
        }
        return arr.toString()
    }

    fun decodePoints(raw: String): List<DrawingPoint> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<DrawingPoint>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONArray(i) ?: continue
                if (item.length() != 2) continue
                val x = item.optDouble(0, Double.NaN).toFloat()
                val y = item.optDouble(1, Double.NaN).toFloat()
                if (x.isFinite() && y.isFinite()) {
                    out += DrawingPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun simplify(points: List<DrawingPoint>, minDelta: Float = 0.0012f): List<DrawingPoint> {
        if (points.size <= 2) return points.map { DrawingPoint(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) }
        val out = ArrayList<DrawingPoint>(points.size)
        val first = points.first()
        var lastX = first.x.coerceIn(0f, 1f)
        var lastY = first.y.coerceIn(0f, 1f)
        out += DrawingPoint(lastX, lastY)
        val minSq = minDelta * minDelta
        for (i in 1 until points.lastIndex) {
            val px = points[i].x.coerceIn(0f, 1f)
            val py = points[i].y.coerceIn(0f, 1f)
            val dx = px - lastX
            val dy = py - lastY
            if (dx * dx + dy * dy >= minSq) {
                out += DrawingPoint(px, py)
                lastX = px
                lastY = py
            }
        }
        val tail = points.last()
        val tx = tail.x.coerceIn(0f, 1f)
        val ty = tail.y.coerceIn(0f, 1f)
        if (out.size == 1 || abs(tx - lastX) > 1e-4f || abs(ty - lastY) > 1e-4f) {
            out += DrawingPoint(tx, ty)
        }
        return out
    }

    /**
     * Hit-tests whether normalized coordinate `(nx, ny)` touches a stroke within [radiusNorm].
     */
    fun hitsStroke(points: List<DrawingPoint>, nx: Float, ny: Float, radiusNorm: Float): Boolean {
        if (points.isEmpty()) return false
        val r = radiusNorm.coerceAtLeast(0.004f)
        if (points.size == 1) {
            return hypot(nx - points[0].x, ny - points[0].y) <= r
        }
        for (i in 0 until points.lastIndex) {
            val a = points[i]
            val b = points[i + 1]
            if (nx < min(a.x, b.x) - r || nx > max(a.x, b.x) + r ||
                ny < min(a.y, b.y) - r || ny > max(a.y, b.y) + r
            ) {
                continue
            }
            if (pointToSegmentDistance(nx, ny, a.x, a.y, b.x, b.y) <= r) return true
        }
        return false
    }

    internal fun pointToSegmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val vx = bx - ax
        val vy = by - ay
        val lenSq = vx * vx + vy * vy
        if (lenSq <= 1e-10f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * vx + (py - ay) * vy) / lenSq).coerceIn(0f, 1f)
        val projX = ax + t * vx
        val projY = ay + t * vy
        return hypot(px - projX, py - projY)
    }

    private fun round4(v: Float): Double = (v * 10000.0).roundToInt() / 10000.0
}

/**
 * Summary counts of locally saved annotations for a book, used by the Export/Share choice prompt.
 */
data class BookAnnotationSummary(
    val highlightCount: Int = 0,
    val commentCount: Int = 0,
    val drawingCount: Int = 0,
) {
    val hasAny: Boolean get() = highlightCount > 0 || commentCount > 0 || drawingCount > 0
}
