package app.dandelion.reader.ui

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.SharedLabels
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID
import app.dandelion.reader.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

enum class MangaDestination(val label: String) {
    LIBRARY("Library"),
    UPDATES("Updates"),
    BROWSE("Browse"),
    DOWNLOADS("Downloaded"),
}

enum class BrowseSection(val label: String) {
    SOURCES("Sources"),
    EXTENSIONS("Extensions"),
    MIGRATE("Migrate"),
}

enum class ChapterFilterMode(val label: String) {
    ALL("All"),
    UNREAD("Unread"),
    DOWNLOADED("Downloaded"),
    BOOKMARKED("Bookmarked"),
}

@Composable
@ReadOnlyComposable
fun MangaDestination.localizedLabel(): String = when (this) {
    MangaDestination.LIBRARY -> tr("Library", "Biblioteca", LocalAppLanguage.current)
    MangaDestination.UPDATES -> tr("Updates", "Novedades", LocalAppLanguage.current)
    MangaDestination.BROWSE -> tr("Browse", "Explorar", LocalAppLanguage.current)
    MangaDestination.DOWNLOADS -> tr("Downloaded", "Descargados", LocalAppLanguage.current)
}

@Composable
@ReadOnlyComposable
fun BrowseSection.localizedLabel(): String = when (this) {
    BrowseSection.SOURCES -> tr("Sources", "Fuentes", LocalAppLanguage.current)
    BrowseSection.EXTENSIONS -> tr("Extensions", "Extensiones", LocalAppLanguage.current)
    BrowseSection.MIGRATE -> tr("Migrate", "Migrar", LocalAppLanguage.current)
}

@Composable
@ReadOnlyComposable
fun ChapterFilterMode.localizedLabel(): String = when (this) {
    ChapterFilterMode.ALL -> tr("All", "Todos", LocalAppLanguage.current)
    ChapterFilterMode.UNREAD -> tr("Unread", "Sin leer", LocalAppLanguage.current)
    ChapterFilterMode.DOWNLOADED -> tr("Downloaded", "Descargados", LocalAppLanguage.current)
    ChapterFilterMode.BOOKMARKED -> tr("Bookmarked", "Marcados", LocalAppLanguage.current)
}

data class MangaLibraryUi(
    val visibleCategories: List<MangaCategoryEntity> = emptyList(),
    val allCategories: List<MangaCategoryEntity> = emptyList(),
    val selectedCategoryId: Int? = null,
    val showAllShelf: Boolean = true,
    val series: List<MangaSeriesWithCategories> = emptyList(),
    val allLibraryCount: Int = 0,
    val readingSeriesCount: Int = 0,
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
    val allChapters: List<MangaChapterEntity> = emptyList(),
    val categoryIds: Set<Int> = emptySet(),
    val loading: Boolean = false,
    val error: String? = null,
    val reverseSort: Boolean = false,
    val chapterFilter: ChapterFilterMode = ChapterFilterMode.ALL,
)

data class LocalEpubComicLaunch(
    val seriesId: String,
    val title: String,
    val author: String,
    val chapterId: String,
    val filePath: String,
)

