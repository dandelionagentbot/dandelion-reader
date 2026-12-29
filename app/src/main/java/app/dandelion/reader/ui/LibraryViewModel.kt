package app.dandelion.reader.ui

import android.app.Application
import android.content.Intent
import android.net.*
import android.os.Build
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.ai.OpenRouterConfig
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.RouteDraft
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

enum class Destination(val label: String) {
    LIBRARY("Library"),
    READING("Reading"),
    BROWSE("Browse"),
    DOWNLOADED("Downloaded"),
}

@Composable
@ReadOnlyComposable
fun Destination.localizedLabel(): String = when (this) {
    Destination.LIBRARY -> tr("Library", "Biblioteca", LocalAppLanguage.current)
    Destination.READING -> tr("Reading", "Leyendo", LocalAppLanguage.current)
    Destination.BROWSE -> tr("Browse", "Explorar", LocalAppLanguage.current)
    Destination.DOWNLOADED -> tr("Downloaded", "Descargados", LocalAppLanguage.current)
}
data class LibraryQuery(
    val destination: Destination = Destination.LIBRARY,
    val text: String = "",
    val filterKind: String = "",
    val filter: String = "",
    val statusFilter: BookStatusFilter = BookStatusFilter.ALL,
    val downloadedOnly: Boolean = false,
    val authorFilter: String = "",
    val tagFilter: String = "",
    val seriesFilter: String = "",
    val shelfId: String? = null,
    val sort: BookSort = BookSort.ALPHABETICAL,
    val ascending: Boolean = true,
    val groupBySeries: Boolean = false,
    val hideNonPdf: Boolean = false,
) {
    val effectiveStatus: BookStatusFilter
        get() = if (statusFilter != BookStatusFilter.ALL) statusFilter else when {
            filterKind == "status" && filter == "reading" -> BookStatusFilter.READING
            filterKind == "status" && filter == "finished" -> BookStatusFilter.FINISHED
            filterKind == "status" && filter == "unread" -> BookStatusFilter.UNREAD
            else -> BookStatusFilter.ALL
        }

    val effectiveAuthor: String
        get() = authorFilter.ifBlank { if (filterKind == "author") filter else "" }

    val effectiveTag: String
        get() = tagFilter.ifBlank { if (filterKind == "tag") filter else "" }

    val effectiveSeries: String
        get() = seriesFilter.ifBlank { if (filterKind == "series") filter else "" }

    val hasActiveFilters: Boolean
        get() = effectiveStatus != BookStatusFilter.ALL ||
            downloadedOnly ||
            hideNonPdf ||
            effectiveAuthor.isNotBlank() ||
            effectiveTag.isNotBlank() ||
            effectiveSeries.isNotBlank()
}

data class LibraryStats(
    val total: Int = 0,
    val reading: Int = 0,
    val finished: Int = 0,
    val downloadedCount: Int = 0,
    val downloadedBytes: Long = 0,
    val removableDownloadsCount: Int = 0,
    val removableDownloadsBytes: Long = 0,
)
data class LibraryUi(
    val books: List<LibraryBook> = emptyList(),
    val allBooks: List<LibraryBook> = emptyList(),
    val query: LibraryQuery = LibraryQuery(),
    val online: Boolean = true,
    val stats: LibraryStats = LibraryStats(),
    val booksByDestination: Map<Destination, List<LibraryBook>> = emptyMap(),
    val gridColumns: Int = 3,
    val shelves: List<BookShelfEntity> = emptyList(),
    val selectedShelfId: String? = null,
    val shelfBookIds: Map<String, Set<String>> = emptyMap(),
    val shelvesByBookId: Map<String, List<BookShelfEntity>> = emptyMap(),
    val localFolders: List<LocalFolderEntity> = emptyList(),
    val folderSourceByBookId: Map<String, String> = emptyMap(),
) {
    val selectedShelf: BookShelfEntity?
        get() = selectedShelfId?.let { sid -> shelves.firstOrNull { it.id == sid } }

    fun booksFor(destination: Destination): List<LibraryBook> =
        booksByDestination[destination] ?: if (destination == query.destination) books else emptyList()

    fun shelfBookCount(shelfId: String?, destination: Destination): Int {
        val scoped = when (destination) {
            Destination.LIBRARY -> allBooks.filter { it.book.available }
            Destination.READING -> allBooks.filter { it.progress?.let { p -> p.started && !p.finished } == true }
            Destination.DOWNLOADED -> allBooks.filter { it.download?.state == DownloadEntity.READY }
            Destination.BROWSE -> allBooks
        }
        if (shelfId == null) return scoped.size
        val ids = shelfBookIds[shelfId].orEmpty()
        return scoped.count { it.book.id in ids }
    }
}

