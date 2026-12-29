package app.dandelion.reader.desktop

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorInfo
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RRect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Shader
import org.jetbrains.skia.Surface
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Base64

/**
 * Renders the master Dandelion Reader icon artwork (`branding/dandelion-reader.png`)
 * into unified Desktop and Android icon assets:
 * - `desktop/src/main/resources/dandelion-reader.png` (512x512 RGBA squircle PNG)
 * - `desktop/src/main/resources/dandelion-reader.ico` (multi-res Windows ICO: 16..256 px)
 * - `branding/dandelion-reader.svg` & `desktop/src/main/resources/dandelion-reader.svg`
 * - `app/src/main/res/mipmap-{mdpi..xxxhdpi}/ic_launcher_foreground.png` (Android adaptive foreground)
 * - `app/src/main/res/drawable-nodpi/dandelion_mark.png` (512x512 in-app Android brand mark)
 */
fun main(args: Array<String>) {
    val icoFile = File(args.firstOrNull() ?: "desktop/src/main/resources/dandelion-reader.ico").absoluteFile
    val desktopResDir = icoFile.parentFile!!
    val pngFile = File(desktopResDir, "dandelion-reader.png")
    val desktopSvgFile = File(desktopResDir, "dandelion-reader.svg")
    desktopResDir.mkdirs()

    val masterFile = locateBrandingMasterPng()
    val repoRoot = masterFile.parentFile!!.parentFile!!
    val brandingSvgFile = File(masterFile.parentFile, "dandelion-reader.svg")
    val master = Image.makeFromEncoded(masterFile.readBytes())
    try {
        // 1. Desktop 512x512 rounded-square icon (Linux AppImage, .deb, Compose window & tray)
        val png512 = renderRoundedIconPng(master, sizePx = 512, insetFraction = 0.03f, radiusFraction = 0.22f)
        pngFile.writeBytes(png512)

        // 2. Multi-resolution Windows ICO (16..256 px)
        val sizes = listOf(16, 24, 32, 48, 64, 128, 256)
        val entries = sizes.map { size ->
            if (size <= 64) {
                IcoEntry(size, renderRoundedIconBmpDib(master, size))
            } else {
                IcoEntry(size, renderRoundedIconPng(master, sizePx = size, insetFraction = 0.03f, radiusFraction = 0.22f))
            }
        }
        icoFile.writeBytes(buildMultiResIco(entries))

        // 3. Unified SVG wrapper (Linux hicolor scalable icon + DesktopPortTest consistency)
        val svgContent = buildEmbeddedPngSvg(png512)
        brandingSvgFile.writeText(svgContent, Charsets.UTF_8)
        desktopSvgFile.writeText(svgContent, Charsets.UTF_8)

        // 4. Android adaptive launcher foreground mipmaps + in-app squircle brand mark
        val androidResDir = File(repoRoot, "app/src/main/res")
        if (androidResDir.isDirectory) {
            val mipmapBuckets = listOf(
                "mipmap-mdpi" to 108,
                "mipmap-hdpi" to 162,
                "mipmap-xhdpi" to 216,
                "mipmap-xxhdpi" to 324,
                "mipmap-xxxhdpi" to 432,
            )
            for ((bucket, px) in mipmapBuckets) {
                val outFile = File(androidResDir, "$bucket/ic_launcher_foreground.png")
                outFile.parentFile?.mkdirs()
                outFile.writeBytes(renderAndroidAdaptiveForegroundPng(master, sizePx = px))
            }
            val inAppMark = File(androidResDir, "drawable-nodpi/dandelion_mark.png")
            inAppMark.parentFile?.mkdirs()
            inAppMark.writeBytes(renderRoundedIconPng(master, sizePx = 512, insetFraction = 0.0f, radiusFraction = 0.22f))
            println("Generated Android adaptive foreground mipmaps and in-app mark: ${inAppMark.absolutePath}")
        }

        println("Generated Linux/window icon: ${pngFile.absolutePath} (${pngFile.length()} bytes, 512x512)")
        println("Generated Windows icon: ${icoFile.absolutePath} (${icoFile.length()} bytes, sizes=$sizes)")
    } finally {
        master.close()
    }
}

private data class IcoEntry(val size: Int, val payload: ByteArray)

private fun locateBrandingMasterPng(): File {
    val candidates = listOf(
        File("branding/dandelion-reader.png"),
        File("../branding/dandelion-reader.png"),
    )
    return candidates.firstOrNull { it.isFile }?.canonicalFile
        ?: error("Could not locate branding/dandelion-reader.png from ${File(".").absolutePath}")
}

