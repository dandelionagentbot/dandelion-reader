package app.dandelion.reader.data

import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Normalized bounding rectangle in uncropped PDF page coordinates ([0f..1f] along width & height).
 * Stored identically across Android, Linux, and Windows so highlights survive DPI changes,
 * margin cropping, Paper-reading quadrant splits, and cross-platform DB sync.
 */
data class HighlightRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

object PdfHighlightCodec {
    fun encodeRects(rects: List<HighlightRect>): String {
        val arr = JSONArray()
        for (r in rects) {
            val l = r.left.coerceIn(0f, 1f)
            val t = r.top.coerceIn(0f, 1f)
            val ri = r.right.coerceIn(l, 1f)
            val b = r.bottom.coerceIn(t, 1f)
            if (ri - l <= 0.0001f || b - t <= 0.0001f) continue
            arr.put(
                JSONArray()
                    .put(round4(l))
                    .put(round4(t))
                    .put(round4(ri))
                    .put(round4(b)),
            )
        }
        return arr.toString()
    }

    fun decodeRects(raw: String): List<HighlightRect> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<HighlightRect>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONArray(i) ?: continue
                if (item.length() != 4) continue
                val l = item.optDouble(0, 0.0).toFloat().coerceIn(0f, 1f)
                val t = item.optDouble(1, 0.0).toFloat().coerceIn(0f, 1f)
                val r = item.optDouble(2, 0.0).toFloat().coerceIn(l, 1f)
                val b = item.optDouble(3, 0.0).toFloat().coerceIn(t, 1f)
                if (r - l > 0.0001f && b - t > 0.0001f) {
                    out += HighlightRect(l, t, r, b)
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun round4(v: Float): Double = (v * 10000.0).roundToInt() / 10000.0
}

data class HighlightColorPreset(
    val nameEn: String,
    val nameEs: String,
    val argb: Int,
)

/**
 * Curated highlighter presets and platform-independent HSV <-> ARGB math shared by Android and Desktop.
 */
object PdfHighlightColors {
    const val DEFAULT_COLOR: Int = 0xFFFACC15.toInt()

    val PRESETS: List<HighlightColorPreset> = listOf(
        HighlightColorPreset("Yellow", "Amarillo", 0xFFFACC15.toInt()),
        HighlightColorPreset("Green", "Verde", 0xFF4ADE80.toInt()),
        HighlightColorPreset("Blue", "Azul", 0xFF38BDF8.toInt()),
        HighlightColorPreset("Pink", "Rosa", 0xFFFB7185.toInt()),
        HighlightColorPreset("Purple", "Morado", 0xFFC084FC.toInt()),
        HighlightColorPreset("Orange", "Naranja", 0xFFFB923C.toInt()),
    )

    fun sanitizeColor(argb: Int): Int = (0xFF000000.toInt()) or (argb and 0x00FFFFFF)

    fun isPreset(argb: Int): Boolean {
        val clean = sanitizeColor(argb)
        return PRESETS.any { it.argb == clean }
    }

    /**
     * Blends [argb] toward white (`1 - strength`) as an opaque RGB color suitable for
     * Multiply blending on white/sepia PDF pages so black text stays crisp and unwashed.
     */
    fun multiplyTintArgb(argb: Int, strength: Float = 0.44f): Int {
        val s = strength.coerceIn(0.05f, 0.95f)
        val r = ((argb ushr 16) and 0xFF)
        val g = ((argb ushr 8) and 0xFF)
        val b = (argb and 0xFF)
        val mr = (255f + (r - 255f) * s).roundToInt().coerceIn(0, 255)
        val mg = (255f + (g - 255f) * s).roundToInt().coerceIn(0, 255)
        val mb = (255f + (b - 255f) * s).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (mr shl 16) or (mg shl 8) or mb
    }

    /** Translucent ARGB color suitable for SrcOver rendering on Dark/Night pages. */
    fun translucentArgb(argb: Int, alpha: Float = 0.36f): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (argb and 0x00FFFFFF)
    }

    fun toHexRgb(argb: Int): String {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return "#%02X%02X%02X".format(r, g, b)
    }

    fun parseHexRgb(raw: String): Int? {
        val clean = raw.trim().removePrefix("#")
        if (clean.length != 6) return null
        val rgb = clean.toIntOrNull(16) ?: return null
        return sanitizeColor(rgb)
    }

    fun hsvToArgb(hue: Float, saturation: Float, value: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (rf, gf, bf) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun argbToHsv(argb: Int): Triple<Float, Float, Float> {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val delta = cMax - cMin
        val h = when {
            delta < 1e-6f -> 0f
            cMax == r -> 60f * (((g - b) / delta) % 6f)
            cMax == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val s = if (cMax <= 1e-6f) 0f else (delta / cMax).coerceIn(0f, 1f)
        val v = cMax.coerceIn(0f, 1f)
        return Triple(h, s, v)
    }
}
