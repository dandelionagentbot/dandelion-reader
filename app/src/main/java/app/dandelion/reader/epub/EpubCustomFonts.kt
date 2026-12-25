package app.dandelion.reader.epub

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Shared custom `.ttf` / `.otf` font management for EPUB reading across Android and Desktop.
 *
 * Stored preference values use `"CUSTOM:<fileName>"` inside the existing `epubFontFamily`
 * preference key, preserving full backwards compatibility with `"SERIF"`, `"SANS"`, `"MONO"`.
 */
data class CustomFontEntry(
    val fileName: String,
    val displayName: String,
    val file: File,
)

object EpubCustomFonts {
    const val PREFIX: String = "CUSTOM:"
    private const val MAX_FONT_BYTES: Long = 50L * 1024L * 1024L

    fun storedKey(fileName: String): String = "$PREFIX$fileName"

    fun customFileNameOrNull(stored: String?): String? {
        if (stored.isNullOrBlank() || !stored.startsWith(PREFIX)) return null
        val name = stored.removePrefix(PREFIX).trim()
        // Reject path traversal or empty names
        if (name.isEmpty() || name.contains('/') || name.contains('\\') || name.contains("..")) return null
        return name
    }

    fun isSupportedExtension(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext == "ttf" || ext == "otf"
    }

