package app.dandelion.reader.data

import app.dandelion.reader.epub.EpubBook
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.tr
import be.stef.rar.RarArchive
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.zip.ZipFile

const val LOCAL_FOLDER_SCOPE_BOOKS = "books"
const val LOCAL_FOLDER_SCOPE_MANGA = "manga"

const val LOCAL_COMIC_SERVER_ID = "__local_comic__"
const val LOCAL_COMIC_SOURCE_ID = "__local_comic__"
const val LOCAL_COMIC_SOURCE_NAME = "Local"
const val LOCAL_COMIC_EPUB_TEXT_MARKER = "local-comic:epub-text"
const val LOCAL_COMIC_EPUB_IMAGES_MARKER = "local-comic:epub-images"
const val LOCAL_COMIC_CBZ_MARKER = "local-comic:cbz"
const val LOCAL_COMIC_CBR_MARKER = "local-comic:cbr"
const val LOCAL_COMIC_PDF_MARKER = "local-comic:pdf"

enum class LocalComicFormat(val extension: String, val label: String, val marker: String) {
    CBZ("cbz", "CBZ", LOCAL_COMIC_CBZ_MARKER),
    CBR("cbr", "CBR", LOCAL_COMIC_CBR_MARKER),
    PDF("pdf", "PDF", LOCAL_COMIC_PDF_MARKER),
    EPUB("epub", "EPUB", LOCAL_COMIC_EPUB_IMAGES_MARKER),
}

data class ComicInfoMetadata(
    val series: String = "",
    val title: String = "",
    val number: Float? = null,
    val writer: String = "",
    val penciller: String = "",
    val summary: String = "",
    val genres: List<String> = emptyList(),
    val isManga: Boolean? = null,
)

data class EpubComicInspection(
    val title: String,
    val author: String,
    val description: String,
    val genres: List<String>,
    val coverImagePath: String?,
    val spineImagePaths: List<String>,
    val isImageComic: Boolean,
)

data class ComicGrouping(
    val seriesKey: String,
    val seriesTitle: String,
    val chapterName: String,
    val chapterNumber: Float,
)

object LocalComicSupport {
    private val SUPPORTED_EXTENSIONS = setOf("cbz", "cbr", "pdf", "epub")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private val SUPPORTED_MIMES = setOf(
        "application/vnd.comicbook+zip",
        "application/x-cbz",
        "application/vnd.comicbook-rar",
        "application/x-cbr",
        "application/x-rar-compressed",
        "application/vnd.rar",
        "application/pdf",
        "application/x-pdf",
        "application/epub+zip",
        "application/epub",
    )

    private val CHAPTER_NUM_PATTERNS = listOf(
        Regex("""(?i)\b(?:ch(?:apter)?|cap(?:itulo|ítulo)?|ep(?:isode)?|issue|#)\s*[._-]?\s*(\d+(?:\.\d+)?)"""),
        Regex("""(?i)\b(?:vol(?:ume)?|tome|tomo|v)\s*[._-]?\s*(\d+(?:\.\d+)?)"""),
        Regex("""(?:^|[\s._\-\[(])(\d+(?:\.\d+)?)(?:\s*[\])\s._\-]*)$"""),
    )

