package app.dandelion.reader.data

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import app.dandelion.reader.network.CatalogException
import app.dandelion.reader.network.TrustedHttp
import kotlinx.coroutines.*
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
        val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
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

/** A .part file is never visible to readers; only a validated, fsynced file is promoted. */
class PdfDownload(
    private val validator: PdfValidator,
    private val freeSpace: (File) -> Long = { it.usableSpace },
    private val attemptId: String = java.util.UUID.randomUUID().toString(),
    private val commit: suspend (File, File) -> Unit = { partial, destination ->
        if (!partial.renameTo(destination)) throw IOException("Could not store the downloaded PDF.")
    },
) {
    suspend fun fetch(http: TrustedHttp, book: BookEntity, destination: File, progress: suspend (Long, Long) -> Unit): Int = withContext(Dispatchers.IO) {
        val acquisition = book.pdfUrl ?: throw CatalogException("PDF unavailable for this book.")
        destination.parentFile?.mkdirs()
        val partial = File(destination.path + ".$attemptId.part")
        partial.delete()
        try {
            val response = http.get(acquisition, "application/pdf")
            response.consume {
                    val body = response.body ?: throw IOException("The server returned an empty download.")
                    val type = body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
                    if (type.isNotBlank() && type !in setOf("application/pdf", "application/x-pdf", "application/octet-stream", "binary/octet-stream"))
                        throw InvalidPdfException("The server did not return a PDF.")
                    val length = body.contentLength()
                    val expected = if (length >= 0) length else book.pdfBytes
                    val available = destination.parentFile?.let(freeSpace) ?: Long.MAX_VALUE
                    if (available < maxOf(expected, 0) + 8L * 1024 * 1024) throw InsufficientStorageException()
                    var copied = 0L
                    var reportedAt = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(partial).use { output ->
                            val bytes = ByteArray(64 * 1024)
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
                    if (length >= 0 && copied != length)
                        throw IOException("The download was interrupted. Try again.")
                    currentCoroutineContext().ensureActive()
                    val count = validator.validate(partial)
                    currentCoroutineContext().ensureActive()
                    progress(copied, copied)
                    commit(partial, destination)
                    count
            }
        } finally { partial.delete() }
    }
}