internal fun partitionBooksByDestination(
    all: List<LibraryBook>,
    filter: LibraryQuery,
    shelfBookIds: Set<String>? = null,
): Map<Destination, List<LibraryBook>> {
    val search = SearchQuery(filter.text)
    val author = filter.effectiveAuthor
    val tag = filter.effectiveTag
    val series = filter.effectiveSeries
    val status = filter.effectiveStatus

    val filtered = all.filter { item ->
        val matchesShelf = shelfBookIds == null || item.book.id in shelfBookIds
        val matchesAuthor = author.isBlank() || item.book.authors.any { it.equals(author, ignoreCase = true) }
        val matchesTag = tag.isBlank() || item.book.tags.any { it.equals(tag, ignoreCase = true) }
        val matchesSeries = series.isBlank() || item.book.series.equals(series, ignoreCase = true)
        val matchesDownloaded = !filter.downloadedOnly || item.download?.state == DownloadEntity.READY
        val matchesPdf = !filter.hideNonPdf || item.book.readable || item.download?.state == DownloadEntity.READY
        val matchesStatus = when (status) {
            BookStatusFilter.ALL -> true
            BookStatusFilter.FINISHED -> item.progress?.finished == true
            BookStatusFilter.READING -> item.progress?.let { it.started && !it.finished } == true
            BookStatusFilter.UNREAD -> item.progress == null || !item.progress.started
        }
        matchesShelf && matchesAuthor && matchesTag && matchesSeries && matchesDownloaded && matchesPdf && matchesStatus &&
            search.matches(item.book.searchText)
    }

    val dir = if (filter.ascending) 1 else -1
    val comparator = Comparator<LibraryBook> { a, b ->
        val primary = when (filter.sort) {
            BookSort.ALPHABETICAL -> normalizeSearch(a.book.title).compareTo(normalizeSearch(b.book.title)) * dir
            BookSort.LAST_READ -> (a.progress?.lastRead ?: 0L).compareTo(b.progress?.lastRead ?: 0L) * dir
            BookSort.RECENTLY_ADDED -> {
                val tsA = a.book.publishedAt.takeIf { it > 0L } ?: a.book.seenAt
                val tsB = b.book.publishedAt.takeIf { it > 0L } ?: b.book.seenAt
                tsA.compareTo(tsB) * dir
            }
            BookSort.AUTHOR -> {
                val aa = normalizeSearch(a.book.author)
                val bb = normalizeSearch(b.book.author)
                when {
                    aa.isBlank() && bb.isBlank() -> 0
                    aa.isBlank() -> 1
                    bb.isBlank() -> -1
                    else -> aa.compareTo(bb) * dir
                }
            }
            BookSort.SERIES -> {
                val sa = normalizeSearch(a.book.series)
                val sb = normalizeSearch(b.book.series)
                when {
                    sa.isBlank() && sb.isBlank() -> 0
                    sa.isBlank() -> 1
                    sb.isBlank() -> -1
                    else -> sa.compareTo(sb) * dir
                }
            }
            BookSort.UNREAD_FIRST -> {
                fun rank(item: LibraryBook) = when {
                    item.progress == null || !item.progress.started -> 0
                    !item.progress.finished -> 1
                    else -> 2
                }
                rank(a).compareTo(rank(b)) * dir
            }
        }
        if (primary != 0) primary
        else normalizeSearch(a.book.title).compareTo(normalizeSearch(b.book.title))
    }

    val sorted = filtered.sortedWith(comparator)
    val readingList = filtered.filter { it.progress?.let { p -> p.started && !p.finished } == true }
    val readingSorted = if (filter.sort == BookSort.ALPHABETICAL && filter.ascending) {
        readingList.sortedByDescending { it.progress?.lastRead }
    } else {
        readingList.sortedWith(comparator)
    }

    return mapOf(
        Destination.LIBRARY to sorted.filter { it.book.available },
        Destination.READING to readingSorted,
        Destination.DOWNLOADED to sorted.filter { it.download?.state == DownloadEntity.READY },
    )
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class LibraryViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val app = application as DandelionApplication
    val repository = app.repository
    val connection = app.connections.connection
    val servers = app.connections.servers
    val sync = repository.sync
    val preferences = app.preferences.values.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())
    val initialized = MutableStateFlow(false)
    val hasLocalBooks = MutableStateFlow(false)
    val hasLocalFolders = MutableStateFlow(false)
    val importingLocal = MutableStateFlow(false)
    val connectionBusy = MutableStateFlow(false)
    val openRouterConfig = app.openRouterStore.config

    fun saveOpenRouterConfig(config: OpenRouterConfig) {
        viewModelScope.launch(Dispatchers.IO) { app.openRouterStore.save(config) }
    }

    fun clearOpenRouterConfig() {
        viewModelScope.launch(Dispatchers.IO) { app.openRouterStore.clear() }
    }
    val connectionError = MutableStateFlow<String?>(null)
    val connectionTestResult = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)
    val openReader = MutableStateFlow<String?>(null)
    val shareIntent = MutableStateFlow<Intent?>(null)
    val downloadFocus = saved.getStateFlow<String?>("downloadFocus", null)
    private val pendingOpen = saved.getStateFlow<String?>("pendingOpen", null)
    val editingConnection = saved.getStateFlow("editingConnection", false)
    val addingServer = saved.getStateFlow("addingServer", false)
    val destination: StateFlow<Destination> = saved.getStateFlow("destination", Destination.LIBRARY.name)
        .map { runCatching { Destination.valueOf(it) }.getOrDefault(Destination.LIBRARY) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Destination.LIBRARY)
    val searchState = TextFieldState(initialText = saved.get<String>("query") ?: "")
    private val baseFilters = combine(
        destination,
        saved.getStateFlow("query", ""),
        saved.getStateFlow("statusFilter", BookStatusFilter.ALL.name),
        saved.getStateFlow("downloadedOnly", false),
    ) { tab, text, statusName, downloadedOnly ->
        val status = runCatching { BookStatusFilter.valueOf(statusName) }.getOrDefault(BookStatusFilter.ALL)
        LibraryQuery(destination = tab, text = text, statusFilter = status, downloadedOnly = downloadedOnly)
    }
    private val facetFilters = combine(
        saved.getStateFlow("authorFilter", ""),
        saved.getStateFlow("tagFilter", ""),
        saved.getStateFlow("seriesFilter", ""),
        preferences,
    ) { author, tag, series, prefs ->
        Pair(Triple(author, tag, series), prefs)
    }
    private val query = combine(baseFilters, facetFilters) { base, (facets, prefs) ->
        base.copy(
            authorFilter = facets.first,
            tagFilter = facets.second,
            seriesFilter = facets.third,
            shelfId = prefs.bookSelectedShelfId,
            sort = prefs.bookSort,
            ascending = prefs.bookSortAscending,
            groupBySeries = prefs.bookGroupBySeries,
            hideNonPdf = prefs.bookHideNonPdf,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LibraryQuery())
    private val books = connection.flatMapLatest { current ->
        if (current == null) repository.dao.observeLocalBooks() else repository.dao.observeBooks(current.libraryKey)
    }.onEach { list ->
        hasLocalBooks.value = list.any { it.book.isLocal }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val shelves = connection.flatMapLatest { current ->
        if (current == null) flowOf(emptyList()) else repository.dao.observeShelves(current.libraryKey)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val shelfCrossRefs = connection.flatMapLatest { current ->
        if (current == null) flowOf(emptyList()) else repository.dao.observeShelfCrossRefs(current.libraryKey)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val shelfData = combine(shelves, shelfCrossRefs) { list, refs -> list to refs }

    val localFolders: StateFlow<List<LocalFolderEntity>> = repository.dao.observeLocalFolders()
        .onEach { list ->
            hasLocalFolders.value = list.isNotEmpty()
            repository.updateLocalFoldersPresence(list.isNotEmpty())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val localFolderEntries = repository.dao.observeAllLocalFolderEntries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val folderData = combine(localFolders, localFolderEntries) { folders, entries -> folders to entries }
    private val catalogMeta = combine(shelfData, folderData) { s, f -> s to f }

    val allSessions = repository.dao.observeAllSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val readingHistory = allSessions
        .map { summarizeReadingHistory(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReadingHistorySummary())

    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    val online = MutableStateFlow(connectivity.activeNetwork != null)
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { online.value = true }
        override fun onLost(network: Network) { online.value = connectivity.activeNetwork != null }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { online.value = connectivity.activeNetwork != null }
    }
    val ui = combine(books, catalogMeta, query, online, preferences) { all, meta, filter, connected, prefs ->
        val (shelfList, refs) = meta.first
        val (foldersList, folderEntries) = meta.second
        val effectiveShelf = effectiveBookShelfId(shelfList, filter.shelfId)
        val shelfById = shelfList.associateBy { it.id }
        val bookIdsByShelf = HashMap<String, MutableSet<String>>(shelfList.size)
        val shelvesByBook = HashMap<String, MutableList<BookShelfEntity>>()
        for (ref in refs) {
            val shelfEntity = shelfById[ref.shelfId] ?: continue
            bookIdsByShelf.getOrPut(ref.shelfId) { HashSet() }.add(ref.bookId)
            shelvesByBook.getOrPut(ref.bookId) { ArrayList() }.add(shelfEntity)
        }
        val orderedShelvesByBook = shelvesByBook.mapValues { (_, list) ->
            list.distinctBy { it.id }.sortedWith(compareBy<BookShelfEntity> { it.sortOrder }.thenBy { normalizeSearch(it.name) })
        }
        val folderById = foldersList.associateBy { it.id }
        val folderSourceByBook = HashMap<String, String>(folderEntries.size)
        for (entry in folderEntries) {
            if (entry.bookId in folderSourceByBook) continue
            val folder = folderById[entry.folderId] ?: continue
            folderSourceByBook[entry.bookId] = LocalFolderSupport.formatFolderSourceLabel(folder.displayName, entry.relativePath)
        }
        val activeShelfBookIds = effectiveShelf?.let { bookIdsByShelf[it] ?: emptySet() }
        val effectiveQuery = filter.copy(shelfId = effectiveShelf)
        val byDestination = partitionBooksByDestination(all, effectiveQuery, activeShelfBookIds)
        val visible = byDestination[effectiveQuery.destination].orEmpty()
        val downloaded = all.filter { it.download?.state == DownloadEntity.READY }
        val removable = downloaded.filterNot { it.book.isLocal }
        val stats = LibraryStats(
            total = all.size,
            reading = all.count { it.progress?.let { p -> p.started && !p.finished } == true },
            finished = all.count { it.progress?.finished == true },
            downloadedCount = downloaded.size,
            downloadedBytes = downloaded.sumOf { it.download?.bytes?.coerceAtLeast(0L) ?: 0L },
            removableDownloadsCount = removable.size,
            removableDownloadsBytes = removable.sumOf { it.download?.bytes?.coerceAtLeast(0L) ?: 0L },
        )
        LibraryUi(
            books = visible,
            allBooks = all,
            query = effectiveQuery,
            online = connected,
            stats = stats,
            booksByDestination = byDestination,
            gridColumns = prefs.bookGridColumns,
            shelves = shelfList,
            selectedShelfId = effectiveShelf,
            shelfBookIds = bookIdsByShelf,
            shelvesByBookId = orderedShelvesByBook,
            localFolders = foldersList,
            folderSourceByBookId = folderSourceByBook,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LibraryUi())

    init {
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }
        viewModelScope.launch {
            snapshotFlow { searchState.text.toString() }
                .distinctUntilChanged()
                .collect { text ->
                    if (saved.get<String>("query") != text) saved["query"] = text
                }
        }
        viewModelScope.launch {
            app.initialized.await()
            val (localPresent, foldersPresent) = withContext(Dispatchers.IO) {
                repository.dao.books(LOCAL_LIBRARY_KEY).isNotEmpty() to repository.dao.localFolders().isNotEmpty()
            }
            hasLocalBooks.value = localPresent
            hasLocalFolders.value = foldersPresent
            repository.updateLocalFoldersPresence(foldersPresent)
            initialized.value = true
            if (app.connections.unreadable) connectionError.value = tr("Your saved connection could not be unlocked. Connect again.", "No se pudo desbloquear tu conexión guardada. Vuelve a conectar.")
            onResume()
        }
        viewModelScope.launch {
            pendingOpen.flatMapLatest { id -> if (id == null) flowOf(null) else repository.dao.observeBook(id) }
                .collect { selected ->
                    if (selected?.download?.state == DownloadEntity.READY && repository.localPdf(selected.book.id) != null) {
                        saved["pendingOpen"] = null; saved["downloadFocus"] = null
                        app.pdfPrewarmer.prewarm(selected.book.id)
                        openReader.value = selected.book.id
                    }
                }
        }
        viewModelScope.launch {
            query.map { it.text }.distinctUntilChanged().debounce(450).collectLatest { text ->
                val search = SearchQuery(text)
                if (text.length >= 2 && online.value && books.value.count { search.matches(it.book.searchText) } < 5) {
                    try { repository.searchServer(text) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Cached search stays available. */ }
                }
            }
        }
    }

    fun onResume() {
        if (!initialized.value) return
        viewModelScope.launch {
            repository.reconcileDownloads()
            val current = connection.value ?: return@launch
            val prefs = app.preferences.values.first()
            if (online.value && (prefs.syncKey != current.libraryKey || System.currentTimeMillis() - prefs.lastSync > 15 * 60 * 1000)) {
                repository.refresh(forceFull = false)
            }
        }
    }
    fun destination(value: Destination) { saved["destination"] = value.name }
    fun search(value: String) {
        if (searchState.text.toString() != value) {
            searchState.setTextAndPlaceCursorAtEnd(value)
        }
        saved["query"] = value
    }
    fun filter(kind: String = "", value: String = "") {
        when (kind) {
            "author" -> saved["authorFilter"] = value
            "tag" -> saved["tagFilter"] = value
            "series" -> saved["seriesFilter"] = value
            "status" -> {
                val st = when (value) {
                    "reading" -> BookStatusFilter.READING
                    "finished" -> BookStatusFilter.FINISHED
                    "unread" -> BookStatusFilter.UNREAD
                    else -> BookStatusFilter.ALL
                }
                setStatusFilter(st)
            }
            "" -> clearFilters()
        }
    }
    fun setStatusFilter(status: BookStatusFilter) {
        saved["statusFilter"] = status.name
        if ((status == BookStatusFilter.FINISHED || status == BookStatusFilter.UNREAD) && query.value.destination == Destination.READING) {
            destination(Destination.LIBRARY)
        }
    }
    fun setDownloadedOnly(value: Boolean) { saved["downloadedOnly"] = value }
    fun setAuthorFilter(value: String) { saved["authorFilter"] = value }
    fun setTagFilter(value: String) { saved["tagFilter"] = value }
    fun setSeriesFilter(value: String) { saved["seriesFilter"] = value }
    fun selectShelf(shelfId: String?) {
        viewModelScope.launch { app.preferences.bookSelectedShelfId(shelfId) }
    }
    fun clearFilters(includeShelf: Boolean = false) {
        saved["statusFilter"] = BookStatusFilter.ALL.name
        saved["downloadedOnly"] = false
        saved["authorFilter"] = ""
        saved["tagFilter"] = ""
        saved["seriesFilter"] = ""
        viewModelScope.launch {
            app.preferences.bookHideNonPdf(false)
            if (includeShelf) app.preferences.bookSelectedShelfId(null)
        }
    }
    fun setBookGridColumns(columns: Int) { viewModelScope.launch { app.preferences.bookGridColumns(columns) } }
    fun setBookSort(sort: BookSort, ascending: Boolean) { viewModelScope.launch { app.preferences.bookSort(sort, ascending) } }
    fun setBookGroupBySeries(value: Boolean) { viewModelScope.launch { app.preferences.bookGroupBySeries(value) } }
    fun setBookHideNonPdf(value: Boolean) { viewModelScope.launch { app.preferences.bookHideNonPdf(value) } }
    fun editConnection(value: Boolean) {
        saved["editingConnection"] = value
        if (value) saved["addingServer"] = false
        connectionError.value = null
        connectionTestResult.value = null
    }
    fun addServer(value: Boolean) {
        saved["addingServer"] = value
        if (value) saved["editingConnection"] = false
        connectionError.value = null
        connectionTestResult.value = null
    }
    fun testConnection(routes: List<RouteDraft>, username: String, password: String) {
        if (connectionBusy.value) return
        viewModelScope.launch {
            connectionBusy.value = true
            connectionError.value = null
            connectionTestResult.value = null
            try {
                connectionTestResult.value = repository.testConnection(routes, username, password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                connectionError.value = LibraryRepository.userMessage(e)
            } finally {
                connectionBusy.value = false
            }
        }
    }
    fun connect(address: String, username: String, password: String, http: Boolean) {
        connect(listOf(RouteDraft(address, http)), username, password, existingId = connection.value?.takeIf { !addingServer.value }?.id, name = "")
    }
    fun connect(routes: List<RouteDraft>, username: String, password: String, existingId: String?, name: String) {
        if (connectionBusy.value) return
        val previousServerId = connection.value?.id
        viewModelScope.launch {
            connectionBusy.value = true; connectionError.value = null
            try {
                val savedConn = repository.connect(routes, username, password, existingId, name)
                if (previousServerId != savedConn.id) {
                    app.preferences.bookSelectedShelfId(null)
                }
                editConnection(false); addServer(false); filter(); search(""); destination(Destination.LIBRARY)
                repository.refresh()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { connectionError.value = LibraryRepository.userMessage(e) }
            finally { connectionBusy.value = false }
        }
    }
    fun selectServer(serverId: String) {
        if (connection.value?.id == serverId) return
        viewModelScope.launch {
            app.preferences.bookSelectedShelfId(null)
            repository.selectServer(serverId)
            filter(); search(""); destination(Destination.LIBRARY)
            onResume()
        }
    }
    fun removeServer(serverId: String) {
        viewModelScope.launch {
            try {
                repository.removeServer(serverId)
                editConnection(false); addServer(false); filter(); search("")
                if (connection.value != null) onResume()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }
    fun open(item: LibraryBook, format: BookFormat = item.book.defaultFormat) {
        if (!item.book.readable && item.download?.state != DownloadEntity.READY) return
        if (item.download?.state == DownloadEntity.READY && item.format == BookFormat.PDF) {
            // Start opening & rendering page 1 immediately while Activity transition begins.
            app.pdfPrewarmer.prewarm(item.book.id)
        }
        viewModelScope.launch {
            val localFile = repository.localPdf(item.book.id)
            if (localFile != null) {
                if (BookFormat.fromPath(localFile.path) == BookFormat.PDF) {
                    app.pdfPrewarmer.prewarm(item.book.id)
                }
                openReader.value = item.book.id
            } else {
                saved["pendingOpen"] = item.book.id
                download(item, format)
            }
        }
    }
    fun download(item: LibraryBook, format: BookFormat = item.book.defaultFormat) {
        saved["downloadFocus"] = item.book.id
        viewModelScope.launch {
            try { repository.enqueue(item.book, format) }
            catch (e: Exception) { if (e is CancellationException) throw e; message.value = LibraryRepository.userMessage(e) }
        }
    }
    fun switchFormat(item: LibraryBook, format: BookFormat) {
        if (format.url(item.book) == null) return
        saved["downloadFocus"] = item.book.id
        viewModelScope.launch {
            try {
                repository.removeDownload(item.book.id)
                repository.enqueue(item.book, format)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }
    fun dismissDownload() { saved["downloadFocus"] = null; saved["pendingOpen"] = null }
    fun cancelDownload(id: String) {
        saved["pendingOpen"] = null; saved["downloadFocus"] = null
        viewModelScope.launch { repository.cancelDownload(id) }
    }
    fun removeDownload(id: String) {
        viewModelScope.launch {
            try { repository.removeDownload(id) }
            catch (e: Exception) { if (e is CancellationException) throw e; message.value = LibraryRepository.userMessage(e) }
        }
    }
    fun removeAllDownloads() {
        val key = connection.value?.libraryKey ?: return
        viewModelScope.launch {
            try {
                repository.removeAllDownloads(key)
                message.value = tr("Removed local downloads", "Descargas locales eliminadas")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }
    fun unread(id: String) { viewModelScope.launch { repository.markUnread(id) } }
    fun restart(item: LibraryBook) { viewModelScope.launch { repository.markUnread(item.book.id); open(item) } }
    fun appTheme(value: AppTheme) { viewModelScope.launch { app.preferences.appTheme(value) } }
    fun appLanguage(value: AppLanguage) {
        AppI18n.currentLanguage = value
        viewModelScope.launch { app.preferences.appLanguage(value) }
    }
    fun volumeKeyNavigation(value: Boolean) { viewModelScope.launch { app.preferences.volumeKeyNavigation(value) } }
    fun readerMiniHud(value: Boolean) { viewModelScope.launch { app.preferences.readerMiniHud(value) } }
    fun hapticChapterSwipe(value: Boolean) { viewModelScope.launch { app.preferences.hapticChapterSwipe(value) } }
    fun mode(value: ReadingMode) { viewModelScope.launch { app.preferences.mode(value) } }
    fun appMode(value: AppMode) { viewModelScope.launch { app.preferences.appMode(value) } }
    fun pageTheme(value: PageTheme) { viewModelScope.launch { app.preferences.pageTheme(value) } }
    fun keepAwake(value: Boolean) { viewModelScope.launch { app.preferences.keepAwake(value) } }
    fun cropMargins(value: Boolean) { viewModelScope.launch { app.preferences.cropMargins(value) } }
    fun pdfTapZones(value: Boolean) { viewModelScope.launch { app.preferences.pdfTapZones(value) } }
    fun pdfDimming(value: Float) { viewModelScope.launch { app.preferences.pdfDimming(value) } }
    fun pdfDoublePageLandscape(value: Boolean) { viewModelScope.launch { app.preferences.pdfDoublePageLandscape(value) } }
    fun pdfDoublePageRtl(value: Boolean) { viewModelScope.launch { app.preferences.pdfDoublePageRtl(value) } }
    fun importLocalPdf(uri: Uri) = importLocalPdfs(listOf(uri), openWhenSingle = true)

    fun importLocalPdfs(uris: List<Uri>, openWhenSingle: Boolean = uris.size == 1) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            importingLocal.value = true
            var imported = 0
            var lastBook: BookEntity? = null
            var lastError: String? = null
            try {
                for (uri in uris) {
                    try {
                        lastBook = repository.importLocalPdf(uri)
                        imported++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastError = LibraryRepository.userMessage(e)
                    }
                }
                if (imported > 0) {
                    hasLocalBooks.value = true
                    editConnection(false)
                    addServer(false)
                    if (openWhenSingle && imported == 1 && lastBook != null) {
                        if (BookFormat.fromPath(repository.localPdf(lastBook.id)?.path) == BookFormat.PDF) {
                            app.pdfPrewarmer.prewarm(lastBook.id)
                        }
                        openReader.value = lastBook.id
                    } else {
                        message.value = if (lastError == null) {
                            if (imported == 1) tr("Imported 1 book", "1 libro importado")
                            else tr("Imported $imported books", "$imported libros importados")
                        } else {
                            tr("Imported $imported books (some failed: $lastError)", "$imported libros importados (algunos fallaron: $lastError)")
                        }
                    }
                } else if (lastError != null) {
                    message.value = lastError
                }
            } finally {
                importingLocal.value = false
            }
        }
    }

    fun updateLocalBookMetadata(
        id: String,
        title: String,
        authorsText: String,
        series: String,
        tagsText: String,
        description: String,
        publisher: String? = null,
    ) {
        viewModelScope.launch {
            try {
                val authors = authorsText.split(",").map { it.trim() }.filter { it.isNotBlank() }
                val tags = tagsText.split(",").map { it.trim() }.filter { it.isNotBlank() }
                repository.updateLocalBookMetadata(id, title, authors, series, tags, description, publisher)
                message.value = tr("Updated book details", "Detalles del libro actualizados")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun refreshLocalBookMetadata(id: String) {
        viewModelScope.launch {
            try {
                val updated = repository.refreshLocalBookMetadata(id)
                if (updated != null) {
                    message.value = tr("Refreshed metadata", "Metadatos actualizados")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }
    fun removeLocalBook(id: String) {
        viewModelScope.launch {
            try {
                repository.removeLocalBook(id)
                hasLocalBooks.value = withContext(Dispatchers.IO) { repository.dao.books(LOCAL_LIBRARY_KEY).isNotEmpty() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun addLocalFolder(treeUri: Uri) {
        viewModelScope.launch {
            importingLocal.value = true
            try {
                val (folder, summary) = repository.addLocalFolder(treeUri)
                hasLocalFolders.value = true
                hasLocalBooks.value = withContext(Dispatchers.IO) { repository.dao.books(LOCAL_LIBRARY_KEY).isNotEmpty() }
                editConnection(false)
                addServer(false)
                message.value = LocalFolderSupport.formatAddFolderMessage(folder.displayName, summary)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            } finally {
                importingLocal.value = false
            }
        }
    }

    fun removeLocalFolder(folderId: String) {
        viewModelScope.launch {
            try {
                repository.removeLocalFolder(folderId)
                val (localPresent, foldersPresent) = withContext(Dispatchers.IO) {
                    repository.dao.books(LOCAL_LIBRARY_KEY).isNotEmpty() to repository.dao.localFolders().isNotEmpty()
                }
                hasLocalBooks.value = localPresent
                hasLocalFolders.value = foldersPresent
                message.value = tr("Removed local folder", "Carpeta local eliminada")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }

    fun rescanLocalFolders() {
        viewModelScope.launch {
            try {
                val summary = repository.scanLocalFolders()
                hasLocalBooks.value = withContext(Dispatchers.IO) { repository.dao.books(LOCAL_LIBRARY_KEY).isNotEmpty() }
                message.value = LocalFolderSupport.formatRescanSummaryMessage(summary)
                    ?: tr("Local folders are up to date", "Las carpetas locales están al día")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }
    suspend fun annotationSummary(bookId: String): BookAnnotationSummary =
        repository.annotationSummary(bookId)

    fun sharePdf(item: LibraryBook, includeAnnotations: Boolean = false) {
        viewModelScope.launch {
            var tempAnnotated: File? = null
            try {
                val file = repository.localPdf(item.book.id) ?: run {
                    message.value = tr("Download this book first to share it.", "Descarga este libro primero para compartirlo.")
                    return@launch
                }
                val prepared = repository.prepareBookForExport(item.book.id, file, includeAnnotations)
                if (prepared != file) tempAnnotated = prepared
                val staged = withContext(Dispatchers.IO) {
                    PdfExport.stageForShare(getApplication(), prepared, item.book.title, item.book.id)
                }
                shareIntent.value = PdfExport.shareIntent(getApplication(), staged, item.book.title)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message.value = tr("Could not prepare file for sharing.", "No se pudo preparar el archivo para compartirlo.")
            } finally {
                tempAnnotated?.delete()
            }
        }
    }
    fun exportPdfToDownloads(item: LibraryBook, includeAnnotations: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        viewModelScope.launch {
            var tempAnnotated: File? = null
            try {
                val file = repository.localPdf(item.book.id) ?: run {
                    message.value = tr("Download this book first to export it.", "Descarga este libro primero para exportarlo.")
                    return@launch
                }
                val prepared = repository.prepareBookForExport(item.book.id, file, includeAnnotations)
                if (prepared != file) tempAnnotated = prepared
                val result = withContext(Dispatchers.IO) {
                    PdfExport.exportToDownloads(getApplication(), prepared, item.book.title)
                }
                message.value = tr("Saved to ${result.folderLabel}", "Guardado en ${result.folderLabel}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = if (e is InsufficientStorageException) {
                    LibraryRepository.userMessage(e)
                } else {
                    tr("Could not save file to Downloads.", "No se pudo guardar el archivo en Descargas.")
                }
            } finally {
                tempAnnotated?.delete()
            }
        }
    }
    fun exportPdfToUri(item: LibraryBook, destinationUri: Uri, includeAnnotations: Boolean = false) {
        viewModelScope.launch {
            var tempAnnotated: File? = null
            try {
                val file = repository.localPdf(item.book.id) ?: run {
                    message.value = tr("Download this book first to export it.", "Descarga este libro primero para exportarlo.")
                    return@launch
                }
                val prepared = repository.prepareBookForExport(item.book.id, file, includeAnnotations)
                if (prepared != file) tempAnnotated = prepared
                withContext(Dispatchers.IO) {
                    PdfExport.exportToUri(getApplication(), prepared, destinationUri)
                }
                message.value = tr("File saved", "Archivo guardado")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = if (e is InsufficientStorageException) {
                    LibraryRepository.userMessage(e)
                } else {
                    tr("Could not save file.", "No se pudo guardar el archivo.")
                }
            } finally {
                tempAnnotated?.delete()
            }
        }
    }
    fun clearReadingHistory() {
        viewModelScope.launch {
            runCatching { repository.clearReadingHistory() }
            message.value = tr("Reading history cleared", "Historial de lectura borrado")
        }
    }
    override fun onCleared() { runCatching { connectivity.unregisterNetworkCallback(callback) } }
}
