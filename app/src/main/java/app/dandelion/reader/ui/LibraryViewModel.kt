package app.dandelion.reader.ui

import android.app.Application
import android.net.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.*
import app.dandelion.reader.network.RouteDraft
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class Destination(val label: String) {
    LIBRARY("Library"),
    READING("Reading"),
    BROWSE("Browse"),
    DOWNLOADED("Downloaded"),
}
data class LibraryQuery(val destination: Destination = Destination.LIBRARY, val text: String = "", val filterKind: String = "", val filter: String = "")
data class LibraryStats(
    val total: Int = 0,
    val reading: Int = 0,
    val finished: Int = 0,
    val downloadedCount: Int = 0,
    val downloadedBytes: Long = 0,
)
data class LibraryUi(
    val books: List<LibraryBook> = emptyList(),
    val allBooks: List<LibraryBook> = emptyList(),
    val query: LibraryQuery = LibraryQuery(),
    val online: Boolean = true,
    val stats: LibraryStats = LibraryStats(),
    val booksByDestination: Map<Destination, List<LibraryBook>> = emptyMap(),
) {
    fun booksFor(destination: Destination): List<LibraryBook> =
        booksByDestination[destination] ?: if (destination == query.destination) books else emptyList()
}

internal fun partitionBooksByDestination(all: List<LibraryBook>, filter: LibraryQuery): Map<Destination, List<LibraryBook>> {
    val search = SearchQuery(filter.text)
    val filtered = all.filter { item ->
        val filterMatch = when (filter.filterKind) {
            "author" -> item.book.authors.any { it == filter.filter }
            "tag" -> item.book.tags.any { it == filter.filter }
            "status" -> when (filter.filter) {
                "finished" -> item.progress?.finished == true
                "reading" -> item.progress?.let { it.started && !it.finished } == true
                "unread" -> item.progress == null || !item.progress.started
                else -> true
            }
            else -> true
        }
        filterMatch && search.matches(item.book.searchText)
    }
    val alphaSorted = filtered
        .map { it to (normalizeSearch(it.book.title) to normalizeSearch(it.book.author)) }
        .sortedWith(compareBy({ it.second.first }, { it.second.second }))
        .map { it.first }
    return mapOf(
        Destination.LIBRARY to alphaSorted.filter { it.book.available },
        Destination.READING to filtered
            .filter { it.progress?.let { p -> p.started && !p.finished } == true }
            .sortedByDescending { it.progress?.lastRead },
        Destination.DOWNLOADED to alphaSorted.filter { it.download?.state == DownloadEntity.READY },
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
    val importingLocal = MutableStateFlow(false)
    val connectionBusy = MutableStateFlow(false)
    val connectionError = MutableStateFlow<String?>(null)
    val message = MutableStateFlow<String?>(null)
    val openReader = MutableStateFlow<String?>(null)
    val downloadFocus = saved.getStateFlow<String?>("downloadFocus", null)
    private val pendingOpen = saved.getStateFlow<String?>("pendingOpen", null)
    val editingConnection = saved.getStateFlow("editingConnection", false)
    val addingServer = saved.getStateFlow("addingServer", false)
    val destination: StateFlow<Destination> = saved.getStateFlow("destination", Destination.LIBRARY.name)
        .map { runCatching { Destination.valueOf(it) }.getOrDefault(Destination.LIBRARY) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Destination.LIBRARY)
    val searchState = TextFieldState(initialText = saved.get<String>("query") ?: "")
    private val query = combine(destination, saved.getStateFlow("query", ""),
        saved.getStateFlow("filterKind", ""), saved.getStateFlow("filter", "")) { tab, text, kind, filter ->
        LibraryQuery(tab, text, kind, filter)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LibraryQuery())
    private val books = connection.flatMapLatest { current ->
        if (current == null) repository.dao.observeLocalBooks() else repository.dao.observeBooks(current.libraryKey)
    }.onEach { list ->
        hasLocalBooks.value = list.any { it.book.isLocal }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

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
    val ui = combine(books, query, online) { all, filter, connected ->
        val byDestination = partitionBooksByDestination(all, filter)
        val visible = byDestination[filter.destination].orEmpty()
        val downloaded = all.filter { it.download?.state == DownloadEntity.READY }
        val stats = LibraryStats(
            total = all.size,
            reading = all.count { it.progress?.let { p -> p.started && !p.finished } == true },
            finished = all.count { it.progress?.finished == true },
            downloadedCount = downloaded.size,
            downloadedBytes = downloaded.sumOf { it.download?.bytes?.coerceAtLeast(0L) ?: 0L },
        )
        LibraryUi(visible, all, filter, connected, stats, byDestination)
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
            hasLocalBooks.value = withContext(Dispatchers.IO) { repository.dao.books(LOCAL_LIBRARY_KEY).isNotEmpty() }
            initialized.value = true
            if (app.connections.unreadable) connectionError.value = "Your saved connection could not be unlocked. Connect again."
            onResume()
        }
        viewModelScope.launch {
            pendingOpen.flatMapLatest { id -> if (id == null) flowOf(null) else repository.dao.observeBook(id) }
                .collect { selected ->
                    if (selected?.download?.state == DownloadEntity.READY && repository.localPdf(selected.book.id) != null) {
                        saved["pendingOpen"] = null; saved["downloadFocus"] = null; openReader.value = selected.book.id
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
        saved["filterKind"] = kind; saved["filter"] = value
        if (kind == "status" && (value == "finished" || value == "unread") && query.value.destination == Destination.READING) {
            destination(Destination.LIBRARY)
        }
    }
    fun editConnection(value: Boolean) {
        saved["editingConnection"] = value
        if (value) saved["addingServer"] = false
        connectionError.value = null
    }
    fun addServer(value: Boolean) {
        saved["addingServer"] = value
        if (value) saved["editingConnection"] = false
        connectionError.value = null
    }
    fun connect(address: String, username: String, password: String, http: Boolean) {
        connect(listOf(RouteDraft(address, http)), username, password, existingId = connection.value?.takeIf { !addingServer.value }?.id, name = "")
    }
    fun connect(routes: List<RouteDraft>, username: String, password: String, existingId: String?, name: String) {
        if (connectionBusy.value) return
        viewModelScope.launch {
            connectionBusy.value = true; connectionError.value = null
            try {
                repository.connect(routes, username, password, existingId, name)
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
    fun open(item: LibraryBook) {
        if (item.book.pdfUrl == null && item.download?.state != DownloadEntity.READY) return
        viewModelScope.launch {
            if (repository.localPdf(item.book.id) != null) openReader.value = item.book.id
            else { saved["pendingOpen"] = item.book.id; download(item) }
        }
    }
    fun download(item: LibraryBook) {
        saved["downloadFocus"] = item.book.id
        viewModelScope.launch {
            try { repository.enqueue(item.book) }
            catch (e: Exception) { if (e is CancellationException) throw e; message.value = LibraryRepository.userMessage(e) }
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
                message.value = "Removed local downloads"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                message.value = LibraryRepository.userMessage(e)
            }
        }
    }
    fun unread(id: String) { viewModelScope.launch { repository.markUnread(id) } }
    fun restart(item: LibraryBook) { viewModelScope.launch { repository.markUnread(item.book.id); open(item) } }
    fun appTheme(value: AppTheme) { viewModelScope.launch { app.preferences.appTheme(value) } }
    fun mode(value: ReadingMode) { viewModelScope.launch { app.preferences.mode(value) } }
    fun appMode(value: AppMode) { viewModelScope.launch { app.preferences.appMode(value) } }
    fun pageTheme(value: PageTheme) { viewModelScope.launch { app.preferences.pageTheme(value) } }
    fun keepAwake(value: Boolean) { viewModelScope.launch { app.preferences.keepAwake(value) } }
    fun cropMargins(value: Boolean) { viewModelScope.launch { app.preferences.cropMargins(value) } }
    fun pdfTapZones(value: Boolean) { viewModelScope.launch { app.preferences.pdfTapZones(value) } }
    fun pdfDoublePageLandscape(value: Boolean) { viewModelScope.launch { app.preferences.pdfDoublePageLandscape(value) } }
    fun importLocalPdf(uri: Uri) {
        if (importingLocal.value) return
        viewModelScope.launch {
            importingLocal.value = true
            try {
                val book = repository.importLocalPdf(uri)
                hasLocalBooks.value = true
                editConnection(false)
                addServer(false)
                openReader.value = book.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = LibraryRepository.userMessage(e)
            } finally {
                importingLocal.value = false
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
    fun clearReadingHistory() {
        viewModelScope.launch {
            runCatching { repository.clearReadingHistory() }
            message.value = "Reading history cleared"
        }
    }
    override fun onCleared() { runCatching { connectivity.unregisterNetworkCallback(callback) } }
}
