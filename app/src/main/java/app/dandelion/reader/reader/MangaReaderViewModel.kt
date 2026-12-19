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

data class LoadedChapterBlock(
    val chapter: MangaChapterEntity,
    val pages: List<MangaPageEntry> = emptyList(),
    val offline: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

data class MangaReaderState(
    val series: MangaSeriesEntity? = null,
    val chapters: List<MangaChapterEntity> = emptyList(), // Ascending reading order (Ch 1 -> Ch N)
    val loadedChapters: List<LoadedChapterBlock> = emptyList(),
    val streamGeneration: Int = 0,
    val initialFocusChapterId: String? = null,
    val initialFocusPage: Int = 0,
    val currentChapter: MangaChapterEntity? = null,
    val pages: List<MangaPageEntry> = emptyList(),
    val currentPage: Int = 0,
    val loadingChapter: Boolean = true,
    val loadingNextChapter: Boolean = false,
    val nextChapterError: String? = null,
    val error: String? = null,
    val readerMode: MangaReaderMode = MangaReaderMode.PAGED_RTL,
    val hasPrevChapter: Boolean = false,
    val hasNextChapter: Boolean = false,
    val prevChapterName: String? = null,
    val nextChapterName: String? = null,
    val streamPrevChapter: MangaChapterEntity? = null,
    val streamNextChapter: MangaChapterEntity? = null,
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
    private var preloadNextJob: Job? = null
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
    private val completedInSession = HashSet<String>()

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

    fun loadChapter(chapterId: String, startPageOverride: Int? = 0, startAtEnd: Boolean = false) {
        loadJob?.cancel()
        preloadNextJob?.cancel()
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
                loadedChapters = emptyList(),
                currentChapter = chapter,
                pages = emptyList(),
                currentPage = 0,
                loadingChapter = true,
                loadingNextChapter = false,
                nextChapterError = null,
                error = null,
                hasPrevChapter = prevChapter != null,
                hasNextChapter = nextChapter != null,
                prevChapterName = prevChapter?.name,
                nextChapterName = nextChapter?.name,
                streamPrevChapter = prevChapter,
                streamNextChapter = nextChapter,
            )

            try {
                val block = resolveChapterBlock(chapter)
                val startPage = when {
                    startAtEnd -> (block.pages.size - 1).coerceAtLeast(0)
                    startPageOverride != null -> startPageOverride
                    chapter.isRead -> 0
                    else -> chapter.lastPageRead
                }.coerceIn(0, (block.pages.size - 1).coerceAtLeast(0))

                val nextGen = mutableState.value.streamGeneration + 1
                mutableState.value = mutableState.value.copy(
                    loadedChapters = listOf(block),
                    streamGeneration = nextGen,
                    initialFocusChapterId = chapter.id,
                    initialFocusPage = startPage,
                    currentChapter = chapter,
                    pages = block.pages,
                    currentPage = startPage,
                    loadingChapter = false,
                    error = null,
                    offlineChapter = block.offline,
                    streamPrevChapter = prevChapter,
                    streamNextChapter = nextChapter,
                )
                startSessionIfNeeded(chapter.id, startPage)
                if (!block.offline) {
                    ensurePagesLoadedAround(chapter.id, startPage)
                }
                if (block.pages.size <= 4 && nextChapter != null) {
                    preloadNextChapterInStream()
                }
                // Check if single-page chapter is already finished on open.
                if (block.pages.size == 1) {
                    onStreamPageVisible(chapter.id, 0)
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

    private suspend fun resolveChapterBlock(chapter: MangaChapterEntity): LoadedChapterBlock {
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
        return LoadedChapterBlock(
            chapter = chapter,
            pages = initialPages,
            offline = source is MangaPageSource.Local,
            loading = false,
            error = null,
        )
    }

    fun preloadNextChapterInStream() {
        val current = mutableState.value
        val nextChapter = current.streamNextChapter ?: return
        if (current.loadingNextChapter) return
        if (current.loadedChapters.any { it.chapter.id == nextChapter.id }) return
        val expectedGen = current.streamGeneration

        preloadNextJob?.cancel()
        preloadNextJob = viewModelScope.launch {
            mutableState.update {
                if (it.streamGeneration != expectedGen) it
                else it.copy(loadingNextChapter = true, nextChapterError = null)
            }
            try {
                val block = resolveChapterBlock(nextChapter)
                mutableState.update { state ->
                    if (state.streamGeneration != expectedGen) return@update state
                    if (state.loadedChapters.any { it.chapter.id == block.chapter.id }) {
                        return@update state.copy(loadingNextChapter = false)
                    }
                    val updatedLoaded = state.loadedChapters + block
                    val nextIdx = state.chapters.indexOfFirst { it.id == block.chapter.id }
                    val afterNext = if (nextIdx >= 0 && nextIdx < state.chapters.lastIndex) state.chapters[nextIdx + 1] else null
                    state.copy(
                        loadedChapters = updatedLoaded,
                        loadingNextChapter = false,
                        nextChapterError = null,
                        streamNextChapter = afterNext,
                    )
                }
                if (!block.offline && block.pages.isNotEmpty()) {
                    // Warm up the first few pages of the newly appended chapter so crossing is instant.
                    val warmCount = preferences.value.mangaPreloadPages.coerceIn(1, 4).coerceAtMost(block.pages.size)
                    for (idx in 0 until warmCount) {
                        launch(Dispatchers.IO) { fetchSinglePage(block.chapter.id, idx) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.update { state ->
                    if (state.streamGeneration != expectedGen) state
                    else state.copy(
                        loadingNextChapter = false,
                        nextChapterError = LibraryRepository.userMessage(e),
                    )
                }
            }
        }
    }

    fun loadNextChapter() {
        val current = mutableState.value
        val curId = current.currentChapter?.id ?: return
        val idx = current.chapters.indexOfFirst { it.id == curId }
        if (idx >= 0 && idx < current.chapters.lastIndex) {
            markChapterCompletedIfNeeded(current.currentChapter, (current.pages.size - 1).coerceAtLeast(0))
            loadChapter(current.chapters[idx + 1].id, startPageOverride = 0)
        }
    }

    fun loadPreviousChapter(startAtEnd: Boolean = false) {
        val current = mutableState.value
        val curId = current.currentChapter?.id ?: return
        val idx = current.chapters.indexOfFirst { it.id == curId }
        if (idx > 0) {
            loadChapter(current.chapters[idx - 1].id, startPageOverride = if (startAtEnd) null else 0, startAtEnd = startAtEnd)
        }
    }

    fun retryChapter() {
        val id = mutableState.value.currentChapter?.id ?: initialChapterId
        loadChapter(id, startPageOverride = mutableState.value.currentPage)
    }

    fun retryPage(chapterId: String, pageIndex: Int) {
        viewModelScope.launch { fetchSinglePage(chapterId, pageIndex) }
    }

    fun retryPage(pageIndex: Int) {
        val chapterId = mutableState.value.currentChapter?.id ?: return
        retryPage(chapterId, pageIndex)
    }

    fun onPageChanged(pageIndex: Int) {
        val chapterId = mutableState.value.currentChapter?.id ?: return
        onStreamPageVisible(chapterId, pageIndex)
    }

    fun markChapterCompleted(chapterId: String) {
        val current = mutableState.value
        val block = current.loadedChapters.firstOrNull { it.chapter.id == chapterId }
        val chapter = current.chapters.firstOrNull { it.id == chapterId } ?: block?.chapter ?: return
        val lastPageIndex = ((block?.pages?.size ?: chapter.pageCount.coerceAtLeast(1)) - 1).coerceAtLeast(0)
        markChapterCompletedIfNeeded(chapter, lastPageIndex)
    }

    fun onStreamPageVisible(
        chapterId: String,
        pageIndex: Int,
        prefetchEndIndex: Int = pageIndex,
        reachedEndOverride: Boolean? = null,
    ) {
        val current = mutableState.value
        val block = current.loadedChapters.firstOrNull { it.chapter.id == chapterId } ?: return
        val total = block.pages.size
        if (total <= 0) return
        val clamped = pageIndex.coerceIn(0, total - 1)
        val clampedEnd = prefetchEndIndex.coerceIn(clamped, total - 1)
        val previousChapter = current.currentChapter
        val chapterSwitched = previousChapter != null && previousChapter.id != chapterId

        if (chapterSwitched) {
            val prevIdx = current.chapters.indexOfFirst { it.id == previousChapter.id }
            val newIdx = current.chapters.indexOfFirst { it.id == chapterId }
            if (prevIdx >= 0 && newIdx > prevIdx) {
                val prevBlock = current.loadedChapters.firstOrNull { it.chapter.id == previousChapter.id }
                val prevLastPage = ((prevBlock?.pages?.size ?: 1) - 1).coerceAtLeast(0)
                markChapterCompletedIfNeeded(previousChapter, prevLastPage)
            }
        }

        val chapterIdx = current.chapters.indexOfFirst { it.id == chapterId }
        val prevCh = if (chapterIdx > 0) current.chapters[chapterIdx - 1] else null
        val nextCh = if (chapterIdx >= 0 && chapterIdx < current.chapters.lastIndex) current.chapters[chapterIdx + 1] else null
        val chapter = if (chapterIdx >= 0) current.chapters[chapterIdx] else block.chapter

        val reachedEnd = reachedEndOverride ?: (clamped >= total - 1)
        val incognito = preferences.value.mangaIncognito
        val effectiveSavedPage = if (reachedEnd) total - 1 else clamped
        val updatedChapter = if (!incognito) {
            chapter.copy(
                lastPageRead = effectiveSavedPage,
                isRead = reachedEnd || chapter.isRead,
                lastReadAt = System.currentTimeMillis(),
            )
        } else {
            chapter
        }

        mutableState.update { st ->
            val updatedChapters = if (!incognito) {
                st.chapters.map { if (it.id == updatedChapter.id) updatedChapter else it }
            } else st.chapters
            val updatedBlocks = if (!incognito) {
                st.loadedChapters.map { if (it.chapter.id == updatedChapter.id) it.copy(chapter = updatedChapter) else it }
            } else st.loadedChapters
            val activeBlock = updatedBlocks.firstOrNull { it.chapter.id == updatedChapter.id }
            st.copy(
                chapters = updatedChapters,
                loadedChapters = updatedBlocks,
                currentChapter = updatedChapter,
                pages = activeBlock?.pages ?: block.pages,
                currentPage = clamped,
                offlineChapter = activeBlock?.offline ?: block.offline,
                hasPrevChapter = prevCh != null,
                hasNextChapter = nextCh != null,
                prevChapterName = prevCh?.name,
                nextChapterName = nextCh?.name,
            )
        }

        if (sessionStartPage < 0) sessionStartPage = clamped
        sessionLastPage = clampedEnd
        for (p in clamped..clampedEnd) {
            visitedPages += "${chapter.id}:$p"
        }

        if (!block.offline) {
            ensurePagesLoadedAround(chapter.id, clamped, clampedEnd)
        }

        // Seamless preloading: when approaching the end of the last loaded chapter, queue the next chapter.
        val lastLoaded = mutableState.value.loadedChapters.lastOrNull()
        if (lastLoaded != null && lastLoaded.chapter.id == chapterId) {
            val pagesRemaining = (total - 1) - clampedEnd
            if (pagesRemaining <= 3 && mutableState.value.streamNextChapter != null) {
                preloadNextChapterInStream()
            }
        }

        if (!incognito) {
            if (reachedEnd) {
                // Cancel any pending debounced mid-chapter sync so it cannot overwrite the completed page,
                // then fire an uncancellable completion write on applicationScope.
                progressSyncJob?.cancel()
                progressSyncJob = null
                if (completedInSession.add(chapter.id) || !chapter.isRead) {
                    app.applicationScope.launch {
                        repo.updateChapterProgress(
                            chapterId = chapter.id,
                            isRead = true,
                            lastPageRead = total - 1,
                            incognito = false,
                        )
                    }
                }
            } else if (chapter.id !in completedInSession) {
                progressSyncJob?.cancel()
                progressSyncJob = app.applicationScope.launch {
                    delay(600)
                    repo.updateChapterProgress(
                        chapterId = chapter.id,
                        isRead = null,
                        lastPageRead = clamped,
                        incognito = false,
                    )
                }
            }
        }
    }

    private fun markChapterCompletedIfNeeded(chapter: MangaChapterEntity, lastPageIndex: Int) {
        if (preferences.value.mangaIncognito) return
        val firstCompletionInSession = completedInSession.add(chapter.id)
        if (chapter.isRead && !firstCompletionInSession) return
        progressSyncJob?.cancel()
        progressSyncJob = null
        val completed = chapter.copy(isRead = true, lastPageRead = lastPageIndex, lastReadAt = System.currentTimeMillis())
        mutableState.update { st ->
            st.copy(
                currentChapter = if (st.currentChapter?.id == completed.id) completed else st.currentChapter,
                chapters = st.chapters.map { if (it.id == completed.id) completed else it },
                loadedChapters = st.loadedChapters.map { if (it.chapter.id == completed.id) it.copy(chapter = completed) else it },
            )
        }
        app.applicationScope.launch {
            repo.updateChapterProgress(
                chapterId = chapter.id,
                isRead = true,
                lastPageRead = lastPageIndex,
                incognito = false,
            )
        }
    }

    fun toggleBookmarkCurrentChapter() {
        val chapter = mutableState.value.currentChapter ?: return
        val next = !chapter.isBookmarked
        val updated = chapter.copy(isBookmarked = next)
        mutableState.update { st ->
            st.copy(
                currentChapter = updated,
                chapters = st.chapters.map { if (it.id == updated.id) updated else it },
                loadedChapters = st.loadedChapters.map { if (it.chapter.id == updated.id) it.copy(chapter = updated) else it },
            )
        }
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

    fun ensurePagesLoadedAround(chapterId: String, startIndex: Int, endIndex: Int = startIndex) {
        val preload = preferences.value.mangaPreloadPages.coerceIn(1, 8)
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            val block = mutableState.value.loadedChapters.firstOrNull { it.chapter.id == chapterId } ?: return@launch
            val pages = block.pages
            if (pages.isEmpty()) return@launch
            val lo = startIndex.coerceIn(0, pages.lastIndex)
            val hi = endIndex.coerceIn(lo, pages.lastIndex)
            val order = buildList {
                // Prioritize every page currently visible in the viewport (critical for chapters with many small images).
                for (idx in lo..hi) add(idx)
                for (offset in 1..preload) {
                    if (hi + offset in pages.indices) add(hi + offset)
                }
                if (lo - 1 in pages.indices) add(lo - 1)
            }.distinct()
            for (idx in order) {
                ensureActive()
                val latestBlock = mutableState.value.loadedChapters.firstOrNull { it.chapter.id == chapterId } ?: return@launch
                val entry = latestBlock.pages.getOrNull(idx) ?: continue
                if (!entry.isReady && !entry.loading && entry.remoteUrl != null) {
                    launch { fetchSinglePage(chapterId, idx) }
                }
            }
            // Also prefetch the first pages of the following loaded block when near the end.
            val loaded = mutableState.value.loadedChapters
            val blockIdx = loaded.indexOfFirst { it.chapter.id == chapterId }
            val nextBlock = if (blockIdx >= 0 && blockIdx < loaded.lastIndex) loaded[blockIdx + 1] else null
            if (nextBlock != null && !nextBlock.offline && hi >= (pages.size - preload - 1).coerceAtLeast(0)) {
                val warm = preload.coerceAtMost(3).coerceAtMost(nextBlock.pages.size)
                for (nextIdx in 0 until warm) {
                    val entry = nextBlock.pages.getOrNull(nextIdx) ?: continue
                    if (!entry.isReady && !entry.loading && entry.remoteUrl != null) {
                        launch { fetchSinglePage(nextBlock.chapter.id, nextIdx) }
                    }
                }
            }
        }
    }

    private suspend fun fetchSinglePage(chapterId: String, pageIndex: Int) {
        val block = mutableState.value.loadedChapters.firstOrNull { it.chapter.id == chapterId } ?: return
        val entry = block.pages.getOrNull(pageIndex) ?: return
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
            val blockIdx = state.loadedChapters.indexOfFirst { it.chapter.id == expectedChapterId }
            if (blockIdx < 0) return@update state
            val block = state.loadedChapters[blockIdx]
            if (pageIndex !in block.pages.indices) return@update state
            val updatedPages = block.pages.toMutableList()
            updatedPages[pageIndex] = transform(updatedPages[pageIndex])
            val updatedBlocks = state.loadedChapters.toMutableList()
            updatedBlocks[blockIdx] = block.copy(pages = updatedPages)
            state.copy(
                loadedChapters = updatedBlocks,
                pages = if (state.currentChapter?.id == expectedChapterId) updatedPages else state.pages,
            )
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
        preloadNextJob?.cancel()
        prefetchJob?.cancel()
        onBackground()
        bitmapCache.clear()
    }
}
