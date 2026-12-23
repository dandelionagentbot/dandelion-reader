package app.dandelion.reader.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Lossless persistent disk cache for rendered PDF pages, fast previews, and parsed TOC outlines.
 *
 * Complex math-heavy, code-heavy, and vector-graph pages can take hundreds of milliseconds to
 * rasterize in PDFium (which is serialized behind Android's process-wide `sPdfiumLock`).
 * Caching lossless PNG renders on disk lets subsequent visits, jumps, and cold reopens decode
 * in ~10–20ms on parallel `Dispatchers.IO` threads completely bypassing `sPdfiumLock`.
 */
class PdfRenderDiskCache(
    val rootDir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    constructor(context: Context, maxBytes: Long = DEFAULT_MAX_BYTES) : this(
        rootDir = File(context.cacheDir, CACHE_DIR_NAME),
        maxBytes = maxBytes,
    )

    private val writesSincePrune = AtomicInteger(0)
    private val lastPruneAt = AtomicLong(0L)
    private val pruning = AtomicBoolean(false)

    class DocumentHandle internal constructor(
        private val cache: PdfRenderDiskCache,
        val docDir: File,
        private val knownFiles: MutableSet<String>,
    ) {
        fun hasAnyCached(key: RenderKey, crop: PageCrop): Boolean = findBestCached(key, crop) != null

        fun findBestCached(key: RenderKey, crop: PageCrop): Pair<RenderKey, String>? {
            if (key.level == 0) {
                val name = previewFileName(key.page)
                return if (knownFiles.contains(name)) key to name else null
            }
            if (key.x != PdfEngine.FULL_PAGE_TILE || key.y != PdfEngine.FULL_PAGE_TILE) return null
            val tag = cropTag(crop)
            if (key.exactWidth > 0) {
                for (delta in intArrayOf(0, 1, -1, 2, -2)) {
                    val w = key.exactWidth + delta
                    if (w <= 0) continue
                    val exactName = exactFullPageFileName(key.page, w, tag)
                    if (knownFiles.contains(exactName)) return key.copy(exactWidth = w) to exactName
                }
                return null
            }
            // Exact match first, then +1 / +2 / -1 (matching PdfEngine.isAcceptableFullPageLevel).
            val exact = fullPageFileName(key.page, key.level, tag)
            if (knownFiles.contains(exact)) return key to exact
            val sharper = fullPageFileName(key.page, key.level + 1, tag)
            if (knownFiles.contains(sharper)) return key.copy(level = key.level + 1) to sharper
            val sharpest = fullPageFileName(key.page, key.level + 2, tag)
            if (knownFiles.contains(sharpest)) return key.copy(level = key.level + 2) to sharpest
            if (key.level > 1) {
                val softer = fullPageFileName(key.page, key.level - 1, tag)
                if (knownFiles.contains(softer)) return key.copy(level = key.level - 1) to softer
            }
            return null
        }

        fun fileNameFor(key: RenderKey, crop: PageCrop): String? = when {
            key.level == 0 -> previewFileName(key.page)
            key.x == PdfEngine.FULL_PAGE_TILE && key.y == PdfEngine.FULL_PAGE_TILE && key.exactWidth > 0 ->
                exactFullPageFileName(key.page, key.exactWidth, cropTag(crop))
            key.x == PdfEngine.FULL_PAGE_TILE && key.y == PdfEngine.FULL_PAGE_TILE ->
                fullPageFileName(key.page, key.level, cropTag(crop))
            else -> null
        }

        fun loadBitmap(fileName: String): Bitmap? {
            if (!knownFiles.contains(fileName)) return null
            val file = File(docDir, fileName)
            if (!file.isFile) {
                knownFiles.remove(fileName)
                return null
            }
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
            }
            val decoded = runCatching { BitmapFactory.decodeFile(file.path, options) }.getOrNull()
            if (decoded == null || decoded.width <= 0 || decoded.height <= 0) {
                knownFiles.remove(fileName)
                runCatching { file.delete() }
                return null
            }
            val now = System.currentTimeMillis()
            if (now - file.lastModified() > TOUCH_INTERVAL_MS) {
                runCatching { file.setLastModified(now) }
            }
            return decoded
        }

        fun storeBitmap(fileName: String, bitmap: Bitmap): Boolean {
            if (bitmap.isRecycled) return false
            if (!docDir.exists() && !docDir.mkdirs()) return false
            val target = File(docDir, fileName)
            val tmp = File(docDir, "$fileName.${System.nanoTime()}.tmp")
            return try {
                tmp.outputStream().buffered(32 * 1024).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        tmp.delete()
                        return false
                    }
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                    return false
                }
                knownFiles.add(fileName)
                cache.onWriteCompleted()
                true
            } catch (_: Throwable) {
                runCatching { tmp.delete() }
                false
            }
        }

        fun readToc(): List<TocEntry>? = cache.readTocFromDir(docDir)

        fun writeToc(entries: List<TocEntry>) = cache.writeTocToDir(docDir, entries)

        internal fun forgetFile(fileName: String) {
            knownFiles.remove(fileName)
        }
    }

    private val openHandles = ConcurrentHashMap<String, java.lang.ref.WeakReference<DocumentHandle>>()

    fun openDocument(file: File): DocumentHandle {
        val pathPrefix = pathPrefix(file)
        val dirName = docDirName(file)
        val docDir = File(rootDir, dirName)
        // Clean up any stale cache folders from an earlier file revision at the same path.
        runCatching {
            rootDir.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name.startsWith("${pathPrefix}_") && child.name != dirName) {
                    child.deleteRecursively()
                }
            }
        }
        val known = ConcurrentHashMap.newKeySet<String>()
        runCatching {
            docDir.list()?.forEach { name ->
                if (name.endsWith(".png")) {
                    known.add(name)
                } else if (name.endsWith(".tmp")) {
                    File(docDir, name).delete()
                }
            }
        }
        val handle = DocumentHandle(this, docDir, known)
        openHandles[docDir.name] = java.lang.ref.WeakReference(handle)
        return handle
    }

    fun readToc(file: File): List<TocEntry>? = readTocFromDir(File(rootDir, docDirName(file)))

    fun writeToc(file: File, entries: List<TocEntry>) = writeTocToDir(File(rootDir, docDirName(file)), entries)

    private fun readTocFromDir(docDir: File): List<TocEntry>? {
        val tocFile = File(docDir, TOC_FILE_NAME)
        if (!tocFile.isFile) return null
        return runCatching {
            val raw = tocFile.readText(Charsets.UTF_8)
            val arr = JSONArray(raw)
            val out = ArrayList<TocEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.getJSONArray(i)
                out += TocEntry(
                    title = item.getString(0),
                    page = item.getInt(1),
                    depth = item.getInt(2),
                )
            }
            out
        }.getOrNull()
    }

    private fun writeTocToDir(docDir: File, entries: List<TocEntry>) {
        runCatching {
            if (!docDir.exists() && !docDir.mkdirs()) return
            val arr = JSONArray()
            for (entry in entries) {
                arr.put(JSONArray().put(entry.title).put(entry.page).put(entry.depth))
            }
            val target = File(docDir, TOC_FILE_NAME)
            val tmp = File(docDir, "$TOC_FILE_NAME.${System.nanoTime()}.tocpart")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }

    fun evictFile(file: File) {
        val prefix = "${pathPrefix(file)}_"
        runCatching {
            rootDir.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name.startsWith(prefix)) {
                    child.deleteRecursively()
                }
            }
        }
    }

    fun clearAll() {
        runCatching { rootDir.deleteRecursively() }
    }

    internal fun pruneNow() {
        if (!pruning.compareAndSet(false, true)) return
        try {
            if (!rootDir.isDirectory) return
            val entries = ArrayList<File>()
            var totalBytes = 0L
            val staleCutoff = System.currentTimeMillis() - 60_000L
            rootDir.listFiles()?.forEach { docDir ->
                if (!docDir.isDirectory) return@forEach
                val children = docDir.listFiles() ?: return@forEach
                if (children.isEmpty()) {
                    docDir.delete()
                    return@forEach
                }
                for (f in children) {
                    if (f.isFile && f.name.endsWith(".png")) {
                        totalBytes += f.length()
                        entries += f
                    } else if (f.isFile && (f.name.endsWith(".tmp") || f.name.endsWith(".tocpart")) && f.lastModified() < staleCutoff) {
                        f.delete()
                    }
                }
            }
            if (totalBytes <= maxBytes) return
            val targetBytes = (maxBytes * 3L) / 4L
            entries.sortBy { it.lastModified() }
            for (f in entries) {
                if (totalBytes <= targetBytes) break
                val len = f.length()
                val dirName = f.parentFile?.name
                if (f.delete()) {
                    totalBytes -= len
                    if (dirName != null) {
                        openHandles[dirName]?.get()?.forgetFile(f.name)
                    }
                }
            }
            rootDir.listFiles()?.forEach { docDir ->
                if (docDir.isDirectory && docDir.list().isNullOrEmpty()) {
                    docDir.delete()
                }
            }
        } finally {
            lastPruneAt.set(System.currentTimeMillis())
            pruning.set(false)
        }
    }

    private fun onWriteCompleted() {
        val count = writesSincePrune.incrementAndGet()
        val now = System.currentTimeMillis()
        if (count >= PRUNE_WRITE_INTERVAL && now - lastPruneAt.get() >= PRUNE_MIN_INTERVAL_MS) {
            writesSincePrune.set(0)
            pruneNow()
        }
    }

    companion object {
        const val CACHE_DIR_NAME = "pdf_render_cache"
        const val DEFAULT_MAX_BYTES = 96L * 1024L * 1024L
        private const val TOC_FILE_NAME = "toc.json"
        private const val TOUCH_INTERVAL_MS = 60_000L
        private const val PRUNE_WRITE_INTERVAL = 24
        private const val PRUNE_MIN_INTERVAL_MS = 30_000L

        internal fun previewFileName(page: Int): String = "prev_$page.png"

        internal fun fullPageFileName(page: Int, level: Int, cropTag: String): String =
            "full_${page}_${level}_$cropTag.png"

        internal fun exactFullPageFileName(page: Int, exactWidth: Int, cropTag: String): String =
            "exact_${page}_w${exactWidth}_$cropTag.png"

        internal fun cropTag(crop: PageCrop): String {
            if (!crop.isCropped) return "0"
            val l = (crop.left * 1000f).roundToInt()
            val t = (crop.top * 1000f).roundToInt()
            val r = (crop.right * 1000f).roundToInt()
            val b = (crop.bottom * 1000f).roundToInt()
            return "${l}_${t}_${r}_$b"
        }

        private fun pathPrefix(file: File): String = shortHash(file.absolutePath, 16)

        private fun docDirName(file: File): String =
            "${pathPrefix(file)}_${shortHash("${file.length()}:${file.lastModified()}", 12)}"

        private fun shortHash(value: String, chars: Int): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(chars)
            for (b in digest) {
                if (sb.length >= chars) break
                val v = b.toInt() and 0xFF
                sb.append(HEX[v ushr 4])
                if (sb.length < chars) sb.append(HEX[v and 0x0F])
            }
            return sb.toString()
        }

        private val HEX = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')
    }
}
