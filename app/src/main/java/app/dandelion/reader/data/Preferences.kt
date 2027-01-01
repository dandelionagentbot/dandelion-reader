package app.dandelion.reader.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import java.io.IOException

private val Context.readerPreferences by preferencesDataStore("reader")

data class SyncValidator(
    val etag: String? = null,
    val lastModified: String? = null,
)

data class AppPreferences(
    val appTheme: AppTheme = AppTheme.GREEN,
    val appLanguage: AppLanguage = AppLanguage.ENGLISH,
    val volumeKeyNavigation: Boolean = true,
    val readerMiniHud: Boolean = false,
    val hapticChapterSwipe: Boolean = true,
    val bookGridColumns: Int = 3,
    val bookSort: BookSort = BookSort.ALPHABETICAL,
    val bookSortAscending: Boolean = true,
    val bookGroupBySeries: Boolean = false,
    val bookHideNonPdf: Boolean = false,
    val bookSelectedShelfId: String? = null,
    val mode: ReadingMode = ReadingMode.CONTINUOUS,
    val pageTheme: PageTheme = PageTheme.ORIGINAL,
    val keepAwake: Boolean = true,
    val cropMargins: Boolean = true,
    val pdfTapZones: Boolean = true,
    val pdfDimming: Float = 0f,
    val pdfHighlightColor: Int = PdfHighlightColors.DEFAULT_COLOR,
    val pdfDrawingColor: Int = DrawingColors.DEFAULT_COLOR,
    val pdfDrawingStrokeWidth: Float = DrawingColors.DEFAULT_STROKE_WIDTH,
    val translateSourceLang: String = "auto",
    val translateTargetLang: String = "",
    val ttsVoice: String = "M5",
    val ttsLanguage: String = "auto",
    val ttsSpeed: Float = 1.10f,
    val pdfDoublePageLandscape: Boolean = false,
    val pdfDoublePageRtl: Boolean = false,
    val epubFontFamily: String = "SERIF",
    val epubFontSizeSp: Float = 18f,
    val epubLineHeight: Float = 1.55f,
    val epubMargins: Int = 1,
    val epubJustify: Boolean = true,
    val syncKey: String = "",
    val lastSync: Long = 0,
    val syncValidators: Map<String, SyncValidator> = emptyMap(),
    val appMode: AppMode = AppMode.BOOKS,
    val mangaLocalMode: Boolean = true,
    val mangaIncognito: Boolean = false,
    val mangaShowAllShelf: Boolean = true,
    val mangaGridColumns: Int = 3,
    val mangaSort: MangaSort = MangaSort.LAST_READ,
    val mangaSortAscending: Boolean = false,
    val mangaPushCaughtUpToBottom: Boolean = true,
    val mangaReaderMode: MangaReaderMode = MangaReaderMode.PAGED_RTL,
    val mangaReaderBackground: MangaBackground = MangaBackground.INK,
    val mangaTapZones: Boolean = true,
    val mangaWebtoonSidePadding: Int = 0,
    val mangaCropBorders: Boolean = false,
    val mangaDimming: Float = 0f,
    val mangaPreloadPages: Int = 3,
    val mangaDoublePageLandscape: Boolean = false,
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
)

