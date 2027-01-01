package app.dandelion.reader.data

import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Every top-bar and bottom-bar button from Android is represented as a configurable item
 * in the desktop app's Left Column, allowing users to reorder, show/hide, and switch
 * between expanded sidebar and compact icon rail.
 */
enum class SidebarItemId(
    val defaultLabel: String,
    val section: SidebarSection,
    val defaultVisible: Boolean = true,
    val booksOnly: Boolean = false,
    val mangaOnly: Boolean = false,
) {
    // Primary Navigation — exact names & default order from Android Destination / MangaDestination
    NAV_BOOKS_LIBRARY("Library", SidebarSection.NAVIGATION, booksOnly = true),
    NAV_BOOKS_READING("Reading", SidebarSection.NAVIGATION, booksOnly = true),
    NAV_BOOKS_BROWSE("Browse", SidebarSection.NAVIGATION, booksOnly = true),
    NAV_BOOKS_DOWNLOADED("Downloaded", SidebarSection.NAVIGATION, booksOnly = true),
    NAV_MANGA_LIBRARY("Library", SidebarSection.NAVIGATION, mangaOnly = true),
    NAV_MANGA_UPDATES("Updates", SidebarSection.NAVIGATION, mangaOnly = true),
    NAV_MANGA_BROWSE("Browse", SidebarSection.NAVIGATION, mangaOnly = true),
    NAV_MANGA_DOWNLOADED("Downloaded", SidebarSection.NAVIGATION, mangaOnly = true),

    // Quick Actions (formerly Top Bar buttons, using exact Android wording)
    ACTION_SYNC("Refresh", SidebarSection.ACTIONS),
    ACTION_FILTERS("Filter", SidebarSection.ACTIONS),
    ACTION_IMPORT_PDF("Open local book", SidebarSection.ACTIONS, booksOnly = true),
    ACTION_ADD_FOLDER("Add local folder", SidebarSection.ACTIONS, booksOnly = true),
    ACTION_IMPORT_COMIC("Import local comic", SidebarSection.ACTIONS, mangaOnly = true),
    ACTION_ADD_COMIC_FOLDER("Add comic folder", SidebarSection.ACTIONS, mangaOnly = true),
    ACTION_INCOGNITO("Incognito", SidebarSection.ACTIONS, mangaOnly = true),
    ACTION_OPEN_DOWNLOADS("Downloads folder", SidebarSection.ACTIONS),

    // Workspace Utilities
    UTIL_STATS("Reading history", SidebarSection.UTILITIES),
    UTIL_SERVERS("Servers", SidebarSection.UTILITIES),
    UTIL_SETTINGS("Settings", SidebarSection.UTILITIES),
}

enum class SidebarSection(val label: String) {
    NAVIGATION("Browse"),
    ACTIONS("Actions"),
    UTILITIES("Workspace"),
}

data class SidebarItemConfig(
    val id: SidebarItemId,
    val visible: Boolean = id.defaultVisible,
)

enum class SidebarWidthPreset(val label: String, val widthDp: Int) {
    COMPACT("Compact", 200),
    STANDARD("Standard", 236),
    WIDE("Wide", 276),
}

enum class ReaderProgressBarPosition(val label: String) {
    BOTTOM("Bottom"),
    TOP("Top"),
    LEFT("Left"),
    RIGHT("Right"),
    HIDDEN("Off"),
}

fun defaultSidebarItems(): List<SidebarItemConfig> =
    SidebarItemId.entries.map { SidebarItemConfig(it, it.defaultVisible) }

fun normalizeSidebarItems(raw: List<SidebarItemConfig>): List<SidebarItemConfig> {
    val seen = LinkedHashSet<SidebarItemId>()
    val result = ArrayList<SidebarItemConfig>(SidebarItemId.entries.size)
    for (item in raw) {
        if (seen.add(item.id)) result += item
    }
    for (id in SidebarItemId.entries) {
        if (seen.add(id)) result += SidebarItemConfig(id, id.defaultVisible)
    }
    return result
}

