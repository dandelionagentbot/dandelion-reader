package app.dandelion.reader.ui

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.*
import app.dandelion.reader.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class MangaDestination(val label: String) {
    LIBRARY("Library"),
    UPDATES("Updates"),
    BROWSE("Browse"),
    DOWNLOADS("Downloads"),
}

enum class ChapterFilterMode(val label: String) {
    ALL("All"),
    UNREAD("Unread"),
    DOWNLOADED("Downloaded"),
    BOOKMARKED("Bookmarked"),
}

data class MangaLibraryUi(
    val visibleCategories: List<MangaCategoryEntity> = emptyList(),
    val allCategories: List<MangaCategoryEntity> = emptyList(),
    val selectedCategoryId: Int? = null,
    val showAllShelf: Boolean = true,
    val series: List<MangaSeriesWithCategories> = emptyList(),
    val allLibraryCount: Int = 0,
    val countByCategory: Map<Int, Int> = emptyMap(),
    val continueReading: MangaSeriesEntity? = null,
    val availableSources: List<String> = emptyList(),
    val filter: MangaLibraryFilter = MangaLibraryFilter(),
    val gridColumns: Int = 3,
    val pendingSyncCount: Int = 0,
    val online: Boolean = true,
    val downloadedChaptersCount: Int = 0,
    val downloadedBytes: Long = 0L,
)

data class SourceBrowseState(
    val source: RemoteMangaSource,
    val mode: SourceFetchType = SourceFetchType.POPULAR,
    val query: String = "",
    val page: Int = 1,
    val hasNextPage: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val items: List<RemoteMangaSeries> = emptyList(),
)

data class GlobalSearchSourceResult(
    val source: RemoteMangaSource,
    val loading: Boolean = true,
    val items: List<RemoteMangaSeries> = emptyList(),
    val error: String? = null,
)

data class MangaDetailUi(
    val series: MangaSeriesEntity? = null,
    val chapters: List<MangaChapterEntity> = emptyList(),
    val categoryIds: Set<Int> = emptySet(),
    val loading: Boolean = false,
    val error: String? = null,
    val reverseSort: Boolean = false,
    val chapterFilter: ChapterFilterMode = ChapterFilterMode.ALL,
)

