package app.dandelion.reader.reader

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import org.jetbrains.skia.Bitmap as SkiaBitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorInfo
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Native Google PDFium backend loaded via JNA for Evince/Chrome-class PDF rendering speed and
 * FreeType-hinted text sharpness on Linux x64 and Windows x64.
 *
 * PDFium is not internally thread-safe across documents, so all native calls serialize through
 * [pdfiumLock]. Individual full-page renders complete in ~5–20 ms in native C++ with direct
 * BGRA_8888 pixel output straight into Skia (zero BufferedImage or Java2D overhead).
 */
internal object DesktopPdfium {
    private const val FPDF_ANNOT = 0x01
    private const val FPDF_LCD_TEXT = 0x02
    private const val FPDF_BITMAP_BGRA = 4
    private const val PDFIUM_CACHE_VERSION = "chromium-8230"

    @Structure.FieldOrder("version", "m_pUserFontPaths", "m_pIsolate", "m_v8EmbedderSlot")
    open class FpdfLibraryConfig : Structure() {
        @JvmField var version: Int = 2
        @JvmField var m_pUserFontPaths: Pointer? = null
        @JvmField var m_pIsolate: Pointer? = null
        @JvmField var m_v8EmbedderSlot: Int = 0
    }

    internal interface PdfiumLibrary : Library {
        fun FPDF_InitLibraryWithConfig(config: FpdfLibraryConfig)
        fun FPDF_DestroyLibrary()
        fun FPDF_LoadDocument(filePathUtf8: ByteArray, password: ByteArray?): Pointer?
        fun FPDF_CloseDocument(document: Pointer)
        fun FPDF_GetPageCount(document: Pointer): Int
        fun FPDF_LoadPage(document: Pointer, pageIndex: Int): Pointer?
        fun FPDF_ClosePage(page: Pointer)
        fun FPDF_GetPageWidthF(page: Pointer): Float
        fun FPDF_GetPageHeightF(page: Pointer): Float
        fun FPDFBitmap_CreateEx(width: Int, height: Int, format: Int, firstScan: Pointer?, stride: Int): Pointer?
        fun FPDFBitmap_FillRect(bitmap: Pointer, left: Int, top: Int, width: Int, height: Int, color: Long)
        fun FPDFBitmap_GetBuffer(bitmap: Pointer): Pointer?
        fun FPDFBitmap_GetStride(bitmap: Pointer): Int
        fun FPDFBitmap_Destroy(bitmap: Pointer)
        fun FPDF_RenderPageBitmap(
            bitmap: Pointer,
            page: Pointer,
            startX: Int,
            startY: Int,
            sizeX: Int,
            sizeY: Int,
            rotate: Int,
            flags: Int,
        )
    }

    internal val pdfiumLock = Any()
    @Volatile private var initialized = false
    @Volatile private var lib: PdfiumLibrary? = null

    val isAvailable: Boolean
        get() = ensureLoaded() != null

    private fun ensureLoaded(): PdfiumLibrary? {
        if (initialized) return lib
        synchronized(pdfiumLock) {
            if (initialized) return lib
            initialized = true
            lib = runCatching {
                val extracted = extractNativeLibrary() ?: return@runCatching null
                val loaded = Native.load(extracted.absolutePath, PdfiumLibrary::class.java)
                val cfg = FpdfLibraryConfig().apply {
                    version = 2
                    m_pUserFontPaths = null
                    m_pIsolate = null
                    m_v8EmbedderSlot = 0
                }
                loaded.FPDF_InitLibraryWithConfig(cfg)
                loaded
            }.getOrNull()
            return lib
        }
    }

