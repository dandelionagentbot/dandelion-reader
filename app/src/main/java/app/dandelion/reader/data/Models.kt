package app.dandelion.reader.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.room.*
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.SharedLabels
import app.dandelion.reader.i18n.formatLocalizedWeekdayShort
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray

enum class ReadingMode(val label: String) {
    CONTINUOUS("Continuous"),
    BOOK("Paged"),
    PAPER("Paper"),
    DOUBLE_PAGE("Double Page");

    val isPaged: Boolean get() = this != CONTINUOUS
    val isPaper: Boolean get() = this == PAPER
    val isDoublePage: Boolean get() = this == DOUBLE_PAGE

    companion object {
        fun fromStored(raw: String?, fallback: ReadingMode = CONTINUOUS): ReadingMode {
            if (raw.isNullOrBlank()) return fallback
            if (raw == "BOOK_RTL") return BOOK
            return runCatching { valueOf(raw) }.getOrDefault(fallback)
        }
    }
}

enum class AppTheme(val label: String, val isLight: Boolean = false) {
    GREEN("Green"),
    PURPLE("Purple"),
    OLED_BLACK("OLED Black"),
    DARK("Dark"),
    OCEAN_DARK("Ocean Dark"),
    LIGHT("Light", isLight = true),
}

enum class PageTheme(val label: String) {
    ORIGINAL("Original"),
    SEPIA("Sepia"),
    DARK("Dark"),
    NIGHT("Night"),
}

enum class BookSort(val label: String) {
    ALPHABETICAL("Alphabetical"),
    LAST_READ("Last read"),
    RECENTLY_ADDED("Recently added"),
    AUTHOR("Author"),
    SERIES("Series"),
    UNREAD_FIRST("Unread first"),
}

enum class BookStatusFilter(val label: String) {
    ALL("All"),
    READING("Reading"),
    UNREAD("Unread"),
    FINISHED("Finished"),
}

@Composable @ReadOnlyComposable fun ReadingMode.localizedLabel(): String = SharedLabels.readingMode(name, LocalAppLanguage.current)
@Composable @ReadOnlyComposable fun AppTheme.localizedLabel(): String = SharedLabels.appTheme(name, LocalAppLanguage.current)
@Composable @ReadOnlyComposable fun PageTheme.localizedLabel(): String = SharedLabels.pageTheme(name, LocalAppLanguage.current)
@Composable @ReadOnlyComposable fun BookSort.localizedLabel(): String = SharedLabels.bookSort(name, LocalAppLanguage.current)
@Composable @ReadOnlyComposable fun BookStatusFilter.localizedLabel(): String = SharedLabels.bookStatusFilter(name, LocalAppLanguage.current)

fun findMatchingLibraryBook(
    title: String,
    authors: List<String>,
    libraryBooks: List<LibraryBook>,
): LibraryBook? {
    val normTitle = normalizeSearch(title)
    if (normTitle.isBlank()) return null
    val normAuthors = authors.map(::normalizeSearch).filter { it.isNotBlank() }
    val exactTitleMatches = libraryBooks.filter { normalizeSearch(it.book.title) == normTitle }
    if (exactTitleMatches.isEmpty()) return null
    if (normAuthors.isEmpty()) return exactTitleMatches.first()
    val authorMatch = exactTitleMatches.firstOrNull { candidate ->
        val candidateAuthors = candidate.book.authors.map(::normalizeSearch).filter { it.isNotBlank() }
        candidateAuthors.any { ca -> normAuthors.any { na -> ca == na || ca.contains(na) || na.contains(ca) } }
    }
    if (authorMatch != null) return authorMatch
    // Only fall back when the library entry has no recorded author; if both specify distinct authors, don't false-positive.
    return exactTitleMatches.firstOrNull { it.book.authors.all { a -> a.isBlank() } }
}

const val LOCAL_LIBRARY_KEY = "__local__"

