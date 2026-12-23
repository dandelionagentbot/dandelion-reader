package app.dandelion.reader.desktop

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorInfo
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.svg.SVGDOM
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Renders the official Android Dandelion Reader SVG (`branding/dandelion-reader.svg`)
 * into high-resolution desktop icons:
 * - `dandelion-reader.png` (512x512 RGBA PNG for Linux AppImage, `.deb`, and Compose window icon)
 * - `dandelion-reader.ico` (multi-resolution Windows icon: 16, 24, 32, 48, 64, 128, 256 px)
 */
fun main(args: Array<String>) {
    val icoFile = File(args.firstOrNull() ?: "desktop/src/main/resources/dandelion-reader.ico")
    val pngFile = File(icoFile.parentFile, "dandelion-reader.png")
    icoFile.parentFile?.mkdirs()

    val svgBytes = locateBrandingSvg().readBytes()
    val png512 = renderAndroidIconPng(svgBytes, sizePx = 512)
    pngFile.writeBytes(png512)

    val sizes = listOf(16, 24, 32, 48, 64, 128, 256)
    val entries = sizes.map { size ->
        if (size <= 64) {
            IcoEntry(size, renderAndroidIconBmpDib(svgBytes, size))
        } else {
            IcoEntry(size, renderAndroidIconPng(svgBytes, size))
        }
    }
    icoFile.writeBytes(buildMultiResIco(entries))
    println("Generated Linux/window icon: ${pngFile.absolutePath} (${pngFile.length()} bytes, 512x512)")
    println("Generated Windows icon: ${icoFile.absolutePath} (${icoFile.length()} bytes, sizes=$sizes)")
}

private data class IcoEntry(val size: Int, val payload: ByteArray)

private fun locateBrandingSvg(): File {
    val candidates = listOf(
        File("branding/dandelion-reader.svg"),
        File("../branding/dandelion-reader.svg"),
        File("desktop/src/main/resources/dandelion-reader.svg"),
        File("src/main/resources/dandelion-reader.svg"),
    )
    return candidates.firstOrNull { it.isFile }
        ?: error("Could not locate branding/dandelion-reader.svg from ${File(".").absolutePath}")
}

/**
 * Renders the Android adaptive icon viewport (`18..90` of `108x108`) with clean rounded-square
 * corners matching Android's adaptive icon silhouette and supersampled anti-aliasing.
 */
private fun renderAndroidIconSurface(svgBytes: ByteArray, sizePx: Int): Surface {
    val surface = Surface.makeRasterN32Premul(sizePx, sizePx)
    val canvas = surface.canvas
    val dom = SVGDOM(Data.makeFromBytes(svgBytes))
    try {
        val f = sizePx.toFloat()
        val inset = f * 0.03f
        val drawSide = f - inset * 2f
        val radius = drawSide * 0.22f
        val clipRRect = RRect.makeXYWH(inset, inset, drawSide, drawSide, radius)
        val save = canvas.save()
        try {
            canvas.clipRRect(clipRRect, antiAlias = true)
            // Exact Android adaptive visible window: 72x72 centered inside 108x108 (18..90).
            val scale = drawSide / 72f
            canvas.translate(inset - 18f * scale, inset - 18f * scale)
            canvas.scale(scale, scale)
            dom.setContainerSize(108f, 108f)
            dom.render(canvas)
        } finally {
            canvas.restoreToCount(save)
        }
    } finally {
        dom.close()
    }
    return surface
}

private fun renderAndroidIconPng(svgBytes: ByteArray, sizePx: Int): ByteArray {
    val surface = renderAndroidIconSurface(svgBytes, sizePx)
    return try {
        val image = surface.makeImageSnapshot()
        try {
            image.encodeToData(EncodedImageFormat.PNG)?.bytes
                ?: error("Failed to encode ${sizePx}x${sizePx} PNG icon")
        } finally {
            image.close()
        }
    } finally {
        surface.close()
    }
}