private fun buildEmbeddedPngSvg(png512: ByteArray): String {
    val b64 = Base64.getEncoder().encodeToString(png512)
    return buildString {
        appendLine("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512" width="512" height="512" role="img" aria-labelledby="title">""")
        appendLine("""  <title id="title">Dandelion Reader</title>""")
        appendLine("""  <image width="512" height="512" href="data:image/png;base64,$b64"/>""")
        appendLine("</svg>")
    }
}

private fun renderRoundedIconSurface(
    master: Image,
    sizePx: Int,
    insetFraction: Float = 0.03f,
    radiusFraction: Float = 0.22f,
): Surface {
    val surface = Surface.makeRasterN32Premul(sizePx, sizePx)
    val canvas = surface.canvas
    val f = sizePx.toFloat()
    val inset = f * insetFraction
    val drawSide = f - inset * 2f
    val radius = drawSide * radiusFraction
    val clipRRect = RRect.makeXYWH(inset, inset, drawSide, drawSide, radius)
    val save = canvas.save()
    try {
        canvas.clipRRect(clipRRect, antiAlias = true)
        val src = Rect.makeWH(master.width.toFloat(), master.height.toFloat())
        val dst = Rect.makeXYWH(inset, inset, drawSide, drawSide)
        canvas.drawImageRect(master, src, dst, SamplingMode.MITCHELL, null, true)
    } finally {
        canvas.restoreToCount(save)
    }
    return surface
}

private fun renderRoundedIconPng(
    master: Image,
    sizePx: Int,
    insetFraction: Float,
    radiusFraction: Float,
): ByteArray {
    val surface = renderRoundedIconSurface(master, sizePx, insetFraction, radiusFraction)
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
 * Renders the 108dp Android adaptive icon foreground from the full-bleed master artwork:
 * - Scales the full artwork to 71% centered in the 108dp canvas so the brass-corner volume
 *   and drifting dandelion seeds fit cleanly inside Android's 66-72dp circular/squircle mask.
 * - Softly feathers the outer 9% perimeter strip on each edge so the foreground dissolves
 *   invisibly into the color-matched diagonal emerald `<background>` with zero seam during
 *   launcher parallax while keeping the book and upper-right seeds at 100% full brightness.
 */
private fun renderAndroidAdaptiveForegroundPng(master: Image, sizePx: Int): ByteArray {
    val surface = Surface.makeRasterN32Premul(sizePx, sizePx)
    return try {
        val canvas = surface.canvas
        val f = sizePx.toFloat()
        val artFraction = 0.665f
        val artSide = f * artFraction
        val offset = (f - artSide) / 2f
        val src = Rect.makeWH(master.width.toFloat(), master.height.toFloat())
        val dst = Rect.makeXYWH(offset, offset, artSide, artSide)
        canvas.drawImageRect(master, src, dst, SamplingMode.MITCHELL, null, true)

        val feather = artSide * 0.10f
        val p0 = offset / f
        val p1 = (offset + feather) / f
        val p2 = (offset + artSide - feather) / f
        val p3 = (offset + artSide) / f
        val stops = floatArrayOf(0f, p0, p1, p2, p3, 1f)
        val colors = intArrayOf(
            0x00FFFFFF,
            0x00FFFFFF,
            0xFFFFFFFF.toInt(),
            0xFFFFFFFF.toInt(),
            0x00FFFFFF,
            0x00FFFFFF,
        )
        // Horizontal and vertical DST_IN feather masks keep all 4 interior quadrants at 100% alpha.
        for ((x0, y0, x1, y1) in listOf(
            floatArrayOf(0f, 0f, f, 0f),
            floatArrayOf(0f, 0f, 0f, f),
        )) {
            val maskPaint = Paint().apply {
                blendMode = BlendMode.DST_IN
                shader = Shader.makeLinearGradient(x0, y0, x1, y1, colors, stops)
            }
            try {
                canvas.drawRect(Rect.makeWH(f, f), maskPaint)
            } finally {
                maskPaint.close()
            }
        }

        val image = surface.makeImageSnapshot()
        try {
            image.encodeToData(EncodedImageFormat.PNG)?.bytes
                ?: error("Failed to encode ${sizePx}x${sizePx} Android adaptive foreground PNG")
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
private fun renderRoundedIconBmpDib(master: Image, sizePx: Int): ByteArray {
    val surface = renderRoundedIconSurface(master, sizePx)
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
        writeIntLE(40)                // biSize
        writeIntLE(sizePx)            // biWidth
        writeIntLE(sizePx * 2)        // biHeight (XOR + AND)
        writeShortLE(1)               // biPlanes
        writeShortLE(32)              // biBitCount
        writeIntLE(0)                 // biCompression = BI_RGB
        writeIntLE(xorSize + andSize) // biSizeImage
        writeIntLE(0)                 // biXPelsPerMeter
        writeIntLE(0)                 // biYPelsPerMeter
        writeIntLE(0)                 // biClrUsed
        writeIntLE(0)                 // biClrImportant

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