fun stableHash(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

private val COMBINING_MARKS_REGEX = Regex("\\p{M}+")
private val WHITESPACE_REGEX = Regex("\\s+")

fun normalizeSearch(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
    .replace(COMBINING_MARKS_REGEX, "").lowercase(Locale.ROOT)
    .replace('ł', 'l').replace("ß", "ss").replace('ø', 'o')
    .replace(WHITESPACE_REGEX, " ").trim()

class SearchQuery(query: String) {
    private val terms = normalizeSearch(query).split(' ').filter { it.isNotBlank() }
    fun matches(haystack: String): Boolean = terms.all { haystack.contains(it) }
}
fun matchesSearch(haystack: String, query: String): Boolean = SearchQuery(query).matches(haystack)

@Entity(tableName = "books", indices = [Index("libraryKey")])
data class BookEntity(
    @PrimaryKey val id: String,
    val libraryKey: String,
    val remoteId: String,
    val title: String,
    val authors: List<String>,
    val description: String = "",
    val tags: List<String> = emptyList(),
    val series: String = "",
    val coverUrl: String? = null,
    val coverPath: String? = null,
    val pdfUrl: String? = null,
    val pdfBytes: Long = 0,
    val revision: String = "",
    val searchText: String = "",
    val seenAt: Long = 0,
    val available: Boolean = true,
    val publishedAt: Long = 0,
    val language: String = "",
    val publisher: String = "",
    val isbn: String = "",
    val formats: List<String> = emptyList(),
    val epubUrl: String? = null,
    val epubBytes: Long = 0,
) {
    val author: String get() = authors.joinToString(", ")
    val isLocal: Boolean get() = libraryKey == LOCAL_LIBRARY_KEY
    val hasPdf: Boolean get() = pdfUrl != null || (isLocal && "EPUB" !in formats)
}

@Entity(tableName = "progress")
data class ReadingProgress(
    @PrimaryKey val bookId: String,
    val page: Int = 0,
    val pageCount: Int = 0,
    val offset: Float = 0f,
    val mode: ReadingMode = ReadingMode.CONTINUOUS,
    val started: Boolean = true,
    val finished: Boolean = false,
    val lastRead: Long = System.currentTimeMillis(),
) {
    val fraction: Float get() = if (finished) 1f else if (pageCount > 0)
        ((page + offset.coerceIn(0f, 1f)) / pageCount).coerceIn(0f, 1f) else 0f
}

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val bookId: String,
    val state: String = QUEUED,
    val bytes: Long = 0,
    val total: Long = 0,
    val path: String? = null,
    val error: String? = null,
) {
    val active: Boolean get() = state == QUEUED || state == RUNNING
    companion object {
        const val QUEUED = "queued"
        const val RUNNING = "running"
        const val READY = "ready"
        const val FAILED = "failed"
    }
}

data class LibraryBook(
    @Embedded val book: BookEntity,
    @Relation(parentColumn = "id", entityColumn = "bookId") val progress: ReadingProgress?,
    @Relation(parentColumn = "id", entityColumn = "bookId") val download: DownloadEntity?,
)

@Entity(
    tableName = "book_shelves",
    primaryKeys = ["libraryKey", "id"],
    indices = [Index("libraryKey")],
)
data class BookShelfEntity(
    val libraryKey: String,
    val id: String,
    val name: String,
    val isMagic: Boolean = false,
    val sortOrder: Int = 0,
)

@Entity(
    tableName = "book_shelf_cross_ref",
    primaryKeys = ["libraryKey", "shelfId", "bookId"],
    indices = [Index("libraryKey"), Index("shelfId"), Index("bookId")],
)
data class BookShelfCrossRef(
    val libraryKey: String,
    val shelfId: String,
    val bookId: String,
)

fun effectiveBookShelfId(shelves: List<BookShelfEntity>, selectedShelfId: String?): String? {
    if (selectedShelfId.isNullOrBlank()) return null
    return selectedShelfId.takeIf { id -> shelves.any { it.id == id } }
}

@Entity(tableName = "local_folders")
data class LocalFolderEntity(
    @PrimaryKey val id: String,
    val uri: String,
    val displayName: String,
    val pathLabel: String = "",
    val addedAt: Long = 0L,
    val lastScannedAt: Long = 0L,
    val bookCount: Int = 0,
    val lastError: String? = null,
    val scope: String = LOCAL_FOLDER_SCOPE_BOOKS,
)

@Entity(
    tableName = "local_folder_entries",
    primaryKeys = ["folderId", "sourceUri"],
    indices = [Index("folderId"), Index("bookId")],
)
data class LocalFolderEntryEntity(
    val folderId: String,
    val sourceUri: String,
    val bookId: String,
    val relativePath: String = "",
    val fileSize: Long = 0L,
    val lastModified: Long = 0L,
    val scannedAt: Long = 0L,
)

@Entity(
    tableName = "reading_sessions",
    indices = [Index("bookId"), Index("endedAt"), Index("dayKey")],
)
data class ReadingSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: String,
    val bookTitle: String,
    val startedAt: Long,
    val endedAt: Long,
    val durationMs: Long,
    val pagesRead: Int,
    val startPage: Int,
    val endPage: Int,
    val dayKey: String,
)

@Entity(tableName = "pdf_page_cache")
data class PdfPageCacheEntity(
    @PrimaryKey val bookId: String,
    val fileLength: Long,
    val lastModified: Long,
    val pageCount: Int,
    val dimensionsJson: String,
)

@Entity(tableName = "pdf_crop_cache")
data class PdfCropCacheEntity(
    @PrimaryKey val bookId: String,
    val fileLength: Long,
    val lastModified: Long,
    val cropsJson: String,
)