class Preferences(context: Context) {
    private val store = context.readerPreferences
    val values = store.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }.map {
        AppPreferences(
            appTheme = runCatching { AppTheme.valueOf(it[APP_THEME].orEmpty()) }.getOrDefault(AppTheme.GREEN),
            appLanguage = AppLanguage.fromStored(it[APP_LANGUAGE]),
            volumeKeyNavigation = it[VOLUME_KEY_NAV] ?: true,
            readerMiniHud = it[READER_MINI_HUD] ?: false,
            hapticChapterSwipe = it[HAPTIC_CHAPTER_SWIPE] ?: true,
            bookGridColumns = (it[BOOK_GRID_COLUMNS] ?: 3).coerceIn(0, 4),
            bookSort = runCatching { BookSort.valueOf(it[BOOK_SORT].orEmpty()) }.getOrDefault(BookSort.ALPHABETICAL),
            bookSortAscending = it[BOOK_SORT_ASC] ?: true,
            bookGroupBySeries = it[BOOK_GROUP_BY_SERIES] ?: false,
            bookHideNonPdf = it[BOOK_HIDE_NON_PDF] ?: false,
            bookSelectedShelfId = it[BOOK_SELECTED_SHELF_ID]?.takeIf { s -> s.isNotBlank() },
            mode = ReadingMode.fromStored(it[MODE], ReadingMode.CONTINUOUS),
            pageTheme = runCatching { PageTheme.valueOf(it[PAGE_THEME].orEmpty()) }.getOrDefault(PageTheme.ORIGINAL),
            keepAwake = it[AWAKE] ?: true,
            cropMargins = it[CROP_MARGINS] ?: true,
            pdfTapZones = it[PDF_TAP_ZONES] ?: true,
            pdfDimming = (it[PDF_DIMMING] ?: 0f).coerceIn(0f, 0.75f),
            pdfHighlightColor = PdfHighlightColors.sanitizeColor(it[PDF_HIGHLIGHT_COLOR] ?: PdfHighlightColors.DEFAULT_COLOR),
            pdfDrawingColor = DrawingColors.sanitizeColor(it[PDF_DRAWING_COLOR] ?: DrawingColors.DEFAULT_COLOR),
            pdfDrawingStrokeWidth = DrawingColors.sanitizeStrokeWidth(it[PDF_DRAWING_STROKE_WIDTH] ?: DrawingColors.DEFAULT_STROKE_WIDTH),
            translateSourceLang = it[TRANSLATE_SOURCE_LANG].orEmpty().ifBlank { "auto" },
            translateTargetLang = it[TRANSLATE_TARGET_LANG].orEmpty(),
            ttsVoice = it[TTS_VOICE].orEmpty().ifBlank { "M5" },
            ttsLanguage = it[TTS_LANGUAGE].orEmpty().ifBlank { "auto" },
            ttsSpeed = (it[TTS_SPEED] ?: 1.10f).coerceIn(0.80f, 1.60f),
            pdfDoublePageLandscape = it[PDF_DOUBLE_PAGE_LANDSCAPE] ?: false,
            pdfDoublePageRtl = it[PDF_DOUBLE_PAGE_RTL] ?: false,
            epubFontFamily = it[EPUB_FONT_FAMILY].orEmpty().ifBlank { "SERIF" },
            epubFontSizeSp = (it[EPUB_FONT_SIZE] ?: 18f).coerceIn(13f, 32f),
            epubLineHeight = (it[EPUB_LINE_HEIGHT] ?: 1.55f).coerceIn(1.2f, 2.1f),
            epubMargins = (it[EPUB_MARGINS] ?: 1).coerceIn(0, 2),
            epubJustify = it[EPUB_JUSTIFY] ?: true,
            syncKey = it[SYNC_KEY].orEmpty(),
            lastSync = it[SYNC_TIME] ?: 0,
            syncValidators = decodeValidators(it[SYNC_VALIDATORS].orEmpty()),
            appMode = runCatching { AppMode.valueOf(it[APP_MODE].orEmpty()) }.getOrDefault(AppMode.BOOKS),
            mangaLocalMode = it[MANGA_LOCAL_MODE] ?: true,
            mangaIncognito = it[MANGA_INCOGNITO] ?: false,
            mangaShowAllShelf = it[MANGA_SHOW_ALL_SHELF] ?: true,
            mangaGridColumns = (it[MANGA_GRID_COLUMNS] ?: 3).coerceIn(0, 4),
            mangaSort = runCatching { MangaSort.valueOf(it[MANGA_SORT].orEmpty()) }.getOrDefault(MangaSort.LAST_READ),
            mangaSortAscending = it[MANGA_SORT_ASC] ?: false,
            mangaPushCaughtUpToBottom = it[MANGA_PUSH_CAUGHT_UP] ?: true,
            mangaReaderMode = runCatching { MangaReaderMode.valueOf(it[MANGA_READER_MODE].orEmpty()) }.getOrDefault(MangaReaderMode.PAGED_RTL),
            mangaReaderBackground = runCatching { MangaBackground.valueOf(it[MANGA_READER_BG].orEmpty()) }.getOrDefault(MangaBackground.INK),
            mangaTapZones = it[MANGA_TAP_ZONES] ?: true,
            mangaWebtoonSidePadding = (it[MANGA_WEBTOON_PADDING] ?: 0).coerceIn(0, 48),
            mangaCropBorders = it[MANGA_CROP_BORDERS] ?: false,
            mangaDimming = (it[MANGA_DIMMING] ?: 0f).coerceIn(0f, 0.75f),
            mangaPreloadPages = (it[MANGA_PRELOAD_PAGES] ?: 3).coerceIn(1, 8),
            mangaDoublePageLandscape = it[MANGA_DOUBLE_PAGE_LANDSCAPE] ?: false,
            mangaDoublePageRtl = it[MANGA_DOUBLE_PAGE_RTL] ?: true,
            mangaPinnedSources = it[MANGA_PINNED_SOURCES] ?: emptySet(),
            mangaLastSync = it[MANGA_SYNC_TIME] ?: 0L,
            mangaSyncKey = it[MANGA_SYNC_KEY].orEmpty(),
            mangaNotifyNewChapters = it[MANGA_NOTIFY_NEW_CHAPTERS] ?: false,
            mangaPullUpdatesServer = it[MANGA_PULL_UPDATES_SERVER] ?: false,
            mangaSelectedCategoryId = it[MANGA_SELECTED_CATEGORY_ID],
            shelfmarkFormatFilter = it[SHELFMARK_FORMAT_FILTER].orEmpty().ifBlank { "ALL" },
            shelfmarkReleaseSort = it[SHELFMARK_RELEASE_SORT].orEmpty().ifBlank { "PDF_FIRST" },
            shelfmarkRecentQueries = decodeStringList(it[SHELFMARK_RECENT_QUERIES].orEmpty()),
        )
    }

    suspend fun appTheme(theme: AppTheme) { store.edit { it[APP_THEME] = theme.name } }
    suspend fun appLanguage(language: AppLanguage) {
        AppI18n.currentLanguage = language
        store.edit { it[APP_LANGUAGE] = language.code }
    }
    suspend fun volumeKeyNavigation(value: Boolean) { store.edit { it[VOLUME_KEY_NAV] = value } }
    suspend fun readerMiniHud(value: Boolean) { store.edit { it[READER_MINI_HUD] = value } }
    suspend fun hapticChapterSwipe(value: Boolean) { store.edit { it[HAPTIC_CHAPTER_SWIPE] = value } }
    suspend fun bookGridColumns(columns: Int) { store.edit { it[BOOK_GRID_COLUMNS] = columns.coerceIn(0, 4) } }
    suspend fun bookSort(sort: BookSort, ascending: Boolean) {
        store.edit {
            it[BOOK_SORT] = sort.name
            it[BOOK_SORT_ASC] = ascending
        }
    }
    suspend fun bookGroupBySeries(value: Boolean) { store.edit { it[BOOK_GROUP_BY_SERIES] = value } }
    suspend fun bookHideNonPdf(value: Boolean) { store.edit { it[BOOK_HIDE_NON_PDF] = value } }
    suspend fun bookSelectedShelfId(shelfId: String?) {
        store.edit { prefs ->
            val cleaned = shelfId?.trim()?.takeIf { it.isNotBlank() }
            if (cleaned == null) prefs.remove(BOOK_SELECTED_SHELF_ID)
            else prefs[BOOK_SELECTED_SHELF_ID] = cleaned
        }
    }
    suspend fun mode(mode: ReadingMode) { store.edit { it[MODE] = mode.name } }
    suspend fun pageTheme(theme: PageTheme) { store.edit { it[PAGE_THEME] = theme.name } }
    suspend fun keepAwake(value: Boolean) { store.edit { it[AWAKE] = value } }
    suspend fun cropMargins(value: Boolean) { store.edit { it[CROP_MARGINS] = value } }
    suspend fun pdfTapZones(value: Boolean) { store.edit { it[PDF_TAP_ZONES] = value } }
    suspend fun pdfDimming(value: Float) { store.edit { it[PDF_DIMMING] = value.coerceIn(0f, 0.75f) } }
    suspend fun pdfHighlightColor(argb: Int) { store.edit { it[PDF_HIGHLIGHT_COLOR] = PdfHighlightColors.sanitizeColor(argb) } }
    suspend fun pdfDrawingColor(argb: Int) { store.edit { it[PDF_DRAWING_COLOR] = DrawingColors.sanitizeColor(argb) } }
    suspend fun pdfDrawingStrokeWidth(width: Float) { store.edit { it[PDF_DRAWING_STROKE_WIDTH] = DrawingColors.sanitizeStrokeWidth(width) } }
    suspend fun translateSourceLang(code: String) { store.edit { it[TRANSLATE_SOURCE_LANG] = code.trim().ifBlank { "auto" } } }
    suspend fun translateTargetLang(code: String) { store.edit { it[TRANSLATE_TARGET_LANG] = code.trim() } }
    suspend fun ttsVoice(voiceId: String) { store.edit { it[TTS_VOICE] = voiceId.trim().ifBlank { "M5" } } }
    suspend fun ttsLanguage(langCode: String) { store.edit { it[TTS_LANGUAGE] = langCode.trim().ifBlank { "auto" } } }
    suspend fun ttsSpeed(speed: Float) { store.edit { it[TTS_SPEED] = speed.coerceIn(0.80f, 1.60f) } }
    suspend fun pdfDoublePageLandscape(value: Boolean) { store.edit { it[PDF_DOUBLE_PAGE_LANDSCAPE] = value } }
    suspend fun pdfDoublePageRtl(value: Boolean) { store.edit { it[PDF_DOUBLE_PAGE_RTL] = value } }
    suspend fun epubFontFamily(value: String) { store.edit { it[EPUB_FONT_FAMILY] = value } }
    suspend fun epubFontSizeSp(value: Float) { store.edit { it[EPUB_FONT_SIZE] = value.coerceIn(13f, 32f) } }
    suspend fun epubLineHeight(value: Float) { store.edit { it[EPUB_LINE_HEIGHT] = value.coerceIn(1.2f, 2.1f) } }
    suspend fun epubMargins(value: Int) { store.edit { it[EPUB_MARGINS] = value.coerceIn(0, 2) } }
    suspend fun epubJustify(value: Boolean) { store.edit { it[EPUB_JUSTIFY] = value } }
    suspend fun appMode(value: AppMode) { store.edit { it[APP_MODE] = value.name } }
    suspend fun mangaLocalMode(value: Boolean) { store.edit { it[MANGA_LOCAL_MODE] = value } }
    suspend fun mangaIncognito(value: Boolean) { store.edit { it[MANGA_INCOGNITO] = value } }
    suspend fun mangaNotifyNewChapters(value: Boolean) { store.edit { it[MANGA_NOTIFY_NEW_CHAPTERS] = value } }
    suspend fun mangaPullUpdatesServer(value: Boolean) { store.edit { it[MANGA_PULL_UPDATES_SERVER] = value } }
    suspend fun mangaSelectedCategoryId(categoryId: Int?) {
        store.edit { prefs ->
            if (categoryId == null) prefs.remove(MANGA_SELECTED_CATEGORY_ID)
            else prefs[MANGA_SELECTED_CATEGORY_ID] = categoryId
        }
    }
    suspend fun mangaShowAllShelf(value: Boolean) { store.edit { it[MANGA_SHOW_ALL_SHELF] = value } }
    suspend fun mangaGridColumns(columns: Int) { store.edit { it[MANGA_GRID_COLUMNS] = columns.coerceIn(0, 4) } }
    suspend fun mangaSort(sort: MangaSort, ascending: Boolean) {
        store.edit {
            it[MANGA_SORT] = sort.name
            it[MANGA_SORT_ASC] = ascending
        }
    }
    suspend fun mangaReaderMode(value: MangaReaderMode) { store.edit { it[MANGA_READER_MODE] = value.name } }
    suspend fun mangaReaderBackground(value: MangaBackground) { store.edit { it[MANGA_READER_BG] = value.name } }
    suspend fun mangaTapZones(value: Boolean) { store.edit { it[MANGA_TAP_ZONES] = value } }
    suspend fun mangaWebtoonSidePadding(dp: Int) { store.edit { it[MANGA_WEBTOON_PADDING] = dp.coerceIn(0, 48) } }
    suspend fun mangaCropBorders(value: Boolean) { store.edit { it[MANGA_CROP_BORDERS] = value } }
    suspend fun mangaDimming(value: Float) { store.edit { it[MANGA_DIMMING] = value.coerceIn(0f, 0.75f) } }
    suspend fun mangaPreloadPages(count: Int) { store.edit { it[MANGA_PRELOAD_PAGES] = count.coerceIn(1, 8) } }
    suspend fun mangaDoublePageLandscape(value: Boolean) { store.edit { it[MANGA_DOUBLE_PAGE_LANDSCAPE] = value } }
    suspend fun mangaDoublePageRtl(value: Boolean) { store.edit { it[MANGA_DOUBLE_PAGE_RTL] = value } }
    suspend fun mangaPushCaughtUpToBottom(value: Boolean) { store.edit { it[MANGA_PUSH_CAUGHT_UP] = value } }
    suspend fun shelfmarkFormatFilter(value: String) { store.edit { it[SHELFMARK_FORMAT_FILTER] = value } }
    suspend fun shelfmarkReleaseSort(value: String) { store.edit { it[SHELFMARK_RELEASE_SORT] = value } }
    suspend fun shelfmarkRecentQueries(queries: List<String>) {
        store.edit { it[SHELFMARK_RECENT_QUERIES] = encodeStringList(queries) }
    }
    suspend fun togglePinnedSource(sourceId: String) {
        store.edit { prefs ->
            val current = (prefs[MANGA_PINNED_SOURCES] ?: emptySet()).toMutableSet()
            if (!current.add(sourceId)) current.remove(sourceId)
            prefs[MANGA_PINNED_SOURCES] = current
        }
    }
    suspend fun mangaSynced(key: String) {
        store.edit { prefs ->
            prefs[MANGA_SYNC_KEY] = key
            prefs[MANGA_SYNC_TIME] = System.currentTimeMillis()
        }
    }
    suspend fun synced(key: String, validator: SyncValidator? = null) {
        store.edit { prefs ->
            prefs[SYNC_KEY] = key
            prefs[SYNC_TIME] = System.currentTimeMillis()
            if (validator != null) {
                val map = decodeValidators(prefs[SYNC_VALIDATORS].orEmpty()).toMutableMap()
                if (validator.etag.isNullOrBlank() && validator.lastModified.isNullOrBlank()) map.remove(key)
                else map[key] = validator
                prefs[SYNC_VALIDATORS] = encodeValidators(map)
            }
        }
    }
    suspend fun clearValidator(key: String) {
        store.edit { prefs ->
            val map = decodeValidators(prefs[SYNC_VALIDATORS].orEmpty()).toMutableMap()
            if (map.remove(key) != null) prefs[SYNC_VALIDATORS] = encodeValidators(map)
        }
    }

    companion object {
        private val APP_THEME = stringPreferencesKey("app_theme")
        private val APP_LANGUAGE = stringPreferencesKey("app_language")
        private val VOLUME_KEY_NAV = booleanPreferencesKey("volume_key_nav")
        private val READER_MINI_HUD = booleanPreferencesKey("reader_mini_hud")
        private val HAPTIC_CHAPTER_SWIPE = booleanPreferencesKey("haptic_chapter_swipe")
        private val BOOK_GRID_COLUMNS = intPreferencesKey("book_grid_columns")
        private val BOOK_SORT = stringPreferencesKey("book_sort")
        private val BOOK_SORT_ASC = booleanPreferencesKey("book_sort_asc")
        private val BOOK_GROUP_BY_SERIES = booleanPreferencesKey("book_group_by_series")
        private val BOOK_HIDE_NON_PDF = booleanPreferencesKey("book_hide_non_pdf")
        private val BOOK_SELECTED_SHELF_ID = stringPreferencesKey("book_selected_shelf_id")
        private val MODE = stringPreferencesKey("mode")
        private val PAGE_THEME = stringPreferencesKey("page_theme")
        private val AWAKE = booleanPreferencesKey("keep_awake")
        private val CROP_MARGINS = booleanPreferencesKey("crop_margins")
        private val PDF_TAP_ZONES = booleanPreferencesKey("pdf_tap_zones")
        private val PDF_DIMMING = floatPreferencesKey("pdf_dimming")
        private val PDF_HIGHLIGHT_COLOR = intPreferencesKey("pdf_highlight_color")
        private val PDF_DRAWING_COLOR = intPreferencesKey("pdf_drawing_color")
        private val PDF_DRAWING_STROKE_WIDTH = floatPreferencesKey("pdf_drawing_stroke_width")
        private val TRANSLATE_SOURCE_LANG = stringPreferencesKey("translate_source_lang")
        private val TRANSLATE_TARGET_LANG = stringPreferencesKey("translate_target_lang")
        private val TTS_VOICE = stringPreferencesKey("tts_voice")
        private val TTS_LANGUAGE = stringPreferencesKey("tts_language")
        private val TTS_SPEED = floatPreferencesKey("tts_speed")
        private val PDF_DOUBLE_PAGE_LANDSCAPE = booleanPreferencesKey("pdf_double_page_landscape")
        private val PDF_DOUBLE_PAGE_RTL = booleanPreferencesKey("pdf_double_page_rtl")
        private val EPUB_FONT_FAMILY = stringPreferencesKey("epub_font_family")
        private val EPUB_FONT_SIZE = floatPreferencesKey("epub_font_size")
        private val EPUB_LINE_HEIGHT = floatPreferencesKey("epub_line_height")
        private val EPUB_MARGINS = intPreferencesKey("epub_margins")
        private val EPUB_JUSTIFY = booleanPreferencesKey("epub_justify")
        private val SYNC_KEY = stringPreferencesKey("sync_key")
        private val SYNC_TIME = longPreferencesKey("sync_time")
        private val SYNC_VALIDATORS = stringPreferencesKey("sync_validators")
        private val APP_MODE = stringPreferencesKey("app_mode")
        private val MANGA_LOCAL_MODE = booleanPreferencesKey("manga_local_mode")
        private val MANGA_INCOGNITO = booleanPreferencesKey("manga_incognito")
        private val MANGA_SHOW_ALL_SHELF = booleanPreferencesKey("manga_show_all_shelf")
        private val MANGA_GRID_COLUMNS = intPreferencesKey("manga_grid_columns")
        private val MANGA_SORT = stringPreferencesKey("manga_sort")
        private val MANGA_SORT_ASC = booleanPreferencesKey("manga_sort_asc")
        private val MANGA_READER_MODE = stringPreferencesKey("manga_reader_mode")
        private val MANGA_READER_BG = stringPreferencesKey("manga_reader_bg")
        private val MANGA_TAP_ZONES = booleanPreferencesKey("manga_tap_zones")
        private val MANGA_WEBTOON_PADDING = intPreferencesKey("manga_webtoon_padding")
        private val MANGA_CROP_BORDERS = booleanPreferencesKey("manga_crop_borders")
        private val MANGA_DIMMING = floatPreferencesKey("manga_dimming")
        private val MANGA_PRELOAD_PAGES = intPreferencesKey("manga_preload_pages")
        private val MANGA_DOUBLE_PAGE_LANDSCAPE = booleanPreferencesKey("manga_double_page_landscape")
        private val MANGA_DOUBLE_PAGE_RTL = booleanPreferencesKey("manga_double_page_rtl")
        private val MANGA_PUSH_CAUGHT_UP = booleanPreferencesKey("manga_push_caught_up")
        private val MANGA_PINNED_SOURCES = stringSetPreferencesKey("manga_pinned_sources")
        private val MANGA_SYNC_KEY = stringPreferencesKey("manga_sync_key")
        private val MANGA_SYNC_TIME = longPreferencesKey("manga_sync_time")
        private val MANGA_NOTIFY_NEW_CHAPTERS = booleanPreferencesKey("manga_notify_new_chapters")
        private val MANGA_PULL_UPDATES_SERVER = booleanPreferencesKey("manga_pull_updates_server")
        private val MANGA_SELECTED_CATEGORY_ID = intPreferencesKey("manga_selected_category_id")
        private val SHELFMARK_FORMAT_FILTER = stringPreferencesKey("shelfmark_format_filter")
        private val SHELFMARK_RELEASE_SORT = stringPreferencesKey("shelfmark_release_sort")
        private val SHELFMARK_RECENT_QUERIES = stringPreferencesKey("shelfmark_recent_queries")

        internal fun encodeStringList(values: List<String>): String =
            org.json.JSONArray(values).toString()

        internal fun decodeStringList(raw: String): List<String> {
            if (raw.isBlank()) return emptyList()
            return runCatching {
                val arr = org.json.JSONArray(raw)
                List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
            }.getOrDefault(emptyList())
        }

        internal fun encodeValidators(map: Map<String, SyncValidator>): String {
            val root = JSONObject()
            for ((key, v) in map) {
                val obj = JSONObject()
                if (!v.etag.isNullOrBlank()) obj.put("etag", v.etag)
                if (!v.lastModified.isNullOrBlank()) obj.put("lastModified", v.lastModified)
                root.put(key, obj)
            }
            return root.toString()
        }

        internal fun decodeValidators(raw: String): Map<String, SyncValidator> {
            if (raw.isBlank()) return emptyMap()
            return runCatching {
                val root = JSONObject(raw)
                val out = HashMap<String, SyncValidator>()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val obj = root.optJSONObject(key) ?: continue
                    val etag = obj.optString("etag").takeIf { it.isNotBlank() }
                    val lastModified = obj.optString("lastModified").takeIf { it.isNotBlank() }
                    if (etag != null || lastModified != null) out[key] = SyncValidator(etag, lastModified)
                }
                out
            }.getOrDefault(emptyMap())
        }
    }
}