data class DesktopAppPreferences(
    val appTheme: AppTheme = AppTheme.GREEN,
    val appLanguage: AppLanguage = AppLanguage.ENGLISH,
    val readerMiniHud: Boolean = false,
    val bookGridColumns: Int = 0, // 0 = auto-fit, 1 = list, 2..6 = fixed columns
    val bookSort: BookSort = BookSort.ALPHABETICAL,
    val bookSortAscending: Boolean = true,
    val bookGroupBySeries: Boolean = false,
    val bookHideNonPdf: Boolean = false,
    val bookSelectedShelfId: String? = null,
    val mode: ReadingMode = ReadingMode.DOUBLE_PAGE,
    val pageTheme: PageTheme = PageTheme.ORIGINAL,
    val keepAwake: Boolean = true,
    val cropMargins: Boolean = true,
    val pdfDimming: Float = 0f,
    val pdfHighlightColor: Int = PdfHighlightColors.DEFAULT_COLOR,
    val pdfDrawingColor: Int = DrawingColors.DEFAULT_COLOR,
    val pdfDrawingStrokeWidth: Float = DrawingColors.DEFAULT_STROKE_WIDTH,
    val translateSourceLang: String = "auto",
    val translateTargetLang: String = "",
    val ttsVoice: String = "M5",
    val ttsLanguage: String = "auto",
    val ttsSpeed: Float = 1.10f,
    val pdfTapZones: Boolean = true,
    val pdfDoublePageAutoWide: Boolean = false,
    val pdfDoublePageRtl: Boolean = false,
    val epubFontFamily: String = "SERIF",
    val epubFontSizeSp: Float = 18f,
    val epubLineHeight: Float = 1.55f,
    val epubMargins: Int = 1,
    val epubJustify: Boolean = true,
    val syncKey: String = "",
    val lastSync: Long = 0L,
    val syncValidators: Map<String, SyncValidator> = emptyMap(),
    val appMode: AppMode = AppMode.BOOKS,
    val mangaLocalMode: Boolean = true,
    val mangaIncognito: Boolean = false,
    val mangaShowAllShelf: Boolean = true,
    val mangaGridColumns: Int = 0, // 0 = auto-fit, 1 = list, 2..6 = fixed columns
    val mangaSort: MangaSort = MangaSort.LAST_READ,
    val mangaSortAscending: Boolean = false,
    val mangaPushCaughtUpToBottom: Boolean = true,
    val mangaReaderMode: MangaReaderMode = MangaReaderMode.PAGED_RTL,
    val mangaReaderBackground: MangaBackground = MangaBackground.INK,
    val mangaWebtoonSidePadding: Int = 140,
    val mangaCropBorders: Boolean = false,
    val mangaDimming: Float = 0f,
    val mangaPreloadPages: Int = 4,
    val mangaDoublePageAutoWide: Boolean = true,
    val mangaDoublePageRtl: Boolean = true,
    val mangaPinnedSources: Set<String> = emptySet(),
    val mangaLastSync: Long = 0L,
    val mangaSyncKey: String = "",
    val mangaNotifyNewChapters: Boolean = false,
    val mangaPullUpdatesServer: Boolean = false,
    val mangaSelectedCategoryId: Int? = null,
    val shelfmarkFormatFilter: String = "ALL",
    val shelfmarkReleaseSort: String = "PDF_FIRST",
    val shelfmarkRecentQueries: List<String> = emptyList(),
    // Configurable Left Column & resizable panel widths (null = default size)
    val sidebarCollapsed: Boolean = false,
    val sidebarWidthPreset: SidebarWidthPreset = SidebarWidthPreset.STANDARD,
    val sidebarShowSectionLabels: Boolean = true,
    val sidebarShowBadges: Boolean = true,
    val sidebarItems: List<SidebarItemConfig> = defaultSidebarItems(),
    val leftSidebarWidthDp: Int? = null,
    val bookDetailWidthDp: Int? = null,
    val shelfmarkPanelWidthDp: Int? = null,
    val mangaDetailWidthDp: Int? = null,
    val filterPanelWidthDp: Int? = null,
    val readerPanelWidthDp: Int? = null,
    val readerLeftPanelOpen: Boolean = true,
    val readerProgressBarPosition: ReaderProgressBarPosition = ReaderProgressBarPosition.BOTTOM,
) {
    val effectiveLeftSidebarWidthDp: Int
        get() = (leftSidebarWidthDp ?: sidebarWidthPreset.widthDp).coerceIn(MIN_LEFT_SIDEBAR_DP, MAX_LEFT_SIDEBAR_DP)

    val effectiveBookDetailWidthDp: Int
        get() = (bookDetailWidthDp ?: DEFAULT_BOOK_DETAIL_DP).coerceIn(MIN_RIGHT_PANEL_DP, MAX_RIGHT_PANEL_DP)

    val effectiveShelfmarkPanelWidthDp: Int
        get() = (shelfmarkPanelWidthDp ?: DEFAULT_SHELFMARK_PANEL_DP).coerceIn(MIN_RIGHT_PANEL_DP, MAX_RIGHT_PANEL_DP)

    val effectiveMangaDetailWidthDp: Int
        get() = (mangaDetailWidthDp ?: DEFAULT_MANGA_DETAIL_DP).coerceIn(MIN_RIGHT_PANEL_DP, MAX_RIGHT_PANEL_DP)

    val effectiveFilterPanelWidthDp: Int
        get() = (filterPanelWidthDp ?: DEFAULT_FILTER_PANEL_DP).coerceIn(MIN_RIGHT_PANEL_DP, MAX_RIGHT_PANEL_DP)

    val effectiveReaderPanelWidthDp: Int
        get() = (readerPanelWidthDp ?: DEFAULT_READER_PANEL_DP).coerceIn(MIN_READER_PANEL_DP, MAX_READER_PANEL_DP)

    val hasCustomPanelSizes: Boolean
        get() = leftSidebarWidthDp != null ||
            sidebarWidthPreset != SidebarWidthPreset.STANDARD ||
            bookDetailWidthDp != null ||
            shelfmarkPanelWidthDp != null ||
            mangaDetailWidthDp != null ||
            filterPanelWidthDp != null ||
            readerPanelWidthDp != null

    fun withDefaultPanelSizes(): DesktopAppPreferences = copy(
        sidebarWidthPreset = SidebarWidthPreset.STANDARD,
        leftSidebarWidthDp = null,
        bookDetailWidthDp = null,
        shelfmarkPanelWidthDp = null,
        mangaDetailWidthDp = null,
        filterPanelWidthDp = null,
        readerPanelWidthDp = null,
    )

    companion object {
        const val MIN_LEFT_SIDEBAR_DP = 172
        const val MAX_LEFT_SIDEBAR_DP = 440
        const val MIN_RIGHT_PANEL_DP = 260
        const val MAX_RIGHT_PANEL_DP = 680
        const val MIN_READER_PANEL_DP = 220
        const val MAX_READER_PANEL_DP = 640

        const val DEFAULT_BOOK_DETAIL_DP = 336
        const val DEFAULT_SHELFMARK_PANEL_DP = 380
        const val DEFAULT_MANGA_DETAIL_DP = 380
        const val DEFAULT_FILTER_PANEL_DP = 320
        const val DEFAULT_READER_PANEL_DP = 292
    }
}