    fun isSupportedComicFileName(name: String, mimeType: String? = null): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith(".")) return false
        if (trimmed.endsWith(".part", ignoreCase = true) || trimmed.endsWith(".tmp", ignoreCase = true)) return false
        val dot = trimmed.lastIndexOf('.')
        if (dot > 0 && dot < trimmed.lastIndex) {
            val ext = trimmed.substring(dot + 1).lowercase(Locale.ROOT)
            return ext in SUPPORTED_EXTENSIONS
        }
        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return normalizedMime in SUPPORTED_MIMES
    }

    fun isComicImageEntry(entryName: String): Boolean {
        val norm = entryName.replace('\\', '/').trim('/')
        if (norm.isEmpty() || norm.endsWith("/")) return false
        val segments = norm.split('/')
        if (segments.any { it.startsWith(".") || it.equals("__MACOSX", ignoreCase = true) }) return false
        val leaf = segments.last()
        val dot = leaf.lastIndexOf('.')
        if (dot <= 0 || dot >= leaf.lastIndex) return false
        return leaf.substring(dot + 1).lowercase(Locale.ROOT) in IMAGE_EXTENSIONS
    }

    fun isZipFile(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        val magic = ByteArray(4)
        file.inputStream().use { if (it.read(magic) < 4) return false }
        return magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() &&
            (magic[2] == 0x03.toByte() || magic[2] == 0x05.toByte() || magic[2] == 0x07.toByte())
    }

    fun isRarFile(file: File): Boolean {
        if (!file.isFile || file.length() < 7L) return false
        val magic = ByteArray(7)
        file.inputStream().use { if (it.read(magic) < 7) return false }
        // RAR4: 52 61 72 21 1A 07 00  |  RAR5: 52 61 72 21 1A 07 01 00
        return magic[0] == 0x52.toByte() &&
            magic[1] == 0x61.toByte() &&
            magic[2] == 0x72.toByte() &&
            magic[3] == 0x21.toByte() &&
            magic[4] == 0x1A.toByte() &&
            magic[5] == 0x07.toByte()
    }

    fun isPdfFile(file: File): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        val head = ByteArray(minOf(1024L, file.length()).toInt())
        file.inputStream().use { if (it.read(head) < 5) return false }
        return String(head, Charsets.ISO_8859_1).contains("%PDF-")
    }

    fun detectFormat(file: File, fallbackName: String = file.name): LocalComicFormat? {
        if (isPdfFile(file)) return LocalComicFormat.PDF
        if (isRarFile(file)) return LocalComicFormat.CBR
        if (isZipFile(file)) {
            if (fallbackName.endsWith(".epub", ignoreCase = true)) return LocalComicFormat.EPUB
            val looksLikeEpub = runCatching {
                ZipFile(file).use { zf ->
                    zf.getEntry("META-INF/container.xml") != null
                }
            }.getOrDefault(false)
            return if (looksLikeEpub) LocalComicFormat.EPUB else LocalComicFormat.CBZ
        }
        return null
    }

    fun cleanComicTitle(raw: String): String =
        raw.replace(Regex("""(?i)\.(cbz|cbr|pdf|epub)$"""), "")
            .replace('_', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()
            .ifBlank { "Untitled comic" }

    fun parseChapterNumber(name: String, fallbackIndex: Int = 1): Float {
        val stem = cleanComicTitle(name)
        for (pattern in CHAPTER_NUM_PATTERNS) {
            val match = pattern.find(stem) ?: continue
            val parsed = match.groupValues.getOrNull(1)?.toFloatOrNull()
            if (parsed != null && parsed.isFinite() && parsed >= 0f) return parsed
        }
        return fallbackIndex.toFloat()
    }

    /**
     * Natural alphanumeric comparator: sorts `page_2.jpg` before `page_10.jpg`
     * and `Ch 2.cbz` before `Ch 10.cbz`.
     */
    fun naturalCompare(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val la = a.length
        val lb = b.length
        while (ia < la && ib < lb) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca.isDigit() && cb.isDigit()) {
                val startA = ia
                while (ia < la && a[ia].isDigit()) ia++
                val startB = ib
                while (ib < lb && b[ib].isDigit()) ib++
                val numA = a.substring(startA, ia).trimStart('0')
                val numB = b.substring(startB, ib).trimStart('0')
                if (numA.length != numB.length) return numA.length.compareTo(numB.length)
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return cmp
                // Tie-break equal numeric value by raw digit length (e.g. 01 before 001)
                val rawLenCmp = (ia - startA).compareTo(ib - startB)
                if (rawLenCmp != 0) return rawLenCmp
            } else {
                val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (cmp != 0) return cmp
                ia++
                ib++
            }
        }
        return (la - ia).compareTo(lb - ib)
    }

    fun groupComic(
        folderId: String?,
        relativePath: String,
        fileName: String,
        fileContentHash: String,
        comicInfo: ComicInfoMetadata?,
    ): ComicGrouping {
        val cleanName = cleanComicTitle(fileName)
        val normRel = relativePath.replace('\\', '/').trim('/')
        val segments = normRel.split('/').filter { it.isNotBlank() }
        val infoSeries = comicInfo?.series?.trim().orEmpty()
        val infoTitle = comicInfo?.title?.trim().orEmpty()
        val chNum = comicInfo?.number ?: parseChapterNumber(cleanName, fallbackIndex = 1)

        if (folderId != null && segments.size >= 2) {
            val topSubfolder = segments.first()
            val nestedPrefix = if (segments.size > 2) {
                segments.subList(1, segments.lastIndex).joinToString(" / ")
            } else ""
            val seriesTitle = infoSeries.ifBlank { cleanComicTitle(topSubfolder) }
            val baseChapter = infoTitle.ifBlank { cleanName }
            val chapterName = if (nestedPrefix.isNotBlank()) "$nestedPrefix · $baseChapter" else baseChapter
            val seriesKey = "folder:$folderId:${normalizeSearch(topSubfolder)}"
            return ComicGrouping(
                seriesKey = seriesKey,
                seriesTitle = seriesTitle,
                chapterName = chapterName,
                chapterNumber = chNum,
            )
        }

        if (infoSeries.isNotBlank()) {
            val chapterName = infoTitle.ifBlank { cleanName }
            return ComicGrouping(
                seriesKey = "series:${normalizeSearch(infoSeries)}",
                seriesTitle = infoSeries,
                chapterName = chapterName,
                chapterNumber = chNum,
            )
        }

        return ComicGrouping(
            seriesKey = "single:${fileContentHash.take(24)}",
            seriesTitle = cleanName,
            chapterName = cleanName,
            chapterNumber = 1f,
        )
    }

    /**
     * Deterministic non-zero positive 31-bit remoteId derived from a stable key so local comics
     * fit seamlessly into `manga_series` / `manga_chapters` without colliding across restarts.
     */
    fun stableRemoteId(key: String): Int {
        val hex = stableHash(key).take(8)
        val raw = (hex.toLong(16) and 0x7FFFFFFFL).toInt()
        return if (raw == 0) 1 else raw
    }

    fun listCbzImages(file: File): Pair<List<String>, ComicInfoMetadata?> {
        ZipFile(file).use { zf ->
            val images = ArrayList<String>()
            var comicInfo: ComicInfoMetadata? = null
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val name = entry.name
                if (isComicImageEntry(name)) {
                    images += name
                } else if (comicInfo == null && name.replace('\\', '/').substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true)) {
                    if (entry.size in 1L..512_000L) {
                        comicInfo = runCatching {
                            zf.getInputStream(entry).use { parseComicInfoXml(it.readBytes()) }
                        }.getOrNull()
                    }
                }
            }
            images.sortWith(::naturalCompare)
            if (images.isEmpty()) throw IOException("No comic images found in CBZ archive.")
            return images to comicInfo
        }
    }

    fun extractCbzEntry(file: File, entryName: String, outFile: File) {
        outFile.parentFile?.mkdirs()
        val part = File(outFile.parentFile, "${outFile.name}.part")
        try {
            ZipFile(file).use { zf ->
                val entry = zf.getEntry(entryName)
                    ?: throw IOException("Missing image entry in CBZ: $entryName")
                zf.getInputStream(entry).use { inp ->
                    part.outputStream().use { out -> inp.copyTo(out) }
                }
            }
            if (!part.renameTo(outFile)) {
                part.copyTo(outFile, overwrite = true)
                part.delete()
            }
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }

    fun listCbrImages(file: File): Pair<List<String>, ComicInfoMetadata?> {
        if (isZipFile(file)) return listCbzImages(file)
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ch ->
            val archive = RarArchive.open(ch, null)
            if (archive.areHeadersLocked()) {
                throw IOException("This CBR archive is password-protected.")
            }
            val images = ArrayList<String>()
            var comicInfoEntry: RarArchive.Entry? = null
            for (entry in archive.entries) {
                if (entry.isDirectory) continue
                if (entry.isEncrypted) continue
                val name = entry.name
                if (isComicImageEntry(name)) {
                    images += name
                } else if (comicInfoEntry == null && name.replace('\\', '/').substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true)) {
                    if (entry.unpackedSize in 1L..512_000L) {
                        comicInfoEntry = entry
                    }
                }
            }
            val comicInfo = comicInfoEntry?.let { entry ->
                runCatching {
                    val baos = ByteArrayOutputStream()
                    archive.extract(entry, baos)
                    parseComicInfoXml(baos.toByteArray())
                }.getOrNull()
            }
            images.sortWith(::naturalCompare)
            if (images.isEmpty()) throw IOException("No comic images found in CBR archive.")
            return images to comicInfo
        }
    }

    fun extractCbrSingleImage(file: File, entryName: String, outFile: File) {
        if (isZipFile(file)) {
            extractCbzEntry(file, entryName, outFile)
            return
        }
        outFile.parentFile?.mkdirs()
        val part = File(outFile.parentFile, "${outFile.name}.part")
        try {
            FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ch ->
                val archive = RarArchive.open(ch, null)
                val target = archive.entries.firstOrNull { !it.isDirectory && it.name == entryName }
                    ?: throw IOException("Missing image entry in CBR: $entryName")
                part.outputStream().use { out -> archive.extract(target, out) }
            }
            if (!part.renameTo(outFile)) {
                part.copyTo(outFile, overwrite = true)
                part.delete()
            }
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }

    /**
     * Extracts all image entries from a CBR archive into [cacheDir] as `%04d.img` in a single pass
     * (essential for solid RAR4/RAR5 archives so reading page-by-page is O(N) instead of O(N^2)).
     */
    fun extractAllCbrImages(file: File, cacheDir: File): List<File> {
        cacheDir.mkdirs()
        val marker = File(cacheDir, ".cbr_complete")
        val stamp = "${file.length()}:${file.lastModified()}"
        if (marker.isFile && runCatching { marker.readText().trim() == stamp }.getOrDefault(false)) {
            val existing = cacheDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".img") && it.length() > 0L }
                ?.sortedBy { it.name }
                .orEmpty()
            if (existing.isNotEmpty()) return existing
        }

        if (isZipFile(file)) {
            val (ordered, _) = listCbzImages(file)
            val files = ArrayList<File>(ordered.size)
            ZipFile(file).use { zf ->
                ordered.forEachIndexed { idx, name ->
                    val target = File(cacheDir, String.format(Locale.US, "%04d.img", idx))
                    val entry = zf.getEntry(name) ?: return@forEachIndexed
                    val part = File(cacheDir, "${target.name}.part")
                    try {
                        zf.getInputStream(entry).use { inp -> part.outputStream().use { out -> inp.copyTo(out) } }
                        if (!part.renameTo(target)) {
                            part.copyTo(target, overwrite = true)
                            part.delete()
                        }
                        files += target
                    } catch (t: Throwable) {
                        part.delete()
                        throw t
                    }
                }
            }
            if (files.isEmpty()) throw IOException("No comic images found in CBR archive.")
            marker.writeText(stamp)
            return files
        }

        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { ch ->
            val archive = RarArchive.open(ch, null)
            if (archive.areHeadersLocked()) {
                throw IOException("This CBR archive is password-protected.")
            }
            val imageEntries = archive.entries
                .filter { !it.isDirectory && !it.isEncrypted && isComicImageEntry(it.name) }
            val orderedNames = imageEntries.map { it.name }.sortedWith(::naturalCompare)
            if (orderedNames.isEmpty()) throw IOException("No comic images found in CBR archive.")
            val indexByName = HashMap<String, Int>(orderedNames.size)
            orderedNames.forEachIndexed { idx, name -> indexByName[name] = idx }

            // Extract in archive order (optimal for solid blocks) directly to final indexed filenames.
            for (entry in imageEntries) {
                val idx = indexByName[entry.name] ?: continue
                val target = File(cacheDir, String.format(Locale.US, "%04d.img", idx))
                val part = File(cacheDir, "${target.name}.part")
                try {
                    part.outputStream().use { out -> archive.extract(entry, out) }
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                } catch (t: Throwable) {
                    part.delete()
                    throw t
                }
            }
            val files = cacheDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".img") && it.length() > 0L }
                ?.sortedBy { it.name }
                .orEmpty()
            if (files.isEmpty()) throw IOException("Could not extract images from CBR archive.")
            marker.writeText(stamp)
            return files
        }
    }

    /**
     * Inspects an EPUB to decide whether it is an image/manga EPUB (e.g. KCC / fixed-layout comic)
     * or a reflowable prose/light-novel EPUB.
     */
    fun inspectEpubForManga(file: File, fallbackName: String = file.name): EpubComicInspection {
        EpubBook.open(file).use { epub ->
            val meta = epub.extractMetadata(fallbackName)
            val orderedImages = LinkedHashSet<String>()
            var totalWords = 0

            ZipFile(file).use { zf ->
                val validEntries = HashSet<String>()
                val all = zf.entries()
                while (all.hasMoreElements()) {
                    val e = all.nextElement()
                    if (!e.isDirectory) validEntries += e.name
                }
                for (spinePath in epub.spine) {
                    val entry = zf.getEntry(spinePath) ?: continue
                    val html = runCatching { zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrNull() ?: continue
                    val doc = Jsoup.parse(html)
                    val bodyText = doc.body()?.text()?.trim().orEmpty()
                    if (bodyText.isNotEmpty()) {
                        totalWords += bodyText.split(Regex("""\s+""")).count { it.isNotBlank() }
                    }
                    val baseDir = spinePath.substringBeforeLast('/', "")
                    val imgRefs = ArrayList<String>()
                    for (img in doc.select("img[src]")) {
                        imgRefs += img.attr("src")
                    }
                    for (svgImg in doc.select("image")) {
                        val href = svgImg.attr("xlink:href").ifBlank { svgImg.attr("href") }
                        if (href.isNotBlank()) imgRefs += href
                    }
                    for (rawRef in imgRefs) {
                        val resolved = resolveRelativeZipPath(baseDir, rawRef)
                        if (resolved != null && resolved in validEntries && isComicImageEntry(resolved)) {
                            orderedImages += resolved
                        }
                    }
                }
            }

            val imageList = orderedImages.toList()
            val avgWordsPerImage = if (imageList.isNotEmpty()) totalWords.toDouble() / imageList.size else Double.MAX_VALUE
            val isImageComic = (imageList.size >= 2 && avgWordsPerImage < 45.0) ||
                (imageList.isNotEmpty() && totalWords < 100)

            return EpubComicInspection(
                title = meta.title,
                author = meta.authors.joinToString(", "),
                description = meta.description,
                genres = meta.tags,
                coverImagePath = epub.cover ?: imageList.firstOrNull(),
                spineImagePaths = imageList,
                isImageComic = isImageComic,
            )
        }
    }

    private fun resolveRelativeZipPath(baseDir: String, rawRef: String): String? {
        val cleaned = rawRef.substringBefore('#').substringBefore('?').trim()
        if (cleaned.isEmpty() || cleaned.contains("://") || cleaned.startsWith("data:", true)) return null
        val decoded = runCatching { java.net.URLDecoder.decode(cleaned, "UTF-8") }.getOrDefault(cleaned)
        val combined = if (decoded.startsWith("/")) decoded.removePrefix("/")
        else if (baseDir.isEmpty()) decoded else "$baseDir/$decoded"
        val parts = ArrayDeque<String>()
        for (seg in combined.replace('\\', '/').split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(seg)
            }
        }
        return parts.joinToString("/").takeIf { it.isNotEmpty() }
    }

    fun parseComicInfoXml(bytes: ByteArray): ComicInfoMetadata? {
        val text = bytes.toString(Charsets.UTF_8)
        if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) {
            return null
        }
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        val parser = factory.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

        var series = ""
        var title = ""
        var number: Float? = null
        var writer = ""
        var penciller = ""
        var summary = ""
        var genres = emptyList<String>()
        var isManga: Boolean? = null
        var currentTag: String? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> currentTag = parser.name?.lowercase(Locale.ROOT)
                XmlPullParser.TEXT -> {
                    val v = parser.text?.trim().orEmpty()
                    if (v.isNotEmpty()) {
                        when (currentTag) {
                            "series" -> if (series.isEmpty()) series = v
                            "title" -> if (title.isEmpty()) title = v
                            "number" -> if (number == null) number = v.toFloatOrNull()
                            "writer" -> if (writer.isEmpty()) writer = v
                            "penciller", "artist" -> if (penciller.isEmpty()) penciller = v
                            "summary" -> if (summary.isEmpty()) summary = v
                            "genre" -> if (genres.isEmpty()) genres = v.split(',').map { it.trim() }.filter { it.isNotBlank() }
                            "manga" -> isManga = when (v.lowercase(Locale.ROOT)) {
                                "yes", "yesandrighttoleft" -> true
                                "no" -> false
                                else -> isManga
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> currentTag = null
            }
            event = parser.next()
        }
        return ComicInfoMetadata(
            series = series,
            title = title,
            number = number,
            writer = writer,
            penciller = penciller,
            summary = summary,
            genres = genres,
            isManga = isManga,
        )
    }

    fun formatAddComicFolderMessage(
        folderName: String,
        summary: LocalFolderScanSummary,
        lang: AppLanguage = AppI18n.currentLanguage,
    ): String {
        val skippedSuffix = if (summary.skippedInvalid > 0) {
            if (summary.skippedInvalid == 1) tr(" (1 unreadable skipped)", " (1 ilegible omitido)", lang)
            else tr(" (${summary.skippedInvalid} unreadable skipped)", " (${summary.skippedInvalid} ilegibles omitidos)", lang)
        } else ""
        return when {
            summary.folderErrors.isNotEmpty() && summary.totalMatchedFiles == 0 -> summary.folderErrors.first()
            summary.booksAdded > 0 -> {
                val base = if (summary.booksAdded == 1) {
                    tr("Added 1 comic from \"$folderName\"", "1 cómic añadido desde \"$folderName\"", lang)
                } else {
                    tr("Added ${summary.booksAdded} comics from \"$folderName\"", "${summary.booksAdded} cómics añadidos desde \"$folderName\"", lang)
                }
                base + skippedSuffix
            }
            summary.totalMatchedFiles > 0 -> {
                val base = if (summary.totalMatchedFiles == 1) {
                    tr("Linked \"$folderName\" (1 comic already in library)", "\"$folderName\" vinculada (1 cómic ya estaba en la biblioteca)", lang)
                } else {
                    tr("Linked \"$folderName\" (${summary.totalMatchedFiles} comics already in library)", "\"$folderName\" vinculada (${summary.totalMatchedFiles} cómics ya estaban en la biblioteca)", lang)
                }
                base + skippedSuffix
            }
            else -> tr(
                "Added folder \"$folderName\" (no CBZ, CBR, PDF, or EPUB files found yet)",
                "Carpeta \"$folderName\" añadida (aún no se encontraron archivos CBZ, CBR, PDF ni EPUB)",
                lang,
            ) + skippedSuffix
        }
    }

    fun formatComicCount(count: Int, lang: AppLanguage = AppI18n.currentLanguage): String = when (count) {
        0 -> tr("No comics", "Sin cómics", lang)
        1 -> tr("1 comic", "1 cómic", lang)
        else -> tr("$count comics", "$count cómics", lang)
    }
}
