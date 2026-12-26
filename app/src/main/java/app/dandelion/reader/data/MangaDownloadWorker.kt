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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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
        val isLocalSeries = series.isLocalManga
        val connection = if (isLocalSeries) null else {
            repo.store.servers.value.firstOrNull { it.id == series.serverId }
                ?: repo.store.connection.value
                ?: return@withContext Result.failure()
        }
        if (!isLocalSeries && series.serverId != connection!!.id) {
            repo.dao.updateChapterDownload(chapterId, MangaChapterEntity.FAILED, null, 0L)
            repo.recomputeSeriesCounts(series.id)
            return@withContext Result.failure()
        }
        val existingPages = repo.localChapterPages(chapter)
        if (existingPages.isNotEmpty()) {
            val dir = repo.chapterDirectory(series.id, chapter.remoteId)
            repo.dao.updateChapterDownload(chapterId, MangaChapterEntity.READY, dir.path, existingPages.sumOf { it.length() })
            repo.recomputeSeriesCounts(series.id)
            return@withContext Result.success()
        }

        val owner = this@MangaDownloadWorker.id.toString()
        val targetDir = repo.chapterDirectory(series.id, chapter.remoteId).apply { mkdirs() }
        try {
            repo.beginChapterDownload(chapterId, owner)
            val started = SystemClock.elapsedRealtime()
            val lastNotification = AtomicLong(started)
            val totalBytes = AtomicLong(0L)
            val completedPages = AtomicInteger(0)

            if (isLocalSeries) {
                val localPages = repo.localEngine.fetchChapterPages(series.sourceId, chapter.remoteUrl, chapter.name)
                if (localPages.isEmpty()) throw CatalogException("Chapter has no pages to download.")
                repo.reportDownloadProgress(chapterId, 0, localPages.size)
                val semaphore = Semaphore(CONCURRENT_PAGE_DOWNLOADS)
                coroutineScope {
                    for ((index, localPage) in localPages.withIndex()) {
                        launch(Dispatchers.IO) {
                            semaphore.withPermit {
                                coroutineContext.ensureActive()
                                if (repo.chaptersDirectory.usableSpace < 16L * 1024 * 1024) {
                                    throw InsufficientStorageException()
                                }
                                val pageFile = File(targetDir, String.format(Locale.US, "%04d.img", index))
                                val bytes = if (pageFile.isFile && pageFile.length() > 0L) {
                                    pageFile.length()
                                } else {
                                    repo.localEngine.downloadPageImage(series.sourceId, localPage, pageFile)
                                }
                                totalBytes.addAndGet(bytes)
                                val done = completedPages.incrementAndGet()
                                repo.reportDownloadProgress(chapterId, done, localPages.size)
                                val now = SystemClock.elapsedRealtime()
                                val prevNotif = lastNotification.get()
                                if (now - started > 8_000 && now - prevNotif > 900 && lastNotification.compareAndSet(prevNotif, now)) {
                                    try {
                                        setForeground(notification("${series.title} · ${chapter.name}", done, localPages.size))
                                    } catch (_: IllegalStateException) {
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
            repo.withFailover(connection!!) { _, client ->
                totalBytes.set(0L)
                completedPages.set(0)
                val pageUrls = client.fetchChapterPages(chapter.remoteId)
                if (pageUrls.isEmpty()) throw CatalogException("Chapter has no pages to download.")
                repo.reportDownloadProgress(chapterId, 0, pageUrls.size)
                val semaphore = Semaphore(CONCURRENT_PAGE_DOWNLOADS)
                coroutineScope {
                    for ((index, pageUrl) in pageUrls.withIndex()) {
                        launch(Dispatchers.IO) {
                            semaphore.withPermit {
                                coroutineContext.ensureActive()
                                if (repo.chaptersDirectory.usableSpace < 16L * 1024 * 1024) {
                                    throw InsufficientStorageException()
                                }
                                val pageFile = File(targetDir, String.format(Locale.US, "%04d.img", index))
                                val bytes = if (pageFile.isFile && pageFile.length() > 0L) {
                                    pageFile.length()
                                } else {
                                    client.downloadMediaToFile(pageUrl, pageFile)
                                }
                                totalBytes.addAndGet(bytes)
                                val done = completedPages.incrementAndGet()
                                repo.reportDownloadProgress(chapterId, done, pageUrls.size)
                                val now = SystemClock.elapsedRealtime()
                                val prevNotif = lastNotification.get()
                                if (now - started > 8_000 && now - prevNotif > 900 && lastNotification.compareAndSet(prevNotif, now)) {
                                    try {
                                        setForeground(notification("${series.title} · ${chapter.name}", done, pageUrls.size))
                                    } catch (_: IllegalStateException) {
                                        // Android 12+ may restrict starting FGS while backgrounded.
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }

            repo.commitChapterDownload(chapterId, owner, targetDir, totalBytes.get())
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

    companion object {
        private const val CONCURRENT_PAGE_DOWNLOADS = 4
    }
}
