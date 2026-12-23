package app.dandelion.reader

import android.app.Application
import app.dandelion.reader.data.AppTheme
import app.dandelion.reader.data.BookSort
import app.dandelion.reader.data.BookStatusFilter
import app.dandelion.reader.data.MangaBackground
import app.dandelion.reader.data.MangaReaderMode
import app.dandelion.reader.data.MangaSort
import app.dandelion.reader.data.MangaStatusFilter
import app.dandelion.reader.data.MangaUpdateNotifier
import app.dandelion.reader.data.NewChapterNotificationItem
import app.dandelion.reader.data.PageTheme
import app.dandelion.reader.data.Preferences
import app.dandelion.reader.data.ReadingMode
import app.dandelion.reader.data.ReadingSessionEntity
import app.dandelion.reader.data.formatChapterNumber
import app.dandelion.reader.data.formatMangaStatus
import app.dandelion.reader.data.summarizeReadingHistory
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.SharedLabels
import app.dandelion.reader.i18n.formatLocalizedRelativeDate
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.ShelfmarkQueueBucket
import app.dandelion.reader.network.SuwayomiAuthMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalizationTest {
    @After
    fun resetLanguage() {
        AppI18n.currentLanguage = AppLanguage.ENGLISH
    }

    @Test
    fun appLanguageParsesStoredCodesAndDefaultsToEnglish() {
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStored(null))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStored(""))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStored("unknown"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStored("en"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromStored("ENGLISH"))
        assertEquals(AppLanguage.SPANISH_ES, AppLanguage.fromStored("es-ES"))
        assertEquals(AppLanguage.SPANISH_ES, AppLanguage.fromStored("SPANISH_ES"))
        assertEquals("Español (España)", AppLanguage.SPANISH_ES.nativeLabel)
        assertEquals("English", AppLanguage.ENGLISH.nativeLabel)
    }

    @Test
    fun preferencesPersistSelectedAppLanguage() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = Preferences(context)
        assertEquals(AppLanguage.ENGLISH, prefs.values.first().appLanguage)

        prefs.appLanguage(AppLanguage.SPANISH_ES)
        assertEquals(AppLanguage.SPANISH_ES, prefs.values.first().appLanguage)

        prefs.appLanguage(AppLanguage.ENGLISH)
        assertEquals(AppLanguage.ENGLISH, prefs.values.first().appLanguage)
    }

    @Test
    fun sharedLabelsTranslateAllEnumsToCastilianSpanish() {
        val es = AppLanguage.SPANISH_ES
        val en = AppLanguage.ENGLISH

        ReadingMode.entries.forEach {
            val esLabel = SharedLabels.readingMode(it.name, es)
            assertTrue(esLabel.isNotBlank())
            assertNotEquals(SharedLabels.readingMode(it.name, en), esLabel)
        }
        assertEquals("Paginado (I→D)", SharedLabels.readingMode(ReadingMode.BOOK.name, es))
        assertEquals("Paginado (D→I)", SharedLabels.readingMode(ReadingMode.BOOK_RTL.name, es))
        assertEquals("Doble página", SharedLabels.readingMode(ReadingMode.DOUBLE_PAGE.name, es))

        AppTheme.entries.forEach {
            val esLabel = SharedLabels.appTheme(it.name, es)
            assertTrue(esLabel.isNotBlank())
            assertNotEquals(SharedLabels.appTheme(it.name, en), esLabel)
        }
        assertEquals("Morado", SharedLabels.appTheme(AppTheme.PURPLE.name, es))
        assertEquals("Claro", SharedLabels.appTheme(AppTheme.LIGHT.name, es))

        PageTheme.entries.forEach {
            assertTrue(SharedLabels.pageTheme(it.name, es).isNotBlank())
        }
        BookSort.entries.forEach {
            assertTrue(SharedLabels.bookSort(it.name, es).isNotBlank())
        }
        BookStatusFilter.entries.forEach {
            assertTrue(SharedLabels.bookStatusFilter(it.name, es).isNotBlank())
        }
        MangaReaderMode.entries.forEach {
            assertTrue(SharedLabels.mangaReaderMode(it.name, es).isNotBlank())
        }
        MangaBackground.entries.forEach {
            assertTrue(SharedLabels.mangaBackground(it.name, es).isNotBlank())
        }
        MangaSort.entries.forEach {
            assertTrue(SharedLabels.mangaSort(it.name, es).isNotBlank())
        }
        MangaStatusFilter.entries.forEach {
            assertTrue(SharedLabels.mangaStatusFilter(it.name, es).isNotBlank())
        }
        SuwayomiAuthMode.entries.forEach {
            assertTrue(SharedLabels.suwayomiAuthLabel(it, es).isNotBlank())
            assertTrue(SharedLabels.suwayomiAuthHelper(it, es).isNotBlank())
        }
        ShelfmarkQueueBucket.entries.forEach {
            assertTrue(SharedLabels.shelfmarkQueueBucket(it, es).isNotBlank())
        }

        // Verify Spain-Castilian formatting for chapter numbers & statuses
        assertEquals("Cap. 12", formatChapterNumber(12f, es))
        assertEquals("Ch. 12", formatChapterNumber(12f, en))
        assertEquals("En curso", formatMangaStatus("ONGOING", es))
        assertEquals("En pausa", formatMangaStatus("ON_HIATUS", es))
    }

    @Test
    fun localizedDatesHistoryAndNotificationsRespectLanguage() {
        val zone = ZoneId.of("Europe/Madrid")
        val now = LocalDate.now(zone).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val yesterday = LocalDate.now(zone).minusDays(1).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

        assertEquals("Today", formatLocalizedRelativeDate(now, lang = AppLanguage.ENGLISH, zone = zone))
        assertEquals("Hoy", formatLocalizedRelativeDate(now, lang = AppLanguage.SPANISH_ES, zone = zone))
        assertEquals("Yesterday", formatLocalizedRelativeDate(yesterday, lang = AppLanguage.ENGLISH, zone = zone))
        assertEquals("Ayer", formatLocalizedRelativeDate(yesterday, lang = AppLanguage.SPANISH_ES, zone = zone))

        val todayDate = LocalDate.now(zone)
        val historyEs = summarizeReadingHistory(
            sessions = listOf(
                ReadingSessionEntity(
                    bookId = "b1",
                    bookTitle = "Don Quijote",
                    startedAt = now - 60_000L,
                    endedAt = now,
                    durationMs = 60_000L,
                    pagesRead = 10,
                    startPage = 0,
                    endPage = 9,
                    dayKey = todayDate.toString(),
                ),
            ),
            today = todayDate,
            lang = AppLanguage.SPANISH_ES,
        )
        assertEquals(7, historyEs.daily.size)
        assertTrue(historyEs.daily.all { it.label.isNotBlank() })

        AppI18n.currentLanguage = AppLanguage.SPANISH_ES
        val singleEs = requireNotNull(
            MangaUpdateNotifier.formatNotification(
                listOf(
                    NewChapterNotificationItem("s1", "Atelier of Witch Hat", "c80", "Capítulo 80"),
                ),
            ),
        )
        assertEquals("Atelier of Witch Hat", singleEs.title)
        assertEquals("Nuevo capítulo · Capítulo 80", singleEs.body)

        val multiEs = requireNotNull(
            MangaUpdateNotifier.formatNotification(
                listOf(
                    NewChapterNotificationItem("s1", "Serie A", "c1", "Cap. 1"),
                    NewChapterNotificationItem("s2", "Serie B", "c2", "Cap. 2"),
                ),
            ),
        )
        assertEquals("2 capítulos nuevos", multiEs.title)
        assertEquals("En 2 series", multiEs.body)
        assertTrue(multiEs.lines.any { it.contains("Serie A") })
        assertFalse(tr("Computer", "Ordenador").contains("computadora", ignoreCase = true))
    }
}
