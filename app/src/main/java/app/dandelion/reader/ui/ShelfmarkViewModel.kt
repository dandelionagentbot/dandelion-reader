package app.dandelion.reader.ui

import android.app.Application
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.ShelfmarkRepository
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.SharedLabels
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

data class ShelfmarkSearchUi(
    val query: String = "",
    val sort: String = "relevance",
    val books: List<ShelfmarkBook> = emptyList(),
    val page: Int = 1,
    val hasMore: Boolean = false,
    val totalFound: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val hasSearched: Boolean = false,
)

data class ShelfmarkRecoveryContext(
    val failedSource: String?,
    val failedIndexer: String?,
    val failedMessage: String?,
    val failedDownloadId: String,
)

enum class ShelfmarkReleaseSort(val label: String) {
    PDF_FIRST("PDF first"),
    SEEDERS("Most seeders"),
    SIZE_ASC("Smallest"),
    SIZE_DESC("Largest"),
}

@Composable
@ReadOnlyComposable
fun ShelfmarkReleaseSort.localizedLabel(): String =
    SharedLabels.shelfmarkReleaseSort(name, LocalAppLanguage.current)

data class ShelfmarkReleasesUi(
    val book: ShelfmarkBook,
    val selectedSource: String? = null,
    val releases: List<ShelfmarkRelease> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val expandedSearch: Boolean = false,
    val formatFilter: String = ALL_FILTER,
    val indexerFilter: String = ALL_FILTER,
    val releaseSort: ShelfmarkReleaseSort = ShelfmarkReleaseSort.PDF_FIRST,
    val queueingReleaseId: String? = null,
    val recovery: ShelfmarkRecoveryContext? = null,
) {
    val availableFormats: List<String>
        get() {
            val counts = releases
                .map { it.displayFormat.ifBlank { "OTHER" } }
                .groupingBy { it }
                .eachCount()
            val ordered = counts.keys.sortedWith(
                compareBy<String>(
                    {
                        when (it) {
                            "PDF" -> 0
                            "EPUB" -> 1
                            "AZW3" -> 2
                            "MOBI" -> 3
                            else -> 4
                        }
                    },
                    { -(counts[it] ?: 0) },
                    { it },
                ),
            )
            return ordered
        }

    val availableIndexers: List<String>
        get() = releases
            .filter { release ->
                formatFilter == ALL_FILTER ||
                    release.displayFormat.ifBlank { "OTHER" }.equals(formatFilter, ignoreCase = true)
            }
            .mapNotNull { it.indexer?.takeIf { idx -> idx.isNotBlank() } }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
            .map { it.key }

    val filteredReleases: List<ShelfmarkRelease>
        get() {
            val base = releases.filter { release ->
                val fmtOk = formatFilter == ALL_FILTER ||
                    release.displayFormat.ifBlank { "OTHER" }.equals(formatFilter, ignoreCase = true)
                val idxOk = indexerFilter == ALL_FILTER ||
                    release.indexer.equals(indexerFilter, ignoreCase = true)
                fmtOk && idxOk
            }
            return when (releaseSort) {
                ShelfmarkReleaseSort.PDF_FIRST -> base.sortedWith(
                    compareBy<ShelfmarkRelease> { if (it.isPdf) 0 else 1 }
                        .thenByDescending { it.seeders ?: -1 },
                )
                ShelfmarkReleaseSort.SEEDERS -> base.sortedWith(
                    compareByDescending<ShelfmarkRelease> { it.seeders ?: -1 }
                        .thenBy { if (it.isPdf) 0 else 1 },
                )
                ShelfmarkReleaseSort.SIZE_ASC -> base.sortedWith(
                    compareBy<ShelfmarkRelease> { it.sizeBytes ?: Long.MAX_VALUE }
                        .thenBy { if (it.isPdf) 0 else 1 },
                )
                ShelfmarkReleaseSort.SIZE_DESC -> base.sortedWith(
                    compareByDescending<ShelfmarkRelease> { it.sizeBytes ?: -1L }
                        .thenBy { if (it.isPdf) 0 else 1 },
                )
            }
        }

    companion object {
        const val ALL_FILTER = "__ALL__"
    }
}

class ShelfmarkViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DandelionApplication
    val repository: ShelfmarkRepository = app.shelfmarkRepository

    val connection: StateFlow<ShelfmarkConnection?> = repository.connection
    val config: StateFlow<ShelfmarkConfig?> = repository.config
    val sources: StateFlow<List<ShelfmarkReleaseSource>> = repository.sources
    val status: StateFlow<ShelfmarkStatusSnapshot> = repository.status
    val statusError: StateFlow<String?> = repository.statusError
    val statusRefreshing: StateFlow<Boolean> = repository.statusRefreshing
    private val _browseRefreshing = MutableStateFlow(false)
    val browseRefreshing: StateFlow<Boolean> = _browseRefreshing.asStateFlow()

    val editingConnection = MutableStateFlow(false)
    val connectionBusy = MutableStateFlow(false)
    val connectionError = MutableStateFlow<String?>(null)
    val connectionTestResult = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)

    val searchState = TextFieldState()
    private val _searchUi = MutableStateFlow(ShelfmarkSearchUi())
    val searchUi: StateFlow<ShelfmarkSearchUi> = _searchUi.asStateFlow()

    private val _recentQueries = MutableStateFlow<List<String>>(emptyList())
    val recentQueries: StateFlow<List<String>> = _recentQueries.asStateFlow()

    private val _releasesUi = MutableStateFlow<ShelfmarkReleasesUi?>(null)
    val releasesUi: StateFlow<ShelfmarkReleasesUi?> = _releasesUi.asStateFlow()

    private val _activitySheetOpen = MutableStateFlow(false)
    val activitySheetOpen: StateFlow<Boolean> = _activitySheetOpen.asStateFlow()

    private val _busyDownloadIds = MutableStateFlow<Set<String>>(emptySet())
    val busyDownloadIds: StateFlow<Set<String>> = _busyDownloadIds.asStateFlow()

    private val releaseCache = object : LinkedHashMap<Triple<String, String, Boolean>, List<ShelfmarkRelease>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<String, String, Boolean>, List<ShelfmarkRelease>>?): Boolean = size > 32
    }
    private var searchJob: Job? = null
    private var openBookJob: Job? = null
    private var releasesJob: Job? = null
    private var pollingJob: Job? = null
    private val browseVisible = MutableStateFlow(false)
    private val appForeground = MutableStateFlow(true)
    private var savedFormatPref = ShelfmarkReleasesUi.ALL_FILTER
    private var savedReleaseSort = ShelfmarkReleaseSort.PDF_FIRST
    private var lastResumeStatusMs = 0L

    init {
        viewModelScope.launch {
            app.preferences.values.collect { prefs ->
                _recentQueries.value = prefs.shelfmarkRecentQueries
                savedFormatPref = if (prefs.shelfmarkFormatFilter == "ALL") ShelfmarkReleasesUi.ALL_FILTER else prefs.shelfmarkFormatFilter
                savedReleaseSort = runCatching { ShelfmarkReleaseSort.valueOf(prefs.shelfmarkReleaseSort) }
                    .getOrDefault(ShelfmarkReleaseSort.PDF_FIRST)
            }
        }
        viewModelScope.launch {
            app.initialized.await()
            if (app.shelfmarkConnections.unreadable) {
                connectionError.value = "Your saved Shelfmark connection could not be unlocked. Connect again."
            }
            if (connection.value != null) {
                refreshInitialState()
            }
        }
        viewModelScope.launch {
            // Only poll while app is foregrounded, Shelfmark UI is visible (or activity sheet open),
            // and there is at least one active in-progress download.
            combine(connection, status, browseVisible, activitySheetOpen, appForeground) { conn, snap, visible, sheetOpen, fg ->
                conn != null && snap.activeCount > 0 && fg && (visible || sheetOpen)
            }.distinctUntilChanged().collect { shouldPoll ->
                pollingJob?.cancel()
                if (shouldPoll) {
                    pollingJob = viewModelScope.launch {
                        while (isActive) {
                            delay(4_000L)
                            repository.refreshStatus(force = true, showIndicator = false)
                        }
                    }
                }
            }
        }
    }

    fun setBrowseVisible(visible: Boolean) {
        browseVisible.value = visible
        if (visible && connection.value != null) {
            viewModelScope.launch {
                if (config.value == null || sources.value.isEmpty()) {
                    repository.refreshMetadataAndSources()
                }
                repository.refreshStatus(force = status.value.activeCount > 0, showIndicator = false)
            }
        }
    }

    fun onPause() {
        appForeground.value = false
    }

    fun onResume() {
        appForeground.value = true
        if (connection.value != null) {
            val now = System.currentTimeMillis()
            val forceRefresh = status.value.activeCount > 0 || (now - lastResumeStatusMs > 60_000L)
            lastResumeStatusMs = now
            viewModelScope.launch {
                if (config.value == null || sources.value.isEmpty()) {
                    repository.refreshMetadataAndSources()
                }
                repository.refreshStatus(force = forceRefresh, showIndicator = false)
            }
        }
    }

    fun editConnection(open: Boolean) {
        editingConnection.value = open
        connectionError.value = null
        connectionTestResult.value = null
    }

    fun testConnection(routes: List<RouteDraft>, apiKey: String) {
        if (connectionBusy.value) return
        viewModelScope.launch {
            connectionBusy.value = true
            connectionError.value = null
            connectionTestResult.value = null
            try {
                connectionTestResult.value = repository.testConnection(routes, apiKey)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connectionError.value = ShelfmarkRepository.userMessage(e)
            } finally {
                connectionBusy.value = false
            }
        }
    }

    fun connect(address: String, apiKey: String, allowHttp: Boolean, name: String, onConnected: () -> Unit = {}) =
        connect(listOf(RouteDraft(address, allowHttp)), apiKey, name, onConnected)

    fun connect(routes: List<RouteDraft>, apiKey: String, name: String, onConnected: () -> Unit = {}) {
        if (connectionBusy.value) return
        viewModelScope.launch {
            connectionBusy.value = true
            connectionError.value = null
            connectionTestResult.value = null
            try {
                repository.connect(routes, apiKey, name)
                releaseCache.clear()
                editingConnection.value = false
                message.value = tr("Connected to Shelfmark", "Conectado a Shelfmark")
                onConnected()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connectionError.value = ShelfmarkRepository.userMessage(e)
            } finally {
                connectionBusy.value = false
            }
        }
    }

    fun disconnect() {
        searchJob?.cancel()
        openBookJob?.cancel()
        releasesJob?.cancel()
        pollingJob?.cancel()
        releaseCache.clear()
        repository.disconnect()
        _searchUi.value = ShelfmarkSearchUi()
        _releasesUi.value = null
        _activitySheetOpen.value = false
        editingConnection.value = false
        message.value = tr("Disconnected from Shelfmark", "Desconectado de Shelfmark")
    }

    fun submitSearch(explicitQuery: String? = null) {
        val raw = (explicitQuery ?: searchState.text.toString()).trim()
        if (explicitQuery != null && searchState.text.toString() != raw) {
            searchState.setTextAndPlaceCursorAtEnd(raw)
        }
        if (raw.isBlank()) {
            searchJob?.cancel()
            _searchUi.value = ShelfmarkSearchUi(sort = _searchUi.value.sort)
            return
        }
        recordRecentQuery(raw)
        runSearch(query = raw, sort = _searchUi.value.sort, page = 1, append = false)
    }

    fun clearSearch() {
        searchJob?.cancel()
        _searchUi.value = ShelfmarkSearchUi(sort = _searchUi.value.sort)
    }

    fun setSort(sort: String) {
        if (_searchUi.value.sort == sort) return
        _searchUi.update { it.copy(sort = sort) }
        val activeQuery = _searchUi.value.query.ifBlank { searchState.text.toString().trim() }
        if (activeQuery.isNotBlank()) {
            runSearch(query = activeQuery, sort = sort, page = 1, append = false)
        }
    }

    fun loadMoreResults() {
        val current = _searchUi.value
        if (current.loading || current.loadingMore || !current.hasMore || current.query.isBlank()) return
        runSearch(query = current.query, sort = current.sort, page = current.page + 1, append = true)
    }

    fun refreshBrowse() {
        if (_browseRefreshing.value || connection.value == null) return
        _browseRefreshing.value = true
        viewModelScope.launch {
            try {
                coroutineScope {
                    launch { repository.refreshMetadataAndSources() }
                    launch { repository.refreshStatus(force = true, showIndicator = false) }
                }
                val q = _searchUi.value.query
                if (q.isNotBlank()) {
                    runSearch(query = q, sort = _searchUi.value.sort, page = 1, append = false)
                    searchJob?.join()
                }
            } finally {
                _browseRefreshing.value = false
            }
        }
    }

    fun openBook(book: ShelfmarkBook, preferredSource: String? = null, recovery: ShelfmarkRecoveryContext? = null) {
        openBookJob?.cancel()
        val enabledSources = sources.value
        val initialSource = preferredSource?.takeIf { pref -> enabledSources.any { it.name == pref } }
            ?: config.value?.defaultReleaseSource?.takeIf { def -> enabledSources.any { it.name == def } }
            ?: enabledSources.firstOrNull()?.name
        _releasesUi.value = ShelfmarkReleasesUi(
            book = book,
            selectedSource = initialSource,
            loading = true,
            formatFilter = savedFormatPref,
            releaseSort = savedReleaseSort,
            recovery = recovery,
        )
        openBookJob = viewModelScope.launch {
            if (sources.value.isEmpty()) {
                repository.refreshMetadataAndSources()
                if (_releasesUi.value?.book?.stableKey != book.stableKey) return@launch
                val refreshedSource = _releasesUi.value?.selectedSource
                    ?: config.value?.defaultReleaseSource?.takeIf { def -> sources.value.any { it.name == def } }
                    ?: sources.value.firstOrNull()?.name
                _releasesUi.update { it?.copy(selectedSource = refreshedSource) }
                fetchReleases(book, refreshedSource, expand = false, forceReload = false)
            } else {
                fetchReleases(book, initialSource, expand = false, forceReload = false)
            }
        }
    }

    fun closeBook() {
        openBookJob?.cancel()
        releasesJob?.cancel()
        _releasesUi.value = null
    }

    fun selectReleaseSource(sourceName: String) {
        val current = _releasesUi.value ?: return
        if (current.selectedSource == sourceName && !current.loading && current.error == null) return
        _releasesUi.value = current.copy(
            selectedSource = sourceName,
            expandedSearch = false,
            formatFilter = ShelfmarkReleasesUi.ALL_FILTER,
            indexerFilter = ShelfmarkReleasesUi.ALL_FILTER,
            error = null,
        )
        fetchReleases(current.book, sourceName, expand = false, forceReload = false)
    }

    fun expandReleaseSearch() {
        val current = _releasesUi.value ?: return
        _releasesUi.value = current.copy(expandedSearch = true, error = null)
        fetchReleases(current.book, current.selectedSource, expand = true, forceReload = true)
    }

    fun reloadReleases() {
        val current = _releasesUi.value ?: return
        fetchReleases(current.book, current.selectedSource, expand = current.expandedSearch, forceReload = true)
    }

    fun setFormatFilter(format: String) {
        var persisted = "ALL"
        _releasesUi.update { current ->
            if (current == null) return@update null
            val nextFormat = if (current.formatFilter == format) ShelfmarkReleasesUi.ALL_FILTER else format
            persisted = if (nextFormat == ShelfmarkReleasesUi.ALL_FILTER) "ALL" else nextFormat
            val next = current.copy(formatFilter = nextFormat)
            val validIndexer = next.indexerFilter == ShelfmarkReleasesUi.ALL_FILTER ||
                next.availableIndexers.any { it.equals(next.indexerFilter, ignoreCase = true) }
            if (validIndexer) next else next.copy(indexerFilter = ShelfmarkReleasesUi.ALL_FILTER)
        }
        viewModelScope.launch { app.preferences.shelfmarkFormatFilter(persisted) }
    }

    fun setReleaseSort(sort: ShelfmarkReleaseSort) {
        _releasesUi.update { it?.copy(releaseSort = sort) }
        viewModelScope.launch { app.preferences.shelfmarkReleaseSort(sort.name) }
    }

    fun clearCompletedActivity() {
        viewModelScope.launch {
            try {
                repository.dismissTerminalItems()
                message.value = tr("Cleared finished activity", "Actividad completada borrada")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = ShelfmarkRepository.userMessage(e)
            }
        }
    }

    fun removeRecentQuery(query: String) {
        val next = _recentQueries.value.filterNot { it.equals(query, ignoreCase = true) }
        _recentQueries.value = next
        viewModelScope.launch { app.preferences.shelfmarkRecentQueries(next) }
    }

    fun clearRecentQueries() {
        _recentQueries.value = emptyList()
        viewModelScope.launch { app.preferences.shelfmarkRecentQueries(emptyList()) }
    }

    fun setIndexerFilter(indexer: String) {
        _releasesUi.update { current ->
            current?.copy(indexerFilter = if (current.indexerFilter == indexer) ShelfmarkReleasesUi.ALL_FILTER else indexer)
        }
    }

    fun downloadRelease(release: ShelfmarkRelease) {
        val current = _releasesUi.value ?: return
        if (current.queueingReleaseId != null) return
        viewModelScope.launch {
            _releasesUi.update { it?.copy(queueingReleaseId = release.sourceId) }
            try {
                repository.queueDownload(current.book, release)
                val sourceLabel = sources.value.firstOrNull { it.name == release.source }?.displayName ?: release.source
                message.value = tr("Queued via $sourceLabel", "En cola mediante $sourceLabel")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = ShelfmarkRepository.userMessage(e)
            } finally {
                _releasesUi.update { it?.copy(queueingReleaseId = null) }
            }
        }
    }

    fun openActivitySheet() {
        _activitySheetOpen.value = true
        viewModelScope.launch {
            repository.refreshStatus(force = true, showIndicator = false)
        }
    }

    fun closeActivitySheet() {
        _activitySheetOpen.value = false
    }

    fun refreshStatus(manual: Boolean = true) {
        viewModelScope.launch {
            repository.refreshStatus(force = true, showIndicator = manual)
        }
    }

    fun cancelDownload(downloadId: String) {
        runDownloadAction(downloadId, tr("Cancelled download", "Descarga cancelada")) {
            repository.cancelDownload(downloadId)
        }
    }

    fun retryDownload(downloadId: String) {
        runDownloadAction(downloadId, tr("Retrying download", "Reintentando descarga")) {
            repository.retryDownload(downloadId)
        }
    }

    fun dismissActivity(downloadId: String) {
        runDownloadAction(downloadId, null) {
            repository.dismissActivity(downloadId)
        }
    }

    /**
     * Recovers from a failed or cancelled download by jumping straight into the book's release picker
     * so the user can choose a different provider inside the same source or switch to another source.
     */
    fun tryAnotherRelease(item: ShelfmarkDownloadItem, onFallbackToSearch: () -> Unit = {}) {
        val recovery = ShelfmarkRecoveryContext(
            failedSource = item.sourceDisplayName ?: item.source,
            failedIndexer = item.indexer,
            failedMessage = item.statusMessage,
            failedDownloadId = item.id,
        )
        val cached = repository.resolveBookForDownload(item)
        if (cached != null) {
            _activitySheetOpen.value = false
            // Keep the failed source selected if available so the user can either pick another provider
            // inside the same source or tap another source tab right at the top.
            openBook(cached, preferredSource = item.source, recovery = recovery)
            return
        }
        // Fallback if the app restarted and /api/status didn't carry provider_id:
        // search metadata for the book title and open the best match automatically.
        viewModelScope.launch {
            _busyDownloadIds.update { it + item.id }
            try {
                val page = repository.searchBooks(query = item.title, page = 1, sort = "relevance")
                val match = page.books.firstOrNull {
                    it.title.equals(item.title, ignoreCase = true)
                } ?: page.books.firstOrNull()
                if (match != null) {
                    _activitySheetOpen.value = false
                    openBook(match, preferredSource = item.source, recovery = recovery)
                } else {
                    _activitySheetOpen.value = false
                    submitSearch(item.title)
                    onFallbackToSearch()
                    message.value = tr("Showing search results for \"${item.title}\"", "Mostrando resultados para \"${item.title}\"")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = ShelfmarkRepository.userMessage(e)
            } finally {
                _busyDownloadIds.update { it - item.id }
            }
        }
    }

    suspend fun loadCover(coverUrl: String?): File? = repository.loadCover(coverUrl)

    private fun refreshInitialState() {
        viewModelScope.launch {
            repository.refreshMetadataAndSources()
            repository.refreshStatus(force = false, showIndicator = false)
        }
    }

    private fun runSearch(query: String, sort: String, page: Int, append: Boolean) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _searchUi.update {
                it.copy(
                    query = query,
                    sort = sort,
                    loading = !append,
                    loadingMore = append,
                    error = null,
                    hasSearched = true,
                )
            }
            try {
                val result = repository.searchBooks(query = query, page = page, sort = sort)
                _searchUi.update { current ->
                    val merged = if (append) {
                        val existing = current.books.map { it.stableKey }.toSet()
                        current.books + result.books.distinctBy { it.stableKey }.filterNot { it.stableKey in existing }
                    } else {
                        result.books.distinctBy { it.stableKey }
                    }
                    current.copy(
                        books = merged,
                        page = result.page,
                        hasMore = result.hasMore,
                        totalFound = result.totalFound,
                        loading = false,
                        loadingMore = false,
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _searchUi.update {
                    it.copy(
                        loading = false,
                        loadingMore = false,
                        error = ShelfmarkRepository.userMessage(e),
                    )
                }
            }
        }
    }

    private fun fetchReleases(book: ShelfmarkBook, source: String?, expand: Boolean, forceReload: Boolean) {
        releasesJob?.cancel()
        val cacheKey = Triple(book.stableKey, source.orEmpty(), expand)
        if (!forceReload) {
            releaseCache[cacheKey]?.let { cached ->
                _releasesUi.update { current ->
                    if (current?.book?.stableKey != book.stableKey) current
                    else current.copy(releases = cached, loading = false, error = null)
                }
                return
            }
        }
        releasesJob = viewModelScope.launch {
            _releasesUi.update { current ->
                if (current?.book?.stableKey != book.stableKey) current
                else current.copy(loading = true, error = null)
            }
            try {
                val result = repository.getReleases(book = book, source = source, expandSearch = expand)
                val deduped = result.releases.distinctBy { "${it.source}:${it.sourceId}" }
                releaseCache[cacheKey] = deduped
                _releasesUi.update { current ->
                    if (current?.book?.stableKey != book.stableKey) current
                    else {
                        val fmt = if (current.formatFilter != ShelfmarkReleasesUi.ALL_FILTER &&
                            deduped.none { it.displayFormat.ifBlank { "OTHER" }.equals(current.formatFilter, ignoreCase = true) }
                        ) {
                            ShelfmarkReleasesUi.ALL_FILTER
                        } else {
                            current.formatFilter
                        }
                        current.copy(releases = deduped, loading = false, error = null, formatFilter = fmt)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _releasesUi.update { current ->
                    if (current?.book?.stableKey != book.stableKey) current
                    else current.copy(loading = false, error = ShelfmarkRepository.userMessage(e))
                }
            }
        }
    }

    private fun runDownloadAction(downloadId: String, successMessage: String?, block: suspend () -> Unit) {
        if (downloadId in _busyDownloadIds.value) return
        viewModelScope.launch {
            _busyDownloadIds.update { it + downloadId }
            try {
                block()
                if (successMessage != null) message.value = successMessage
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = ShelfmarkRepository.userMessage(e)
            } finally {
                _busyDownloadIds.update { it - downloadId }
            }
        }
    }

    private fun recordRecentQuery(query: String) {
        val next = (listOf(query) + _recentQueries.value.filterNot { it.equals(query, ignoreCase = true) }).take(6)
        _recentQueries.value = next
        viewModelScope.launch { app.preferences.shelfmarkRecentQueries(next) }
    }
}
