package app.dandelion.reader.data

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import app.dandelion.reader.epub.EpubBook
import app.dandelion.reader.epub.InvalidEpub
import app.dandelion.reader.network.AuthenticationException
import app.dandelion.reader.network.CatalogException
import app.dandelion.reader.network.RangeNotSatisfiableException
import app.dandelion.reader.network.TrustedHttp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

class InsufficientStorageException(message: String = "Not enough storage for this PDF.") : IOException(message)
class InvalidPdfException(message: String) : IOException(message)

fun interface PdfValidator { fun validate(file: File): Int }

class AndroidPdfValidator : PdfValidator {
    override fun validate(file: File): Int {
        PdfIntegrity.check(file)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(descriptor)
        } catch (_: SecurityException) {
            // Password-protected PDFs pass header/EOF integrity checks and are unlocked in ReaderActivity.
            descriptor.close()
            return 0
        } catch (e: Exception) {
            descriptor.close()
            throw e
        }
        return renderer.use {
            if (it.pageCount <= 0) throw InvalidPdfException("This PDF has no pages.")
            it.openPage(0).use { page ->
                val bitmap = createBitmap(32, 32)
                try { page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                finally { bitmap.recycle() }
            }
            it.pageCount
        }
    }
}

object PdfIntegrity {
    fun check(file: File) {
        if (file.length() < 16) throw InvalidPdfException("The download is not a complete PDF.")
        RandomAccessFile(file, "r").use { input ->
            val head = ByteArray(minOf(1024L, file.length()).toInt()).also(input::readFully)
            if (!String(head, Charsets.ISO_8859_1).contains("%PDF-")) throw InvalidPdfException("The server did not return a PDF.")
            input.seek((file.length() - 4096).coerceAtLeast(0))
            val tail = ByteArray(minOf(4096L, file.length()).toInt()).also(input::readFully)
            if (!String(tail, Charsets.ISO_8859_1).contains("%%EOF")) throw InvalidPdfException("The PDF download is incomplete.")
        }
    }
}

internal data class ContentRange(val start: Long, val end: Long, val total: Long?)

internal object ContentRangeParser {
    private val PATTERN = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)
    fun parse(header: String?): ContentRange? {
        val match = PATTERN.matchEntire(header?.trim().orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].takeIf { it != "*" }?.toLongOrNull()
        if (end < start || (total != null && end >= total)) return null
        return ContentRange(start, end, total)
    }
}

