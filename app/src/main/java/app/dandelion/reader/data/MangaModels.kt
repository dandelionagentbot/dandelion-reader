package app.dandelion.reader.data

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.room.*
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.SharedLabels
import org.json.JSONArray
import java.util.Locale

enum class AppMode(val label: String) {
    BOOKS("Books"),
    MANGA("Manga"),
}

enum class MangaReaderMode(val label: String) {
    WEBTOON("Webtoon"),
    PAGED_RTL("Paged (RTL)"),
    PAGED_LTR("Paged (LTR)"),
    DOUBLE_PAGE("Double Page"),
}

enum class MangaBackground(val label: String) {
    INK("Match Theme"),
    DARK_INK("Dark Ink"),
    BLACK("OLED Black"),
    GRAY("Soft Gray"),
}

enum class MangaSort(val label: String) {
    LAST_READ("Last read"),
    LATEST_CHAPTER("Latest chapter"),
    UNREAD_COUNT("Unread count"),
    ALPHABETICAL("Alphabetical"),
    TOTAL_CHAPTERS("Total chapters"),
}

enum class MangaStatusFilter(val label: String) {
    ALL("All"),
    ONGOING("Ongoing"),
    COMPLETED("Completed"),
}

@Composable @ReadOnlyComposable fun AppMode.localizedLabel(): String = SharedLabels.appMode(name, LocalAppLanguage.current)
@Composable @ReadOnlyComposable fun MangaReaderMode.localizedLabel(): String = SharedLabels.mangaReaderMode(name, LocalAppLanguage.current)
@Composable @ReadOnlyComposable fun MangaBackground.localizedLabel(): String = SharedLabels.mangaBackground(name, LocalAppLanguage.current)
@Composable @ReadOnlyComposable fun MangaSort.localizedLabel(): String = SharedLabels.mangaSort(name, LocalAppLanguage.current)
@Composable @ReadOnlyComposable fun MangaStatusFilter.localizedLabel(): String = SharedLabels.mangaStatusFilter(name, LocalAppLanguage.current)
@Composable @ReadOnlyComposable fun MangaSeriesEntity.localizedStatusLabel(): String = SharedLabels.mangaStatus(status, LocalAppLanguage.current)

@Entity(
    tableName = "manga_categories",
    primaryKeys = ["serverId", "id"],
    indices = [Index("serverId")],
)
data class MangaCategoryEntity(
    val serverId: String,
    val id: Int,
    val name: String,
    val sortOrder: Int = 0,
    val isDefault: Boolean = false,
    val hidden: Boolean = false,
)

@Entity(
    tableName = "manga_series",
    indices = [
        Index("serverId"),
        Index("inLibrary"),
        Index("lastReadAt"),
        Index("latestChapterAt"),
    ],
)
data class MangaSeriesEntity(
    @PrimaryKey val id: String,
    val serverId: String,
    val remoteId: Int,
    val title: String,
    val author: String = "",
    val artist: String = "",
    val description: String = "",
    val status: String = "UNKNOWN",
    val genresJson: String = "[]",
    val sourceId: String = "",
    val sourceName: String = "",
    val thumbnailUrl: String? = null,
    val coverPath: String? = null,
    val inLibrary: Boolean = false,
    val unreadCount: Int = 0,
    val downloadedCount: Int = 0,
    val totalChapters: Int = 0,
    val lastReadAt: Long = 0L,
    val latestChapterAt: Long = 0L,
    val preferredReaderMode: String? = null,
    val searchText: String = "",
    val remoteUrl: String = "",
) {
    val isLocalManga: Boolean
        get() = serverId == app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID

    val isLocalComic: Boolean
        get() = serverId == LOCAL_COMIC_SERVER_ID

    val genres: List<String>
        get() = decodeGenresJson(genresJson)

    val readerModeOverride: MangaReaderMode?
        get() = preferredReaderMode?.let { raw -> runCatching { MangaReaderMode.valueOf(raw) }.getOrNull() }

    val statusLabel: String
        get() = formatMangaStatus(status)
}

@Entity(
    tableName = "manga_category_cross_ref",
    primaryKeys = ["seriesId", "categoryId"],
    indices = [Index("seriesId"), Index("categoryId")],
)
data class MangaCategoryCrossRef(
    val seriesId: String,
    val categoryId: Int,
)

