package app.dandelion.reader.reader

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class MangaPageEntry(
    val index: Int,
    val remoteUrl: String? = null,
    val file: File? = null,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val isReady: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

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
    private var predecodeJob: Job? = null
    private var progressSyncJob: Job? = null
    private val pageFetchJobs = ConcurrentHashMap<String, Job>()
    private val preloadSemaphore = Semaphore(4)
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val decodeDispatcher = Dispatchers.Default.limitedParallelism(2)
    @Volatile private var webtoonTargetWidthPx: Int = application.resources.displayMetrics.widthPixels.coerceAtLeast(360)
    private val sessionFlushMutex = Mutex()
    private var unregisterMemoryListener: (() -> Unit)? = null

    // Reading session tracking (shared with reading_sessions table; skipped when Incognito is on).
    @Volatile private var sessionRowId: Long = 0L
    private var lastFlushedDurationMs: Long = -1L
    private var lastFlushedPagesCount: Int = -1
    private var sessionWallStart: Long = 0L
    private var activeStartElapsed: Long = 0L
    private var accumulatedActiveMs: Long = 0L
    private var sessionStartPage: Int = -1
    private var sessionLastPage: Int = -1
    private val visitedPages = HashSet<String>()
    private val completedInSession = HashSet<String>()

    init {
        unregisterMemoryListener = app.registerMemoryTrimListener { level ->
            @Suppress("DEPRECATION")
            when {
                level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                    level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                    bitmapCache.trimToFraction(0.25f)
                    MangaImageTiling.clearDecoderPool()
                    repo.pruneBrowseThumbCache()
                }
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                    bitmapCache.trimToFraction(0.5f)
                }
            }
        }
        viewModelScope.launch {
            app.initialized.await()
            initializeReader()
        }
    }

    private suspend fun initializeReader() = coroutineScope {
        val seriesDeferred = async(Dispatchers.IO) { repo.dao.series(seriesId) }
        val prefsDeferred = async(Dispatchers.IO) { app.preferences.values.first() }
        val chaptersDeferred = async(Dispatchers.IO) {
            sortMangaChaptersAscending(repo.dao.chapters(seriesId))
        }
        val series = seriesDeferred.await()
        if (series == null) {
            prefsDeferred.cancel()
            chaptersDeferred.cancel()
            mutableState.value = mutableState.value.copy(
                loadingChapter = false,
                error = "This manga could not be found in your library.",
            )
            return@coroutineScope
        }
        val categoriesDeferred = async(Dispatchers.IO) {
            val ids = repo.dao.seriesCategoryIds(seriesId).toSet()
            repo.dao.categories(series.serverId).filter { it.id in ids }.map { it.name }
        }
        val prefs = prefsDeferred.await()
        val categories = categoriesDeferred.await()
        val effectiveMode = series.readerModeOverride
            ?: defaultMangaReaderModeForShelves(categories, fallback = prefs.mangaReaderMode)

        var chaptersAsc = chaptersDeferred.await()
        if (chaptersAsc.isEmpty()) {
            runCatching { repo.refreshSeriesDetail(seriesId, refreshOnline = false) }
            chaptersAsc = withContext(Dispatchers.IO) {
                sortMangaChaptersAscending(repo.dao.chapters(seriesId))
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
            return@coroutineScope
        }

        mutableState.value = mutableState.value.copy(
            series = series,
            chapters = chaptersAsc,
            readerMode = effectiveMode,
        )
        loadChapter(targetChapter.id, startPageOverride = null)
    }

    fun setWebtoonTargetWidthPx(widthPx: Int) {
        val clamped = widthPx.coerceAtLeast(360)
        if (webtoonTargetWidthPx != clamped) {
            webtoonTargetWidthPx = clamped
        }
    }

    private fun cancelAllPageFetchJobs() {
        val keys = pageFetchJobs.keys.toList()
        for (k in keys) {
            pageFetchJobs.remove(k)?.cancel()
        }
    }

    fun loadChapter(chapterId: String, startPageOverride: Int? = 0, startAtEnd: Boolean = false) {
        loadJob?.cancel()
        preloadNextJob?.cancel()
        predecodeJob?.cancel()
        cancelAllPageFetchJobs()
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

                // If the starting page is already on disk (downloaded or cached), warm its bitmap
                // briefly so Frame 1 renders crisp artwork with zero spinner flash.
                block.pages.getOrNull(startPage)?.takeIf { it.isReady }?.let { firstReady ->
                    withTimeoutOrNull(65L) {
                        withContext(decodeDispatcher) { predecodeEntry(chapter.id, firstReady) }
                    }
                }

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
                schedulePredecodeAround(chapter.id, startPage, startPage)
                if (block.pages.size <= 6 && nextChapter != null) {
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
            is MangaPageSource.Local -> withContext(Dispatchers.IO) {
                measureLocalFilesFast(source.files)
            }
            is MangaPageSource.Remote -> withContext(Dispatchers.IO) {
                hydrateRemoteEntriesFromDiskCache(chapter.id, source.urls)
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

    private suspend fun measureLocalFilesFast(files: List<File>): List<MangaPageEntry> {
        if (files.size <= 12) {
            return files.mapIndexed { idx, file ->
                val dims = MangaImageTiling.measureImage(file)
                MangaPageEntry(
                    index = idx,
                    file = file,
                    widthPx = dims?.first ?: 0,
                    heightPx = dims?.second ?: 0,
                    isReady = dims != null || (file.isFile && file.length() > 0L),
                )
            }
        }
        val out = arrayOfNulls<MangaPageEntry>(files.size)
        val chunkSize = (files.size + 3) / 4
        coroutineScope {
            var start = 0
            while (start < files.size) {
                val from = start
                val to = (start + chunkSize).coerceAtMost(files.size)
                launch(Dispatchers.IO) {
                    for (idx in from until to) {
                        val file = files[idx]
                        val dims = MangaImageTiling.measureImage(file)
                        out[idx] = MangaPageEntry(
                            index = idx,
                            file = file,
                            widthPx = dims?.first ?: 0,
                            heightPx = dims?.second ?: 0,
                            isReady = dims != null || (file.isFile && file.length() > 0L),
                        )
                    }
                }
                start = to
            }
        }
        return out.map { it!! }
    }

    private suspend fun hydrateRemoteEntriesFromDiskCache(chapterId: String, urls: List<String>): List<MangaPageEntry> {
        if (urls.size <= 16) {
            return urls.mapIndexed { idx, url ->
                val cached = repo.cachedRemotePage(chapterId, idx)
                if (cached != null) {
                    val dims = MangaImageTiling.measureImage(cached)
                    MangaPageEntry(
                        index = idx,
                        remoteUrl = url,
                        file = cached,
                        widthPx = dims?.first ?: 0,
                        heightPx = dims?.second ?: 0,
                        isReady = true,
                        loading = false,
                    )
                } else {
                    MangaPageEntry(index = idx, remoteUrl = url, isReady = false, loading = false)
                }
            }
        }
        val out = arrayOfNulls<MangaPageEntry>(urls.size)
        val chunkSize = (urls.size + 3) / 4
        coroutineScope {
            var start = 0
            while (start < urls.size) {
                val from = start
                val to = (start + chunkSize).coerceAtMost(urls.size)
                launch(Dispatchers.IO) {
                    for (idx in from until to) {
                        val url = urls[idx]
                        val cached = repo.cachedRemotePage(chapterId, idx)
                        out[idx] = if (cached != null) {
                            val dims = MangaImageTiling.measureImage(cached)
                            MangaPageEntry(
                                index = idx,
                                remoteUrl = url,
                                file = cached,
                                widthPx = dims?.first ?: 0,
                                heightPx = dims?.second ?: 0,
                                isReady = true,
                                loading = false,
                            )
                        } else {
                            MangaPageEntry(index = idx, remoteUrl = url, isReady = false, loading = false)
                        }
                    }
                }
                start = to
            }
        }
        return out.map { it!! }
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
                if (block.pages.isNotEmpty()) {
                    if (!block.offline) {
                        // Warm up the first pages of the newly appended chapter so crossing is instant.
                        val warmCount = preferences.value.mangaPreloadPages.coerceIn(2, 5).coerceAtMost(block.pages.size)
                        for (idx in 0 until warmCount) {
                            val entry = block.pages[idx]
                            if (!entry.isReady) {
                                launchPageFetch(block.chapter.id, idx, highPriority = false)
                            } else if (idx == 0) {
                                viewModelScope.launch(decodeDispatcher) { predecodeEntry(block.chapter.id, entry) }
                            }
                        }
                    } else {
                        // Pre-decode first 2 pages of offline next chapter into bitmap cache.
                        viewModelScope.launch(decodeDispatcher) {
                            for (idx in 0 until minOf(2, block.pages.size)) {
                                predecodeEntry(block.chapter.id, block.pages[idx])
                            }
                        }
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
            // Only mark the current chapter completed if the reader actually reached the end of it.
            val lastPageIdx = (current.pages.size - 1).coerceAtLeast(0)
            if (current.pages.isNotEmpty() && current.currentPage >= lastPageIdx) {
                markChapterCompletedIfNeeded(current.currentChapter, lastPageIdx)
            }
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
        val st = mutableState.value
        if (st.series == null || st.chapters.isEmpty()) {
            viewModelScope.launch {
                mutableState.update { it.copy(loadingChapter = true, error = null) }
                initializeReader()
            }
            return
        }
        val id = st.currentChapter?.id ?: initialChapterId
        val startOverride = if (st.pages.isEmpty()) null else st.currentPage
        loadChapter(id, startPageOverride = startOverride)
    }

    fun retryPage(chapterId: String, pageIndex: Int) {
        viewModelScope.launch { fetchSinglePage(chapterId, pageIndex, forceRefreshUrls = true) }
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
            // Preserve loadedChapters reference identity when only lastPageRead/lastReadAt changed so
            // Webtoon/Paged canvases don't rebuild rowItems/slots or restart scroll collectors on every turn.
            val existingBlock = st.loadedChapters.firstOrNull { it.chapter.id == updatedChapter.id }
            val blockMetaChanged = !incognito && existingBlock != null && (
                existingBlock.chapter.isRead != updatedChapter.isRead ||
                    existingBlock.chapter.isBookmarked != updatedChapter.isBookmarked
                )
            val updatedBlocks = if (blockMetaChanged) {
                st.loadedChapters.map { if (it.chapter.id == updatedChapter.id) it.copy(chapter = updatedChapter) else it }
            } else st.loadedChapters
            val activeBlock = updatedBlocks.firstOrNull { it.chapter.id == updatedChapter.id }
            st.copy(
                chapters = updatedChapters,
                loadedChapters = updatedBlocks,
                initialFocusChapterId = updatedChapter.id,
                initialFocusPage = clamped,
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
        schedulePredecodeAround(chapter.id, clamped, clampedEnd)

        // Seamless preloading: when approaching the end of the last loaded chapter, queue the next chapter early.
        val lastLoaded = mutableState.value.loadedChapters.lastOrNull()
        if (lastLoaded != null && lastLoaded.chapter.id == chapterId) {
            val pagesRemaining = (total - 1) - clampedEnd
            val triggerWindow = maxOf(5, preferences.value.mangaPreloadPages)
            if (pagesRemaining <= triggerWindow && mutableState.value.streamNextChapter != null) {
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
        val cur = mutableState.value
        if (cur.readerMode == mode) return
        mutableState.value = cur.copy(
            readerMode = mode,
            initialFocusChapterId = cur.currentChapter?.id ?: cur.initialFocusChapterId,
            initialFocusPage = cur.currentPage,
        )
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
    fun setDoublePageRtl(enabled: Boolean) { viewModelScope.launch { app.preferences.mangaDoublePageRtl(enabled) } }
    fun setIncognito(enabled: Boolean) { viewModelScope.launch { app.preferences.mangaIncognito(enabled) } }

    fun ensurePagesLoadedAround(chapterId: String, startIndex: Int, endIndex: Int = startIndex) {
        val preload = preferences.value.mangaPreloadPages.coerceIn(1, 8)
        val block = mutableState.value.loadedChapters.firstOrNull { it.chapter.id == chapterId } ?: return
        val pages = block.pages
        if (pages.isEmpty()) return
        val lo = startIndex.coerceIn(0, pages.lastIndex)
        val hi = endIndex.coerceIn(lo, pages.lastIndex)

        // Visible pages + immediate next page get unthrottled top priority; lookahead uses bounded concurrency.
        val highPrioritySet = HashSet<Int>((hi - lo) + 2)
        for (idx in lo..hi) highPrioritySet += idx
        if (hi + 1 in pages.indices) highPrioritySet += (hi + 1)

        val keepSet = HashSet<String>(preload + (hi - lo) + 6)
        val order = buildList {
            for (idx in lo..hi) add(idx)
            for (offset in 1..preload) {
                if (hi + offset in pages.indices) add(hi + offset)
            }
            if (lo - 1 in pages.indices) add(lo - 1)
        }.distinct()
        for (idx in order) keepSet += "$chapterId:$idx"

        val loaded = mutableState.value.loadedChapters
        val blockIdx = loaded.indexOfFirst { it.chapter.id == chapterId }
        val nextBlock = if (blockIdx >= 0 && blockIdx < loaded.lastIndex) loaded[blockIdx + 1] else null
        val nextWarmIndices = if (nextBlock != null && !nextBlock.offline && hi >= (pages.size - preload - 2).coerceAtLeast(0)) {
            val warm = preload.coerceIn(2, 4).coerceAtMost(nextBlock.pages.size)
            (0 until warm).toList().also { list -> list.forEach { keepSet += "${nextBlock.chapter.id}:$it" } }
        } else emptyList()

        // Cancel only stale fetch jobs far outside the active window; never cancel in-window fetches!
        val keepLo = (lo - 2).coerceAtLeast(0)
        val keepHi = (hi + preload + 2).coerceAtMost(pages.lastIndex)
        for ((key, job) in pageFetchJobs) {
            if (key in keepSet) continue
            val sameChapter = key.startsWith("$chapterId:")
            val idx = if (sameChapter) key.substringAfterLast(':').toIntOrNull() else null
            if (!sameChapter || idx == null || idx !in keepLo..keepHi) {
                if (pageFetchJobs.remove(key, job)) job.cancel()
            }
        }

        for (idx in order) {
            val entry = pages.getOrNull(idx) ?: continue
            if (!entry.isReady && !entry.loading && entry.remoteUrl != null) {
                launchPageFetch(chapterId, idx, highPriority = idx in highPrioritySet)
            }
        }
        if (nextBlock != null) {
            for (nextIdx in nextWarmIndices) {
                val entry = nextBlock.pages.getOrNull(nextIdx) ?: continue
                if (!entry.isReady && !entry.loading && entry.remoteUrl != null) {
                    launchPageFetch(nextBlock.chapter.id, nextIdx, highPriority = false)
                }
            }
        }
    }

    private fun launchPageFetch(chapterId: String, pageIndex: Int, highPriority: Boolean) {
        val jobKey = "$chapterId:$pageIndex"
        if (pageFetchJobs[jobKey]?.isActive == true) return
        val job = viewModelScope.launch(Dispatchers.IO) {
            try {
                if (highPriority) {
                    fetchSinglePage(chapterId, pageIndex)
                } else {
                    preloadSemaphore.withPermit {
                        fetchSinglePage(chapterId, pageIndex)
                    }
                }
            } finally {
                pageFetchJobs.remove(jobKey)
            }
        }
        val prev = pageFetchJobs.putIfAbsent(jobKey, job)
        if (prev != null && prev.isActive) {
            job.cancel()
        }
    }

    private fun schedulePredecodeAround(chapterId: String, startIndex: Int, endIndex: Int) {
        predecodeJob?.cancel()
        predecodeJob = viewModelScope.launch(decodeDispatcher) {
            val st = mutableState.value
            val block = st.loadedChapters.firstOrNull { it.chapter.id == chapterId } ?: return@launch
            val pages = block.pages
            if (pages.isEmpty()) return@launch
            val lo = startIndex.coerceIn(0, pages.lastIndex)
            val hi = endIndex.coerceIn(lo, pages.lastIndex)
            val order = buildList {
                for (idx in lo..hi) add(idx)
                for (offset in 1..3) {
                    if (hi + offset in pages.indices) add(hi + offset)
                }
                if (lo - 1 in pages.indices) add(lo - 1)
            }.distinct()
            for (idx in order) {
                ensureActive()
                val entry = mutableState.value.loadedChapters
                    .firstOrNull { it.chapter.id == chapterId }
                    ?.pages
                    ?.getOrNull(idx)
                    ?: continue
                if (entry.isReady) {
                    predecodeEntry(chapterId, entry)
                }
            }
        }
    }

    private suspend fun predecodeEntry(chapterId: String, page: MangaPageEntry) {
        val file = page.file ?: return
        if (!page.isReady) return
        val mode = mutableState.value.readerMode
        val cropBorders = preferences.value.mangaCropBorders
        if (mode == MangaReaderMode.WEBTOON) {
            if (page.widthPx <= 0 || page.heightPx <= 0) return
            val targetW = webtoonTargetWidthPx
            val slices = MangaImageTiling.computeStripSlices(page.index, page.widthPx, page.heightPx)
            // Pre-decode up to the first 3 slices of tall strips immediately; remaining slices decode on demand.
            val count = minOf(slices.size, 3)
            for (i in 0 until count) {
                val slice = slices[i]
                val key = MangaBitmapCache.sliceKey(chapterId, slice.key, targetW, cropBorders)
                bitmapCache.getOrDecode(key, decodeDispatcher) {
                    MangaImageTiling.decodeSliceBitmap(file, slice, targetW, cropBorders)
                }
            }
        } else {
            val key = MangaBitmapCache.pageKey(chapterId, page.index, cropBorders)
            bitmapCache.getOrDecode(key, decodeDispatcher) {
                MangaImageTiling.decodePageBitmap(
                    file = file,
                    maxSidePx = 2400,
                    cropBorders = cropBorders,
                    knownWidthPx = page.widthPx,
                    knownHeightPx = page.heightPx,
                )
            }
        }
    }

    private suspend fun fetchSinglePage(chapterId: String, pageIndex: Int, forceRefreshUrls: Boolean = false) {
        val block = mutableState.value.loadedChapters.firstOrNull { it.chapter.id == chapterId } ?: return
        var entry = block.pages.getOrNull(pageIndex) ?: return
        if (entry.isReady || entry.loading) return

        updatePageEntry(chapterId, pageIndex) { it.copy(loading = true, error = null) }
        try {
            var url = entry.remoteUrl
            if (forceRefreshUrls || url == null) {
                val refreshed = runCatching { repo.resolveChapterPages(block.chapter, forceRefresh = true) }.getOrNull()
                if (refreshed is MangaPageSource.Remote && pageIndex in refreshed.urls.indices) {
                    val freshUrls = refreshed.urls
                    mutableState.update { st ->
                        val updatedBlocks = st.loadedChapters.map { blk ->
                            if (blk.chapter.id != chapterId) blk
                            else blk.copy(
                                pages = blk.pages.mapIndexed { idx, p ->
                                    freshUrls.getOrNull(idx)?.let { p.copy(remoteUrl = it) } ?: p
                                },
                            )
                        }
                        st.copy(
                            loadedChapters = updatedBlocks,
                            pages = if (st.currentChapter?.id == chapterId) {
                                updatedBlocks.firstOrNull { it.chapter.id == chapterId }?.pages ?: st.pages
                            } else st.pages,
                        )
                    }
                    url = freshUrls[pageIndex]
                    entry = entry.copy(remoteUrl = url)
                }
            }
            val finalUrl = url ?: throw IllegalStateException("Page URL unavailable.")
            val file = repo.loadRemotePageToCache(chapterId, pageIndex, finalUrl)
            val dims = withContext(Dispatchers.IO) { MangaImageTiling.measureImage(file) }
            val readyEntry = entry.copy(
                file = file,
                widthPx = dims?.first ?: 0,
                heightPx = dims?.second ?: 0,
                isReady = true,
                loading = false,
                error = null,
            )
            // Pre-decode into bitmapCache before/alongside UI emission when near the current page so
            // Compose hits memory cache synchronously without a second decode-spinner frame.
            val st = mutableState.value
            val nearCurrent = st.currentChapter?.id == chapterId && pageIndex in (st.currentPage - 1)..(st.currentPage + 3)
            if (nearCurrent) {
                viewModelScope.launch(decodeDispatcher) { predecodeEntry(chapterId, readyEntry) }
            }
            updatePageEntry(chapterId, pageIndex) {
                it.copy(
                    file = file,
                    widthPx = readyEntry.widthPx,
                    heightPx = readyEntry.heightPx,
                    isReady = true,
                    loading = false,
                    error = null,
                )
            }
        } catch (e: CancellationException) {
            updatePageEntry(chapterId, pageIndex) { it.copy(loading = false) }
            throw e
        } catch (e: Exception) {
            if (e.message?.contains("HTTP 404") == true || e.message?.contains("HTTP 410") == true) {
                repo.invalidateChapterPageUrls(block.chapter)
            }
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
        app.applicationScope.launch {
            sessionFlushMutex.withLock {
                if (totalMs == lastFlushedDurationMs && pagesCount == lastFlushedPagesCount && sessionRowId != 0L) {
                    return@withLock
                }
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
                runCatching {
                    val savedId = repo.saveReadingSession(entry)
                    if (sessionRowId == 0L) sessionRowId = savedId
                    lastFlushedDurationMs = totalMs
                    lastFlushedPagesCount = pagesCount
                }
            }
        }
    }

    override fun onCleared() {
        unregisterMemoryListener?.invoke()
        unregisterMemoryListener = null
        loadJob?.cancel()
        preloadNextJob?.cancel()
        predecodeJob?.cancel()
        cancelAllPageFetchJobs()
        onBackground()
        bitmapCache.clear()
        MangaImageTiling.clearDecoderPool()
    }
}