    /**
     * Checks TrueType / OpenType / TrueType-Collection sfnt magic bytes:
     * - `00 01 00 00` (TrueType)
     * - `'true'` (Apple TrueType)
     * - `'OTTO'` (OpenType CFF)
     * - `'ttcf'` (TrueType Collection)
     */
    fun isValidFontHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        val isTtf = b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00
        val isAppleTrue = b0 == 't'.code && b1 == 'r'.code && b2 == 'u'.code && b3 == 'e'.code
        val isOtf = b0 == 'O'.code && b1 == 'T'.code && b2 == 'T'.code && b3 == 'O'.code
        val isTtc = b0 == 't'.code && b1 == 't'.code && b2 == 'c'.code && b3 == 'f'.code
        return isTtf || isAppleTrue || isOtf || isTtc
    }

    /**
     * Reads the human-readable font name from the sfnt `name` table (nameID 4 Full Name or 1 Family),
     * falling back to a prettified filename if the table cannot be parsed.
     */
    fun readDisplayName(file: File): String {
        val parsed = runCatching { parseSfntName(file.readBytes()) }.getOrNull()
        if (!parsed.isNullOrBlank()) return parsed
        return prettifyFileName(file.name)
    }

    fun prettifyFileName(fileName: String): String {
        val stem = fileName.substringBeforeLast('.').trim()
        if (stem.isEmpty()) return "Custom font"
        return stem
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun sanitizeFontFileName(rawName: String): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val ext = base.substringAfterLast('.', "ttf").lowercase(Locale.ROOT).let {
            if (it == "otf") "otf" else "ttf"
        }
        val stem = base.substringBeforeLast('.', base)
            .replace(Regex("[^A-Za-z0-9._ -]"), "_")
            .trim(' ', '.', '_')
            .take(64)
            .ifBlank { "custom-font" }
        return "$stem.$ext"
    }

    fun listCustomFonts(fontsDir: File): List<CustomFontEntry> {
        if (!fontsDir.isDirectory) return emptyList()
        return fontsDir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && isSupportedExtension(it.name) && it.length() > 12 }
            ?.map { file ->
                CustomFontEntry(
                    fileName = file.name,
                    displayName = readDisplayName(file),
                    file = file,
                )
            }
            ?.sortedBy { it.displayName.lowercase(Locale.ROOT) }
            ?.toList()
            .orEmpty()
    }

    fun resolveStoredFontFile(stored: String?, fontsDir: File): File? {
        val fileName = customFileNameOrNull(stored) ?: return null
        val file = File(fontsDir, fileName)
        return if (file.isFile && file.length() > 12) file else null
    }

    /**
     * Imports a `.ttf` / `.otf` stream into [fontsDir], validating its header and running
     * an optional platform [validator] (e.g. `Typeface.createFromFile` / Skiko font decode).
     */
    fun importFont(
        source: InputStream,
        originalFileName: String,
        fontsDir: File,
        validator: (File) -> Boolean = { true },
    ): Result<CustomFontEntry> = runCatching {
        fontsDir.mkdirs()
        val sanitized = sanitizeFontFileName(originalFileName)
        val tmp = File(fontsDir, ".import-${System.nanoTime()}.tmp")
        try {
            var total = 0L
            val buf = ByteArray(16384)
            tmp.outputStream().use { out ->
                while (true) {
                    val read = source.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_FONT_BYTES) {
                        throw IllegalArgumentException("Font file is too large.")
                    }
                    out.write(buf, 0, read)
                }
            }
            val header = ByteArray(12)
            val headerRead = tmp.inputStream().use { it.read(header) }
            if (headerRead < 12 || !isValidFontHeader(header)) {
                throw IllegalArgumentException("Not a valid TrueType (.ttf) or OpenType (.otf) font file.")
            }
            if (!validator(tmp)) {
                throw IllegalArgumentException("Font file could not be loaded by the renderer.")
            }
            val dest = uniqueDestFile(fontsDir, sanitized)
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            CustomFontEntry(
                fileName = dest.name,
                displayName = readDisplayName(dest),
                file = dest,
            )
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun importFontFile(
        sourceFile: File,
        fontsDir: File,
        validator: (File) -> Boolean = { true },
    ): Result<CustomFontEntry> {
        if (!sourceFile.isFile) {
            return Result.failure(IllegalArgumentException("Font file does not exist."))
        }
        return sourceFile.inputStream().use { inp ->
            importFont(inp, sourceFile.name, fontsDir, validator)
        }
    }

    fun deleteFont(fileName: String, fontsDir: File): Boolean {
        if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) {
            return false
        }
        val target = File(fontsDir, fileName)
        return target.isFile && target.delete()
    }

    private fun uniqueDestFile(dir: File, sanitized: String): File {
        val candidate = File(dir, sanitized)
        if (!candidate.exists()) return candidate
        val stem = sanitized.substringBeforeLast('.')
        val ext = sanitized.substringAfterLast('.')
        for (i in 2..99) {
            val next = File(dir, "$stem ($i).$ext")
            if (!next.exists()) return next
        }
        return File(dir, "$stem-${System.currentTimeMillis()}.$ext")
    }

    internal fun parseSfntName(data: ByteArray): String? {
        if (data.size < 16) return null
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        val tag0 = buf.getInt(0)
        // For TTC collections, jump to first font offset
        val sfntOffset = if (tag0 == 0x74746366) { // 'ttcf'
            if (data.size < 16) return null
            val numFonts = buf.getInt(8)
            if (numFonts <= 0) return null
            buf.getInt(12)
        } else {
            0
        }
        if (sfntOffset < 0 || sfntOffset + 12 > data.size) return null
        val numTables = buf.getShort(sfntOffset + 4).toInt() and 0xFFFF
        var nameTableOffset = -1
        var nameTableLength = 0
        for (i in 0 until numTables) {
            val recPos = sfntOffset + 12 + i * 16
            if (recPos + 16 > data.size) break
            val tag = buf.getInt(recPos)
            if (tag == 0x6E616D65) { // 'name'
                nameTableOffset = buf.getInt(recPos + 8)
                nameTableLength = buf.getInt(recPos + 12)
                break
            }
        }
        if (nameTableOffset < 0 || nameTableOffset + 6 > data.size || nameTableLength <= 6) return null
        val count = buf.getShort(nameTableOffset + 2).toInt() and 0xFFFF
        val stringOffset = buf.getShort(nameTableOffset + 4).toInt() and 0xFFFF
        val storageStart = nameTableOffset + stringOffset
        if (storageStart > data.size) return null

        var bestFull: String? = null
        var bestFamily: String? = null
        var bestScoreFull = -1
        var bestScoreFamily = -1

        for (i in 0 until count) {
            val pos = nameTableOffset + 6 + i * 12
            if (pos + 12 > data.size) break
            val platformId = buf.getShort(pos).toInt() and 0xFFFF
            val encodingId = buf.getShort(pos + 2).toInt() and 0xFFFF
            val languageId = buf.getShort(pos + 4).toInt() and 0xFFFF
            val nameId = buf.getShort(pos + 6).toInt() and 0xFFFF
            if (nameId != 1 && nameId != 4) continue
            val len = buf.getShort(pos + 8).toInt() and 0xFFFF
            val off = buf.getShort(pos + 10).toInt() and 0xFFFF
            val strStart = storageStart + off
            if (len <= 0 || strStart < 0 || strStart + len > data.size) continue

            val decoded = when (platformId) {
                3, 0 -> String(data, strStart, len, Charsets.UTF_16BE)
                1 -> if (encodingId == 0) String(data, strStart, len, Charsets.ISO_8859_1) else continue
                else -> continue
            }.trim().replace("\u0000", "")
            if (decoded.isBlank() || decoded.length > 80) continue

            val score = when {
                platformId == 3 && languageId == 0x0409 -> 4 // Windows English US
                platformId == 3 -> 3
                platformId == 0 -> 2
                platformId == 1 && languageId == 0 -> 1
                else -> 0
            }
            if (nameId == 4 && score > bestScoreFull) {
                bestScoreFull = score
                bestFull = decoded
            } else if (nameId == 1 && score > bestScoreFamily) {
                bestScoreFamily = score
                bestFamily = decoded
            }
        }
        return bestFull ?: bestFamily
    }
}