@Entity(
    tableName = "manga_chapters",
    indices = [
        Index("seriesId"),
        Index("fetchedAt"),
        Index("localState"),
        Index("isBookmarked"),
        Index("serverDownloaded"),
    ],
)
data class MangaChapterEntity(
    @PrimaryKey val id: String,
    val seriesId: String,
    val remoteId: Int,
    val name: String,
    val chapterNumber: Float = -1f,
    val scanlator: String = "",
    val uploadDate: Long = 0L,
    val fetchedAt: Long = 0L,
    val pageCount: Int = 0,
    val isRead: Boolean = false,
    val isBookmarked: Boolean = false,
    val lastPageRead: Int = 0,
    val lastReadAt: Long = 0L,
    val localState: String = NONE,
    val localPath: String? = null,
    val localBytes: Long = 0L,
    val serverDownloaded: Boolean = false,
    val sourceOrder: Int = 0,
    val remoteUrl: String = "",
) {
    val isDownloaded: Boolean get() = localState == READY && !localPath.isNullOrBlank()
    val isDownloadActive: Boolean get() = localState == QUEUED || localState == RUNNING
    val isLocalComicFile: Boolean get() = localState == READY && !localPath.isNullOrBlank() && remoteUrl.startsWith("local-comic:")
    val isLocalComicEpubText: Boolean get() = isLocalComicFile && remoteUrl == LOCAL_COMIC_EPUB_TEXT_MARKER

    companion object {
        const val NONE = "none"
        const val QUEUED = "queued"
        const val RUNNING = "running"
        const val READY = "ready"
        const val FAILED = "failed"
    }
}

@Entity(
    tableName = "pending_manga_sync",
    indices = [Index("serverId")],
)
data class PendingMangaSyncEntity(
    @PrimaryKey val chapterId: String,
    val serverId: String,
    val remoteChapterId: Int,
    val isRead: Boolean? = null,
    val lastPageRead: Int? = null,
    val isBookmarked: Boolean? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class MangaSeriesWithCategories(
    val series: MangaSeriesEntity,
    val categoryIds: Set<Int>,
    val hasBookmarkedChapters: Boolean = false,
)

data class MangaChapterWithSeries(
    @Embedded val chapter: MangaChapterEntity,
    @Relation(parentColumn = "seriesId", entityColumn = "id")
    val series: MangaSeriesEntity?,
)

data class MangaLibraryFilter(
    val categoryId: Int? = null, // null = All shelf
    val query: String = "",
    val unreadOnly: Boolean = false,
    val downloadedOnly: Boolean = false,
    val bookmarkedOnly: Boolean = false,
    val status: MangaStatusFilter = MangaStatusFilter.ALL,
    val sourceName: String = "",
    val sort: MangaSort = MangaSort.LAST_READ,
    val ascending: Boolean = false,
    val pushCaughtUpToBottom: Boolean = true,
) {
    val hasActiveFilters: Boolean
        get() = unreadOnly || downloadedOnly || bookmarkedOnly ||
            status != MangaStatusFilter.ALL || sourceName.isNotBlank()
}

fun mangaSeriesId(serverId: String, remoteId: Int): String = "$serverId:$remoteId"

fun mangaChapterId(serverId: String, remoteId: Int): String = "$serverId:ch:$remoteId"

fun encodeGenresJson(genres: List<String>): String = JSONArray(genres).toString()

fun decodeGenresJson(raw: String): List<String> {
    if (raw.isBlank() || raw == "[]") return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())
}

fun buildMangaSearchText(
    title: String,
    author: String,
    artist: String,
    genres: List<String>,
    sourceName: String = "",
): String = normalizeSearch(
    buildString {
        append(title)
        if (author.isNotBlank()) append(' ').append(author)
        if (artist.isNotBlank() && artist != author) append(' ').append(artist)
        if (genres.isNotEmpty()) append(' ').append(genres.joinToString(" "))
        if (sourceName.isNotBlank()) append(' ').append(sourceName)
    },
)

fun formatMangaStatus(raw: String, lang: AppLanguage = AppI18n.currentLanguage): String =
    SharedLabels.mangaStatus(raw, lang)

/**
 * Infers a smart default reading mode based on Suwayomi shelf/category names.
 * Manhwa/Manhua/Webtoon shelves default to seamless Webtoon; Manga defaults to Paged RTL.
 */
