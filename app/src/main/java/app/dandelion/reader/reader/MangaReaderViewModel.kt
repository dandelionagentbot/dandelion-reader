package app.dandelion.reader.reader

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

data class MangaPageEntry(
    val index: Int,
    val remoteUrl: String? = null,
    val file: File? = null,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val loading: Boolean = false,
    val error: String? = null,
) {
    val isReady: Boolean get() = file != null && file.isFile && file.length() > 0L
}

data class MangaReaderState(
    val series: MangaSeriesEntity? = null,
    val chapters: List<MangaChapterEntity> = emptyList(), // Ascending reading order (Ch 1 -> Ch N)
    val currentChapter: MangaChapterEntity? = null,
    val pages: List<MangaPageEntry> = emptyList(),
    val currentPage: Int = 0,
    val loadingChapter: Boolean = true,
    val error: String? = null,
    val readerMode: MangaReaderMode = MangaReaderMode.PAGED_RTL,
    val hasPrevChapter: Boolean = false,
    val hasNextChapter: Boolean = false,
    val prevChapterName: String? = null,
    val nextChapterName: String? = null,
    val offlineChapter: Boolean = false,
)

class MangaReaderViewModel(
    application: Application,
    saved: SavedStateHandle,
) : AndroidViewModel(application) {
    private val app = application as DandelionApplication
    private val repo = app.mangaRepository
    private val seriesId: String = saved.get<String>("seriesId").orEmpty()
    private val initialChapterId: String = saved.get<String>("chapterId").orEmpty()

    val preferences = app.preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())
    val bitmapCache = MangaBitmapCache()

    private val mutableState = MutableStateFlow(MangaReaderState())
    val state = mutableState.asStateFlow()

    private var loadJob: Job? = null
    private var prefetchJob: Job? = null
    private var progressSyncJob: Job? = null

    // Reading session tracking (shared with reading_sessions table; skipped when Incognito is on).
    private var sessionRowId: Long = 0L
    private var sessionWallStart: Long = 0L
    private var activeStartElapsed: Long = 0L
    private var accumulatedActiveMs: Long = 0L
    private var sessionStartPage: Int = -1
    private var sessionLastPage: Int = -1
    private val visitedPages = HashSet<String>()

    init {
        viewModelScope.launch {
            app.initialized.await()
            initializeReader()
        }
    }

    private suspend fun initializeReader() {
        val series = withContext(Dispatchers.IO) { repo.dao.series(seriesId) }
        if (series == null) {
            mutableState.value = mutableState.value.copy(
                loadingChapter = false,
                error = "This manga could not be found in your library.",
            )
            return
        }
        val prefs = app.preferences.values.first()
        val categories = withContext(Dispatchers.IO) {
            val ids = repo.dao.seriesCategoryIds(seriesId).toSet()
            repo.dao.categories(series.serverId).filter { it.id in ids }.map { it.name }
        }
        val effectiveMode = series.readerModeOverride
            ?: defaultMangaReaderModeForShelves(categories, fallback = prefs.mangaReaderMode)

        var chaptersAsc = withContext(Dispatchers.IO) {
            repo.dao.chapters(seriesId).sortedWith(compareBy<MangaChapterEntity> { it.chapterNumber }.thenBy { it.remoteId })
        }
        if (chaptersAsc.isEmpty()) {
            runCatching { repo.refreshSeriesDetail(seriesId, refreshOnline = false) }
            chaptersAsc = withContext(Dispatchers.IO) {
                repo.dao.chapters(seriesId).sortedWith(compareBy<MangaChapterEntity> { it.chapterNumber }.thenBy { it.remoteId })
            }
        }
        val targetChapter = chaptersAsc.firstOrNull { it.id == initialChapterId }
            ?: chaptersAsc.firstOrNull { !it.isRead }
            ?: chaptersAsc.lastOrNull()

        if (targetChapter == null) {
            mutableState.value = mutableState.value.copy(
                series = series,
                chapters = chaptersAsc,
                readerMode = effectiveMode,
                loadingChapter = false,
                error = "No chapters available to read.",
            )
            return
        }

        mutableState.value = mutableState.value.copy(
            series = series,
            chapters = chaptersAsc,
            readerMode = effectiveMode,
        )
        loadChapter(targetChapter.id, startPageOverride = null)
    }

    fun loadChapter(chapterId: String, startPageOverride: Int? = 0) {
        loadJob?.cancel()
        prefetchJob?.cancel()
        loadJob = viewModelScope.launch {
            val current = mutableState.value
            val chapters = current.chapters
            val index = chapters.indexOfFirst { it.id == chapterId }
            val chapter = if (index >= 0) chapters[index] else withContext(Dispatchers.IO) { repo.dao.chapter(chapterId) }
            if (chapter == null) {
                mutableState.value = current.copy(loadingChapter = false, error = "Chapter not found.")
                return@launch
            }
            val prevChapter = if (index > 0) chapters[index - 1] else null
            val nextChapter = if (index >= 0 && index < chapters.lastIndex) chapters[index + 1] else null

            mutableState.value = current.copy(
                currentChapter = chapter,
                pages = emptyList(),
                currentPage = 0,
                loadingChapter = true,
                error = null,
                hasPrevChapter = prevChapter != null,
                hasNextChapter = nextChapter != null,
                prevChapterName = prevChapter?.name,
                nextChapterName = nextChapter?.name,
            )

            try {
                val source = repo.resolveChapterPages(chapter)
                val initialPages = when (source) {
                    is MangaPageSource.Local -> source.files.mapIndexed { idx, file ->
                        val dims = withContext(Dispatchers.IO) { MangaImageTiling.measureImage(file) }
                        MangaPageEntry(
                            index = idx,
                            file = file,
                            widthPx = dims?.first ?: 0,
                            heightPx = dims?.second ?: 0,
                        )
                    }
                    is MangaPageSource.Remote -> source.urls.mapIndexed { idx, url ->
                        MangaPageEntry(index = idx, remoteUrl = url, loading = false)
                    }
                }
                val startPage = (startPageOverride ?: if (chapter.isRead) 0 else chapter.lastPageRead)
                    .coerceIn(0, (initialPages.size - 1).coerceAtLeast(0))

                mutableState.value = mutableState.value.copy(
                    pages = initialPages,
                    currentPage = startPage,
                    loadingChapter = false,
                    error = null,
                    offlineChapter = source is MangaPageSource.Local,
                )
                startSessionIfNeeded(chapter.id, startPage)
                if (source is MangaPageSource.Remote) {
                    ensurePagesLoadedAround(startPage)
                }
                // Check if single-page chapter is already finished on open.
                if (initialPages.size == 1) {
                    onPageChanged(0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.value = mutableState.value.copy(
                    loadingChapter = false,
                    error = LibraryRepository.userMessage(e),
                )
            }
        }
    }

    fun loadNextChapter() {
        val current = mutableState.value
        val curId = current.currentChapter?.id ?: return
        val idx = current.chapters.indexOfFirst { it.id == curId }
        if (idx >= 0 && idx < current.chapters.lastIndex) {
            markCurrentChapterCompletedIfNearEnd()
            loadChapter(current.chapters[idx + 1].id, startPageOverride = 0)
        }
    }

    fun loadPreviousChapter() {
        val current = mutableState.value
        val curId = current.currentChapter?.id ?: return
        val idx = current.chapters.indexOfFirst { it.id == curId }
        if (idx > 0) {
            loadChapter(current.chapters[idx - 1].id, startPageOverride = 0)
        }
    }

    fun retryChapter() {
        val id = mutableState.value.currentChapter?.id ?: initialChapterId
        loadChapter(id, startPageOverride = mutableState.value.currentPage)
    }

    fun retryPage(pageIndex: Int) {
        viewModelScope.launch { fetchSinglePage(pageIndex) }
    }

    fun onPageChanged(pageIndex: Int) {
        val current = mutableState.value
        val total = current.pages.size
        if (total <= 0) return
        val clamped = pageIndex.coerceIn(0, total - 1)
        val chapter = current.currentChapter ?: return
        if (clamped != current.currentPage) {
            mutableState.value = current.copy(currentPage = clamped)
        }
        if (sessionStartPage < 0) sessionStartPage = clamped
        sessionLastPage = clamped
        visitedPages += "${chapter.id}:$clamped"

        if (!current.offlineChapter) {
            ensurePagesLoadedAround(clamped)
        }

        val reachedEnd = clamped >= total - 1
        val shouldMarkRead = reachedEnd || chapter.isRead
        val incognito = preferences.value.mangaIncognito
        if (!incognito) {
            // Update local state in chapters list immediately so UI reflects read status.
            val updatedChapter = chapter.copy(
                lastPageRead = clamped,
                isRead = shouldMarkRead,
                lastReadAt = System.currentTimeMillis(),
            )
            mutableState.value = mutableState.value.copy(
                currentChapter = updatedChapter,
                chapters = mutableState.value.chapters.map { if (it.id == updatedChapter.id) updatedChapter else it },
            )
            progressSyncJob?.cancel()
            progressSyncJob = app.applicationScope.launch {
                if (!reachedEnd) delay(600)
                repo.updateChapterProgress(
                    chapterId = chapter.id,
                    isRead = if (reachedEnd) true else null,
                    lastPageRead = clamped,
                    incognito = false,
                )
            }
        }
    }

    private fun markCurrentChapterCompletedIfNearEnd() {
        val current = mutableState.value
        val chapter = current.currentChapter ?: return
        if (preferences.value.mangaIncognito) return
        val lastIdx = (current.pages.size - 1).coerceAtLeast(0)
        if (current.currentPage >= (lastIdx - 1).coerceAtLeast(0) && !chapter.isRead) {
            app.applicationScope.launch {
                repo.updateChapterProgress(
                    chapterId = chapter.id,
                    isRead = true,
                    lastPageRead = lastIdx,
                    incognito = false,
                )
            }
        }
    }

    fun toggleBookmarkCurrentChapter() {
        val chapter = mutableState.value.currentChapter ?: return
        val next = !chapter.isBookmarked
        val updated = chapter.copy(isBookmarked = next)
        mutableState.value = mutableState.value.copy(
            currentChapter = updated,
            chapters = mutableState.value.chapters.map { if (it.id == updated.id) updated else it },
        )
        viewModelScope.launch {
            repo.updateChapterProgress(
                chapterId = chapter.id,
                isBookmarked = next,
                incognito = false,
            )
        }
    }

    fun setReaderMode(mode: MangaReaderMode) {
        if (mutableState.value.readerMode == mode) return
        mutableState.value = mutableState.value.copy(readerMode = mode)
        viewModelScope.launch {
            repo.setPreferredReaderMode(seriesId, mode)
        }
    }

    fun setBackground(bg: MangaBackground) { viewModelScope.launch { app.preferences.mangaReaderBackground(bg) } }
    fun setTapZones(enabled: Boolean) { viewModelScope.launch { app.preferences.mangaTapZones(enabled) } }
    fun setWebtoonSidePadding(dp: Int) { viewModelScope.launch { app.preferences.mangaWebtoonSidePadding(dp) } }
    fun setCropBorders(enabled: Boolean) {
        bitmapCache.clear()
        viewModelScope.launch { app.preferences.mangaCropBorders(enabled) }
    }
    fun setDimming(alpha: Float) { viewModelScope.launch { app.preferences.mangaDimming(alpha) } }
    fun setKeepAwake(enabled: Boolean) { viewModelScope.launch { app.preferences.keepAwake(enabled) } }
    fun setPreloadPages(count: Int) { viewModelScope.launch { app.preferences.mangaPreloadPages(count) } }
    fun setDoublePageLandscape(enabled: Boolean) { viewModelScope.launch { app.preferences.mangaDoublePageLandscape(enabled) } }
    fun setIncognito(enabled: Boolean) { viewModelScope.launch { app.preferences.mangaIncognito(enabled) } }

    fun ensurePagesLoadedAround(centerIndex: Int) {
        val preload = preferences.value.mangaPreloadPages.coerceIn(1, 8)
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            val pages = mutableState.value.pages
            if (pages.isEmpty()) return@launch
            val order = buildList {
                add(centerIndex)
                for (offset in 1..preload) {
                    if (centerIndex + offset in pages.indices) add(centerIndex + offset)
                }
                if (centerIndex - 1 in pages.indices) add(centerIndex - 1)
            }.distinct()
            for (idx in order) {
                ensureActive()
                val entry = mutableState.value.pages.getOrNull(idx) ?: continue
                if (!entry.isReady && !entry.loading && entry.remoteUrl != null) {
                    launch { fetchSinglePage(idx) }
                }
            }
        }
    }

    private suspend fun fetchSinglePage(pageIndex: Int) {
        val current = mutableState.value
        val chapterId = current.currentChapter?.id ?: return
        val entry = current.pages.getOrNull(pageIndex) ?: return
        val url = entry.remoteUrl ?: return
        if (entry.isReady || entry.loading) return

        updatePageEntry(chapterId, pageIndex) { it.copy(loading = true, error = null) }
        try {
            val file = repo.loadRemotePageToCache(chapterId, pageIndex, url)
            val dims = withContext(Dispatchers.IO) { MangaImageTiling.measureImage(file) }
            updatePageEntry(chapterId, pageIndex) {
                it.copy(
                    file = file,
                    widthPx = dims?.first ?: 0,
                    heightPx = dims?.second ?: 0,
                    loading = false,
                    error = null,
                )
            }
        } catch (e: CancellationException) {
            updatePageEntry(chapterId, pageIndex) { it.copy(loading = false) }
            throw e
        } catch (e: Exception) {
            updatePageEntry(chapterId, pageIndex) {
                it.copy(loading = false, error = LibraryRepository.userMessage(e))
            }
        }
    }

    private fun updatePageEntry(
        expectedChapterId: String,
        pageIndex: Int,
        transform: (MangaPageEntry) -> MangaPageEntry,
    ) {
        mutableState.update { state ->
            if (state.currentChapter?.id != expectedChapterId) return@update state
            if (pageIndex !in state.pages.indices) return@update state
            val updated = state.pages.toMutableList()
            updated[pageIndex] = transform(updated[pageIndex])
            state.copy(pages = updated)
        }
    }

    private fun startSessionIfNeeded(chapterId: String, page: Int) {
        if (sessionWallStart == 0L) {
            sessionWallStart = System.currentTimeMillis()
            sessionStartPage = page
            sessionLastPage = page
            visitedPages += "$chapterId:$page"
        }
        if (activeStartElapsed == 0L) {
            activeStartElapsed = SystemClock.elapsedRealtime()
        }
    }

    fun onForeground() {
        val ch = mutableState.value.currentChapter ?: return
        startSessionIfNeeded(ch.id, mutableState.value.currentPage)
    }

    fun onBackground() {
        if (activeStartElapsed > 0L) {
            accumulatedActiveMs += (SystemClock.elapsedRealtime() - activeStartElapsed).coerceAtLeast(0L)
            activeStartElapsed = 0L
        }
        flushSession()
    }

    private fun flushSession() {
        if (preferences.value.mangaIncognito) return
        val series = mutableState.value.series ?: return
        val liveElapsed = if (activeStartElapsed > 0L) {
            (SystemClock.elapsedRealtime() - activeStartElapsed).coerceAtLeast(0L)
        } else 0L
        val totalMs = accumulatedActiveMs + liveElapsed
        val pagesCount = visitedPages.size
        if (totalMs < 10_000L && !(pagesCount >= 2 && totalMs >= 5_000L)) return
        val now = System.currentTimeMillis()
        val startedAt = if (sessionWallStart > 0L) sessionWallStart else (now - totalMs)
        val startPage = if (sessionStartPage >= 0) sessionStartPage else mutableState.value.currentPage
        val endPage = if (sessionLastPage >= 0) sessionLastPage else mutableState.value.currentPage
        val entry = ReadingSessionEntity(
            id = sessionRowId,
            bookId = "manga:${series.id}",
            bookTitle = series.title,
            startedAt = startedAt,
            endedAt = now,
            durationMs = totalMs,
            pagesRead = pagesCount.coerceAtLeast(1),
            startPage = startPage,
            endPage = endPage,
            dayKey = localDayKey(now),
        )
        app.applicationScope.launch {
            runCatching {
                val savedId = repo.saveReadingSession(entry)
                if (sessionRowId == 0L) sessionRowId = savedId
            }
        }
    }

    override fun onCleared() {
        loadJob?.cancel()
        prefetchJob?.cancel()
        onBackground()
        bitmapCache.clear()
    }
}