data class MangaMigrationState(
    val sourceSeries: MangaSeriesEntity,
    val sourceChapterCount: Int = 0,
    val sourceReadCount: Int = 0,
    val query: String = sourceSeries.title,
    val searching: Boolean = false,
    val results: List<GlobalSearchSourceResult> = emptyList(),
    val selectedTarget: RemoteMangaSeries? = null,
    val previewLoading: Boolean = false,
    val preview: MigrationPreview? = null,
    val matchedReadCount: Int = 0,
    val previewError: String? = null,
    val migrating: Boolean = false,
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
    val serverUpdateStatus = repository.serverUpdateStatus
    val serverDownloadStatus = repository.serverDownloadStatus
    val downloadProgress = repository.downloadProgress
    val preferences = app.preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())
    val localMode: StateFlow<Boolean> = preferences
        .map { it.mangaLocalMode }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val localRepos = repository.localRepos
    val localComicFolders: StateFlow<List<LocalFolderEntity>> = repository.libraryDao
        .observeLocalFolders(LOCAL_FOLDER_SCOPE_MANGA)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val importingLocalComic = MutableStateFlow(false)
    val repoBusy = MutableStateFlow(false)
    val repoError = MutableStateFlow<String?>(null)
    val activeMangaScopeId: StateFlow<String?> = combine(localMode, connection) { isLocal, conn ->
        if (isLocal) LOCAL_MANGA_SERVER_ID else conn?.id
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LOCAL_MANGA_SERVER_ID)

    val connectionBusy = MutableStateFlow(false)
    val connectionError = MutableStateFlow<String?>(null)
    val connectionTestResult = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)
    val openChapter = MutableStateFlow<Pair<String, String>?>(null) // seriesId to chapterId
    val openEpubComic = MutableStateFlow<LocalEpubComicLaunch?>(null)

    val editingConnection = saved.getStateFlow("mangaEditingConnection", false)
    val addingServer = saved.getStateFlow("mangaAddingServer", false)
    val destination: StateFlow<MangaDestination> = saved.getStateFlow("mangaDestination", MangaDestination.LIBRARY.name)
        .map { runCatching { MangaDestination.valueOf(it) }.getOrDefault(MangaDestination.LIBRARY) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, MangaDestination.LIBRARY)
    val browseSection = MutableStateFlow(BrowseSection.SOURCES)

    // Library shelf & filter state (selectedCategoryId is persisted in Preferences)
    val searchState = TextFieldState(initialText = saved.get<String>("mangaSearchQuery") ?: "")
    private val searchQuery = MutableStateFlow(searchState.text.toString())
    private val unreadOnly = MutableStateFlow(false)
    private val downloadedOnly = MutableStateFlow(false)
    private val bookmarkedOnly = MutableStateFlow(false)
    private val statusFilter = MutableStateFlow(MangaStatusFilter.ALL)
    private val sourceFilter = MutableStateFlow("")

    // Updates, Browse, Extensions, Migration, and Detail state
    val updatesRefreshing = MutableStateFlow(false)
    val sources = MutableStateFlow<List<RemoteMangaSource>>(emptyList())
    val sourcesLoading = MutableStateFlow(false)
    val sourcesError = MutableStateFlow<String?>(null)
    val extensions = MutableStateFlow<List<RemoteMangaExtension>>(emptyList())
    val extensionsLoading = MutableStateFlow(false)
    val extensionsError = MutableStateFlow<String?>(null)
    val extensionBusyPkgs = MutableStateFlow<Set<String>>(emptySet())
    val sourceBrowse = MutableStateFlow<SourceBrowseState?>(null)
    val globalSearchQuery = MutableStateFlow("")
    val globalSearchActive = MutableStateFlow(false)
    val globalSearchResults = MutableStateFlow<List<GlobalSearchSourceResult>>(emptyList())
    val migrationState = MutableStateFlow<MangaMigrationState?>(null)

    val activeDetailSeriesId = MutableStateFlow<String?>(null)
    private val detailLoading = MutableStateFlow(false)
    val detailRefreshing: StateFlow<Boolean> = detailLoading.asStateFlow()
    private val detailError = MutableStateFlow<String?>(null)
    private val detailReverseSort = MutableStateFlow(false)
    private val detailChapterFilter = MutableStateFlow(ChapterFilterMode.ALL)

    private var globalSearchJob: Job? = null
    private var sourceBrowseJob: Job? = null
    private var migrationSearchJob: Job? = null
    private var detailJob: Job? = null

    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    val online = MutableStateFlow(connectivity.activeNetwork != null)
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            online.value = true
            if (!localMode.value) {
                viewModelScope.launch { runCatching { repository.flushPendingSync() } }
            }
        }
        override fun onLost(network: Network) {
            online.value = connectivity.activeNetwork != null
        }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            online.value = connectivity.activeNetwork != null
        }
    }

    private val categoriesFlow = activeMangaScopeId.flatMapLatest { scopeId ->
        if (scopeId == null) flowOf(emptyList()) else repository.dao.observeCategories(scopeId)
    }
    private val seriesFlow = activeMangaScopeId.flatMapLatest { scopeId ->
        if (scopeId == null) repository.dao.observeLocalComicSeries() else repository.dao.observeLibrarySeries(scopeId)
    }
    private val crossRefsFlow = activeMangaScopeId.flatMapLatest { scopeId ->
        if (scopeId == null) flowOf(emptyList()) else repository.dao.observeCategoryCrossRefs(scopeId)
    }
    private val bookmarkedSeriesIdsFlow = activeMangaScopeId.flatMapLatest { scopeId ->
        if (scopeId == null) flowOf(emptyList()) else repository.dao.observeBookmarkedSeriesIds(scopeId)
    }
    private val pendingSyncCountFlow = activeMangaScopeId.flatMapLatest { scopeId ->
        if (scopeId == null || scopeId == LOCAL_MANGA_SERVER_ID) flowOf(0) else repository.dao.observePendingSyncCount(scopeId)
    }

    val updates: StateFlow<List<MangaChapterWithSeries>> = activeMangaScopeId.flatMapLatest { scopeId ->
        if (scopeId == null) flowOf(emptyList()) else repository.dao.observeRecentUpdates(scopeId, limit = 150)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloads: StateFlow<List<MangaChapterWithSeries>> = activeMangaScopeId.flatMapLatest { scopeId ->
        if (scopeId == null) flowOf(emptyList()) else repository.dao.observeDownloadedAndQueuedChapters(scopeId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val serverDownloadedCount: StateFlow<Int> = activeMangaScopeId.flatMapLatest { scopeId ->
        if (scopeId == null || scopeId == LOCAL_MANGA_SERVER_ID) flowOf(0) else repository.dao.observeServerDownloadedCount(scopeId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val allLibrarySeries: StateFlow<List<MangaSeriesEntity>> = seriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val filterFlow = combine(
        searchQuery,
        unreadOnly,
        downloadedOnly,
        bookmarkedOnly,
    ) { q, unread, dl, bm ->
        MangaLibraryFilter(
            query = q,
            unreadOnly = unread,
            downloadedOnly = dl,
            bookmarkedOnly = bm,
        )
    }.combine(combine(statusFilter, sourceFilter, preferences) { st, src, prefs -> Triple(st, src, prefs) }) { base, (st, src, prefs) ->
        base.copy(
            categoryId = prefs.mangaSelectedCategoryId,
            status = st,
            sourceName = src,
            sort = prefs.mangaSort,
            ascending = prefs.mangaSortAscending,
            pushCaughtUpToBottom = prefs.mangaPushCaughtUpToBottom,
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
        val nonDefaultPresent = visibleCats.any { !it.isDefault }
        val displayCats = visibleCats.filterNot { cat ->
            nonDefaultPresent && cat.isDefault && (countByCat[cat.id] ?: 0) == 0
        }
        val effectiveCategoryId = when {
            rawFilter.categoryId != null && visibleCats.any { it.id == rawFilter.categoryId } -> rawFilter.categoryId
            prefs.mangaShowAllShelf -> null
            else -> displayCats.firstOrNull()?.id ?: visibleCats.firstOrNull()?.id
        }
        val effectiveFilter = rawFilter.copy(categoryId = effectiveCategoryId)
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
            readingSeriesCount = bundle.series.count { it.lastReadAt > 0L },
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
                    allChapters = chapters,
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
            snapshotFlow { searchState.text.toString() }
                .distinctUntilChanged()
                .collect { text ->
                    if (saved.get<String>("mangaSearchQuery") != text) saved["mangaSearchQuery"] = text
                    if (searchQuery.value != text) searchQuery.value = text
                }
        }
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
            runCatching { repository.reconcileDownloads() }
            val prefs = runCatching { app.preferences.values.first() }.getOrNull() ?: return@launch
            if (prefs.mangaLocalMode) {
                runCatching { repository.ensureLocalReady() }
                return@launch
            }
            val current = connection.value ?: return@launch
            if (online.value) {
                runCatching { repository.flushPendingSync() }
                if (prefs.mangaSyncKey != current.id || System.currentTimeMillis() - prefs.mangaLastSync > 15 * 60 * 1000) {
                    repository.refreshLibrary()
                }
            }
        }
    }

    fun setLocalMode(enabled: Boolean) {
        if (localMode.value == enabled) return
        viewModelScope.launch {
            app.preferences.mangaLocalMode(enabled)
            app.preferences.mangaSelectedCategoryId(null)
            editConnection(false)
            addServer(false)
            resetServerSessionState()
            if (enabled) {
                runCatching { repository.ensureLocalReady() }
                if (destination.value == MangaDestination.BROWSE) {
                    loadSources()
                    loadExtensions(refreshOnline = false)
                }
            } else {
                onResume()
            }
        }
    }

    fun clearRepoError() {
        repoError.value = null
    }

    fun addLocalExtensionRepo(rawUrl: String, onSuccess: () -> Unit = {}) {
        if (repoBusy.value) return
        viewModelScope.launch {
            repoBusy.value = true
            repoError.value = null
            try {
                val repo = repository.addLocalExtensionRepo(rawUrl)
                extensions.value = repository.fetchExtensions(refreshOnline = false).sortedWith(
                    compareByDescending<RemoteMangaExtension> { it.hasUpdate }
                        .thenByDescending { it.isInstalled }
                        .thenBy { it.name.lowercase() },
                )
                message.value = tr(
                    "Added ${repo.name} (${repo.extensionCount} extensions)",
                    "Añadido ${repo.name} (${repo.extensionCount} extensiones)",
                )
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                repoError.value = LibraryRepository.userMessage(e)
            } finally {
                repoBusy.value = false
            }
        }
    }

    fun removeLocalExtensionRepo(repoUrl: String) {
        viewModelScope.launch {
            try {
                repository.removeLocalExtensionRepo(repoUrl)
                extensions.value = repository.fetchExtensions(refreshOnline = false).sortedWith(
                    compareByDescending<RemoteMangaExtension> { it.hasUpdate }
                        .thenByDescending { it.isInstalled }
                        .thenBy { it.name.lowercase() },
                )
                message.value = tr("Repository removed", "Repositorio eliminado")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun destination(value: MangaDestination) {
        saved["mangaDestination"] = value.name
        if (value == MangaDestination.BROWSE && sources.value.isEmpty() && !sourcesLoading.value) {
            loadSources()
        }
        if (value == MangaDestination.BROWSE && extensions.value.isEmpty() && !extensionsLoading.value) {
            loadExtensions(refreshOnline = false)
        }
        if (value == MangaDestination.UPDATES && updates.value.isEmpty() && !updatesRefreshing.value) {
            refreshUpdates()
        }
    }

    fun requestBrowseSection(section: BrowseSection) {
        browseSection.value = section
        if (section == BrowseSection.EXTENSIONS && extensions.value.isEmpty() && !extensionsLoading.value) {
            loadExtensions(refreshOnline = false)
        }
    }

    fun editConnection(value: Boolean) {
        saved["mangaEditingConnection"] = value
        if (value) saved["mangaAddingServer"] = false
        connectionError.value = null
        connectionTestResult.value = null
    }

    fun addServer(value: Boolean) {
        saved["mangaAddingServer"] = value
        if (value) saved["mangaEditingConnection"] = false
        connectionError.value = null
        connectionTestResult.value = null
    }

    fun testConnection(
        routes: List<RouteDraft>,
        authMode: SuwayomiAuthMode,
        username: String,
        password: String,
        bearerToken: String,
    ) {
        if (connectionBusy.value) return
        viewModelScope.launch {
            connectionBusy.value = true
            connectionError.value = null
            connectionTestResult.value = null
            try {
                connectionTestResult.value = repository.testConnection(routes, authMode, username, password, bearerToken)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connectionError.value = LibraryRepository.userMessage(e)
            } finally {
                connectionBusy.value = false
            }
        }
    }

    private fun resetServerSessionState() {
        globalSearchJob?.cancel()
        sourceBrowseJob?.cancel()
        migrationSearchJob?.cancel()
        detailJob?.cancel()
        sources.value = emptyList()
        sourcesError.value = null
        extensions.value = emptyList()
        extensionsError.value = null
        sourceBrowse.value = null
        globalSearchQuery.value = ""
        globalSearchActive.value = false
        globalSearchResults.value = emptyList()
        migrationState.value = null
        activeDetailSeriesId.value = null
        clearFilters()
        search("")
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
            connectionTestResult.value = null
            try {
                repository.connect(routes, authMode, username, password, bearerToken, existingId, name)
                editConnection(false)
                addServer(false)
                app.preferences.mangaSelectedCategoryId(null)
                resetServerSessionState()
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
            app.preferences.mangaSelectedCategoryId(null)
            resetServerSessionState()
            onResume()
        }
    }

    fun removeServer(serverId: String) {
        viewModelScope.launch {
            try {
                repository.removeServer(serverId)
                editConnection(false)
                addServer(false)
                resetServerSessionState()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun selectCategory(categoryId: Int?) {
        viewModelScope.launch { app.preferences.mangaSelectedCategoryId(categoryId) }
    }
    fun search(text: String) {
        if (searchState.text.toString() != text) {
            searchState.setTextAndPlaceCursorAtEnd(text)
        }
        saved["mangaSearchQuery"] = text
        searchQuery.value = text
    }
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
    fun setPushCaughtUpToBottom(enabled: Boolean) { viewModelScope.launch { app.preferences.mangaPushCaughtUpToBottom(enabled) } }
    fun setSeriesReaderMode(seriesId: String, mode: MangaReaderMode) {
        viewModelScope.launch {
            repository.setPreferredReaderMode(seriesId, mode)
            val modeLabel = SharedLabels.mangaReaderMode(mode.name)
            message.value = tr("Reading mode set to $modeLabel", "Modo de lectura establecido en $modeLabel")
        }
    }

    fun flushPendingSyncNow() {
        viewModelScope.launch {
            val flushed = runCatching { repository.flushPendingSync() }.getOrDefault(0)
            message.value = if (flushed > 0) {
                if (flushed == 1) tr("Synced 1 update", "1 actualización sincronizada")
                else tr("Synced $flushed updates", "$flushed actualizaciones sincronizadas")
            } else {
                tr("No updates could be synced yet", "Todavía no se ha podido sincronizar ninguna actualización")
            }
        }
    }

    fun refreshServerDownloadStatus() {
        viewModelScope.launch {
            runCatching { repository.fetchServerDownloadStatus() }
                .onFailure { if (it !is CancellationException) message.value = LibraryRepository.userMessage(it) }
        }
    }

    fun startServerDownloader() {
        viewModelScope.launch {
            runCatching { repository.startServerDownloader() }
                .onFailure { if (it !is CancellationException) message.value = LibraryRepository.userMessage(it) }
        }
    }

    fun stopServerDownloader() {
        viewModelScope.launch {
            runCatching { repository.stopServerDownloader() }
                .onFailure { if (it !is CancellationException) message.value = LibraryRepository.userMessage(it) }
        }
    }

    fun clearServerDownloader() {
        viewModelScope.launch {
            runCatching { repository.clearServerDownloader() }
                .onSuccess { message.value = tr("Cleared server download queue", "Cola de descargas del servidor vaciada") }
                .onFailure { if (it !is CancellationException) message.value = LibraryRepository.userMessage(it) }
        }
    }

    fun dequeueServerDownload(chapterRemoteId: Int) {
        viewModelScope.launch {
            runCatching { repository.dequeueServerDownloads(listOf(chapterRemoteId)) }
                .onFailure { if (it !is CancellationException) message.value = LibraryRepository.userMessage(it) }
        }
    }
    val creatingCategory = MutableStateFlow(false)
    val createCategoryError = MutableStateFlow<String?>(null)

    fun clearCreateCategoryError() { createCategoryError.value = null }

    fun createCategory(name: String, onCreated: () -> Unit = {}) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) {
            createCategoryError.value = tr("Enter a shelf name", "Introduce un nombre para la estantería")
            return
        }
        if (libraryUi.value.allCategories.any { it.name.equals(trimmed, ignoreCase = true) }) {
            createCategoryError.value = tr("A shelf with that name already exists", "Ya existe una estantería con ese nombre")
            return
        }
        if (creatingCategory.value) return
        viewModelScope.launch {
            creatingCategory.value = true
            createCategoryError.value = null
            try {
                val created = repository.createCategory(trimmed)
                message.value = tr("Created shelf \"${created.name}\"", "Estantería \"${created.name}\" creada")
                onCreated()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                createCategoryError.value = LibraryRepository.userMessage(e)
            } finally {
                creatingCategory.value = false
            }
        }
    }

    fun setCategoryHidden(categoryId: Int, hidden: Boolean) { viewModelScope.launch { repository.setCategoryHidden(categoryId, hidden) } }
    fun setAppTheme(theme: AppTheme) { viewModelScope.launch { app.preferences.appTheme(theme) } }
    fun setAppLanguage(language: AppLanguage) {
        AppI18n.currentLanguage = language
        viewModelScope.launch { app.preferences.appLanguage(language) }
    }
    fun setVolumeKeyNavigation(value: Boolean) { viewModelScope.launch { app.preferences.volumeKeyNavigation(value) } }
    fun setReaderMiniHud(value: Boolean) { viewModelScope.launch { app.preferences.readerMiniHud(value) } }
    fun setHapticChapterSwipe(value: Boolean) { viewModelScope.launch { app.preferences.hapticChapterSwipe(value) } }
    fun setIncognito(enabled: Boolean) { viewModelScope.launch { app.preferences.mangaIncognito(enabled) } }
    fun setDefaultReaderMode(mode: MangaReaderMode) { viewModelScope.launch { app.preferences.mangaReaderMode(mode) } }
    fun setReaderBackground(bg: MangaBackground) { viewModelScope.launch { app.preferences.mangaReaderBackground(bg) } }
    fun setMangaDimming(value: Float) { viewModelScope.launch { app.preferences.mangaDimming(value) } }
    fun setTapZones(value: Boolean) { viewModelScope.launch { app.preferences.mangaTapZones(value) } }
    fun setCropBorders(value: Boolean) { viewModelScope.launch { app.preferences.mangaCropBorders(value) } }
    fun setDoublePageLandscape(value: Boolean) { viewModelScope.launch { app.preferences.mangaDoublePageLandscape(value) } }
    fun setDoublePageRtl(value: Boolean) { viewModelScope.launch { app.preferences.mangaDoublePageRtl(value) } }
    fun setKeepAwake(value: Boolean) { viewModelScope.launch { app.preferences.keepAwake(value) } }

    fun setNotifyNewChapters(enabled: Boolean) {
        viewModelScope.launch {
            runCatching {
                app.preferences.mangaNotifyNewChapters(enabled)
                MangaUpdateScheduler.syncSchedule(app, enabled)
            }
        }
    }

    fun setPullUpdatesServer(enabled: Boolean) {
        viewModelScope.launch { app.preferences.mangaPullUpdatesServer(enabled) }
    }

    fun refreshLibraryManual() {
        repository.refreshLibrary(userInitiated = true, categoryId = libraryUi.value.selectedCategoryId)
    }

    fun triggerServerLibraryUpdate(categoryId: Int? = null) {
        viewModelScope.launch {
            try {
                repository.triggerServerLibraryUpdate(categoryId)
                message.value = if (localMode.value) {
                    tr("Checked installed sources for updates", "Fuentes instaladas comprobadas en busca de novedades")
                } else {
                    tr("Library update requested on Suwayomi", "Actualización de biblioteca solicitada en Suwayomi")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun refreshUpdates(triggerServerUpdate: Boolean = false) {
        if (updatesRefreshing.value) return
        updatesRefreshing.value = true
        viewModelScope.launch {
            try {
                if (localMode.value) {
                    repository.refreshLocalLibraryFromSources(categoryId = null, notifyOnFinish = false)
                } else {
                    if (triggerServerUpdate) {
                        repository.triggerServerLibraryUpdate(null)
                    }
                    repository.refreshUpdates(notifyIfNew = false)
                }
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
        sourcesLoading.value = true
        sourcesError.value = null
        viewModelScope.launch {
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

    fun loadExtensions(refreshOnline: Boolean = false) {
        if (extensionsLoading.value) return
        extensionsLoading.value = true
        extensionsError.value = null
        viewModelScope.launch {
            try {
                val list = repository.fetchExtensions(refreshOnline = refreshOnline)
                extensions.value = list.sortedWith(
                    compareByDescending<RemoteMangaExtension> { it.hasUpdate }
                        .thenByDescending { it.isInstalled }
                        .thenBy { it.name.lowercase() },
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                extensionsError.value = LibraryRepository.userMessage(e)
            } finally {
                extensionsLoading.value = false
            }
        }
    }

    fun installExtension(ext: RemoteMangaExtension) {
        mutateExtension(ext.pkgName, tr("Installed ${ext.name}", "${ext.name} instalada")) {
            repository.updateExtension(ext.pkgName, install = true)
        }
    }

    fun updateExtension(ext: RemoteMangaExtension) {
        mutateExtension(ext.pkgName, tr("Updated ${ext.name}", "${ext.name} actualizada")) {
            repository.updateExtension(ext.pkgName, update = true)
        }
    }

    fun uninstallExtension(ext: RemoteMangaExtension) {
        mutateExtension(ext.pkgName, tr("Uninstalled ${ext.name}", "${ext.name} desinstalada")) {
            repository.updateExtension(ext.pkgName, uninstall = true)
        }
    }

    private fun mutateExtension(
        pkgName: String,
        successMessage: String,
        action: suspend () -> RemoteMangaExtension?,
    ) {
        if (pkgName in extensionBusyPkgs.value) return
        viewModelScope.launch {
            extensionBusyPkgs.update { it + pkgName }
            try {
                val updated = action()
                if (updated != null) {
                    extensions.update { list -> list.map { if (it.pkgName == pkgName) updated else it } }
                } else {
                    loadExtensions(refreshOnline = false)
                }
                // Refresh installed sources so newly installed/updated providers appear immediately.
                runCatching { sources.value = repository.fetchSources().sortedBy { it.displayName.lowercase() } }
                message.value = successMessage
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val loadError = e.message?.takeIf { e is java.io.IOException && it.startsWith("Could not load") }
                message.value = loadError ?: LibraryRepository.userMessage(e)
            } finally {
                extensionBusyPkgs.update { it - pkgName }
            }
        }
    }

    fun updateOutdatedExtensions(pkgNames: List<String>? = null) {
        val outdated = pkgNames?.takeIf { it.isNotEmpty() }
            ?: extensions.value.filter { it.isInstalled && it.hasUpdate }.map { it.pkgName }
        if (outdated.isEmpty()) return
        viewModelScope.launch {
            extensionBusyPkgs.update { it + outdated }
            try {
                val updatedList = repository.updateAllExtensions(outdated)
                val byPkg = updatedList.associateBy { it.pkgName }
                if (byPkg.isNotEmpty()) {
                    extensions.update { list -> list.map { byPkg[it.pkgName] ?: it } }
                } else {
                    loadExtensions(refreshOnline = false)
                }
                runCatching { sources.value = repository.fetchSources().sortedBy { it.displayName.lowercase() } }
                message.value = if (outdated.size == 1) tr("Updated 1 provider", "1 fuente actualizada")
                else tr("Updated ${outdated.size} providers", "${outdated.size} fuentes actualizadas")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            } finally {
                extensionBusyPkgs.update { it - outdated.toSet() }
            }
        }
    }

    fun updateAllOutdatedExtensions() = updateOutdatedExtensions(null)

    fun startMigration(seriesId: String) {
        viewModelScope.launch {
            val series = withContext(Dispatchers.IO) { repository.dao.series(seriesId) } ?: return@launch
            val chapters = withContext(Dispatchers.IO) { repository.dao.chapters(seriesId) }
            migrationState.value = MangaMigrationState(
                sourceSeries = series,
                sourceChapterCount = if (chapters.isNotEmpty()) chapters.size else series.totalChapters,
                sourceReadCount = chapters.count { it.isRead },
                query = series.title,
                searching = true,
            )
            runMigrationSearch(series.title)
        }
    }

    fun closeMigration() {
        migrationSearchJob?.cancel()
        migrationState.value = null
    }

    fun runMigrationSearch(query: String) {
        val current = migrationState.value ?: return
        val trimmed = query.trim()
        migrationState.value = current.copy(query = query, searching = trimmed.isNotBlank())
        if (trimmed.isBlank()) return
        migrationSearchJob?.cancel()
        migrationSearchJob = viewModelScope.launch {
            if (sources.value.isEmpty()) {
                runCatching { sources.value = repository.fetchSources().sortedBy { it.displayName.lowercase() } }
            }
            val pinned = preferences.value.mangaPinnedSources
            // Allow same-source migration too (placed after other sources) for re-indexed/re-uploaded entries.
            val otherSources = sources.value.filter { it.id != current.sourceSeries.sourceId }
            val sameSource = sources.value.filter { it.id == current.sourceSeries.sourceId }
            val candidates = (otherSources.filter { it.id in pinned } + otherSources.filter { it.id !in pinned } + sameSource)
            migrationState.update { st ->
                st?.copy(
                    searching = false,
                    results = candidates.map { GlobalSearchSourceResult(source = it, loading = true) },
                )
            }
            val semaphore = Semaphore(4)
            coroutineScope {
                for (source in candidates) {
                    launch {
                        val res = semaphore.withPermit {
                            runCatching {
                                repository.fetchSourceManga(source.id, SourceFetchType.SEARCH, page = 1, query = trimmed)
                            }
                        }
                        migrationState.update { st ->
                            st?.copy(
                                results = st.results.map { item ->
                                    if (item.source.id != source.id) item
                                    else res.fold(
                                        onSuccess = { page ->
                                            val items = page.mangas
                                                .filter { it.remoteId != current.sourceSeries.remoteId }
                                                .distinctBy { it.remoteId }
                                            item.copy(loading = false, items = items, error = null)
                                        },
                                        onFailure = { item.copy(loading = false, error = LibraryRepository.userMessage(it)) },
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    fun selectMigrationTarget(target: RemoteMangaSeries) {
        val current = migrationState.value ?: return
        migrationState.value = current.copy(
            selectedTarget = target,
            previewLoading = true,
            preview = null,
            matchedReadCount = 0,
            previewError = null,
        )
        viewModelScope.launch {
            try {
                val preview = repository.previewMigrationTarget(target)
                val oldChapters = withContext(Dispatchers.IO) { repository.dao.chapters(current.sourceSeries.id) }
                val readNumbers = oldChapters.filter { it.isRead && it.chapterNumber >= 0f }.mapTo(HashSet()) { it.chapterNumber }
                val readNames = oldChapters.filter { it.isRead && it.chapterNumber < 0f }.mapTo(HashSet()) { it.name.trim().lowercase() }
                val matched = preview.targetChapters.count { ch ->
                    (ch.chapterNumber >= 0f && ch.chapterNumber in readNumbers) ||
                        (ch.chapterNumber < 0f && ch.name.trim().lowercase() in readNames)
                }
                migrationState.update { st ->
                    if (st?.selectedTarget?.remoteId != target.remoteId) st
                    else st.copy(previewLoading = false, preview = preview, matchedReadCount = matched, previewError = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                migrationState.update { st ->
                    if (st?.selectedTarget?.remoteId != target.remoteId) st
                    else st.copy(previewLoading = false, previewError = LibraryRepository.userMessage(e))
                }
            }
        }
    }

    fun dismissMigrationConfirm() {
        migrationState.update { it?.copy(selectedTarget = null, previewLoading = false, preview = null, previewError = null) }
    }

    fun executeMigration(options: MigrationOptions) {
        val st = migrationState.value ?: return
        val target = st.selectedTarget ?: return
        if (st.migrating) return
        viewModelScope.launch {
            migrationState.update { it?.copy(migrating = true) }
            try {
                val migrated = repository.migrateSeries(st.sourceSeries.id, target, options)
                migrationSearchJob?.cancel()
                migrationState.value = null
                openSeriesDetail(migrated.id)
                val targetName = migrated.sourceName.ifBlank { target.sourceName.ifBlank { tr("new provider", "nueva fuente") } }
                message.value = tr("Migrated to $targetName", "Migrado a $targetName")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                migrationState.update { it?.copy(migrating = false) }
                message.value = LibraryRepository.userMessage(e)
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
                    val merged = if (append) (state.items + res.mangas).distinctBy { it.remoteId } else res.mangas.distinctBy { it.remoteId }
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
            val targetSources = sources.value.filter { it.id in pinned } + sources.value.filter { it.id !in pinned }
            globalSearchResults.value = targetSources.map { GlobalSearchSourceResult(source = it, loading = true) }
            val semaphore = Semaphore(4)
            coroutineScope {
                for (source in targetSources) {
                    launch {
                        val res = semaphore.withPermit {
                            runCatching {
                                repository.fetchSourceManga(source.id, SourceFetchType.SEARCH, page = 1, query = trimmed)
                            }
                        }
                        globalSearchResults.update { list ->
                            list.map { item ->
                                if (item.source.id != source.id) item
                                else res.fold(
                                    onSuccess = { item.copy(loading = false, items = it.mangas.distinctBy { m -> m.remoteId }, error = null) },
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
    fun openSeriesDetail(seriesId: String, refreshOnline: Boolean = false) {
        activeDetailSeriesId.value = seriesId
        detailReverseSort.value = false
        detailChapterFilter.value = ChapterFilterMode.ALL
        detailError.value = null
        refreshActiveSeriesDetail(refreshOnline = refreshOnline)
        // Speculatively prewarm the likely-next chapter while the user inspects the series sheet.
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val chapters = sortMangaChaptersAscending(repository.dao.chapters(seriesId))
                val next = chapters.firstOrNull { !it.isRead } ?: chapters.lastOrNull()
                if (next != null) {
                    repository.prewarmChapter(next.id, warmPageCount = 2)
                }
            }
        }
    }

    fun openRemoteSeriesDetail(remote: RemoteMangaSeries) {
        viewModelScope.launch {
            try {
                val savedEntity = repository.ensureRemoteSeriesSaved(remote)
                openSeriesDetail(savedEntity.id, refreshOnline = true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun closeSeriesDetail() {
        detailJob?.cancel()
        detailLoading.value = false
        activeDetailSeriesId.value = null
    }

    fun refreshActiveSeriesDetail(refreshOnline: Boolean = true) {
        val sid = activeDetailSeriesId.value ?: return
        detailJob?.cancel()
        detailLoading.value = true
        detailError.value = null
        detailJob = viewModelScope.launch {
            try {
                repository.refreshSeriesDetail(sid, refreshOnline = refreshOnline)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeDetailSeriesId.value == sid) {
                    detailError.value = LibraryRepository.userMessage(e)
                }
            } finally {
                if (activeDetailSeriesId.value == sid) {
                    detailLoading.value = false
                }
            }
        }
    }

    fun toggleDetailReverseSort() { detailReverseSort.value = !detailReverseSort.value }
    fun setDetailChapterFilter(mode: ChapterFilterMode) { detailChapterFilter.value = mode }

    fun toggleSeriesInLibrary(seriesId: String, currentlyInLibrary: Boolean, defaultCategoryIds: Set<Int>) {
        viewModelScope.launch {
            try {
                repository.setSeriesInLibrary(seriesId, !currentlyInLibrary, if (!currentlyInLibrary) defaultCategoryIds else null)
                message.value = if (!currentlyInLibrary) tr("Added to library", "Añadido a la biblioteca") else tr("Removed from library", "Eliminado de la biblioteca")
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
                message.value = tr("Shelves updated", "Estanterías actualizadas")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun resumeSeries(seriesId: String) {
        viewModelScope.launch {
            val series = withContext(Dispatchers.IO) { repository.dao.series(seriesId) }
            var chapters = withContext(Dispatchers.IO) {
                sortMangaChaptersAscending(repository.dao.chapters(seriesId))
            }
            if (chapters.isEmpty() || (series != null && chapters.size < series.totalChapters)) {
                runCatching { repository.refreshSeriesDetail(seriesId, refreshOnline = false) }
                chapters = withContext(Dispatchers.IO) {
                    sortMangaChaptersAscending(repository.dao.chapters(seriesId))
                }
            }
            val next = chapters.firstOrNull { !it.isRead } ?: chapters.lastOrNull()
            if (next != null) {
                launchChapterEntity(series, next)
            } else {
                openSeriesDetail(seriesId)
            }
        }
    }

    fun openChapterInReader(seriesId: String, chapterId: String) {
        viewModelScope.launch {
            val (series, chapter) = withContext(Dispatchers.IO) {
                repository.dao.series(seriesId) to repository.dao.chapter(chapterId)
            }
            if (chapter != null) {
                launchChapterEntity(series, chapter)
            } else {
                repository.prewarmChapter(chapterId, warmPageCount = 3)
                openChapter.value = seriesId to chapterId
            }
        }
    }

    private fun launchChapterEntity(series: MangaSeriesEntity?, chapter: MangaChapterEntity) {
        if (chapter.isLocalComicEpubText && !chapter.localPath.isNullOrBlank()) {
            openEpubComic.value = LocalEpubComicLaunch(
                seriesId = chapter.seriesId,
                title = series?.title?.ifBlank { chapter.name } ?: chapter.name,
                author = series?.author.orEmpty(),
                chapterId = chapter.id,
                filePath = chapter.localPath,
            )
        } else {
            repository.prewarmChapter(chapter.id, warmPageCount = 3)
            openChapter.value = chapter.seriesId to chapter.id
        }
    }

    fun importLocalComics(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            importingLocalComic.value = true
            var imported = 0
            var lastPair: Pair<MangaSeriesEntity, MangaChapterEntity>? = null
            var lastErr: String? = null
            try {
                for (uri in uris) {
                    try {
                        lastPair = repository.importLocalComic(uri)
                        imported++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastErr = e.message?.takeIf { it.isNotBlank() } ?: LibraryRepository.userMessage(e)
                    }
                }
                if (imported > 0) {
                    if (uris.size == 1 && lastPair != null) {
                        launchChapterEntity(lastPair.first, lastPair.second)
                    } else {
                        message.value = if (lastErr == null) {
                            if (imported == 1) tr("Imported 1 comic", "1 cómic importado")
                            else tr("Imported $imported comics", "$imported cómics importados")
                        } else {
                            tr("Imported $imported comics (some failed: $lastErr)", "$imported cómics importados (algunos fallaron: $lastErr)")
                        }
                    }
                } else if (lastErr != null) {
                    message.value = lastErr
                }
            } finally {
                importingLocalComic.value = false
            }
        }
    }

    fun addLocalComicFolder(treeUri: Uri) {
        viewModelScope.launch {
            importingLocalComic.value = true
            try {
                val (folder, summary) = repository.addLocalComicFolder(treeUri)
                message.value = LocalComicSupport.formatAddComicFolderMessage(folder.displayName, summary)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = e.message?.takeIf { it.isNotBlank() } ?: LibraryRepository.userMessage(e)
            } finally {
                importingLocalComic.value = false
            }
        }
    }

    fun removeLocalComicFolder(folderId: String) {
        viewModelScope.launch {
            try {
                repository.removeLocalComicFolder(folderId)
                message.value = tr("Removed comic folder", "Carpeta de cómics eliminada")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun rescanLocalComicFolders() {
        viewModelScope.launch {
            try {
                val summary = repository.scanLocalComicFolders()
                message.value = LocalFolderSupport.formatRescanSummaryMessage(summary)
                    ?: tr("Local comic folders are up to date", "Las carpetas de cómics locales están al día")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun removeLocalComicSeries(seriesId: String) {
        viewModelScope.launch {
            try {
                repository.removeLocalComicSeries(seriesId)
                if (activeDetailSeriesId.value == seriesId) activeDetailSeriesId.value = null
                message.value = tr("Removed local comic", "Cómic local eliminado")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun markChaptersRead(seriesId: String, chapterIds: List<String>, isRead: Boolean) {
        viewModelScope.launch {
            runCatching { repository.batchUpdateChapters(seriesId, chapterIds, isRead = isRead) }
                .onFailure { if (it is CancellationException) throw it; message.value = LibraryRepository.userMessage(it) }
        }
    }

    fun markPreviousChaptersRead(seriesId: String, targetChapter: MangaChapterEntity) {
        viewModelScope.launch {
            try {
                val all = withContext(Dispatchers.IO) {
                    sortMangaChaptersAscending(repository.dao.chapters(seriesId))
                }
                val idx = all.indexOfFirst { it.id == targetChapter.id }
                if (idx > 0) {
                    val previousIds = all.subList(0, idx).filter { !it.isRead }.map { it.id }
                    if (previousIds.isNotEmpty()) {
                        repository.batchUpdateChapters(seriesId, previousIds, isRead = true)
                        message.value = tr("Marked ${previousIds.size} previous chapters as read", "${previousIds.size} capítulos anteriores marcados como leídos")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun toggleChaptersBookmarked(seriesId: String, chapterIds: List<String>, bookmarked: Boolean) {
        viewModelScope.launch {
            runCatching { repository.batchUpdateChapters(seriesId, chapterIds, isBookmarked = bookmarked) }
                .onFailure { if (it is CancellationException) throw it; message.value = LibraryRepository.userMessage(it) }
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
                message.value = if (chapterIds.size == 1) tr("Queued 1 chapter for local download", "1 capítulo en cola para descarga local")
                else tr("Queued ${chapterIds.size} chapters for local download", "${chapterIds.size} capítulos en cola para descarga local")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun downloadChaptersToServer(seriesId: String, chapterIds: List<String>) {
        if (chapterIds.isEmpty()) return
        viewModelScope.launch {
            try {
                repository.enqueueServerChapterDownloads(seriesId, chapterIds)
                message.value = if (chapterIds.size == 1) tr("Queued 1 chapter on Suwayomi server", "1 capítulo en cola en el servidor Suwayomi")
                else tr("Queued ${chapterIds.size} chapters on Suwayomi server", "${chapterIds.size} capítulos en cola en el servidor Suwayomi")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun deleteChaptersFromServer(seriesId: String, chapterIds: List<String>) {
        if (chapterIds.isEmpty()) return
        viewModelScope.launch {
            try {
                repository.deleteServerChapterDownloads(seriesId, chapterIds)
                message.value = if (chapterIds.size == 1) tr("Deleted 1 server download", "1 descarga del servidor eliminada")
                else tr("Deleted ${chapterIds.size} server downloads", "${chapterIds.size} descargas del servidor eliminadas")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun downloadNextUnread(seriesId: String, limit: Int?) {
        viewModelScope.launch {
            val unreadAsc = runCatching {
                withContext(Dispatchers.IO) {
                    sortMangaChaptersAscending(repository.dao.chapters(seriesId))
                        .filter { !it.isRead && !it.isDownloaded && !it.isDownloadActive }
                }
            }.getOrDefault(emptyList())
            val chosen = if (limit != null) unreadAsc.take(limit) else unreadAsc
            if (chosen.isEmpty()) {
                message.value = tr("No unread chapters left to download", "No quedan capítulos sin leer por descargar")
            } else {
                downloadChapters(chosen.map { it.id })
            }
        }
    }

    fun cancelChapterDownload(chapterId: String) {
        viewModelScope.launch { runCatching { repository.cancelChapterDownload(chapterId) } }
    }

    fun cancelAllDownloads() {
        viewModelScope.launch {
            runCatching { repository.cancelAllActiveDownloads() }
            message.value = tr("Cancelled active downloads", "Descargas activas canceladas")
        }
    }

    fun deleteChapterDownload(chapterId: String) {
        viewModelScope.launch { runCatching { repository.deleteChapterDownload(chapterId) } }
    }

    fun deleteChaptersDownloads(chapterIds: List<String>) {
        viewModelScope.launch {
            for (id in chapterIds) runCatching { repository.deleteChapterDownload(id) }
        }
    }

    fun deleteSeriesDownloads(seriesId: String) {
        viewModelScope.launch {
            runCatching { repository.deleteSeriesDownloads(seriesId) }
            message.value = tr("Removed downloaded chapters", "Capítulos descargados eliminados")
        }
    }

    fun deleteAllLocalDownloads() {
        viewModelScope.launch {
            try {
                val removed = repository.deleteAllLocalDownloads()
                message.value = if (removed > 0) {
                    if (removed == 1) tr("Removed 1 local chapter", "1 capítulo local eliminado")
                    else tr("Removed $removed local chapters", "$removed capítulos locales eliminados")
                } else tr("No local downloads to remove", "No hay descargas locales que eliminar")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun deleteAllServerDownloads() {
        viewModelScope.launch {
            try {
                val removed = repository.deleteAllServerDownloads()
                message.value = if (removed > 0) {
                    if (removed == 1) tr("Removed 1 chapter from Suwayomi server", "1 capítulo eliminado del servidor Suwayomi")
                    else tr("Removed $removed chapters from Suwayomi server", "$removed capítulos eliminados del servidor Suwayomi")
                } else tr("No downloads on Suwayomi server", "No hay descargas en el servidor Suwayomi")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    override fun onCleared() {
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
    }
}
