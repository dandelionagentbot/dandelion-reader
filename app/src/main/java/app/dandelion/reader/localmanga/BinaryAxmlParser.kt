package app.dandelion.reader.localmanga

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

data class ExtensionManifestInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sourceClasses: List<String>,
    val isNsfw: Boolean,
)

/**
 * Pure-Kotlin parser for Android binary `AndroidManifest.xml` (AXML) inside Mihon/Tachiyomi
 * extension `.apk` and `.jar` archives. Works identically on Android and Desktop JVM.
 */
object BinaryAxmlParser {
    private const val CHUNK_XML = 0x0003
    private const val CHUNK_STRING_POOL = 0x0001
    private const val CHUNK_START_ELEMENT = 0x0102
    private const val UTF8_FLAG = 0x00000100
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11
    private const val TYPE_INT_BOOLEAN = 0x12

    fun parseArchive(archiveFile: File): ExtensionManifestInfo {
        ZipFile(archiveFile).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
                ?: throw IOException("Extension archive is missing AndroidManifest.xml.")
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            return parseBytes(bytes)
        }
    }

    fun parseBytes(bytes: ByteArray): ExtensionManifestInfo {
        if (bytes.size < 8) throw IOException("Invalid binary AndroidManifest.xml.")
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val rootType = buf.short.toInt() and 0xFFFF
        val rootHeaderSize = buf.short.toInt() and 0xFFFF
        val rootSize = buf.int
        if (rootType != CHUNK_XML) {
            // Handle plain text XML manifests (e.g. unit test fixtures)
            val text = String(bytes, Charsets.UTF_8)
            if (text.contains("<manifest")) return parsePlainXml(text)
            throw IOException("Unsupported AndroidManifest.xml format (0x${rootType.toString(16)}).")
        }

        var strings: List<String> = emptyList()
        var packageName = ""
        var versionName = ""
        var versionCode = 0L
        var rawSourceClasses = ""
        var isNsfw = false

        var offset = rootHeaderSize
        val limit = minOf(rootSize, bytes.size)
        while (offset + 8 <= limit) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val headerSize = buf.getShort(offset + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize < 8 || offset + chunkSize > bytes.size) break

            when (chunkType) {
                CHUNK_STRING_POOL -> {
                    strings = parseStringPool(bytes, offset, chunkSize)
                }
                CHUNK_START_ELEMENT -> {
                    // Header (16 bytes: type, headerSize, chunkSize, lineNumber, comment)
                    // Body: ns(4), name(4), attrStart(2), attrSize(2), attrCount(2), idIdx(2), classIdx(2), styleIdx(2)
                    val bodyStart = offset + headerSize
                    if (bodyStart + 20 <= offset + chunkSize) {
                        val nameIdx = buf.getInt(bodyStart + 4)
                        val elemName = strings.getOrNull(nameIdx).orEmpty()
                        val attrStart = buf.getShort(bodyStart + 8).toInt() and 0xFFFF
                        val attrSize = buf.getShort(bodyStart + 10).toInt() and 0xFFFF
                        val attrCount = buf.getShort(bodyStart + 12).toInt() and 0xFFFF
                        var attrOffset = bodyStart + attrStart

                        var metaName = ""
                        var metaValueStr: String? = null
                        var metaValueInt: Int? = null

                        for (a in 0 until attrCount) {
                            if (attrOffset + 20 > offset + chunkSize) break
                            val attrNameIdx = buf.getInt(attrOffset + 4)
                            val attrRawStrIdx = buf.getInt(attrOffset + 8)
                            val valType = buf.get(attrOffset + 15).toInt() and 0xFF
                            val valData = buf.getInt(attrOffset + 16)
                            val attrName = strings.getOrNull(attrNameIdx).orEmpty()
                            val strVal = when {
                                valType == TYPE_STRING -> strings.getOrNull(valData)
                                attrRawStrIdx >= 0 -> strings.getOrNull(attrRawStrIdx)
                                else -> null
                            }

                            when (elemName) {
                                "manifest" -> when (attrName) {
                                    "package" -> if (!strVal.isNullOrBlank()) packageName = strVal
                                    "versionName" -> if (!strVal.isNullOrBlank()) versionName = strVal
                                    "versionCode" -> if (valType == TYPE_INT_DEC || valType == TYPE_INT_HEX) {
                                        versionCode = valData.toLong()
                                    }
                                }
                                "meta-data" -> when (attrName) {
                                    "name" -> if (!strVal.isNullOrBlank()) metaName = strVal
                                    "value" -> {
                                        metaValueStr = strVal
                                        if (valType == TYPE_INT_DEC || valType == TYPE_INT_HEX || valType == TYPE_INT_BOOLEAN) {
                                            metaValueInt = valData
                                        }
                                    }
                                }
                            }
                            attrOffset += attrSize.coerceAtLeast(20)
                        }

                        if (elemName == "meta-data") {
                            when (metaName) {
                                "tachiyomi.extension.class" -> if (!metaValueStr.isNullOrBlank()) {
                                    rawSourceClasses = metaValueStr
                                }
                                "tachiyomi.extension.nsfw" -> {
                                    isNsfw = metaValueInt == 1 || metaValueStr == "1" || metaValueStr.equals("true", true)
                                }
                            }
                        }
                    }
                }
            }
            offset += chunkSize
        }

        val resolvedClasses = resolveSourceClasses(packageName, rawSourceClasses)
        return ExtensionManifestInfo(
            packageName = packageName,
            versionName = versionName,
            versionCode = versionCode,
            sourceClasses = resolvedClasses,
            isNsfw = isNsfw,
        )
    }

    private fun parsePlainXml(xml: String): ExtensionManifestInfo {
        val pkg = Regex("""package\s*=\s*"([^"]+)"""").find(xml)?.groupValues?.get(1).orEmpty()
        val vName = Regex("""versionName\s*=\s*"([^"]+)"""").find(xml)?.groupValues?.get(1).orEmpty()
        val vCode = Regex("""versionCode\s*=\s*"(\d+)"""").find(xml)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val cls = Regex("""name\s*=\s*"tachiyomi\.extension\.class"[^>]*value\s*=\s*"([^"]+)"""").find(xml)?.groupValues?.get(1)
            ?: Regex("""value\s*=\s*"([^"]+)"[^>]*name\s*=\s*"tachiyomi\.extension\.class"""").find(xml)?.groupValues?.get(1)
            ?: ""
        val nsfw = Regex("""name\s*=\s*"tachiyomi\.extension\.nsfw"[^>]*value\s*=\s*"1"""").containsMatchIn(xml)
        return ExtensionManifestInfo(pkg, vName, vCode, resolveSourceClasses(pkg, cls), nsfw)
    }

    internal fun resolveSourceClasses(packageName: String, rawClasses: String): List<String> =
        rawClasses.split(';')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .map { cls -> if (cls.startsWith(".")) "$packageName$cls" else cls }

    private fun parseStringPool(bytes: ByteArray, chunkOffset: Int, chunkSize: Int): List<String> {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = buf.getShort(chunkOffset + 2).toInt() and 0xFFFF
        val stringCount = buf.getInt(chunkOffset + 8)
        val flags = buf.getInt(chunkOffset + 16)
        val stringsStart = buf.getInt(chunkOffset + 20)
        val isUtf8 = (flags and UTF8_FLAG) != 0
        val offsetsStart = chunkOffset + headerSize
        val dataStart = chunkOffset + stringsStart
        val chunkEnd = chunkOffset + chunkSize

        val out = ArrayList<String>(stringCount.coerceAtLeast(0))
        for (i in 0 until stringCount) {
            val strRelOffset = buf.getInt(offsetsStart + i * 4)
            var p = dataStart + strRelOffset
            if (p < dataStart || p >= chunkEnd) {
                out += ""
                continue
            }
            if (isUtf8) {
                // Length in UTF-16 chars (1 or 2 bytes)
                val c1 = bytes[p++].toInt() and 0xFF
                if ((c1 and 0x80) != 0 && p < chunkEnd) p++
                // Byte length in UTF-8 (1 or 2 bytes)
                val b1 = bytes[p++].toInt() and 0xFF
                val byteLen = if ((b1 and 0x80) != 0 && p < chunkEnd) {
                    ((b1 and 0x7F) shl 8) or (bytes[p++].toInt() and 0xFF)
                } else {
                    b1
                }
                val safeEnd = (p + byteLen).coerceAtMost(chunkEnd)
                out += String(bytes, p, (safeEnd - p).coerceAtLeast(0), Charsets.UTF_8)
            } else {
                // Length in UTF-16 code units (2 or 4 bytes)
                val u1 = buf.getShort(p).toInt() and 0xFFFF
                p += 2
                val charLen = if ((u1 and 0x8000) != 0 && p + 2 <= chunkEnd) {
                    val u2 = buf.getShort(p).toInt() and 0xFFFF
                    p += 2
                    ((u1 and 0x7FFF) shl 16) or u2
                } else {
                    u1
                }
                val byteLen = (charLen * 2).coerceAtMost(chunkEnd - p)
                out += String(bytes, p, byteLen.coerceAtLeast(0), Charsets.UTF_16LE)
            }
        }
        return out
    }
}
