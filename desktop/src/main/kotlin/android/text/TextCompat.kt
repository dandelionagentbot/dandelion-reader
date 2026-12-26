package android.text

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import org.jsoup.Jsoup
import org.jsoup.nodes.Entities

interface Spanned : CharSequence {
    fun <T> getSpans(start: Int, end: Int, type: Class<T>): Array<T>
    fun getSpanStart(tag: Any): Int
    fun getSpanEnd(tag: Any): Int
    fun getSpanFlags(tag: Any): Int
}

interface Spannable : Spanned {
    fun setSpan(what: Any, start: Int, end: Int, flags: Int)
    fun removeSpan(what: Any)
}

interface Editable : Spannable, Appendable

open class SpannableString(source: CharSequence) : Spannable {
    private val text: String = source.toString()

    override val length: Int get() = text.length
    override fun get(index: Int): Char = text[index]
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.subSequence(startIndex, endIndex)
    override fun toString(): String = text

    @Suppress("UNCHECKED_CAST")
    override fun <T> getSpans(start: Int, end: Int, type: Class<T>): Array<T> =
        java.lang.reflect.Array.newInstance(type, 0) as Array<T>

    override fun getSpanStart(tag: Any): Int = -1
    override fun getSpanEnd(tag: Any): Int = -1
    override fun getSpanFlags(tag: Any): Int = 0
    override fun setSpan(what: Any, start: Int, end: Int, flags: Int) {}
    override fun removeSpan(what: Any) {}
}

interface TextWatcher {
    fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int)
    fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int)
    fun afterTextChanged(s: Editable?)
}

object Html {
    const val FROM_HTML_MODE_LEGACY: Int = 0
    const val FROM_HTML_MODE_COMPACT: Int = 63

    @JvmStatic
    fun fromHtml(source: String): Spanned = fromHtml(source, FROM_HTML_MODE_LEGACY)

    @JvmStatic
    fun fromHtml(source: String, flags: Int): Spanned {
        val doc = Jsoup.parseBodyFragment(source)
        return SpannableString(doc.text())
    }

    @JvmStatic
    fun escapeHtml(text: CharSequence): String = Entities.escape(text.toString())
}

open class TextPaint : Paint {
    constructor() : super()
    constructor(paint: Paint) : super(paint)

    fun hasGlyph(string: String): Boolean = string.isNotEmpty()
}

abstract class Layout {
    enum class Alignment {
        ALIGN_NORMAL,
        ALIGN_OPPOSITE,
        ALIGN_CENTER,
    }

    abstract fun getHeight(): Int
    abstract fun draw(canvas: Canvas)
}

open class StaticLayout(
    private val source: CharSequence,
    private val paint: TextPaint,
    private val width: Int,
    private val align: Alignment,
    private val spacingMult: Float,
    private val spacingAdd: Float,
    private val includePad: Boolean,
) : Layout() {
    private val lines: List<String> = wrapLines(source.toString(), width.coerceAtLeast(40), paint.getTextSize())

    private fun wrapLines(text: String, maxWidthPx: Int, textSize: Float): List<String> {
        val approxCharPx = (textSize * 0.58f).coerceAtLeast(6f)
        val maxChars = (maxWidthPx / approxCharPx).toInt().coerceAtLeast(8)
        val out = ArrayList<String>()
        for (para in text.split('\n')) {
            if (para.isBlank()) {
                out += ""
                continue
            }
            val words = para.split(Regex("\\s+"))
            val cur = StringBuilder()
            for (w in words) {
                if (cur.isNotEmpty() && cur.length + 1 + w.length > maxChars) {
                    out += cur.toString()
                    cur.setLength(0)
                }
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(w)
            }
            if (cur.isNotEmpty()) out += cur.toString()
        }
        return out.ifEmpty { listOf("") }
    }

    override fun getHeight(): Int {
        val lineH = (paint.getTextSize() * 1.3f * spacingMult + spacingAdd).toInt().coerceAtLeast(14)
        return lines.size * lineH + if (includePad) 8 else 0
    }

    override fun draw(canvas: Canvas) {
        val lineH = (paint.getTextSize() * 1.3f * spacingMult + spacingAdd).coerceAtLeast(14f)
        var y = lineH
        for (line in lines) {
            canvas.drawText(line, 0f, y, paint)
            y += lineH
        }
    }
}
