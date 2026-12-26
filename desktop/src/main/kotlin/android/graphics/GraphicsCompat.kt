package android.graphics

import org.jetbrains.skia.Image as SkiaImage
import java.awt.Color as AwtColor
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.ArrayDeque
import javax.imageio.ImageIO

class Bitmap internal constructor(internal val image: BufferedImage) {
    private var recycled = false

    enum class Config {
        ALPHA_8,
        RGB_565,
        ARGB_4444,
        ARGB_8888,
        RGBA_F16,
        HARDWARE,
    }

    enum class CompressFormat {
        JPEG,
        PNG,
        WEBP,
        WEBP_LOSSY,
        WEBP_LOSSLESS,
    }

    val width: Int get() = image.width
    val height: Int get() = image.height

    fun isRecycled(): Boolean = recycled
    fun recycle() { recycled = true }

    fun getConfig(): Config = Config.ARGB_8888

    fun getPixel(x: Int, y: Int): Int = image.getRGB(x, y)
    fun setPixel(x: Int, y: Int, color: Int) { image.setRGB(x, y, color) }

    fun getPixels(pixels: IntArray, offset: Int, stride: Int, x: Int, y: Int, width: Int, height: Int) {
        image.getRGB(x, y, width, height, pixels, offset, stride)
    }

    fun setPixels(pixels: IntArray, offset: Int, stride: Int, x: Int, y: Int, width: Int, height: Int) {
        image.setRGB(x, y, width, height, pixels, offset, stride)
    }

    fun copy(config: Config, isMutable: Boolean): Bitmap {
        val dst = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB)
        val g = dst.createGraphics()
        try {
            g.drawImage(image, 0, 0, null)
        } finally {
            g.dispose()
        }
        return Bitmap(dst)
    }

    fun compress(format: CompressFormat, quality: Int, stream: OutputStream): Boolean {
        val target = when (format) {
            CompressFormat.JPEG -> {
                val rgb = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
                val g = rgb.createGraphics()
                try {
                    g.color = AwtColor.WHITE
                    g.fillRect(0, 0, image.width, image.height)
                    g.drawImage(image, 0, 0, null)
                } finally {
                    g.dispose()
                }
                rgb
            }
            else -> image
        }
        val fmtName = when (format) {
            CompressFormat.JPEG -> "jpg"
            else -> "png"
        }
        return ImageIO.write(target, fmtName, stream)
    }

    companion object {
        @JvmStatic
        fun createBitmap(width: Int, height: Int, config: Config): Bitmap {
            val type = if (config == Config.RGB_565) BufferedImage.TYPE_INT_RGB else BufferedImage.TYPE_INT_ARGB
            return Bitmap(BufferedImage(width.coerceAtLeast(1), height.coerceAtLeast(1), type))
        }

        @JvmStatic
        fun createBitmap(source: Bitmap, x: Int, y: Int, width: Int, height: Int): Bitmap {
            val sub = source.image.getSubimage(x, y, width, height)
            val copy = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
            val g = copy.createGraphics()
            try {
                g.drawImage(sub, 0, 0, null)
            } finally {
                g.dispose()
            }
            return Bitmap(copy)
        }

        @JvmStatic
        fun createBitmap(source: Bitmap, x: Int, y: Int, width: Int, height: Int, m: Matrix?, filter: Boolean): Bitmap =
            createBitmap(source, x, y, width, height)

        @JvmStatic
        fun createScaledBitmap(src: Bitmap, dstWidth: Int, dstHeight: Int, filter: Boolean): Bitmap {
            val dst = BufferedImage(dstWidth.coerceAtLeast(1), dstHeight.coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB)
            val g = dst.createGraphics()
            try {
                if (filter) g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.drawImage(src.image, 0, 0, dstWidth, dstHeight, null)
            } finally {
                g.dispose()
            }
            return Bitmap(dst)
        }
    }
}

object BitmapFactory {
    class Options {
        @JvmField var inJustDecodeBounds: Boolean = false
        @JvmField var inSampleSize: Int = 1
        @JvmField var inPreferredConfig: Bitmap.Config = Bitmap.Config.ARGB_8888
        @JvmField var outWidth: Int = -1
        @JvmField var outHeight: Int = -1
        @JvmField var outMimeType: String? = null
    }

    @JvmStatic
    fun decodeStream(stream: InputStream?): Bitmap? = decodeStream(stream, null, null)