    private fun extractNativeLibrary(): File? {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val arch = System.getProperty("os.arch").orEmpty().lowercase()
        val isX64 = arch == "amd64" || arch == "x86_64"
        if (!isX64) return null
        val (resourcePath, fileName) = when {
            os.contains("win") -> "native/windows-x64/pdfium.dll" to "pdfium.dll"
            os.contains("linux") -> "native/linux-x64/libpdfium.so" to "libpdfium.so"
            else -> return null
        }
        val stream = DesktopPdfium::class.java.classLoader?.getResourceAsStream(resourcePath) ?: return null
        val cacheDir = File(System.getProperty("java.io.tmpdir"), "dandelion-pdfium-$PDFIUM_CACHE_VERSION").apply { mkdirs() }
        val target = File(cacheDir, fileName)
        if (!target.isFile || target.length() == 0L) {
            val tmp = File(cacheDir, "$fileName.${ProcessHandle.current().pid()}.tmp")
            stream.use { inp ->
                tmp.outputStream().use { out -> inp.copyTo(out) }
            }
            runCatching {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }.onFailure {
                if (!target.isFile || target.length() == 0L) {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } else {
                    tmp.delete()
                }
            }
        } else {
            stream.close()
        }
        return target
    }

    private fun utf8CString(value: String): ByteArray {
        val raw = value.toByteArray(Charsets.UTF_8)
        val out = ByteArray(raw.size + 1)
        System.arraycopy(raw, 0, out, 0, raw.size)
        return out
    }