fun defaultMangaReaderModeForShelves(
    shelfNames: Collection<String>,
    fallback: MangaReaderMode = MangaReaderMode.PAGED_RTL,
): MangaReaderMode {
    val normalized = shelfNames.map { normalizeSearch(it) }
    if (normalized.any { name ->
            name.contains("manhwa") || name.contains("manwha") || name.contains("manhua") ||
                name.contains("webtoon") || name.contains("long strip") || name.contains("longstrip")
        }
    ) {
        return MangaReaderMode.WEBTOON
    }
    if (normalized.any { it.contains("manga") }) {
        return MangaReaderMode.PAGED_RTL
    }
    if (normalized.any { it.contains("comic") || it.contains("western") || it.contains("graphic novel") }) {
        return MangaReaderMode.PAGED_LTR
    }
    return fallback
}

fun filterAndSortMangaLibrary(
    items: List<MangaSeriesWithCategories>,
    filter: MangaLibraryFilter,
): List<MangaSeriesWithCategories> {
    val search = SearchQuery(filter.query)
    val filtered = items.filter { entry ->
        val s = entry.series
        val inShelf = filter.categoryId == null || filter.categoryId in entry.categoryIds
        val matchesUnread = !filter.unreadOnly || s.unreadCount > 0
        val matchesDownloaded = !filter.downloadedOnly || s.downloadedCount > 0
        val matchesBookmarked = !filter.bookmarkedOnly || entry.hasBookmarkedChapters
        val matchesStatus = when (filter.status) {
            MangaStatusFilter.ALL -> true
            MangaStatusFilter.ONGOING -> s.status.equals("ONGOING", ignoreCase = true)
            MangaStatusFilter.COMPLETED -> s.status.equals("COMPLETED", ignoreCase = true) ||
                s.status.equals("PUBLISHING_FINISHED", ignoreCase = true)
        }
        val matchesSource = filter.sourceName.isBlank() || s.sourceName.equals(filter.sourceName, ignoreCase = true)
        val matchesText = search.matches(s.searchText)
        inShelf && matchesUnread && matchesDownloaded && matchesBookmarked &&
            matchesStatus && matchesSource && matchesText
    }

    val comparator: Comparator<MangaSeriesWithCategories> = when (filter.sort) {
        MangaSort.LAST_READ -> compareBy<MangaSeriesWithCategories> { it.series.lastReadAt }
            .thenBy { normalizeSearch(it.series.title) }
        MangaSort.LATEST_CHAPTER -> compareBy<MangaSeriesWithCategories> { it.series.latestChapterAt }
            .thenBy { normalizeSearch(it.series.title) }
        MangaSort.UNREAD_COUNT -> compareBy<MangaSeriesWithCategories> { it.series.unreadCount }
            .thenBy { normalizeSearch(it.series.title) }
        MangaSort.ALPHABETICAL -> compareBy<MangaSeriesWithCategories> { normalizeSearch(it.series.title) }
        MangaSort.TOTAL_CHAPTERS -> compareBy<MangaSeriesWithCategories> { it.series.totalChapters }
            .thenBy { normalizeSearch(it.series.title) }
    }

    val orderedBase = if (filter.ascending) comparator else comparator.reversed()
    if (!filter.pushCaughtUpToBottom) return filtered.sortedWith(orderedBase)
    val withFullyReadAtBottom = compareBy<MangaSeriesWithCategories> { it.series.unreadCount <= 0 }
        .then(orderedBase)
    return filtered.sortedWith(withFullyReadAtBottom)
}

/**
 * Sorts chapters in reading order (earliest -> latest), respecting Suwayomi's `sourceOrder`
 * whenever present, and falling back to `chapterNumber` + `remoteId` for legacy cached rows.
 */
fun sortMangaChaptersAscending(chapters: List<MangaChapterEntity>): List<MangaChapterEntity> {
    if (chapters.size <= 1) return chapters
    val hasSourceOrder = chapters.any { it.sourceOrder > 0 }
    return if (hasSourceOrder) {
        chapters.sortedWith(
            compareBy<MangaChapterEntity> { if (it.sourceOrder > 0) it.sourceOrder else Int.MAX_VALUE }
                .thenBy { it.chapterNumber }
                .thenBy { it.remoteId },
        )
    } else {
        chapters.sortedWith(compareBy<MangaChapterEntity> { it.chapterNumber }.thenBy { it.remoteId })
    }
}

fun sortMangaChaptersDescending(chapters: List<MangaChapterEntity>): List<MangaChapterEntity> =
    sortMangaChaptersAscending(chapters).asReversed()

fun formatChapterNumber(chapterNumber: Float, lang: AppLanguage = AppI18n.currentLanguage): String =
    SharedLabels.chapterNumber(chapterNumber, lang)
