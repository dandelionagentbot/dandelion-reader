package app.dandelion.reader.data

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files

data class PdfExportResult(
    val displayName: String,
    val folderLabel: String,
    val uri: Uri,
)

object PdfExport {
    const val EXPORT_SUBFOLDER = "Dandelion"
    const val EXPORT_FOLDER_LABEL = "Downloads/$EXPORT_SUBFOLDER"
    private const val SHARED_DIR = "shared"
    private const val STALE_SHARE_AGE_MS = 24L * 60 * 60 * 1000
    private const val MAX_STEM_LENGTH = 100
    private const val COPY_BUFFER_BYTES = 128 * 1024
    private val ILLEGAL_CHARS = Regex("[/\\\\:*?\"<>|\\u0000-\\u001F\\u007F]")
    private val WHITESPACE = Regex("\\s+")

    fun fileProviderAuthority(context: Context): String = "${context.packageName}.fileprovider"

    /** Produces a clean, cross-platform safe filename for the given book format. */
    fun sanitizeBookFileName(title: String, format: BookFormat = BookFormat.PDF): String {
        val cleaned = ILLEGAL_CHARS.replace(title, " ")
            .let { WHITESPACE.replace(it, " ") }
            .trimEnd { it == '.' || it.isWhitespace() }
            .trimStart()
        val withoutExt = cleaned.replace(Regex("(?i)\\.(pdf|epub)$"), "")
        val trimmed = withoutExt.trim { it == '.' || it.isWhitespace() }
        val truncated = truncateSafe(trimmed, MAX_STEM_LENGTH).trim { it == '.' || it.isWhitespace() }
        val stem = truncated.ifBlank { "book" }
        return "$stem.${format.extension}"
    }

    /** Produces a clean, cross-platform safe `.pdf` filename from a book title. */
    fun sanitizePdfFileName(title: String): String = sanitizeBookFileName(title, BookFormat.PDF)

    private fun truncateSafe(value: String, maxChars: Int): String {
        if (value.length <= maxChars) return value
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(value[end - 1])) end -= 1
        return value.substring(0, end)
    }

    /**
     * Stages a local PDF into `cacheDir/shared/<hash>/<Title>.pdf` so external apps receive
     * a human-readable filename without ever exposing the app's private `files/pdfs` directory.
     */
    fun stageForShare(
        context: Context,
        source: File,
        title: String,
        bookId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): File {
        if (!source.isFile || source.length() <= 0L) {
            throw IOException("The downloaded PDF could not be found.")
        }
        val sharedRoot = File(context.cacheDir, SHARED_DIR).apply { mkdirs() }
        pruneStaleSharedEntries(sharedRoot, nowMs)

        val format = BookFormat.fromPath(source.path)
        val bucket = File(sharedRoot, stableHash(bookId).take(12)).apply { mkdirs() }
        bucket.listFiles()?.forEach { it.delete() }
        val target = File(bucket, sanitizeBookFileName(title, format))

        // Hardlink when possible (0ms, zero extra disk space on the same partition); copy otherwise.
        val linked = runCatching {
            Files.createLink(target.toPath(), source.toPath())
            true
        }.getOrDefault(false)

        if (!linked) {
            source.inputStream().use { input ->
                target.outputStream().use { output ->
                    input.copyTo(output, COPY_BUFFER_BYTES)
                    output.fd.sync()
                }
            }
        }
        bucket.setLastModified(nowMs)
        target.setLastModified(nowMs)
        return target
    }

    fun removeStagedShare(context: Context, bookId: String) {
        val bucket = File(File(context.cacheDir, SHARED_DIR), stableHash(bookId).take(12))
        if (bucket.exists()) bucket.deleteRecursively()
    }

    internal fun pruneStaleSharedEntries(sharedRoot: File, nowMs: Long) {
        val cutoff = nowMs - STALE_SHARE_AGE_MS
        sharedRoot.listFiles()?.forEach { entry ->
            if (entry.lastModified() in 1L until cutoff) {
                entry.deleteRecursively()
            }
        }
    }

    fun shareIntent(context: Context, stagedFile: File, title: String): Intent {
        val format = BookFormat.fromPath(stagedFile.path)
        val uri = FileProvider.getUriForFile(context, fileProviderAuthority(context), stagedFile)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = format.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TITLE, stagedFile.name)
            clipData = ClipData.newRawUri(stagedFile.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, title).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun exportToDownloads(context: Context, source: File, title: String): PdfExportResult {
        if (!source.isFile || source.length() <= 0L) {
            throw IOException("The downloaded book could not be found.")
        }
        val available = runCatching { Environment.getExternalStorageDirectory().usableSpace }.getOrDefault(Long.MAX_VALUE)
        if (available < source.length() + 4L * 1024 * 1024) {
            throw InsufficientStorageException()
        }

        val format = BookFormat.fromPath(source.path)
        val fileName = sanitizeBookFileName(title, format)
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$EXPORT_SUBFOLDER"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, format.mime)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create file in Downloads.")
        try {
            exportToUri(context, source, uri)
            val published = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, published, null, null)
            return PdfExportResult(
                displayName = fileName,
                folderLabel = EXPORT_FOLDER_LABEL,
                uri = uri,
            )
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    fun exportToUri(context: Context, source: File, destinationUri: Uri) {
        if (!source.isFile || source.length() <= 0L) {
            throw IOException("The downloaded PDF could not be found.")
        }
        val output = context.contentResolver.openOutputStream(destinationUri, "w")
            ?: context.contentResolver.openOutputStream(destinationUri)
            ?: throw IOException("Could not open destination for PDF export.")
        source.inputStream().use { input ->
            output.use { out ->
                input.copyTo(out, COPY_BUFFER_BYTES)
                out.flush()
            }
        }
    }
}