class DesktopPreferences(private val file: File) {
    private val mutable = MutableStateFlow(load().also { AppI18n.currentLanguage = it.appLanguage })
    val values: StateFlow<DesktopAppPreferences> = mutable.asStateFlow()

    val current: DesktopAppPreferences get() = mutable.value

    @Synchronized
    fun update(transform: (DesktopAppPreferences) -> DesktopAppPreferences) {
        val next = transform(mutable.value)
        val normalized = next.copy(sidebarItems = normalizeSidebarItems(next.sidebarItems))
        AppI18n.currentLanguage = normalized.appLanguage
        mutable.value = normalized
        save(normalized)
    }

    private fun load(): DesktopAppPreferences {
        if (!file.isFile) return DesktopAppPreferences()
        return runCatching {
            val j = JSONObject(file.readText(Charsets.UTF_8))
            val validators = HashMap<String, SyncValidator>()
            j.optJSONObject("syncValidators")?.let { vObj ->
                for (key in vObj.keys()) {
                    val item = vObj.optJSONObject(key) ?: continue
                    validators[key] = SyncValidator(
                        etag = item.optString("etag").takeIf { it.isNotBlank() },
                        lastModified = item.optString("lastModified").takeIf { it.isNotBlank() },
                    )
                }
            }
            val pinned = j.optJSONArray("mangaPinnedSources")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet()
            } ?: emptySet()
            val recent = j.optJSONArray("shelfmarkRecentQueries")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
            } ?: emptyList()
            val sidebarItems = j.optJSONArray("sidebarItems")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                    val id = runCatching { SidebarItemId.valueOf(o.optString("id")) }.getOrNull() ?: return@mapNotNull null
                    SidebarItemConfig(id, o.optBoolean("visible", id.defaultVisible))
                }
            }?.let(::normalizeSidebarItems) ?: defaultSidebarItems()

            DesktopAppPreferences(
                appTheme = runCatching { AppTheme.valueOf(j.optString("appTheme")) }.getOrDefault(AppTheme.GREEN),
                appLanguage = AppLanguage.fromStored(j.optString("appLanguage", "")),
                readerMiniHud = j.optBoolean("readerMiniHud", false),
                bookGridColumns = j.optInt("bookGridColumns", 0).coerceIn(0, 6),
                bookSort = runCatching { BookSort.valueOf(j.optString("bookSort")) }.getOrDefault(BookSort.ALPHABETICAL),
                bookSortAscending = j.optBoolean("bookSortAscending", true),
                bookGroupBySeries = j.optBoolean("bookGroupBySeries", false),
                bookHideNonPdf = j.optBoolean("bookHideNonPdf", false),
                bookSelectedShelfId = if (j.has("bookSelectedShelfId") && !j.isNull("bookSelectedShelfId")) {
                    j.optString("bookSelectedShelfId", "").takeIf { it.isNotBlank() }
                } else null,
                mode = ReadingMode.fromStored(j.optString("mode"), ReadingMode.DOUBLE_PAGE),
                pageTheme = runCatching { PageTheme.valueOf(j.optString("pageTheme")) }.getOrDefault(PageTheme.ORIGINAL),
                keepAwake = j.optBoolean("keepAwake", true),
                cropMargins = j.optBoolean("cropMargins", true),
                pdfDimming = j.optDouble("pdfDimming", 0.0).toFloat().coerceIn(0f, 0.7f),
                pdfHighlightColor = PdfHighlightColors.sanitizeColor(j.optInt("pdfHighlightColor", PdfHighlightColors.DEFAULT_COLOR)),
                pdfDrawingColor = DrawingColors.sanitizeColor(j.optInt("pdfDrawingColor", DrawingColors.DEFAULT_COLOR)),
                pdfDrawingStrokeWidth = DrawingColors.sanitizeStrokeWidth(j.optDouble("pdfDrawingStrokeWidth", DrawingColors.DEFAULT_STROKE_WIDTH.toDouble()).toFloat()),
                translateSourceLang = j.optString("translateSourceLang", "auto").ifBlank { "auto" },
                translateTargetLang = j.optString("translateTargetLang", ""),
                ttsVoice = j.optString("ttsVoice", "M5").ifBlank { "M5" },
                ttsLanguage = j.optString("ttsLanguage", "auto").ifBlank { "auto" },
                ttsSpeed = j.optDouble("ttsSpeed", 1.10).toFloat().coerceIn(0.80f, 1.60f),
                pdfTapZones = j.optBoolean("pdfTapZones", true),
                pdfDoublePageAutoWide = j.optBoolean("pdfDoublePageAutoWide", false),
                pdfDoublePageRtl = j.optBoolean("pdfDoublePageRtl", false),
                epubFontFamily = j.optString("epubFontFamily", "SERIF").ifBlank { "SERIF" },
                epubFontSizeSp = j.optDouble("epubFontSizeSp", 18.0).toFloat().coerceIn(13f, 32f),
                epubLineHeight = j.optDouble("epubLineHeight", 1.55).toFloat().coerceIn(1.2f, 2.1f),
                epubMargins = j.optInt("epubMargins", 1).coerceIn(0, 2),
                epubJustify = j.optBoolean("epubJustify", true),
                syncKey = j.optString("syncKey", ""),
                lastSync = j.optLong("lastSync", 0L),
                syncValidators = validators,
                appMode = runCatching { AppMode.valueOf(j.optString("appMode")) }.getOrDefault(AppMode.BOOKS),
                mangaLocalMode = j.optBoolean("mangaLocalMode", true),
                mangaIncognito = j.optBoolean("mangaIncognito", false),
                mangaShowAllShelf = j.optBoolean("mangaShowAllShelf", true),
                mangaGridColumns = j.optInt("mangaGridColumns", 0).coerceIn(0, 6),
                mangaSort = runCatching { MangaSort.valueOf(j.optString("mangaSort")) }.getOrDefault(MangaSort.LAST_READ),
                mangaSortAscending = j.optBoolean("mangaSortAscending", false),
                mangaPushCaughtUpToBottom = j.optBoolean("mangaPushCaughtUpToBottom", true),
                mangaReaderMode = runCatching { MangaReaderMode.valueOf(j.optString("mangaReaderMode")) }.getOrDefault(MangaReaderMode.PAGED_RTL),
                mangaReaderBackground = runCatching { MangaBackground.valueOf(j.optString("mangaReaderBackground")) }.getOrDefault(MangaBackground.INK),
                mangaWebtoonSidePadding = j.optInt("mangaWebtoonSidePadding", 140).coerceIn(0, 420),
                mangaCropBorders = j.optBoolean("mangaCropBorders", false),
                mangaDimming = j.optDouble("mangaDimming", 0.0).toFloat().coerceIn(0f, 0.7f),
                mangaPreloadPages = j.optInt("mangaPreloadPages", 4).coerceIn(1, 10),
                mangaDoublePageAutoWide = j.optBoolean("mangaDoublePageAutoWide", true),
                mangaDoublePageRtl = j.optBoolean("mangaDoublePageRtl", true),
                mangaPinnedSources = pinned,
                mangaLastSync = j.optLong("mangaLastSync", 0L),
                mangaSyncKey = j.optString("mangaSyncKey", ""),
                mangaNotifyNewChapters = j.optBoolean("mangaNotifyNewChapters", false),
                mangaPullUpdatesServer = j.optBoolean("mangaPullUpdatesServer", false),
                mangaSelectedCategoryId = if (j.has("mangaSelectedCategoryId") && !j.isNull("mangaSelectedCategoryId")) j.optInt("mangaSelectedCategoryId") else null,
                shelfmarkFormatFilter = j.optString("shelfmarkFormatFilter", "ALL"),
                shelfmarkReleaseSort = j.optString("shelfmarkReleaseSort", "PDF_FIRST"),
                shelfmarkRecentQueries = recent,
                sidebarCollapsed = j.optBoolean("sidebarCollapsed", false),
                sidebarWidthPreset = runCatching { SidebarWidthPreset.valueOf(j.optString("sidebarWidthPreset")) }.getOrDefault(SidebarWidthPreset.STANDARD),
                sidebarShowSectionLabels = j.optBoolean("sidebarShowSectionLabels", true),
                sidebarShowBadges = j.optBoolean("sidebarShowBadges", true),
                sidebarItems = sidebarItems,
                leftSidebarWidthDp = j.optNullableInt("leftSidebarWidthDp")?.coerceIn(DesktopAppPreferences.MIN_LEFT_SIDEBAR_DP, DesktopAppPreferences.MAX_LEFT_SIDEBAR_DP),
                bookDetailWidthDp = j.optNullableInt("bookDetailWidthDp")?.coerceIn(DesktopAppPreferences.MIN_RIGHT_PANEL_DP, DesktopAppPreferences.MAX_RIGHT_PANEL_DP),
                shelfmarkPanelWidthDp = j.optNullableInt("shelfmarkPanelWidthDp")?.coerceIn(DesktopAppPreferences.MIN_RIGHT_PANEL_DP, DesktopAppPreferences.MAX_RIGHT_PANEL_DP),
                mangaDetailWidthDp = j.optNullableInt("mangaDetailWidthDp")?.coerceIn(DesktopAppPreferences.MIN_RIGHT_PANEL_DP, DesktopAppPreferences.MAX_RIGHT_PANEL_DP),
                filterPanelWidthDp = j.optNullableInt("filterPanelWidthDp")?.coerceIn(DesktopAppPreferences.MIN_RIGHT_PANEL_DP, DesktopAppPreferences.MAX_RIGHT_PANEL_DP),
                readerPanelWidthDp = j.optNullableInt("readerPanelWidthDp")?.coerceIn(DesktopAppPreferences.MIN_READER_PANEL_DP, DesktopAppPreferences.MAX_READER_PANEL_DP),
                readerLeftPanelOpen = j.optBoolean("readerLeftPanelOpen", true),
                readerProgressBarPosition = runCatching { ReaderProgressBarPosition.valueOf(j.optString("readerProgressBarPosition")) }.getOrDefault(ReaderProgressBarPosition.BOTTOM),
            )
        }.getOrDefault(DesktopAppPreferences())
    }

    private fun save(p: DesktopAppPreferences) {
        file.parentFile?.mkdirs()
        val validatorsObj = JSONObject()
        for ((k, v) in p.syncValidators) {
            validatorsObj.put(
                k,
                JSONObject()
                    .put("etag", v.etag.orEmpty())
                    .put("lastModified", v.lastModified.orEmpty()),
            )
        }
        val sidebarArr = JSONArray()
        for (item in p.sidebarItems) {
            sidebarArr.put(JSONObject().put("id", item.id.name).put("visible", item.visible))
        }
        val json = JSONObject()
            .put("appTheme", p.appTheme.name)
            .put("appLanguage", p.appLanguage.code)
            .put("readerMiniHud", p.readerMiniHud)
            .put("bookGridColumns", p.bookGridColumns)
            .put("bookSort", p.bookSort.name)
            .put("bookSortAscending", p.bookSortAscending)
            .put("bookGroupBySeries", p.bookGroupBySeries)
            .put("bookHideNonPdf", p.bookHideNonPdf)
            .put("bookSelectedShelfId", p.bookSelectedShelfId ?: JSONObject.NULL)
            .put("mode", p.mode.name)
            .put("pageTheme", p.pageTheme.name)
            .put("keepAwake", p.keepAwake)
            .put("cropMargins", p.cropMargins)
            .put("pdfDimming", p.pdfDimming.toDouble())
            .put("pdfHighlightColor", p.pdfHighlightColor)
            .put("pdfDrawingColor", p.pdfDrawingColor)
            .put("pdfDrawingStrokeWidth", p.pdfDrawingStrokeWidth.toDouble())
            .put("translateSourceLang", p.translateSourceLang)
            .put("translateTargetLang", p.translateTargetLang)
            .put("ttsVoice", p.ttsVoice)
            .put("ttsLanguage", p.ttsLanguage)
            .put("ttsSpeed", p.ttsSpeed.toDouble())
            .put("pdfDoublePageAutoWide", p.pdfDoublePageAutoWide)
            .put("pdfTapZones", p.pdfTapZones)
            .put("pdfDoublePageRtl", p.pdfDoublePageRtl)
            .put("epubFontFamily", p.epubFontFamily)
            .put("epubFontSizeSp", p.epubFontSizeSp.toDouble())
            .put("epubLineHeight", p.epubLineHeight.toDouble())
            .put("epubMargins", p.epubMargins)
            .put("epubJustify", p.epubJustify)
            .put("syncKey", p.syncKey)
            .put("lastSync", p.lastSync)
            .put("syncValidators", validatorsObj)
            .put("appMode", p.appMode.name)
            .put("mangaLocalMode", p.mangaLocalMode)
            .put("mangaIncognito", p.mangaIncognito)
            .put("mangaShowAllShelf", p.mangaShowAllShelf)
            .put("mangaGridColumns", p.mangaGridColumns)
            .put("mangaSort", p.mangaSort.name)
            .put("mangaSortAscending", p.mangaSortAscending)
            .put("mangaPushCaughtUpToBottom", p.mangaPushCaughtUpToBottom)
            .put("mangaReaderMode", p.mangaReaderMode.name)
            .put("mangaReaderBackground", p.mangaReaderBackground.name)
            .put("mangaWebtoonSidePadding", p.mangaWebtoonSidePadding)
            .put("mangaCropBorders", p.mangaCropBorders)
            .put("mangaDimming", p.mangaDimming.toDouble())
            .put("mangaPreloadPages", p.mangaPreloadPages)
            .put("mangaDoublePageAutoWide", p.mangaDoublePageAutoWide)
            .put("mangaDoublePageRtl", p.mangaDoublePageRtl)
            .put("mangaPinnedSources", JSONArray(p.mangaPinnedSources.toList()))
            .put("mangaLastSync", p.mangaLastSync)
            .put("mangaSyncKey", p.mangaSyncKey)
            .put("mangaNotifyNewChapters", p.mangaNotifyNewChapters)
            .put("mangaPullUpdatesServer", p.mangaPullUpdatesServer)
            .put("mangaSelectedCategoryId", p.mangaSelectedCategoryId ?: JSONObject.NULL)
            .put("shelfmarkFormatFilter", p.shelfmarkFormatFilter)
            .put("shelfmarkReleaseSort", p.shelfmarkReleaseSort)
            .put("shelfmarkRecentQueries", JSONArray(p.shelfmarkRecentQueries))
            .put("sidebarCollapsed", p.sidebarCollapsed)
            .put("sidebarWidthPreset", p.sidebarWidthPreset.name)
            .put("sidebarShowSectionLabels", p.sidebarShowSectionLabels)
            .put("sidebarShowBadges", p.sidebarShowBadges)
            .put("sidebarItems", sidebarArr)
            .put("leftSidebarWidthDp", p.leftSidebarWidthDp ?: JSONObject.NULL)
            .put("bookDetailWidthDp", p.bookDetailWidthDp ?: JSONObject.NULL)
            .put("shelfmarkPanelWidthDp", p.shelfmarkPanelWidthDp ?: JSONObject.NULL)
            .put("mangaDetailWidthDp", p.mangaDetailWidthDp ?: JSONObject.NULL)
            .put("filterPanelWidthDp", p.filterPanelWidthDp ?: JSONObject.NULL)
            .put("readerPanelWidthDp", p.readerPanelWidthDp ?: JSONObject.NULL)
            .put("readerLeftPanelOpen", p.readerLeftPanelOpen)
            .put("readerProgressBarPosition", p.readerProgressBarPosition.name)

        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.toString(2), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(json.toString(2), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun JSONObject.optNullableInt(key: String): Int? =
        if (has(key) && !isNull(key)) optInt(key) else null
}