@Entity(
    tableName = "pdf_bookmarks",
    primaryKeys = ["bookId", "page"],
    indices = [Index("bookId")],
)
data class PdfBookmarkEntity(
    val bookId: String,
    val page: Int,
    val label: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "pdf_highlights",
    indices = [Index("bookId"), Index("bookId", "page")],
)
data class PdfHighlightEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val page: Int,
    val colorArgb: Int,
    val text: String = "",
    val comment: String = "",
    val rectsJson: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "pdf_drawings",
    indices = [Index("bookId"), Index("bookId", "page")],
)
data class PdfDrawingEntity(
    @PrimaryKey val id: String,
    val bookId: String,
    val page: Int,
    val colorArgb: Int,
    val strokeWidth: Float = DrawingColors.DEFAULT_STROKE_WIDTH,
    val pointsJson: String,
    val anchorFraction: Float = 0f,
    val createdAt: Long = System.currentTimeMillis(),
)

data class DailyReadingStat(
    val dayKey: String,
    val label: String,
    val durationMs: Long,
    val pagesRead: Int,
)

data class ReadingHistorySummary(
    val totalDurationMs: Long = 0L,
    val weekDurationMs: Long = 0L,
    val totalPagesRead: Int = 0,
    val streakDays: Int = 0,
    val daily: List<DailyReadingStat> = emptyList(),
    val recentSessions: List<ReadingSessionEntity> = emptyList(),
)

private val dayKeyFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

fun localDayKey(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate().format(dayKeyFormatter)

fun summarizeReadingHistory(
    sessions: List<ReadingSessionEntity>,
    today: LocalDate = LocalDate.now(),
    recentLimit: Int = 30,
    lang: AppLanguage = AppI18n.currentLanguage,
): ReadingHistorySummary {
    if (sessions.isEmpty()) {
        val emptyDaily = (6 downTo 0).map { offset ->
            val day = today.minusDays(offset.toLong())
            DailyReadingStat(day.format(dayKeyFormatter), formatLocalizedWeekdayShort(day, lang), 0L, 0)
        }
        return ReadingHistorySummary(daily = emptyDaily)
    }
    var totalDuration = 0L
    var totalPages = 0
    val byDayDuration = HashMap<String, Long>()
    val byDayPages = HashMap<String, Int>()
    for (s in sessions) {
        val dur = s.durationMs.coerceAtLeast(0L)
        val pages = s.pagesRead.coerceAtLeast(0)
        totalDuration += dur
        totalPages += pages
        byDayDuration[s.dayKey] = (byDayDuration[s.dayKey] ?: 0L) + dur
        byDayPages[s.dayKey] = (byDayPages[s.dayKey] ?: 0) + pages
    }
    val daily = (6 downTo 0).map { offset ->
        val day = today.minusDays(offset.toLong())
        val key = day.format(dayKeyFormatter)
        DailyReadingStat(
            dayKey = key,
            label = formatLocalizedWeekdayShort(day, lang),
            durationMs = byDayDuration[key] ?: 0L,
            pagesRead = byDayPages[key] ?: 0,
        )
    }
    val weekDuration = daily.sumOf { it.durationMs }
    val activeDays = byDayDuration.filterValues { it > 0L }.keys
    var streak = 0
    var cursor = if (today.format(dayKeyFormatter) in activeDays) today else today.minusDays(1)
    while (cursor.format(dayKeyFormatter) in activeDays) {
        streak++
        cursor = cursor.minusDays(1)
    }
    val recent = sessions.sortedByDescending { it.endedAt }.take(recentLimit)
    return ReadingHistorySummary(
        totalDurationMs = totalDuration,
        weekDurationMs = weekDuration,
        totalPagesRead = totalPages,
        streakDays = streak,
        daily = daily,
        recentSessions = recent,
    )
}

fun formatReadingDuration(durationMs: Long): String {
    val totalMinutes = (durationMs.coerceAtLeast(0L) / 60_000L)
    if (durationMs <= 0L) return "0m"
    if (totalMinutes < 1L) return "<1m"
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours == 0L -> "${minutes}m"
        minutes == 0L -> "${hours}h"
        else -> "${hours}h ${minutes}m"
    }
}

class Converters {
    @TypeConverter fun encodeList(value: List<String>): String = JSONArray(value).toString()
    @TypeConverter fun decodeList(value: String): List<String> = JSONArray(value).let { a ->
        List(a.length()) { a.getString(it) }
    }
    @TypeConverter fun encodeMode(value: ReadingMode): String = value.name
    @TypeConverter fun decodeMode(value: String): ReadingMode = ReadingMode.fromStored(value, ReadingMode.CONTINUOUS)
}