/** A .part file is never visible to readers; only a validated, fsynced file is promoted. */
class PdfDownload(
    private val validator: PdfValidator,
    private val freeSpace: (File) -> Long = { it.usableSpace },
    private val attemptId: String = java.util.UUID.randomUUID().toString(),
    private val resumable: Boolean = false,
    private val commit: suspend (File, File) -> Unit = { partial, destination ->
        if (!partial.renameTo(destination)) throw IOException("Could not store the downloaded PDF.")
    },
) {
    private data class PartialMeta(val owner: String, val url: String, val validator: String?)

    suspend fun fetch(http: TrustedHttp, book: BookEntity, destination: File, progress: suspend (Long, Long) -> Unit): Int = withContext(Dispatchers.IO) {
        val format = BookFormat.fromPath(destination.path)
        val rawUrl = format.url(book) ?: throw CatalogException("$format unavailable for this book.")
        val acquisition = http.connection.rewriteUrlForRoute(rawUrl)
        destination.parentFile?.mkdirs()
        val partial = if (resumable) resumablePartialFile(destination) else File(destination.path + ".$attemptId.part")
        val metaFile = if (resumable) resumableMetaFile(destination) else null
        if (!resumable) partial.delete()
        var keepPartial = false
        try {
            val count = downloadWithResume(http, format, format.bytes(book), acquisition, destination, partial, metaFile, progress)
            metaFile?.delete()
            count
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (resumable && isResumableError(e) && partial.isFile && partial.length() > 0) {
                keepPartial = true
            }
            throw e
        } finally {
            if (!keepPartial) {
                partial.delete()
                metaFile?.delete()
            }
        }
    }

    private suspend fun downloadWithResume(
        http: TrustedHttp,
        format: BookFormat,
        sizeHint: Long,
        acquisition: String,
        destination: File,
        partial: File,
        metaFile: File?,
        progress: suspend (Long, Long) -> Unit,
    ): Int {
        var existingBytes = 0L
        var ifRange: String? = null
        if (resumable && partial.isFile && partial.length() > 0) {
            val saved = metaFile?.let(::readMeta)
            if (saved != null && saved.url == acquisition) {
                existingBytes = partial.length()
                ifRange = saved.validator
            } else if (saved != null && sameLogicalPath(saved.url, acquisition)) {
                // Route failover for the same server: keep bytes only if we have an ETag/Last-Modified validator.
                if (saved.validator != null) {
                    existingBytes = partial.length()
                    ifRange = saved.validator
                } else {
                    partial.delete(); metaFile.delete()
                }
            } else {
                partial.delete(); metaFile?.delete()
            }
        }
        val headers = if (existingBytes > 0) buildMap {
            put("Range", "bytes=$existingBytes-")
            if (!ifRange.isNullOrBlank()) put("If-Range", ifRange)
        } else emptyMap()

        val response = try {
            http.get(acquisition, format.mime, headers)
        } catch (_: RangeNotSatisfiableException) {
            partial.delete(); metaFile?.delete()
            existingBytes = 0L
            http.get(acquisition, format.mime)
        }

        var needsRestart = false
        val countOrRestart = response.consume {
            val body = response.body ?: throw IOException("The server returned an empty download.")
            val type = body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
            checkType(format, type)

            val isPartial = response.code == 206 && existingBytes > 0
            val range = if (isPartial) ContentRangeParser.parse(response.header("Content-Range")) else null
            if (isPartial && (range == null || range.start != existingBytes)) {
                // Server returned an unexpected Content-Range; close this response first, then restart cleanly from 0.
                partial.delete(); metaFile?.delete()
                needsRestart = true
                return@consume -1
            }

            val append = isPartial && range != null
            val startOffset = if (append) existingBytes else 0L
            val contentLength = body.contentLength()
            val expectedTotal = when {
                append && range?.total != null -> range.total
                append && contentLength >= 0 -> startOffset + contentLength
                !append && contentLength >= 0 -> contentLength
                else -> sizeHint
            }
            val remainingBytes = if (expectedTotal > startOffset) expectedTotal - startOffset else maxOf(contentLength, 0L)
            val available = destination.parentFile?.let(freeSpace) ?: Long.MAX_VALUE
            if (available < remainingBytes + 8L * 1024 * 1024) throw InsufficientStorageException()

            val responseValidator = response.header("ETag")?.takeIf { !it.startsWith("W/", ignoreCase = true) }
                ?: response.header("Last-Modified")
            if (metaFile != null) writeMeta(metaFile, PartialMeta(attemptId, acquisition, responseValidator))

            var copied = startOffset
            var reportedAt = 0L
            var lastSpaceCheck = copied
            if (copied > 0) progress(copied, expectedTotal)
            body.byteStream().use { input ->
                FileOutputStream(partial, append).use { output ->
                    val bytes = ByteArray(128 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val size = input.read(bytes)
                        if (size == -1) break
                        output.write(bytes, 0, size)
                        copied += size
                        if (contentLength < 0 && copied - lastSpaceCheck >= 4L * 1024 * 1024) {
                            lastSpaceCheck = copied
                            val freeNow = destination.parentFile?.let(freeSpace) ?: Long.MAX_VALUE
                            if (freeNow < 8L * 1024 * 1024) throw InsufficientStorageException()
                        }
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - reportedAt > 350) { progress(copied, expectedTotal); reportedAt = now }
                    }
                    output.fd.sync()
                }
            }
            val expectedAfterBody = when {
                append && range?.total != null -> range.total
                append && contentLength >= 0 -> startOffset + contentLength
                !append && contentLength >= 0 -> contentLength
                else -> -1L
            }
            if (expectedAfterBody >= 0 && copied != expectedAfterBody)
                throw IOException("The download was interrupted. Try again.")
            currentCoroutineContext().ensureActive()
            val count = validate(format, partial)
            currentCoroutineContext().ensureActive()
            progress(copied, copied)
            commit(partial, destination)
            count
        }
        return if (needsRestart) {
            restartFromZero(http, format, sizeHint, acquisition, destination, partial, metaFile, progress)
        } else {
            countOrRestart
        }
    }

    private suspend fun restartFromZero(
        http: TrustedHttp,
        format: BookFormat,
        sizeHint: Long,
        acquisition: String,
        destination: File,
        partial: File,
        metaFile: File?,
        progress: suspend (Long, Long) -> Unit,
    ): Int = http.get(acquisition, format.mime).consume { response ->
        val body = response.body ?: throw IOException("The server returned an empty download.")
        val type = body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
        checkType(format, type)
        val length = body.contentLength()
        val expected = if (length >= 0) length else sizeHint
        val available = destination.parentFile?.let(freeSpace) ?: Long.MAX_VALUE
        if (available < maxOf(expected, 0) + 8L * 1024 * 1024) throw InsufficientStorageException()
        val responseValidator = response.header("ETag")?.takeIf { !it.startsWith("W/", ignoreCase = true) }
            ?: response.header("Last-Modified")
        if (metaFile != null) writeMeta(metaFile, PartialMeta(attemptId, acquisition, responseValidator))
        var copied = 0L
        var reportedAt = 0L
        body.byteStream().use { input ->
            FileOutputStream(partial, false).use { output ->
                val bytes = ByteArray(128 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val size = input.read(bytes)
                    if (size == -1) break
                    output.write(bytes, 0, size)
                    copied += size
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - reportedAt > 350) { progress(copied, expected); reportedAt = now }
                }
                output.fd.sync()
            }
        }
        if (length >= 0 && copied != length) throw IOException("The download was interrupted. Try again.")
        currentCoroutineContext().ensureActive()
        val count = validate(format, partial)
        currentCoroutineContext().ensureActive()
        progress(copied, copied)
        commit(partial, destination)
        count
    }

    private fun validate(format: BookFormat, file: File) =
        if (format == BookFormat.EPUB) EpubBook.validate(file) else validator.validate(file)

    private fun checkType(format: BookFormat, type: String) {
        if (type.isBlank() || type in setOf(format.mime, "application/octet-stream", "binary/octet-stream")) return
        if (format == BookFormat.EPUB) {
            if (type != "application/zip") throw InvalidEpub()
        } else if (type != "application/x-pdf") throw InvalidPdfException("The server did not return a PDF.")
    }

    private fun isResumableError(error: Exception): Boolean =
        error is IOException &&
            error !is InvalidEpub &&
            error !is AuthenticationException &&
            error !is CatalogException &&
            error !is InsufficientStorageException &&
            error !is InvalidPdfException

    private fun sameLogicalPath(a: String, b: String): Boolean {
        val pathA = a.substringAfter("://", a).substringAfter('/', "").substringBefore('?')
        val pathB = b.substringAfter("://", b).substringAfter('/', "").substringBefore('?')
        if (pathA.isBlank() || pathB.isBlank()) return false
        if (pathA == pathB) return true
        // Support route failover across different reverse-proxy prefixes (e.g. /calibre/opds/... vs /opds/...)
        val opdsA = pathA.substringAfter("opds/", "")
        val opdsB = pathB.substringAfter("opds/", "")
        if (opdsA.isNotBlank() && opdsA == opdsB) return true
        val tailA = pathA.split('/').filter { it.isNotBlank() }.takeLast(2)
        val tailB = pathB.split('/').filter { it.isNotBlank() }.takeLast(2)
        return tailA.size >= 2 && tailA == tailB
    }

    private fun readMeta(file: File): PartialMeta? = runCatching {
        if (!file.isFile) return null
        val json = JSONObject(file.readText())
        PartialMeta(
            owner = json.optString("owner"),
            url = json.optString("url"),
            validator = json.optString("validator").takeIf { it.isNotBlank() },
        )
    }.getOrNull()

    private fun writeMeta(file: File, meta: PartialMeta) {
        runCatching {
            val json = JSONObject()
                .put("owner", meta.owner)
                .put("url", meta.url)
                .put("validator", meta.validator.orEmpty())
            file.writeText(json.toString())
        }
    }

    companion object {
        fun resumablePartialFile(destination: File): File = File(destination.path + ".part")
        fun resumableMetaFile(destination: File): File = File(destination.path + ".part.meta")
        fun readOwner(metaFile: File): java.util.UUID? = runCatching {
            if (!metaFile.isFile) return null
            java.util.UUID.fromString(JSONObject(metaFile.readText()).optString("owner"))
        }.getOrNull()
    }
}
