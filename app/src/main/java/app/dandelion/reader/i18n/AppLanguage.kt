package app.dandelion.reader.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class AppLanguage(
    val code: String,
    val nativeLabel: String,
    val shortBadge: String,
    val localeTag: String,
) {
    ENGLISH(
        code = "en",
        nativeLabel = "English",
        shortBadge = "EN",
        localeTag = "en-US",
    ),
    SPANISH_ES(
        code = "es-ES",
        nativeLabel = "Español (España)",
        shortBadge = "ES",
        localeTag = "es-ES",
    );

    val locale: Locale get() = Locale.forLanguageTag(localeTag)

    companion object {
        fun fromStored(raw: String?): AppLanguage {
            if (raw.isNullOrBlank()) return ENGLISH
            return entries.firstOrNull {
                it.name.equals(raw, ignoreCase = true) ||
                    it.code.equals(raw, ignoreCase = true) ||
                    it.localeTag.equals(raw, ignoreCase = true)
            } ?: ENGLISH
        }
    }
}

val LocalAppLanguage = staticCompositionLocalOf { AppLanguage.ENGLISH }

object AppI18n {
    @Volatile
    var currentLanguage: AppLanguage = AppLanguage.ENGLISH
}

@Composable
@ReadOnlyComposable
fun currentLanguage(): AppLanguage = LocalAppLanguage.current

@Composable
@ReadOnlyComposable
fun t(en: String, es: String): String =
    if (LocalAppLanguage.current == AppLanguage.SPANISH_ES) es else en

fun tr(en: String, es: String, lang: AppLanguage = AppI18n.currentLanguage): String =
    if (lang == AppLanguage.SPANISH_ES) es else en

fun formatLocalizedRelativeDate(
    epochMs: Long,
    includeYear: Boolean = false,
    lang: AppLanguage = AppI18n.currentLanguage,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val date = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    return when (date) {
        today -> tr("Today", "Hoy", lang)
        today.minusDays(1) -> tr("Yesterday", "Ayer", lang)
        else -> {
            val pattern = if (lang == AppLanguage.SPANISH_ES) {
                if (includeYear) "d MMM yyyy" else "d MMM"
            } else {
                if (includeYear) "MMM d, yyyy" else "MMM d"
            }
            date.format(DateTimeFormatter.ofPattern(pattern, lang.locale))
        }
    }
}

fun formatLocalizedDate(
    epochMs: Long,
    includeYear: Boolean = true,
    lang: AppLanguage = AppI18n.currentLanguage,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val date = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
    val pattern = if (lang == AppLanguage.SPANISH_ES) {
        if (includeYear) "d MMM yyyy" else "d MMM"
    } else {
        if (includeYear) "MMM d, yyyy" else "MMM d"
    }
    return date.format(DateTimeFormatter.ofPattern(pattern, lang.locale))
}

fun formatLocalizedWeekdayShort(
    day: LocalDate,
    lang: AppLanguage = AppI18n.currentLanguage,
): String {
    val raw = day.format(DateTimeFormatter.ofPattern("EEE", lang.locale))
        .trimEnd('.')
        .take(2)
    return raw.replaceFirstChar { if (it.isLowerCase()) it.titlecase(lang.locale) else it.toString() }
}
