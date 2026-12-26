package app.dandelion.reader.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.MainActivity
import app.dandelion.reader.R
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.tr
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

data class NewChapterNotificationItem(
    val seriesId: String,
    val seriesTitle: String,
    val chapterId: String,
    val chapterName: String,
)

data class ChapterNotificationContent(
    val title: String,
    val body: String,
    val lines: List<String>,
    val targetSeriesId: String? = null,
)

object MangaUpdateNotifier {
    const val CHANNEL_ID = "manga_chapter_updates"
    const val EXTRA_OPEN_MANGA_UPDATES = "openMangaUpdates"
    const val EXTRA_OPEN_MANGA_SERIES_ID = "openMangaSeriesId"
    private const val NOTIFICATION_ID = 4201

    fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun formatNotification(
        items: List<NewChapterNotificationItem>,
        lang: AppLanguage = AppI18n.currentLanguage,
    ): ChapterNotificationContent? {
        if (items.isEmpty()) return null
        val bySeries = items.groupBy { it.seriesId }
        if (bySeries.size == 1) {
            val single = items.first()
            return if (items.size == 1) {
                ChapterNotificationContent(
                    title = single.seriesTitle,
                    body = tr("New chapter · ${single.chapterName}", "Nuevo capítulo · ${single.chapterName}", lang),
                    lines = listOf("${single.seriesTitle} — ${single.chapterName}"),
                    targetSeriesId = single.seriesId,
                )
            } else {
                ChapterNotificationContent(
                    title = single.seriesTitle,
                    body = tr(
                        "${items.size} new chapters · Latest: ${single.chapterName}",
                        "${items.size} capítulos nuevos · Último: ${single.chapterName}",
                        lang,
                    ),
                    lines = items.take(6).map { it.chapterName },
                    targetSeriesId = single.seriesId,
                )
            }
        }
        val lines = bySeries.values.take(6).map { group ->
            val first = group.first()
            if (group.size == 1) "${first.seriesTitle} — ${first.chapterName}"
            else tr(
                "${first.seriesTitle} — ${group.size} new chapters",
                "${first.seriesTitle} — ${group.size} capítulos nuevos",
                lang,
            )
        }
        return ChapterNotificationContent(
            title = tr("${items.size} new chapters", "${items.size} capítulos nuevos", lang),
            body = tr("Across ${bySeries.size} series", "En ${bySeries.size} series", lang),
            lines = lines,
            targetSeriesId = null,
        )
    }

    fun notifyNewChapters(context: Context, items: List<NewChapterNotificationItem>) {
        val content = formatNotification(items) ?: return
        if (!canPostNotifications(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_MANGA_UPDATES, true)
            if (content.targetSeriesId != null) {
                putExtra(EXTRA_OPEN_MANGA_SERIES_ID, content.targetSeriesId)
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        if (content.lines.size > 1) {
            val style = NotificationCompat.InboxStyle().setBigContentTitle(content.title)
            content.lines.forEach { style.addLine(it) }
            if (items.size > content.lines.size) {
                style.setSummaryText(tr("+${items.size - content.lines.size} more", "+${items.size - content.lines.size} más"))
            }
            builder.setStyle(style)
        }

        runCatching { manager.notify(NOTIFICATION_ID, builder.build()) }
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                tr("New manga chapters", "Nuevos capítulos de manga"),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = tr(
                    "Alerts when Suwayomi library updates find new chapter releases",
                    "Avisos cuando las actualizaciones de Suwayomi encuentran capítulos nuevos",
                )
            },
        )
    }
}

object MangaUpdateScheduler {
    private const val PERIODIC_WORK_NAME = "manga-periodic-update-check"

    fun syncSchedule(context: Context, enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<MangaUpdateCheckWorker>(1, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}

class MangaUpdateCheckWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? DandelionApplication ?: return Result.success()
        app.initialized.await()
        val prefs = app.preferences.values.first()
        if (!prefs.mangaNotifyNewChapters) return Result.success()
        if (!prefs.mangaLocalMode && app.suwayomiConnections.connection.value == null) return Result.success()
        return try {
            app.mangaRepository.refreshUpdates(notifyIfNew = true)
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: app.dandelion.reader.network.AuthenticationException) {
            Result.failure()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
