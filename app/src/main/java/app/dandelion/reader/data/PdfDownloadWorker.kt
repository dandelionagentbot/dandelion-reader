package app.dandelion.reader.data

import android.content.Context
import android.content.Intent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.MainActivity
import app.dandelion.reader.R
import app.dandelion.reader.epub.InvalidEpub
import app.dandelion.reader.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException

class PdfDownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as DandelionApplication
        app.initialized.await()
        val repository = app.repository
        val id = inputData.getString("bookId") ?: return@withContext Result.failure()
        val book = repository.dao.book(id)
        if (book == null) {
            repository.dao.deleteDownload(id)
            return@withContext Result.failure()
        }
        val connection = repository.connections.servers.value.firstOrNull { it.libraryKey == book.libraryKey }
            ?: repository.connections.connection.value
        if (connection == null) {
            repository.dao.putDownload(DownloadEntity(id, DownloadEntity.FAILED, error = "Reconnect to download this book."))
            return@withContext Result.failure()
        }
        if (book.libraryKey != connection.libraryKey) {
            repository.dao.putDownload(DownloadEntity(id, DownloadEntity.FAILED, error = "Reconnect to this book's server to download it."))
            return@withContext Result.failure()
        }
        repository.localPdf(id)?.let { return@withContext Result.success() }
        val format = inputData.getString("format")?.let(BookFormat::valueOf) ?: BookFormat.PDF
        val file = repository.bookFile(id, format)
        val owner = this@PdfDownloadWorker.id.toString()
        try {
            repository.beginDownload(id, owner)
            val started = SystemClock.elapsedRealtime()
            var lastNotification = started
            repository.withFailover(connection) { _, http ->
                PdfDownload(
                    validator = AndroidPdfValidator(),
                    attemptId = owner,
                    resumable = true,
                    commit = { partial, destination -> repository.commitPdf(id, owner, partial, destination) },
                ).fetch(http, book, file) { bytes, total ->
                    repository.downloadProgress(id, owner, bytes, total)
                    // Only sustained downloads need a foreground service. Short downloads stay quiet.
                    val now = SystemClock.elapsedRealtime()
                    if (now - started > 10_000 && now - lastNotification > 1000) {
                        try {
                            setForeground(notification(book.title, bytes, total))
                        } catch (_: IllegalStateException) {
                            // Android 12+ may restrict starting a foreground service while backgrounded;
                            // continue downloading without failing the transfer.
                        }
                        lastNotification = now
                    }
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                repository.deletePartialFiles(id)
                repository.cleanupCancelledDownload(id, owner)
            }
            throw e
        } catch (e: Exception) {
            val retry = e is IOException && e !is AuthenticationException && e !is CatalogException &&
                e !is InsufficientStorageException && e !is InvalidPdfException && e !is InvalidEpub && runAttemptCount < 3
            val partialBytes = if (retry) PdfDownload.resumablePartialFile(file).takeIf { it.isFile }?.length() ?: 0L else 0L
            if (!retry) repository.deletePartialFiles(id)
            val prevTotal = repository.dao.download(id)?.total?.takeIf { it > 0L } ?: format.bytes(book)
            repository.failDownload(
                id,
                owner,
                DownloadEntity(
                    bookId = id,
                    state = if (retry) DownloadEntity.QUEUED else DownloadEntity.FAILED,
                    bytes = partialBytes,
                    total = if (retry) maxOf(prevTotal, partialBytes) else 0L,
                    error = when (e) {
                        is AuthenticationException -> "Sign in again to download this $format."
                        is SecurityException -> "This PDF is password-protected or uses unsupported security."
                        is InsufficientStorageException -> "Not enough storage for this $format."
                        is InvalidPdfException -> "The server returned an incomplete or invalid PDF. Try downloading it again."
                        else -> LibraryRepository.userMessage(e)
                    },
                ),
            )
            if (retry) Result.retry() else Result.failure()
        }
    }

    private fun notification(title: String, bytes: Long, total: Long): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("pdf-downloads", "Book downloads", NotificationManager.IMPORTANCE_LOW))
        val intent = Intent(applicationContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(applicationContext, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(applicationContext, "pdf-downloads")
            .setSmallIcon(R.drawable.ic_download).setContentTitle(title).setContentText("Saving book for offline reading")
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true).setSilent(true)
            .setProgress(100, if (total > 0) (bytes * 100 / total).toInt().coerceIn(0, 100) else 0, total <= 0)
            .addAction(0, "Cancel", WorkManager.getInstance(applicationContext).createCancelPendingIntent(this.id)).build()
        val notificationId = (this.id.hashCode() and Int.MAX_VALUE).coerceAtLeast(1)
        return if (android.os.Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else ForegroundInfo(notificationId, notification)
    }
}