@OptIn(ExperimentalCoroutinesApi::class)
class MangaViewModel(
    application: Application,
    private val saved: SavedStateHandle,
) : AndroidViewModel(application) {
    private val app = application as DandelionApplication
    val repository = app.mangaRepository
    val connection = app.suwayomiConnections.connection
    val servers = app.suwayomiConnections.servers
    val sync = repository.sync
    val downloadProgress = repository.downloadProgress
    val preferences = app.preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())

    val connectionBusy = MutableStateFlow(false)
    val connectionError = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)
    val openChapter = MutableStateFlow<Pair<String, String>?>(null) // seriesId to chapterId

    val editingConnection = saved.getStateFlow("mangaEditingConnection", false)
    val addingServer = saved.getStateFlow("mangaAddingServer", false)
    val destination: StateFlow<MangaDestination> = saved.getStateFlow("mangaDestination", MangaDestination.LIBRARY.name)
        .map { runCatching { MangaDestination.valueOf(it) }.getOrDefault(MangaDestination.LIBRARY) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, MangaDestination.LIBRARY)

    // Library shelf & filter state
    private val selectedCategoryId = MutableStateFlow<Int?>(null)
    private val searchQuery = MutableStateFlow("")
    private val unreadOnly = MutableStateFlow(false)
    private val downloadedOnly = MutableStateFlow(false)
    private val bookmarkedOnly = MutableStateFlow(false)
    private val statusFilter = MutableStateFlow(MangaStatusFilter.ALL)
    private val sourceFilter = MutableStateFlow("")

    // Updates, Browse, and Detail state
    val updatesRefreshing = MutableStateFlow(false)
    val sources = MutableStateFlow<List<RemoteMangaSource>>(emptyList())
    val sourcesLoading = MutableStateFlow(false)
    val sourcesError = MutableStateFlow<String?>(null)
    val sourceBrowse = MutableStateFlow<SourceBrowseState?>(null)
    val globalSearchQuery = MutableStateFlow("")
    val globalSearchActive = MutableStateFlow(false)
    val globalSearchResults = MutableStateFlow<List<GlobalSearchSourceResult>>(emptyList())

    val activeDetailSeriesId = MutableStateFlow<String?>(null)
    private val detailLoading = MutableStateFlow(false)
    private val detailError = MutableStateFlow<String?>(null)
    private val detailReverseSort = MutableStateFlow(false)
    private val detailChapterFilter = MutableStateFlow(ChapterFilterMode.ALL)

    private var globalSearchJob: Job? = null
    private var sourceBrowseJob: Job? = null

    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    val online = MutableStateFlow(connectivity.activeNetwork != null)
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            online.value = true
            viewModelScope.launch { repository.flushPendingSync() }
        }
        override fun onLost(network: Network) {
            online.value = connectivity.activeNetwork != null
        }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            online.value = connectivity.activeNetwork != null
        }
    }

    private val categoriesFlow = connection.flatMapLatest { conn ->
        if (conn == null) flowOf(emptyList()) else repository.dao.observeCategories(conn.id)
    }
    private val seriesFlow = connection.flatMapLatest { conn ->
        if (conn == null) flowOf(emptyList()) else repository.dao.observeLibrarySeries(conn.id)
    }
    private val crossRefsFlow = connection.flatMapLatest { conn ->
        if (conn == null) flowOf(emptyList()) else repository.dao.observeCategoryCrossRefs(conn.id)
    }
    private val bookmarkedSeriesIdsFlow = connection.flatMapLatest { conn ->
        if (conn == null) flowOf(emptyList()) else repository.dao.observeBookmarkedSeriesIds(conn.id)
    }
    private val pendingSyncCountFlow = connection.flatMapLatest { conn ->
        if (conn == null) flowOf(0) else repository.dao.observePendingSyncCount(conn.id)
    }

    val updates: StateFlow<List<MangaChapterWithSeries>> = connection.flatMapLatest { conn ->
        if (conn == null) flowOf(emptyList()) else repository.dao.observeRecentUpdates(conn.id, limit = 150)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloads: StateFlow<List<MangaChapterWithSeries>> = connection.flatMapLatest { conn ->
        if (conn == null) flowOf(emptyList()) else repository.dao.observeDownloadedAndQueuedChapters(conn.id)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val filterFlow = combine(
        selectedCategoryId,
        searchQuery,
        unreadOnly,
        downloadedOnly,
        bookmarkedOnly,
    ) { catId, q, unread, dl, bm ->
        MangaLibraryFilter(
            categoryId = catId,
            query = q,
            unreadOnly = unread,
            downloadedOnly = dl,
            bookmarkedOnly = bm,
        )
    }.combine(combine(statusFilter, sourceFilter, preferences) { st, src, prefs -> Triple(st, src, prefs) }) { base, (st, src, prefs) ->
        base.copy(
            status = st,
            sourceName = src,
            sort = prefs.mangaSort,
            ascending = prefs.mangaSortAscending,
        )
    }

    private data class LibraryDataBundle(
        val categories: List<MangaCategoryEntity>,
        val series: List<MangaSeriesEntity>,
        val crossRefs: List<MangaCategoryCrossRef>,
        val bookmarkedIds: Set<String>,
        val pendingSync: Int,
    )

    private val dataBundleFlow = combine(
        categoriesFlow,
        seriesFlow,
        crossRefsFlow,
        bookmarkedSeriesIdsFlow,
        pendingSyncCountFlow,
    ) { cats, series, refs, bookmarked, pending ->
        LibraryDataBundle(cats, series, refs, bookmarked.toSet(), pending)
    }

    val libraryUi: StateFlow<MangaLibraryUi> = combine(
        dataBundleFlow,
        filterFlow,
        preferences,
        online,
        downloads,
    ) { bundle, rawFilter, prefs, isOnline, dlList ->
        val visibleCats = bundle.categories.filter { !it.hidden }
        val effectiveCategoryId = when {
            rawFilter.categoryId != null && visibleCats.any { it.id == rawFilter.categoryId } -> rawFilter.categoryId
            prefs.mangaShowAllShelf -> null
            else -> visibleCats.firstOrNull()?.id
        }
        val effectiveFilter = rawFilter.copy(categoryId = effectiveCategoryId)

        val refsBySeries = HashMap<String, MutableSet<Int>>()
        val countByCat = HashMap<Int, Int>()
        for (ref in bundle.crossRefs) {
            refsBySeries.getOrPut(ref.seriesId) { HashSet() }.add(ref.categoryId)
        }
        val items = bundle.series.map { s ->
            val cats = refsBySeries[s.id].orEmpty()
            for (c in cats) countByCat[c] = (countByCat[c] ?: 0) + 1
            MangaSeriesWithCategories(
                series = s,
                categoryIds = cats,
                hasBookmarkedChapters = s.id in bundle.bookmarkedIds,
            )
        }
        val filtered = filterAndSortMangaLibrary(items, effectiveFilter)
        val shelfItems = if (effectiveCategoryId == null) items else items.filter { effectiveCategoryId in it.categoryIds }
        val continueReading = shelfItems
            .map { it.series }
            .filter { it.lastReadAt > 0L }
            .maxByOrNull { it.lastReadAt }
        val availableSources = bundle.series.map { it.sourceName }.filter { it.isNotBlank() }.distinct().sorted()
        val readyDownloads = dlList.filter { it.chapter.localState == MangaChapterEntity.READY }

        MangaLibraryUi(
            visibleCategories = visibleCats,
            allCategories = bundle.categories,
            selectedCategoryId = effectiveCategoryId,
            showAllShelf = prefs.mangaShowAllShelf,
            series = filtered,
            allLibraryCount = bundle.series.size,
            countByCategory = countByCat,
            continueReading = continueReading,
            availableSources = availableSources,
            filter = effectiveFilter,
            gridColumns = prefs.mangaGridColumns,
            pendingSyncCount = bundle.pendingSync,
            online = isOnline,
            downloadedChaptersCount = readyDownloads.size,
            downloadedBytes = readyDownloads.sumOf { it.chapter.localBytes.coerceAtLeast(0L) },
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MangaLibraryUi())

    val detailUi: StateFlow<MangaDetailUi> = activeDetailSeriesId.flatMapLatest { sid ->
        if (sid == null) {
            flowOf(MangaDetailUi())
        } else {
            combine(
                repository.dao.observeSeries(sid),
                repository.dao.observeChapters(sid),
                repository.dao.observeSeriesCategoryIds(sid),
                combine(detailLoading, detailError, detailReverseSort, detailChapterFilter) { l, e, rev, f ->
                    listOf(l, e, rev, f)
                },
            ) { series, chapters, catIds, meta ->
                val loading = meta[0] as Boolean
                val error = meta[1] as String?
                val reverse = meta[2] as Boolean
                val chFilter = meta[3] as ChapterFilterMode
                val filtered = chapters.filter { ch ->
                    when (chFilter) {
                        ChapterFilterMode.ALL -> true
                        ChapterFilterMode.UNREAD -> !ch.isRead
                        ChapterFilterMode.DOWNLOADED -> ch.isDownloaded
                        ChapterFilterMode.BOOKMARKED -> ch.isBookmarked
                    }
                }
                val sorted = if (reverse) filtered.asReversed() else filtered
                MangaDetailUi(
                    series = series,
                    chapters = sorted,
                    categoryIds = catIds.toSet(),
                    loading = loading,
                    error = error,
                    reverseSort = reverse,
                    chapterFilter = chFilter,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MangaDetailUi())

    init {
        runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }
        viewModelScope.launch {
            app.initialized.await()
            if (app.suwayomiConnections.unreadable) {
                connectionError.value = "Your saved Suwayomi connection could not be unlocked. Connect again."
            }
            onResume()
        }
    }

    fun onResume() {
        viewModelScope.launch {
            app.initialized.await()
            repository.reconcileDownloads()
            val current = connection.value ?: return@launch
            if (online.value) {
                repository.flushPendingSync()
                val prefs = app.preferences.values.first()
                if (prefs.mangaSyncKey != current.id || System.currentTimeMillis() - prefs.mangaLastSync > 15 * 60 * 1000) {
                    repository.refreshLibrary()
                }
            }
        }
    }

    fun destination(value: MangaDestination) {
        saved["mangaDestination"] = value.name
        if (value == MangaDestination.BROWSE && sources.value.isEmpty() && !sourcesLoading.value) {
            loadSources()
        }
        if (value == MangaDestination.UPDATES && updates.value.isEmpty() && !updatesRefreshing.value) {
            refreshUpdates()
        }
    }

    fun editConnection(value: Boolean) {
        saved["mangaEditingConnection"] = value
        if (value) saved["mangaAddingServer"] = false
        connectionError.value = null
    }

    fun addServer(value: Boolean) {
        saved["mangaAddingServer"] = value
        if (value) saved["mangaEditingConnection"] = false
        connectionError.value = null
    }

    fun connect(
        routes: List<RouteDraft>,
        authMode: SuwayomiAuthMode,
        username: String,
        password: String,
        bearerToken: String,
        existingId: String?,
        name: String,
    ) {
        if (connectionBusy.value) return
        viewModelScope.launch {
            connectionBusy.value = true
            connectionError.value = null
            try {
                repository.connect(routes, authMode, username, password, bearerToken, existingId, name)
                editConnection(false)
                addServer(false)
                selectedCategoryId.value = null
                sources.value = emptyList()
                sourceBrowse.value = null
                activeDetailSeriesId.value = null
                repository.refreshLibrary()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connectionError.value = LibraryRepository.userMessage(e)
            } finally {
                connectionBusy.value = false
            }
        }
    }

    fun selectServer(serverId: String) {
        if (connection.value?.id == serverId) return
        viewModelScope.launch {
            repository.selectServer(serverId)
            selectedCategoryId.value = null
            sources.value = emptyList()
            sourceBrowse.value = null
            activeDetailSeriesId.value = null
            onResume()
        }
    }

    fun removeServer(serverId: String) {
        viewModelScope.launch {
            try {
                repository.removeServer(serverId)
                editConnection(false)
                addServer(false)
                sources.value = emptyList()
                sourceBrowse.value = null
                activeDetailSeriesId.value = null
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun selectCategory(categoryId: Int?) { selectedCategoryId.value = categoryId }
    fun search(text: String) { searchQuery.value = text }
    fun setUnreadOnly(value: Boolean) { unreadOnly.value = value }
    fun setDownloadedOnly(value: Boolean) { downloadedOnly.value = value }
    fun setBookmarkedOnly(value: Boolean) { bookmarkedOnly.value = value }
    fun setStatusFilter(value: MangaStatusFilter) { statusFilter.value = value }
    fun setSourceFilter(value: String) { sourceFilter.value = value }
    fun clearFilters() {
        unreadOnly.value = false
        downloadedOnly.value = false
        bookmarkedOnly.value = false
        statusFilter.value = MangaStatusFilter.ALL
        sourceFilter.value = ""
    }

    fun setGridColumns(columns: Int) { viewModelScope.launch { app.preferences.mangaGridColumns(columns) } }
    fun setSort(sort: MangaSort, ascending: Boolean) { viewModelScope.launch { app.preferences.mangaSort(sort, ascending) } }
    fun setShowAllShelf(show: Boolean) { viewModelScope.launch { app.preferences.mangaShowAllShelf(show) } }
    fun setCategoryHidden(categoryId: Int, hidden: Boolean) { viewModelScope.launch { repository.setCategoryHidden(categoryId, hidden) } }
    fun setIncognito(enabled: Boolean) { viewModelScope.launch { app.preferences.mangaIncognito(enabled) } }
    fun setDefaultReaderMode(mode: MangaReaderMode) { viewModelScope.launch { app.preferences.mangaReaderMode(mode) } }

    fun triggerServerLibraryUpdate(categoryId: Int? = null) {
        viewModelScope.launch {
            try {
                repository.triggerServerLibraryUpdate(categoryId)
                message.value = "Library update requested on Suwayomi"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun refreshUpdates(triggerServerUpdate: Boolean = false) {
        if (updatesRefreshing.value) return
        viewModelScope.launch {
            updatesRefreshing.value = true
            try {
                if (triggerServerUpdate) {
                    repository.triggerServerLibraryUpdate(null)
                }
                repository.refreshUpdates()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            } finally {
                updatesRefreshing.value = false
            }
        }
    }

    fun loadSources() {
        if (sourcesLoading.value) return
        viewModelScope.launch {
            sourcesLoading.value = true
            sourcesError.value = null
            try {
                sources.value = repository.fetchSources().sortedBy { it.displayName.lowercase() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                sourcesError.value = LibraryRepository.userMessage(e)
            } finally {
                sourcesLoading.value = false
            }
        }
    }

    fun togglePinSource(sourceId: String) {
        viewModelScope.launch { app.preferences.togglePinnedSource(sourceId) }
    }

    fun openSource(source: RemoteMangaSource) {
        sourceBrowse.value = SourceBrowseState(source = source, mode = SourceFetchType.POPULAR, loading = true)
        fetchSourcePage(source, SourceFetchType.POPULAR, page = 1, query = "", append = false)
    }

    fun closeSource() {
        sourceBrowseJob?.cancel()
        sourceBrowse.value = null
    }

    fun switchSourceMode(mode: SourceFetchType, query: String = "") {
        val current = sourceBrowse.value ?: return
        sourceBrowse.value = current.copy(mode = mode, query = query, page = 1, items = emptyList(), loading = true, error = null)
        fetchSourcePage(current.source, mode, page = 1, query = query, append = false)
    }

    fun loadMoreSourcePage() {
        val current = sourceBrowse.value ?: return
        if (current.loading || !current.hasNextPage) return
        val nextPage = current.page + 1
        sourceBrowse.value = current.copy(loading = true, error = null)
        fetchSourcePage(current.source, current.mode, page = nextPage, query = current.query, append = true)
    }

    private fun fetchSourcePage(
        source: RemoteMangaSource,
        mode: SourceFetchType,
        page: Int,
        query: String,
        append: Boolean,
    ) {
        sourceBrowseJob?.cancel()
        sourceBrowseJob = viewModelScope.launch {
            try {
                val res = repository.fetchSourceManga(
                    sourceId = source.id,
                    type = mode,
                    page = page,
                    query = if (mode == SourceFetchType.SEARCH) query else null,
                )
                sourceBrowse.update { state ->
                    if (state?.source?.id != source.id) return@update state
                    val merged = if (append) (state.items + res.mangas).distinctBy { it.remoteId } else res.mangas
                    state.copy(
                        page = page,
                        hasNextPage = res.hasNextPage,
                        loading = false,
                        error = null,
                        items = merged,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sourceBrowse.update { state ->
                    if (state?.source?.id != source.id) return@update state
                    state.copy(loading = false, error = LibraryRepository.userMessage(e))
                }
            }
        }
    }

    fun runGlobalSearch(query: String) {
        val trimmed = query.trim()
        globalSearchQuery.value = trimmed
        if (trimmed.isBlank()) {
            clearGlobalSearch()
            return
        }
        globalSearchActive.value = true
        globalSearchJob?.cancel()
        globalSearchJob = viewModelScope.launch {
            if (sources.value.isEmpty()) {
                runCatching { sources.value = repository.fetchSources().sortedBy { it.displayName.lowercase() } }
            }
            val pinned = preferences.value.mangaPinnedSources
            val targetSources = (sources.value.filter { it.id in pinned } + sources.value.filter { it.id !in pinned }).take(12)
            globalSearchResults.value = targetSources.map { GlobalSearchSourceResult(source = it, loading = true) }
            coroutineScope {
                for (source in targetSources) {
                    launch {
                        val res = runCatching {
                            repository.fetchSourceManga(source.id, SourceFetchType.SEARCH, page = 1, query = trimmed)
                        }
                        globalSearchResults.update { list ->
                            list.map { item ->
                                if (item.source.id != source.id) item
                                else res.fold(
                                    onSuccess = { item.copy(loading = false, items = it.mangas, error = null) },
                                    onFailure = { item.copy(loading = false, error = LibraryRepository.userMessage(it)) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun clearGlobalSearch() {
        globalSearchJob?.cancel()
        globalSearchQuery.value = ""
        globalSearchActive.value = false
        globalSearchResults.value = emptyList()
    }

    // Series detail workflows
    fun openSeriesDetail(seriesId: String) {
        activeDetailSeriesId.value = seriesId
        detailReverseSort.value = false
        detailChapterFilter.value = ChapterFilterMode.ALL
        detailError.value = null
        refreshActiveSeriesDetail(refreshOnline = false)
    }

    fun openRemoteSeriesDetail(remote: RemoteMangaSeries) {
        viewModelScope.launch {
            try {
                val savedEntity = repository.ensureRemoteSeriesSaved(remote)
                openSeriesDetail(savedEntity.id)
                refreshActiveSeriesDetail(refreshOnline = true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun closeSeriesDetail() {
        activeDetailSeriesId.value = null
    }

    fun refreshActiveSeriesDetail(refreshOnline: Boolean = true) {
        val sid = activeDetailSeriesId.value ?: return
        viewModelScope.launch {
            detailLoading.value = true
            detailError.value = null
            try {
                repository.refreshSeriesDetail(sid, refreshOnline = refreshOnline)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                detailError.value = LibraryRepository.userMessage(e)
            } finally {
                detailLoading.value = false
            }
        }
    }

    fun toggleDetailReverseSort() { detailReverseSort.value = !detailReverseSort.value }
    fun setDetailChapterFilter(mode: ChapterFilterMode) { detailChapterFilter.value = mode }

    fun toggleSeriesInLibrary(seriesId: String, currentlyInLibrary: Boolean, defaultCategoryIds: Set<Int>) {
        viewModelScope.launch {
            try {
                repository.setSeriesInLibrary(seriesId, !currentlyInLibrary, if (!currentlyInLibrary) defaultCategoryIds else null)
                message.value = if (!currentlyInLibrary) "Added to library" else "Removed from library"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun updateSeriesCategories(seriesId: String, categoryIds: Set<Int>) {
        viewModelScope.launch {
            try {
                repository.updateSeriesCategories(seriesId, categoryIds)
                message.value = "Shelves updated"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun resumeSeries(seriesId: String) {
        viewModelScope.launch {
            var chapters = withContext(Dispatchers.IO) {
                repository.dao.chapters(seriesId).sortedWith(compareBy<MangaChapterEntity> { it.chapterNumber }.thenBy { it.remoteId })
            }
            if (chapters.isEmpty()) {
                runCatching { repository.refreshSeriesDetail(seriesId, refreshOnline = false) }
                chapters = withContext(Dispatchers.IO) {
                    repository.dao.chapters(seriesId).sortedWith(compareBy<MangaChapterEntity> { it.chapterNumber }.thenBy { it.remoteId })
                }
            }
            val next = chapters.firstOrNull { !it.isRead } ?: chapters.lastOrNull()
            if (next != null) {
                openChapter.value = seriesId to next.id
            } else {
                openSeriesDetail(seriesId)
            }
        }
    }

    fun openChapterInReader(seriesId: String, chapterId: String) {
        openChapter.value = seriesId to chapterId
    }

    fun markChaptersRead(seriesId: String, chapterIds: List<String>, isRead: Boolean) {
        viewModelScope.launch {
            repository.batchUpdateChapters(seriesId, chapterIds, isRead = isRead)
        }
    }

    fun markPreviousChaptersRead(seriesId: String, targetChapter: MangaChapterEntity) {
        viewModelScope.launch {
            val all = withContext(Dispatchers.IO) {
                repository.dao.chapters(seriesId).sortedWith(compareBy<MangaChapterEntity> { it.chapterNumber }.thenBy { it.remoteId })
            }
            val idx = all.indexOfFirst { it.id == targetChapter.id }
            if (idx > 0) {
                val previousIds = all.subList(0, idx).filter { !it.isRead }.map { it.id }
                if (previousIds.isNotEmpty()) {
                    repository.batchUpdateChapters(seriesId, previousIds, isRead = true)
                    message.value = "Marked ${previousIds.size} previous chapters as read"
                }
            }
        }
    }

    fun toggleChaptersBookmarked(seriesId: String, chapterIds: List<String>, bookmarked: Boolean) {
        viewModelScope.launch {
            repository.batchUpdateChapters(seriesId, chapterIds, isBookmarked = bookmarked)
        }
    }

    fun downloadChapter(chapterId: String) {
        viewModelScope.launch {
            try { repository.enqueueChapterDownload(chapterId) }
            catch (e: Exception) { if (e is CancellationException) throw e; message.value = LibraryRepository.userMessage(e) }
        }
    }

    fun downloadChapters(chapterIds: List<String>) {
        if (chapterIds.isEmpty()) return
        viewModelScope.launch {
            try {
                repository.enqueueChaptersDownload(chapterIds)
                message.value = "Queued ${chapterIds.size} chapter${if (chapterIds.size == 1) "" else "s"} for download"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun downloadNextUnread(seriesId: String, limit: Int?) {
        viewModelScope.launch {
            val unreadAsc = withContext(Dispatchers.IO) {
                repository.dao.chapters(seriesId)
                    .sortedWith(compareBy<MangaChapterEntity> { it.chapterNumber }.thenBy { it.remoteId })
                    .filter { !it.isRead && !it.isDownloaded && !it.isDownloadActive }
            }
            val chosen = if (limit != null) unreadAsc.take(limit) else unreadAsc
            if (chosen.isEmpty()) {
                message.value = "No unread chapters left to download"
            } else {
                downloadChapters(chosen.map { it.id })
            }
        }
    }

    fun cancelChapterDownload(chapterId: String) {
        viewModelScope.launch { repository.cancelChapterDownload(chapterId) }
    }

    fun cancelAllDownloads() {
        viewModelScope.launch {
            repository.cancelAllActiveDownloads()
            message.value = "Cancelled active downloads"
        }
    }

    fun deleteChapterDownload(chapterId: String) {
        viewModelScope.launch { repository.deleteChapterDownload(chapterId) }
    }

    fun deleteChaptersDownloads(chapterIds: List<String>) {
        viewModelScope.launch {
            for (id in chapterIds) repository.deleteChapterDownload(id)
        }
    }

    fun deleteSeriesDownloads(seriesId: String) {
        viewModelScope.launch {
            repository.deleteSeriesDownloads(seriesId)
            message.value = "Removed downloaded chapters"
        }
    }

    override fun onCleared() {
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
    }
}