    class NativeDocument internal constructor(
        private val native: PdfiumLibrary,
        private var handle: Pointer?,
        val pageCount: Int,
    ) : AutoCloseable {

        @Volatile private var closed = false
        private var cachedPageIndex = -1
        private var cachedPageHandle: Pointer? = null

        private fun getOrLoadPageLocked(pageIndex: Int): Pointer? {
            val doc = handle ?: return null
            if (cachedPageIndex == pageIndex && cachedPageHandle != null) return cachedPageHandle
            cachedPageHandle?.let { native.FPDF_ClosePage(it) }
            cachedPageHandle = native.FPDF_LoadPage(doc, pageIndex)
            cachedPageIndex = if (cachedPageHandle != null) pageIndex else -1
            return cachedPageHandle
        }

        fun measurePageSizes(): List<PageSize> = synchronized(pdfiumLock) {
            if (closed || handle == null) return emptyList()
            val out = ArrayList<PageSize>(pageCount)
            for (i in 0 until pageCount) {
                val p = getOrLoadPageLocked(i)
                if (p != null) {
                    val w = native.FPDF_GetPageWidthF(p).coerceAtLeast(1f)
                    val h = native.FPDF_GetPageHeightF(p).coerceAtLeast(1f)
                    out += PageSize(w, h)
                } else {
                    out += PageSize(612f, 792f)
                }
            }
            out
        }

        /**
         * Detects tight white-margin bounds using a ~2 ms native PDFium probe render.
         */
        fun detectCrop(pageIndex: Int, pageSize: PageSize): PageCrop = synchronized(pdfiumLock) {
            if (closed || handle == null) return PageCrop()
            val page = getOrLoadPageLocked(pageIndex) ?: return PageCrop()
            val safeW = pageSize.width.coerceAtLeast(1f)
            val safeH = pageSize.height.coerceAtLeast(1f)
            val probeW = 320
            val probeH = (probeW * (safeH / safeW)).roundToInt().coerceIn(32, 640)
            val bmp = native.FPDFBitmap_CreateEx(probeW, probeH, FPDF_BITMAP_BGRA, null, 0) ?: return PageCrop()
            try {
                native.FPDFBitmap_FillRect(bmp, 0, 0, probeW, probeH, 0xFFFFFFFFL)
                native.FPDF_RenderPageBitmap(bmp, page, 0, 0, probeW, probeH, 0, FPDF_ANNOT)
                val buf = native.FPDFBitmap_GetBuffer(bmp) ?: return PageCrop()
                val stride = native.FPDFBitmap_GetStride(bmp)
                val bytes = buf.getByteArray(0, stride * probeH)
                val threshold = 242
                var minX = probeW
                var maxX = 0
                var minY = probeH
                var maxY = 0
                var found = false
                for (y in 0 until probeH) {
                    val row = y * stride
                    for (x in 0 until probeW) {
                        val off = row + (x shl 2)
                        val b = bytes[off].toInt() and 0xFF
                        val g = bytes[off + 1].toInt() and 0xFF
                        val r = bytes[off + 2].toInt() and 0xFF
                        if (r < threshold || g < threshold || b < threshold) {
                            found = true
                            if (x < minX) minX = x
                            if (x > maxX) maxX = x
                            if (y < minY) minY = y
                            if (y > maxY) maxY = y
                        }
                    }
                }
                if (!found) return PageCrop()
                val padX = (probeW * 0.025f).roundToInt()
                val padY = (probeH * 0.025f).roundToInt()
                val l = ((minX - padX).coerceAtLeast(0).toFloat() / probeW).coerceIn(0f, 0.35f)
                val t = ((minY - padY).coerceAtLeast(0).toFloat() / probeH).coerceIn(0f, 0.35f)
                val r = ((maxX + padX).coerceAtMost(probeW).toFloat() / probeW).coerceIn(l + 0.3f, 1f)
                val b = ((maxY + padY).coerceAtMost(probeH).toFloat() / probeH).coerceIn(t + 0.3f, 1f)
                PageCrop(l, t, r, b)
            } finally {
                native.FPDFBitmap_Destroy(bmp)
            }
        }

        /**
         * Renders [pageIndex] (optionally cropped to [crop]) straight to exact physical pixels
         * ([outW] x [outH]) with native FreeType hinting (and optional LCD subpixel text).
         */
        fun renderExact(
            pageIndex: Int,
            outW: Int,
            outH: Int,
            crop: PageCrop,
            lcdText: Boolean,
        ): ImageBitmap? = synchronized(pdfiumLock) {
            if (closed || handle == null || outW <= 0 || outH <= 0) return null
            val page = getOrLoadPageLocked(pageIndex) ?: return null
            val bmp = native.FPDFBitmap_CreateEx(outW, outH, FPDF_BITMAP_BGRA, null, 0) ?: return null
            try {
                native.FPDFBitmap_FillRect(bmp, 0, 0, outW, outH, 0xFFFFFFFFL)
                val flags = if (lcdText) (FPDF_ANNOT or FPDF_LCD_TEXT) else FPDF_ANNOT
                if (crop.isCropped) {
                    val fullW = max(outW, (outW / crop.widthFraction.coerceAtLeast(0.1f)).roundToInt())
                    val fullH = max(outH, (outH / crop.heightFraction.coerceAtLeast(0.1f)).roundToInt())
                    val startX = -(crop.left * fullW).roundToInt()
                    val startY = -(crop.top * fullH).roundToInt()
                    native.FPDF_RenderPageBitmap(bmp, page, startX, startY, fullW, fullH, 0, flags)
                } else {
                    native.FPDF_RenderPageBitmap(bmp, page, 0, 0, outW, outH, 0, flags)
                }
                val buf = native.FPDFBitmap_GetBuffer(bmp) ?: return null
                val stride = native.FPDFBitmap_GetStride(bmp)
                val rowBytes = outW * 4
                val pixels = if (stride == rowBytes) {
                    buf.getByteArray(0, rowBytes * outH)
                } else {
                    val packed = ByteArray(rowBytes * outH)
                    for (y in 0 until outH) {
                        buf.read((y.toLong() * stride), packed, y * rowBytes, rowBytes)
                    }
                    packed
                }
                val info = ImageInfo(ColorInfo(ColorType.BGRA_8888, ColorAlphaType.OPAQUE, null), outW, outH)
                val skiaBitmap = SkiaBitmap()
                if (skiaBitmap.installPixels(info, pixels, rowBytes)) {
                    skiaBitmap.setImmutable()
                    return skiaBitmap.asComposeImageBitmap()
                }
                skiaBitmap.close()
                null
            } finally {
                native.FPDFBitmap_Destroy(bmp)
            }
        }

        /**
         * Renders [pageIndex] directly to a PNG file on disk (scaled to fit within [maxEdge] pixels).
         * Used for on-demand rendering of local PDF comic pages in Manga mode.
         */
        fun renderPageToPng(pageIndex: Int, maxEdge: Int, target: File): Boolean = synchronized(pdfiumLock) {
            if (closed || handle == null || pageIndex !in 0 until pageCount) return false
            val page = getOrLoadPageLocked(pageIndex) ?: return false
            val pageW = native.FPDF_GetPageWidthF(page).coerceAtLeast(1f)
            val pageH = native.FPDF_GetPageHeightF(page).coerceAtLeast(1f)
            val scale = (maxEdge.toFloat() / max(pageW, pageH)).coerceIn(0.25f, 4.0f)
            val outW = (pageW * scale).roundToInt().coerceAtLeast(1)
            val outH = (pageH * scale).roundToInt().coerceAtLeast(1)
            val bmp = native.FPDFBitmap_CreateEx(outW, outH, FPDF_BITMAP_BGRA, null, 0) ?: return false
            try {
                native.FPDFBitmap_FillRect(bmp, 0, 0, outW, outH, 0xFFFFFFFFL)
                native.FPDF_RenderPageBitmap(bmp, page, 0, 0, outW, outH, 0, FPDF_ANNOT)
                val buf = native.FPDFBitmap_GetBuffer(bmp) ?: return false
                val stride = native.FPDFBitmap_GetStride(bmp)
                val rowBytes = outW * 4
                val pixels = if (stride == rowBytes) {
                    buf.getByteArray(0, rowBytes * outH)
                } else {
                    val packed = ByteArray(rowBytes * outH)
                    for (y in 0 until outH) {
                        buf.read(y.toLong() * stride, packed, y * rowBytes, rowBytes)
                    }
                    packed
                }
                val info = ImageInfo(ColorInfo(ColorType.BGRA_8888, ColorAlphaType.OPAQUE, null), outW, outH)
                val skiaBitmap = SkiaBitmap()
                try {
                    if (!skiaBitmap.installPixels(info, pixels, rowBytes)) return false
                    skiaBitmap.setImmutable()
                    val skiaImage = org.jetbrains.skia.Image.makeFromBitmap(skiaBitmap)
                    try {
                        val encoded = skiaImage.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG) ?: return false
                        target.parentFile?.mkdirs()
                        val part = File(target.parentFile, "${target.name}.part")
                        try {
                            part.writeBytes(encoded.bytes)
                            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        } finally {
                            part.delete()
                        }
                        true
                    } finally {
                        skiaImage.close()
                    }
                } finally {
                    skiaBitmap.close()
                }
            } finally {
                native.FPDFBitmap_Destroy(bmp)
            }
        }

        override fun close() {
            synchronized(pdfiumLock) {
                if (closed) return
                closed = true
                cachedPageHandle?.let { native.FPDF_ClosePage(it) }
                cachedPageHandle = null
                cachedPageIndex = -1
                handle?.let { native.FPDF_CloseDocument(it) }
                handle = null
            }
        }
    }

    fun openDocument(file: File, password: String? = null): NativeDocument? {
        val native = ensureLoaded() ?: return null
        return synchronized(pdfiumLock) {
            val pathBytes = utf8CString(file.absolutePath)
            val passBytes = password?.let(::utf8CString)
            val doc = native.FPDF_LoadDocument(pathBytes, passBytes) ?: return null
            val count = native.FPDF_GetPageCount(doc)
            if (count <= 0) {
                native.FPDF_CloseDocument(doc)
                return null
            }
            NativeDocument(native, doc, count)
        }
    }
}
