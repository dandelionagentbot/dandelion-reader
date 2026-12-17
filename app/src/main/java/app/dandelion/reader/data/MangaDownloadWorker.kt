package app.dandelion.reader.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.MainActivity
import app.dandelion.reader.R
import app.dandelion.reader.network.AuthenticationException
import app.dandelion.reader.network.CatalogException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

class MangaDownloadWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as DandelionApplication
        app.initialized.await()
        val repo = app.mangaRepository
        val chapterId = inputData.getString("chapterId") ?: return@withContext Result.failure()
        val chapter = repo.dao.chapter(chapterId) ?: return@withContext Result.failure()
        val series = repo.dao.series(chapter.seriesId) ?: return@withContext Result.failure()
        val connection = repo.store.servers.value.firstOrNull { it.id == series.serverId }
            ?: repo.store.connection.value
            ?: return@withContext Result.failure()
        if (series.serverId != connection.id) {
            repo.dao.updateChapterDownload(chapterId, MangaChapterEntity.FAILED, null, 0L)
            return@withContext Result.failure()
        }
        val existingPages = repo.localChapterPages(chapter)
        if (existingPages.isNotEmpty()) {
            val dir = repo.chapterDirectory(series.id, chapter.remoteId)
            repo.dao.updateChapterDownload(chapterId, MangaChapterEntity.READY, dir.path, existingPages.sumOf { it.length() })
            return@withContext Result.success()
        }

        val owner = this@MangaDownloadWorker.id.toString()
        val targetDir = repo.chapterDirectory(series.id, chapter.remoteId).apply { mkdirs() }
        try {
            repo.beginChapterDownload(chapterId, owner)
            val started = SystemClock.elapsedRealtime()
            var lastNotification = started
            var totalBytes = 0L

            repo.withFailover(connection) { _, client ->
                val pageUrls = client.fetchChapterPages(chapter.remoteId)
                if (pageUrls.isEmpty()) throw CatalogException("Chapter has no pages to download.")
                repo.reportDownloadProgress(chapterId, 0, pageUrls.size)
                for ((index, pageUrl) in pageUrls.withIndex()) {
                    coroutineContext.ensureActive()
                    if (repo.chaptersDirectory.usableSpace < 16L * 1024 * 1024) {
                        throw InsufficientStorageException()
                    }
                    val pageFile = File(targetDir, String.format(Locale.US, "%04d.img", index))
                    if (pageFile.isFile && pageFile.length() > 0L) {
                        totalBytes += pageFile.length()
                    } else {
                        totalBytes += client.downloadMediaToFile(pageUrl, pageFile)
                    }
                    repo.reportDownloadProgress(chapterId, index + 1, pageUrls.size)
                    val now = SystemClock.elapsedRealtime()
                    if (now - started > 8_000 && now - lastNotification > 900) {
                        try {
                            setForeground(notification("${series.title} · ${chapter.name}", index + 1, pageUrls.size))
                        } catch (_: IllegalStateException) {
                            // Android 12+ may restrict starting FGS while backgrounded.
                        }
                        lastNotification = now
                    }
                }
            }

            repo.commitChapterDownload(chapterId, owner, targetDir, totalBytes)
            Result.success()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                repo.cleanupCancelledChapterDownload(chapterId, owner)
            }
            throw e
        } catch (e: Exception) {
            val retry = e is IOException &&
                e !is AuthenticationException &&
                e !is CatalogException &&
                e !is InsufficientStorageException &&
                runAttemptCount < 3
            if (!retry) targetDir.deleteRecursively()
            repo.failChapterDownload(chapterId, owner, retry)
            if (retry) Result.retry() else Result.failure()
        }
    }

    private fun notification(title: String, completed: Int, total: Int): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("manga-downloads", "Manga chapter downloads", NotificationManager.IMPORTANCE_LOW),
        )
        val intent = Intent(applicationContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(
            applicationContext,
            1,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(applicationContext, "manga-downloads")
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText("Downloading pages ($completed/$total)")
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setProgress(total.coerceAtLeast(1), completed.coerceIn(0, total.coerceAtLeast(1)), total <= 0)
            .addAction(0, "Cancel", WorkManager.getInstance(applicationContext).createCancelPendingIntent(this.id))
            .build()
        val notificationId = ((this.id.hashCode() and Int.MAX_VALUE) xor 0x2000).coerceAtLeast(2)
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }
}