/**
 * Encodes a standard 32-bit BGRA Windows ICO DIB (BITMAPINFOHEADER + bottom-up BGRA pixels + AND mask)
 * for maximum compatibility across all Windows Explorer, taskbar, shortcut, and Win32 icon sizes.
 */
private fun renderAndroidIconBmpDib(svgBytes: ByteArray, sizePx: Int): ByteArray {
    val surface = renderAndroidIconSurface(svgBytes, sizePx)
    val bgraPixels: ByteArray = try {
        val image = surface.makeImageSnapshot()
        try {
            val info = ImageInfo(
                ColorInfo(ColorType.BGRA_8888, ColorAlphaType.UNPREMUL, null),
                sizePx,
                sizePx,
            )
            val bitmap = Bitmap()
            bitmap.allocPixels(info)
            require(image.readPixels(bitmap, 0, 0)) { "Failed to read BGRA pixels for ${sizePx}px icon" }
            bitmap.readPixels(info, sizePx * 4, 0, 0)
                ?: error("Failed to extract BGRA buffer for ${sizePx}px icon")
        } finally {
            image.close()
        }
    } finally {
        surface.close()
    }

    val andRowBytes = ((sizePx + 31) / 32) * 4
    val xorSize = sizePx * sizePx * 4
    val andSize = andRowBytes * sizePx

    val baos = ByteArrayOutputStream(40 + xorSize + andSize)
    DataOutputStream(baos).use { out ->
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        // BITMAPINFOHEADER (40 bytes)
        writeIntLE(40)              // biSize
        writeIntLE(sizePx)          // biWidth
        writeIntLE(sizePx * 2)      // biHeight (XOR + AND)
        writeShortLE(1)             // biPlanes
        writeShortLE(32)            // biBitCount
        writeIntLE(0)               // biCompression = BI_RGB
        writeIntLE(xorSize + andSize) // biSizeImage
        writeIntLE(0)               // biXPelsPerMeter
        writeIntLE(0)               // biYPelsPerMeter
        writeIntLE(0)               // biClrUsed
        writeIntLE(0)               // biClrImportant

        // XOR bitmap (bottom-up BGRA rows)
        val rowBytes = sizePx * 4
        for (y in sizePx - 1 downTo 0) {
            out.write(bgraPixels, y * rowBytes, rowBytes)
        }

        // AND mask (bottom-up 1bpp, 1 = transparent where alpha == 0)
        for (y in sizePx - 1 downTo 0) {
            val maskRow = ByteArray(andRowBytes)
            for (x in 0 until sizePx) {
                val alpha = bgraPixels[(y * sizePx + x) * 4 + 3].toInt() and 0xFF
                if (alpha < 128) {
                    maskRow[x / 8] = (maskRow[x / 8].toInt() or (1 shl (7 - (x % 8)))).toByte()
                }
            }
            out.write(maskRow)
        }
    }
    return baos.toByteArray()
}

private fun buildMultiResIco(entries: List<IcoEntry>): ByteArray {
    val baos = ByteArrayOutputStream()
    DataOutputStream(baos).use { out ->
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        // ICONDIR header
        writeShortLE(0)             // reserved
        writeShortLE(1)             // type = icon
        writeShortLE(entries.size)  // image count

        var offset = 6 + entries.size * 16
        for (entry in entries) {
            val dimByte = if (entry.size >= 256) 0 else entry.size
            out.write(dimByte)          // bWidth
            out.write(dimByte)          // bHeight
            out.write(0)                // bColorCount
            out.write(0)                // bReserved
            writeShortLE(1)             // wPlanes
            writeShortLE(32)            // wBitCount
            writeIntLE(entry.payload.size)
            writeIntLE(offset)
            offset += entry.payload.size
        }
        for (entry in entries) {
            out.write(entry.payload)
        }
    }
    return baos.toByteArray()
}
