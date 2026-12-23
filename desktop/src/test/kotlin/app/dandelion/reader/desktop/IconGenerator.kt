package app.dandelion.reader.desktop

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import app.dandelion.reader.ui.DandelionBrandMark
import org.jetbrains.skia.EncodedImageFormat
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File

/** Generates 256x256 PNG and Windows `.ico` icons from DandelionBrandMark. */
fun main(args: Array<String>) {
    val outFile = File(args.firstOrNull() ?: "desktop/src/main/resources/dandelion-reader.ico")
    val pngFile = File(outFile.parentFile, "dandelion-reader.png")
    outFile.parentFile?.mkdirs()
    val scene = ImageComposeScene(256, 256, Density(1f)) {
        DandelionBrandMark(Modifier.fillMaxSize())
    }
    val pngBytes: ByteArray = try {
        val img = scene.render(0L)
        img.encodeToData(EncodedImageFormat.PNG)?.bytes ?: error("Failed to encode PNG icon")
    } finally {
        scene.close()
    }
    pngFile.writeBytes(pngBytes)
    // Standard ICO header with 1 PNG entry (256x256 => width/height bytes = 0)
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
        writeShortLE(0) // reserved
        writeShortLE(1) // type = icon
        writeShortLE(1) // count = 1
        out.write(0) // width 256
        out.write(0) // height 256
        out.write(0) // color count
        out.write(0) // reserved
        writeShortLE(1) // planes
        writeShortLE(32) // bpp
        writeIntLE(pngBytes.size)
        writeIntLE(22) // 6 + 16 header offset
        out.write(pngBytes)
    }
    outFile.writeBytes(baos.toByteArray())
    println("Generated Windows icon: ${outFile.absolutePath} (${outFile.length()} bytes)")
}