    @JvmStatic
    fun decodeStream(stream: InputStream?, outPadding: Rect?, opts: Options?): Bitmap? {
        if (stream == null) return null
        val bytes = stream.readBytes()
        return decodeByteArray(bytes, 0, bytes.size, opts)
    }

    @JvmStatic
    fun decodeFile(pathName: String): Bitmap? = decodeFile(pathName, null)

    @JvmStatic
    fun decodeFile(pathName: String, opts: Options?): Bitmap? {
        val file = File(pathName)
        if (!file.isFile) return null
        val bytes = file.readBytes()
        return decodeByteArray(bytes, 0, bytes.size, opts)
    }

    @JvmStatic
    fun decodeByteArray(data: ByteArray, offset: Int, length: Int): Bitmap? =
        decodeByteArray(data, offset, length, null)

    @JvmStatic
    fun decodeByteArray(data: ByteArray, offset: Int, length: Int, opts: Options?): Bitmap? {
        if (length <= 0) return null
        val slice = if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length)
        val img = runCatching { ImageIO.read(ByteArrayInputStream(slice)) }.getOrNull()
            ?: decodeWithSkia(slice)
            ?: return null
        opts?.outWidth = img.width
        opts?.outHeight = img.height
        if (opts?.inJustDecodeBounds == true) return null
        val argb = if (img.type == BufferedImage.TYPE_INT_ARGB) img else {
            BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_ARGB).also { dst ->
                val g = dst.createGraphics()
                try {
                    g.drawImage(img, 0, 0, null)
                } finally {
                    g.dispose()
                }
            }
        }
        return Bitmap(argb)
    }

    private fun decodeWithSkia(bytes: ByteArray): BufferedImage? = runCatching {
        SkiaImage.makeFromEncoded(bytes).use { skiaImg ->
            val w = skiaImg.width
            val h = skiaImg.height
            if (w <= 0 || h <= 0) return null
            val skBmp = org.jetbrains.skia.Bitmap()
            try {
                if (!skBmp.allocN32Pixels(w, h) || !skiaImg.readPixels(skBmp)) return null
                val raw = skBmp.readPixels() ?: return null
                val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
                val pixels = IntArray(w * h)
                var p = 0
                for (i in pixels.indices) {
                    val b = raw[p].toInt() and 0xFF
                    val g = raw[p + 1].toInt() and 0xFF
                    val r = raw[p + 2].toInt() and 0xFF
                    val a = raw[p + 3].toInt() and 0xFF
                    pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    p += 4
                }
                out.setRGB(0, 0, w, h, pixels, 0, w)
                out
            } finally {
                skBmp.close()
            }
        }
    }.getOrNull()
}

open class Canvas(bitmap: Bitmap) {
    private val g: Graphics2D = bitmap.image.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    }
    private val width = bitmap.width
    private val height = bitmap.height
    private val savedTransforms = ArrayDeque<AffineTransform>()

    fun save(): Int {
        savedTransforms.push(g.transform)
        return savedTransforms.size
    }

    fun restore() {
        if (savedTransforms.isNotEmpty()) {
            g.transform = savedTransforms.pop()
        }
    }

    fun translate(dx: Float, dy: Float) {
        g.translate(dx.toDouble(), dy.toDouble())
    }

    fun scale(sx: Float, sy: Float) {
        g.scale(sx.toDouble(), sy.toDouble())
    }

    fun rotate(degrees: Float) {
        g.rotate(Math.toRadians(degrees.toDouble()))
    }

    fun drawColor(color: Int) {
        val prev = g.color
        g.color = AwtColor(color, true)
        g.fillRect(0, 0, width, height)
        g.color = prev
    }

    fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) {
        g.drawImage(bitmap.image, left.toInt(), top.toInt(), null)
    }

    fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: Rect, paint: Paint?) {
        val sx1 = src?.left ?: 0
        val sy1 = src?.top ?: 0
        val sx2 = src?.right ?: bitmap.width
        val sy2 = src?.bottom ?: bitmap.height
        g.drawImage(bitmap.image, dst.left, dst.top, dst.right, dst.bottom, sx1, sy1, sx2, sy2, null)
    }

    fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {
        drawBitmap(bitmap, src, Rect(dst.left.toInt(), dst.top.toInt(), dst.right.toInt(), dst.bottom.toInt()), paint)
    }

    fun drawRect(rect: Rect, paint: Paint) {
        g.color = AwtColor(paint.getColor(), true)
        g.fillRect(rect.left, rect.top, rect.width(), rect.height())
    }

    fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {
        g.color = AwtColor(paint.getColor(), true)
        g.fillRect(left.toInt(), top.toInt(), (right - left).toInt(), (bottom - top).toInt())
    }

    fun drawText(text: String, x: Float, y: Float, paint: Paint) {
        g.color = AwtColor(paint.getColor(), true)
        g.font = paint.toAwtFont()
        g.drawString(text, x, y)
    }
}

open class Paint {
    private var color: Int = Color.BLACK
    private var textSize: Float = 16f
    private var antiAlias: Boolean = true
    private var typeface: Typeface = Typeface.DEFAULT

    constructor()
    constructor(flags: Int)
    constructor(paint: Paint) {
        this.color = paint.color
        this.textSize = paint.textSize
        this.antiAlias = paint.antiAlias
        this.typeface = paint.typeface
    }

    fun getColor(): Int = color
    fun setColor(color: Int) { this.color = color }
    fun getTextSize(): Float = textSize
    fun setTextSize(textSize: Float) { this.textSize = textSize }
    fun setAntiAlias(aa: Boolean) { this.antiAlias = aa }
    fun getTypeface(): Typeface = typeface
    fun setTypeface(typeface: Typeface?): Typeface {
        this.typeface = typeface ?: Typeface.DEFAULT
        return this.typeface
    }

    internal fun toAwtFont(): Font = typeface.awtFont.deriveFont(textSize)
}

class Typeface internal constructor(internal val awtFont: Font) {
    companion object {
        @JvmField val DEFAULT: Typeface = Typeface(Font(Font.SANS_SERIF, Font.PLAIN, 16))
        @JvmField val DEFAULT_BOLD: Typeface = Typeface(Font(Font.SANS_SERIF, Font.BOLD, 16))
        @JvmField val MONOSPACE: Typeface = Typeface(Font(Font.MONOSPACED, Font.PLAIN, 16))
        @JvmField val SERIF: Typeface = Typeface(Font(Font.SERIF, Font.PLAIN, 16))

        @JvmStatic
        fun createFromFile(file: File): Typeface = runCatching {
            Typeface(Font.createFont(Font.TRUETYPE_FONT, file).deriveFont(16f))
        }.getOrDefault(DEFAULT)

        @JvmStatic
        fun createFromFile(path: String): Typeface = createFromFile(File(path))
    }
}

class Rect @JvmOverloads constructor(
    @JvmField var left: Int = 0,
    @JvmField var top: Int = 0,
    @JvmField var right: Int = 0,
    @JvmField var bottom: Int = 0,
) {
    fun width(): Int = right - left
    fun height(): Int = bottom - top
    fun set(left: Int, top: Int, right: Int, bottom: Int) {
        this.left = left; this.top = top; this.right = right; this.bottom = bottom
    }
}

class RectF @JvmOverloads constructor(
    @JvmField var left: Float = 0f,
    @JvmField var top: Float = 0f,
    @JvmField var right: Float = 0f,
    @JvmField var bottom: Float = 0f,
) {
    fun width(): Float = right - left
    fun height(): Float = bottom - top
}

class Point @JvmOverloads constructor(@JvmField var x: Int = 0, @JvmField var y: Int = 0)
class PointF @JvmOverloads constructor(@JvmField var x: Float = 0f, @JvmField var y: Float = 0f)

class Matrix {
    fun reset() {}
    fun postRotate(degrees: Float): Boolean = true
    fun postScale(sx: Float, sy: Float): Boolean = true
}

object Color {
    const val BLACK: Int = 0xFF000000.toInt()
    const val WHITE: Int = 0xFFFFFFFF.toInt()
    const val TRANSPARENT: Int = 0x00000000
    const val RED: Int = 0xFFFF0000.toInt()
    const val GREEN: Int = 0xFF00FF00.toInt()
    const val BLUE: Int = 0xFF0000FF.toInt()
    const val GRAY: Int = 0xFF888888.toInt()

    @JvmStatic fun rgb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    @JvmStatic fun argb(a: Int, r: Int, g: Int, b: Int): Int = ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    @JvmStatic fun parseColor(colorString: String): Int {
        val hex = colorString.removePrefix("#")
        return when (hex.length) {
            6 -> (0xFF000000L or hex.toLong(16)).toInt()
            8 -> hex.toLong(16).toInt()
            else -> BLACK
        }
    }
}
