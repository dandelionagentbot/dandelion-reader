package app.dandelion.reader.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import android.app.Application
import android.app.DesktopAndroidContext
import app.dandelion.reader.ai.OpenRouterModel
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.localmanga.DesktopExtensionLoader
import app.dandelion.reader.localmanga.LOCAL_MANGA_SERVER_ID
import app.dandelion.reader.localmanga.LocalMangaEngine
import app.dandelion.reader.localmanga.MihonInjektBootstrap
import app.dandelion.reader.network.*
import app.dandelion.reader.reader.*
import app.dandelion.reader.tts.SupertonicModelManager
import app.dandelion.reader.ui.*
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class DesktopAppContainer(
    val paths: DesktopPaths = DesktopPaths(),
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
    val db: DesktopDatabase
    val covers: DesktopCovers
    val preferences: DesktopPreferences
    val vault: DesktopSecretVault
    val calibreStore: DesktopConnectionStore
    val shelfmarkStore: DesktopShelfmarkStore
    val suwayomiStore: DesktopSuwayomiStore
    val openRouterStore: DesktopOpenRouterStore
    val localMangaEngine: LocalMangaEngine
    val libraryRepo: DesktopLibraryRepository
    val shelfmarkRepo: DesktopShelfmarkRepository
    val mangaRepo: DesktopMangaRepository
    val ttsModelManager: SupertonicModelManager
    val appUpdater: DesktopAppUpdater

    init {
        paths.ensureDirectories()
        db = DesktopDatabase(paths.databaseFile)
        preferences = DesktopPreferences(paths.preferencesFile)
        vault = DesktopSecretVault(paths.secretsDir)
        calibreStore = DesktopConnectionStore(vault).apply { load() }
        shelfmarkStore = DesktopShelfmarkStore(vault).apply { load() }
        suwayomiStore = DesktopSuwayomiStore(vault).apply { load() }
        openRouterStore = DesktopOpenRouterStore(vault).apply { load() }
        val androidContext = DesktopAndroidContext(paths.localMangaDir)
        val androidApp = Application(androidContext)
        val networkHelper = NetworkHelper(androidContext)
        MihonInjektBootstrap.ensureInitialized(androidApp, androidContext, networkHelper)
        localMangaEngine = LocalMangaEngine(
            rootDir = paths.localMangaDir,
            networkHelper = networkHelper,
            loader = DesktopExtensionLoader(),
        )
        covers = DesktopCovers(paths, db, localMangaEngine)
        libraryRepo = DesktopLibraryRepository(paths, db, calibreStore, preferences, scope, covers)
        shelfmarkRepo = DesktopShelfmarkRepository(shelfmarkStore, scope) {
            scope.launch { libraryRepo.refresh(forceFull = true) }
        }
        mangaRepo = DesktopMangaRepository(paths, db, suwayomiStore, preferences, scope, covers, localMangaEngine)
        mangaRepo.ensureLocalReady()
        ttsModelManager = SupertonicModelManager(File(paths.ttsModelsDir, "supertonic3"))
        appUpdater = DesktopAppUpdater(paths, scope)
        libraryRepo.reconcileDownloads()
        mangaRepo.startPeriodicUpdateChecker()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val scopeJob = scope.coroutineContext[Job]
        scope.cancel()
        if (scopeJob != null && !scopeJob.isCompleted) {
            runCatching {
                runBlocking {
                    withTimeoutOrNull(1_500L) { scopeJob.join() }
                }
            }
        }
        runCatching { covers.clearMemoryCache() }
        runCatching { db.close() }
    }
}

sealed interface ActiveReaderSession {
    data class Pdf(val book: BookEntity, val file: File, val progress: ReadingProgress?) : ActiveReaderSession
    data class Epub(
        val book: BookEntity,
        val file: File,
        val progress: ReadingProgress?,
        val mangaChapter: MangaChapterEntity? = null,
    ) : ActiveReaderSession
    data class Manga(val series: MangaSeriesEntity, val chapter: MangaChapterEntity, val chapters: List<MangaChapterEntity>) : ActiveReaderSession
}

private fun bookReaderSession(book: BookEntity, file: File, progress: ReadingProgress?): ActiveReaderSession =
    if (BookFormat.fromPath(file.path) == BookFormat.EPUB) ActiveReaderSession.Epub(book, file, progress)
    else ActiveReaderSession.Pdf(book, file, progress)

@Composable
fun DandelionDesktopApp(
    container: DesktopAppContainer,
    initialPdfFiles: List<File> = emptyList(),
    initialComicFiles: List<File> = emptyList(),
    onToggleFullscreen: () -> Unit = {},
    onRequestAppExit: () -> Unit = {},
    initialDestination: DesktopDestination? = null,
    initialMangaBrowseSection: String = "sources",
    initialShowLeftCustomizer: Boolean = false,
    initialShowFilterInspector: Boolean = false,
    initialSelectedBookId: String? = null,
    initialSelectedSeriesId: String? = null,
    initialActiveReader: ActiveReaderSession? = null,
    initialExportDialogBookId: String? = null,
    initialShowOpenRouterDialog: Boolean = false,
    initialOpenRouterModelsOverride: List<OpenRouterModel>? = null,
    initialSettingsScrollPx: Int = 0,
    initialSettingsCategory: DesktopSettingsCategory? = null,
    initialServersTab: String? = null,
    updateStateOverride: AppUpdateState? = null,
) {
    val scope = rememberCoroutineScope()
    val prefs by container.preferences.values.collectAsState()
    val books by container.libraryRepo.books.collectAsState(initial = emptyList())
    val bookShelves by container.libraryRepo.shelves.collectAsState(initial = emptyList())
    val bookShelfCrossRefs by container.libraryRepo.shelfCrossRefs.collectAsState(initial = emptyList())
    val bookLocalFolders by container.libraryRepo.localFolders.collectAsState(initial = emptyList())
    val localFolderEntries by container.libraryRepo.localFolderEntries.collectAsState(initial = emptyList())
    val folderSourceByBookId = remember(bookLocalFolders, localFolderEntries) {
        val byId = bookLocalFolders.associateBy { it.id }
        val map = HashMap<String, String>(localFolderEntries.size)
        for (entry in localFolderEntries) {
            val folder = byId[entry.folderId] ?: continue
            map.putIfAbsent(entry.bookId, LocalFolderSupport.formatFolderSourceLabel(folder.displayName, entry.relativePath))
        }
        map
    }
    val sessions by container.libraryRepo.sessions.collectAsState(initial = emptyList())
    val booksSyncing by container.libraryRepo.syncing.collectAsState()
    val booksSyncError by container.libraryRepo.syncError.collectAsState()
    val booksSyncMessage by container.libraryRepo.syncMessage.collectAsState()

    val calibreServers by container.calibreStore.servers.collectAsState()
    val activeCalibre by container.calibreStore.connection.collectAsState()
    val shelfmarkConn by container.shelfmarkStore.connection.collectAsState()
    val shelfmarkConfig by container.shelfmarkRepo.config.collectAsState()
    val shelfmarkStatus by container.shelfmarkRepo.status.collectAsState()
    val shelfmarkStatusError by container.shelfmarkRepo.statusError.collectAsState()
    val shelfmarkSources by container.shelfmarkRepo.sources.collectAsState()

    val suwayomiServers by container.suwayomiStore.servers.collectAsState()
    val activeSuwayomi by container.suwayomiStore.connection.collectAsState()
    val localMode = prefs.mangaLocalMode
    val activeMangaScopeId = if (localMode) LOCAL_MANGA_SERVER_ID else activeSuwayomi?.id
    val openRouterConfig by container.openRouterStore.config.collectAsState()
    val artwork = remember(activeCalibre, activeSuwayomi, shelfmarkConn, localMode) {
        DesktopArtwork(container.covers, activeCalibre, activeSuwayomi?.let(::SuwayomiClient), shelfmarkConn?.let(::ShelfmarkClient), localMode = localMode)
    }
    val mangaCategories by container.mangaRepo.categories.collectAsState(initial = emptyList())
    val mangaLibrary by container.mangaRepo.library.collectAsState(initial = emptyList())
    val mangaUpdates by container.mangaRepo.updates.collectAsState(initial = emptyList())
    val mangaSyncing by container.mangaRepo.syncing.collectAsState()
    val mangaSyncError by container.mangaRepo.syncError.collectAsState()
    val mangaSyncMessage by container.mangaRepo.syncMessage.collectAsState()
    val mangaLocalFolders by container.mangaRepo.localComicFolders.collectAsState(initial = emptyList())
    val localMangaRepos by container.mangaRepo.localRepos.collectAsState()
    val localUpdateStatus by container.mangaRepo.localUpdateStatus.collectAsState()
    val liveUpdateState by container.appUpdater.state.collectAsState()
    val updateState = updateStateOverride ?: liveUpdateState

    var destination by remember {
        mutableStateOf(
            initialDestination ?: if (prefs.appMode == AppMode.MANGA) DesktopDestination.MANGA_LIBRARY else DesktopDestination.BOOKS_LIBRARY,
        )
    }
    var activeReader by remember { mutableStateOf<ActiveReaderSession?>(initialActiveReader) }
    var showLeftCustomizer by remember { mutableStateOf(initialShowLeftCustomizer) }
    var showFilterInspector by remember { mutableStateOf(initialShowFilterInspector) }
    var serversTab by remember { mutableStateOf<String?>(initialServersTab) }

    // Books state
    var bookFilter by remember { mutableStateOf(DesktopBookFilter()) }
    var selectedBookId by remember { mutableStateOf<String?>(initialSelectedBookId) }
    var pendingExportBook by remember(initialExportDialogBookId) {
        mutableStateOf<Pair<LibraryBook, BookAnnotationSummary>?>(
            initialExportDialogBookId?.let { id ->
                container.db.getLibraryBook(id)?.let { lb ->
                    lb to container.db.queryAnnotationSummary(id)
                }
            },
        )
    }

    // Shelfmark state (Android parity: config, enabled ebook sources, sort, pagination, releases cache, activity)
    var shelfmarkQuery by remember { mutableStateOf("") }
    var shelfmarkSearchUi by remember { mutableStateOf(DesktopShelfmarkSearchUi()) }
    var shelfmarkReleasesUi by remember { mutableStateOf<DesktopShelfmarkReleasesUi?>(null) }
    var shelfmarkActivityOpen by remember { mutableStateOf(false) }
    val shelfmarkReleaseCache = remember { HashMap<Triple<String, String, Boolean>, List<ShelfmarkRelease>>() }
    var shelfmarkSearchJob by remember { mutableStateOf<Job?>(null) }
    var shelfmarkReleasesJob by remember { mutableStateOf<Job?>(null) }

    // Manga state
    var mangaFilter by remember(activeMangaScopeId) {
        mutableStateOf(
            MangaLibraryFilter(
                categoryId = prefs.mangaSelectedCategoryId,
                sort = prefs.mangaSort,
                ascending = prefs.mangaSortAscending,
                pushCaughtUpToBottom = prefs.mangaPushCaughtUpToBottom,
            ),
        )
    }
    val serverCategories = mangaCategories.filter { it.serverId == activeMangaScopeId }
    val effectiveShelf = effectiveMangaShelf(serverCategories, mangaLibrary, mangaFilter.categoryId, prefs.mangaShowAllShelf)
    val effectiveFilter = mangaFilter.copy(categoryId = effectiveShelf)
    var selectedSeriesId by remember(activeMangaScopeId) { mutableStateOf<String?>(initialSelectedSeriesId) }
    val selectedSeries by remember(selectedSeriesId) {
        if (selectedSeriesId == null) flowOf(null)
        else container.db.observeMangaSeries(selectedSeriesId!!)
    }.collectAsState(initial = null)
    val selectedSeriesChapters by remember(selectedSeriesId) {
        if (selectedSeriesId == null) flowOf(emptyList())
        else container.db.observeMangaChapters(selectedSeriesId!!)
    }.collectAsState(initial = emptyList())
    var mangaSources by remember(activeMangaScopeId) { mutableStateOf<List<RemoteMangaSource>>(emptyList()) }
    var mangaExtensions by remember(activeMangaScopeId) { mutableStateOf<List<RemoteMangaExtension>>(emptyList()) }
    var mangaExtensionBusyPkgs by remember(activeMangaScopeId) { mutableStateOf<Set<String>>(emptySet()) }
    var repoBusy by remember { mutableStateOf(false) }
    var repoError by remember { mutableStateOf<String?>(null) }
    var requestedMangaBrowseSection by remember { mutableStateOf(initialMangaBrowseSection) }
    var mangaGlobalSearchQuery by remember(activeMangaScopeId) { mutableStateOf("") }
    var mangaGlobalSearchActive by remember(activeMangaScopeId) { mutableStateOf(false) }
    var mangaGlobalSearchResults by remember(activeMangaScopeId) { mutableStateOf<List<DesktopGlobalSearchSourceResult>>(emptyList()) }
    var mangaGlobalSearchJob by remember { mutableStateOf<Job?>(null) }
    var mangaSourceBrowse by remember(activeMangaScopeId) { mutableStateOf<DesktopSourceBrowseState?>(null) }
    var mangaSourceBrowseJob by remember { mutableStateOf<Job?>(null) }
    var mangaServerDownloadStatus by remember(activeMangaScopeId) { mutableStateOf(SuwayomiServerDownloadStatus()) }
    var mangaServerQueueOpen by remember(activeMangaScopeId) { mutableStateOf(false) }

    fun addLocalRepo(rawUrl: String, onAdded: () -> Unit) {
        if (repoBusy) return
        repoBusy = true
        repoError = null
        scope.launch {
            container.mangaRepo.addLocalExtensionRepo(rawUrl)
                .onSuccess {
                    container.mangaRepo.fetchExtensions(false).onSuccess { mangaExtensions = it }
                    onAdded()
                }
                .onFailure { err ->
                    repoError = err.message ?: tr("Unable to add repository.", "No se pudo añadir el repositorio.")
                }
            repoBusy = false
        }
    }

    fun removeLocalRepo(url: String) {
        scope.launch {
            container.mangaRepo.removeLocalExtensionRepo(url)
            container.mangaRepo.fetchExtensions(false).onSuccess { mangaExtensions = it }
        }
    }

    fun recordShelfmarkRecentQuery(q: String) {
        val next = (listOf(q) + prefs.shelfmarkRecentQueries.filterNot { it.equals(q, ignoreCase = true) }).take(6)
        container.preferences.update { it.copy(shelfmarkRecentQueries = next) }
    }

    fun runShelfmarkSearch(rawQuery: String, sort: String = shelfmarkSearchUi.sort, page: Int = 1, append: Boolean = false) {
        val trimmed = rawQuery.trim()
        if (!append && shelfmarkQuery != trimmed) shelfmarkQuery = trimmed
        if (trimmed.isBlank()) {
            shelfmarkSearchJob?.cancel()
            shelfmarkSearchUi = DesktopShelfmarkSearchUi(sort = sort)
            return
        }
        if (!append) recordShelfmarkRecentQuery(trimmed)
        shelfmarkSearchJob?.cancel()
        shelfmarkSearchJob = scope.launch {
            shelfmarkSearchUi = shelfmarkSearchUi.copy(
                query = trimmed,
                sort = sort,
                loading = !append,
                loadingMore = append,
                error = null,
                hasSearched = true,
            )
            container.shelfmarkRepo.search(trimmed, page = page, sort = sort)
                .onSuccess { res ->
                    val merged = if (append) {
                        val existing = shelfmarkSearchUi.books.mapTo(HashSet()) { it.stableKey }
                        shelfmarkSearchUi.books + res.books.distinctBy { it.stableKey }.filterNot { it.stableKey in existing }
                    } else {
                        res.books.distinctBy { it.stableKey }
                    }
                    shelfmarkSearchUi = shelfmarkSearchUi.copy(
                        books = merged,
                        page = res.page,
                        hasMore = res.hasMore,
                        totalFound = res.totalFound,
                        loading = false,
                        loadingMore = false,
                        error = null,
                    )
                }
                .onFailure { err ->
                    if (err !is CancellationException) {
                        shelfmarkSearchUi = shelfmarkSearchUi.copy(
                            loading = false,
                            loadingMore = false,
                            error = DesktopShelfmarkRepository.userMessage(err),
                        )
                    }
                }
        }
    }

    fun loadShelfmarkReleases(book: ShelfmarkBook, source: String?, expand: Boolean, forceReload: Boolean) {
        shelfmarkReleasesJob?.cancel()
        val cacheKey = Triple(book.stableKey, source.orEmpty(), expand)
        if (!forceReload) {
            shelfmarkReleaseCache[cacheKey]?.let { cached ->
                val cur = shelfmarkReleasesUi
                if (cur?.book?.stableKey == book.stableKey) {
                    val fmt = if (cur.formatFilter != DesktopShelfmarkReleasesUi.ALL_FILTER &&
                        cached.none { it.displayFormat.ifBlank { "OTHER" }.equals(cur.formatFilter, ignoreCase = true) }
                    ) DesktopShelfmarkReleasesUi.ALL_FILTER else cur.formatFilter
                    shelfmarkReleasesUi = cur.copy(releases = cached, loading = false, error = null, formatFilter = fmt)
                }
                return
            }
        }
        shelfmarkReleasesJob = scope.launch {
            shelfmarkReleasesUi = shelfmarkReleasesUi?.takeIf { it.book.stableKey == book.stableKey }
                ?.copy(loading = true, error = null) ?: shelfmarkReleasesUi
            container.shelfmarkRepo.fetchReleases(book, source = source, expandSearch = expand)
                .onSuccess { res ->
                    val deduped = res.releases
                    shelfmarkReleaseCache[cacheKey] = deduped
                    val cur = shelfmarkReleasesUi
                    if (cur?.book?.stableKey == book.stableKey) {
                        val fmt = if (cur.formatFilter != DesktopShelfmarkReleasesUi.ALL_FILTER &&
                            deduped.none { it.displayFormat.ifBlank { "OTHER" }.equals(cur.formatFilter, ignoreCase = true) }
                        ) DesktopShelfmarkReleasesUi.ALL_FILTER else cur.formatFilter
                        shelfmarkReleasesUi = cur.copy(releases = deduped, loading = false, error = null, formatFilter = fmt)
                    }
                }
                .onFailure { err ->
                    if (err !is CancellationException) {
                        val cur = shelfmarkReleasesUi
                        if (cur?.book?.stableKey == book.stableKey) {
                            shelfmarkReleasesUi = cur.copy(loading = false, error = DesktopShelfmarkRepository.userMessage(err))
                        }
                    }
                }
        }
    }

    fun openShelfmarkBook(
        book: ShelfmarkBook,
        preferredSource: String? = null,
        recovery: DesktopShelfmarkRecoveryContext? = null,
    ) {
        shelfmarkActivityOpen = false
        shelfmarkReleasesJob?.cancel()
        val savedFmt = if (prefs.shelfmarkFormatFilter == "ALL") DesktopShelfmarkReleasesUi.ALL_FILTER else prefs.shelfmarkFormatFilter
        val savedSort = runCatching { DesktopShelfmarkReleaseSort.valueOf(prefs.shelfmarkReleaseSort) }
            .getOrDefault(DesktopShelfmarkReleaseSort.PDF_FIRST)
        val currentSources = container.shelfmarkRepo.sources.value
        val currentConfig = container.shelfmarkRepo.config.value
        val initialSource = preferredSource?.takeIf { p -> currentSources.any { it.name == p } }
            ?: currentConfig?.defaultReleaseSource?.takeIf { d -> currentSources.any { it.name == d } }
            ?: currentSources.firstOrNull()?.name
        shelfmarkReleasesUi = DesktopShelfmarkReleasesUi(
            book = book,
            selectedSource = initialSource,
            loading = true,
            formatFilter = savedFmt,
            releaseSort = savedSort,
            recovery = recovery,
        )
        scope.launch {
            var targetSource = initialSource
            if (container.shelfmarkRepo.sources.value.isEmpty()) {
                container.shelfmarkRepo.loadConfigAndSources()
                if (shelfmarkReleasesUi?.book?.stableKey != book.stableKey) return@launch
                val loadedSources = container.shelfmarkRepo.sources.value
                val loadedConfig = container.shelfmarkRepo.config.value
                targetSource = preferredSource?.takeIf { p -> loadedSources.any { it.name == p } }
                    ?: loadedConfig?.defaultReleaseSource?.takeIf { d -> loadedSources.any { it.name == d } }
                    ?: loadedSources.firstOrNull()?.name
                shelfmarkReleasesUi = shelfmarkReleasesUi?.copy(selectedSource = targetSource)
            }
            loadShelfmarkReleases(book, targetSource, expand = false, forceReload = false)
        }
    }

    fun tryAnotherShelfmarkRelease(item: ShelfmarkDownloadItem) {
        val recovery = DesktopShelfmarkRecoveryContext(
            failedSource = item.sourceDisplayName ?: item.source,
            failedIndexer = item.indexer,
            failedMessage = item.statusMessage,
            failedDownloadId = item.id,
        )
        val resolved = container.shelfmarkRepo.resolveBookForDownload(item)
        if (resolved != null) {
            openShelfmarkBook(resolved, preferredSource = item.source, recovery = recovery)
            return
        }
        scope.launch {
            container.shelfmarkRepo.search(item.title, page = 1, sort = "relevance").onSuccess { page ->
                val match = page.books.firstOrNull { it.title.equals(item.title, ignoreCase = true) } ?: page.books.firstOrNull()
                if (match != null) openShelfmarkBook(match, preferredSource = item.source, recovery = recovery)
                else {
                    shelfmarkActivityOpen = false
                    runShelfmarkSearch(item.title)
                }
            }
        }
    }

    fun fetchMangaSourcePage(source: RemoteMangaSource, mode: SourceFetchType, page: Int, query: String, append: Boolean) {
        mangaSourceBrowseJob?.cancel()
        mangaSourceBrowseJob = scope.launch {
            container.mangaRepo.browseSource(source.id, mode, if (mode == SourceFetchType.SEARCH) query else "", page)
                .onSuccess { res ->
                    val cur = mangaSourceBrowse
                    if (cur?.source?.id == source.id) {
                        val merged = if (append) (cur.items + res.mangas).distinctBy { it.remoteId } else res.mangas.distinctBy { it.remoteId }
                        mangaSourceBrowse = cur.copy(page = page, hasNextPage = res.hasNextPage, loading = false, error = null, items = merged)
                    }
                }
                .onFailure { err ->
                    if (err !is CancellationException) {
                        val cur = mangaSourceBrowse
                        if (cur?.source?.id == source.id) {
                            mangaSourceBrowse = cur.copy(loading = false, error = err.message ?: tr("Unable to load source.", "No se pudo cargar la fuente."))
                        }
                    }
                }
        }
    }

    fun runMangaGlobalSearch(rawQuery: String) {
        val trimmed = rawQuery.trim()
        mangaGlobalSearchQuery = trimmed
        if (trimmed.isBlank()) {
            mangaGlobalSearchJob?.cancel()
            mangaGlobalSearchActive = false
            mangaGlobalSearchResults = emptyList()
            return
        }
        mangaSourceBrowseJob?.cancel()
        mangaSourceBrowse = null
        mangaGlobalSearchActive = true
        mangaGlobalSearchJob?.cancel()
        mangaGlobalSearchJob = scope.launch {
            if (mangaSources.isEmpty()) {
                container.mangaRepo.fetchSources().onSuccess { fetched ->
                    mangaSources = fetched.sortedBy { it.displayName.lowercase() }
                }
            }
            val pinned = container.preferences.current.mangaPinnedSources
            val targetSources = mangaSources.filter { it.id in pinned } + mangaSources.filter { it.id !in pinned }
            mangaGlobalSearchResults = targetSources.map { DesktopGlobalSearchSourceResult(source = it, loading = true) }
            val semaphore = Semaphore(4)
            coroutineScope {
                for (source in targetSources) {
                    launch {
                        val res = semaphore.withPermit {
                            container.mangaRepo.browseSource(source.id, SourceFetchType.SEARCH, query = trimmed, page = 1)
                        }
                        mangaGlobalSearchResults = mangaGlobalSearchResults.map { item ->
                            if (item.source.id != source.id) item
                            else res.fold(
                                onSuccess = { page -> item.copy(loading = false, items = page.mangas.distinctBy { it.remoteId }, error = null) },
                                onFailure = { err -> item.copy(loading = false, error = err.message ?: tr("Search failed", "Error en la búsqueda")) },
                            )
                        }
                    }
                }
            }
        }
    }

    // Handle CLI PDF/EPUB files passed on launch ("Open with Dandelion Reader")
    LaunchedEffect(initialPdfFiles) {
        for (file in initialPdfFiles) {
            container.libraryRepo.importLocalPdf(file).onSuccess { imported ->
                val path = imported.download?.path ?: file.absolutePath
                activeReader = bookReaderSession(imported.book, File(path), imported.progress)
            }
        }
    }

    // Handle CLI CBZ/CBR comic files passed on launch
    LaunchedEffect(initialComicFiles) {
        for (file in initialComicFiles) {
            container.mangaRepo.importLocalComic(file).onSuccess { series ->
                container.preferences.update { it.copy(appMode = AppMode.MANGA) }
                destination = DesktopDestination.MANGA_LIBRARY
                selectedSeriesId = series.id
                val chs = withContext(Dispatchers.IO) { container.db.queryMangaChapters(series.id) }
                val first = chs.firstOrNull()
                if (first != null && !first.isLocalComicEpubText) {
                    activeReader = ActiveReaderSession.Manga(series, first, chs)
                }
            }
        }
    }

    LaunchedEffect(destination, shelfmarkConn) {
        if (shelfmarkConn == null) {
            container.shelfmarkRepo.clearSession()
            shelfmarkReleaseCache.clear()
            shelfmarkSearchUi = DesktopShelfmarkSearchUi()
            shelfmarkReleasesUi = null
            shelfmarkActivityOpen = false
        } else if (destination == DesktopDestination.BOOKS_BROWSE) {
            if (shelfmarkConfig == null || shelfmarkSources.isEmpty()) {
                container.shelfmarkRepo.loadConfigAndSources()
            }
            val snap = container.shelfmarkRepo.refreshStatus().getOrNull()
            if (snap != null && snap.active.isNotEmpty()) {
                container.shelfmarkRepo.ensurePolling()
            }
        }
    }

    LaunchedEffect(destination, activeMangaScopeId) {
        if (activeMangaScopeId != null && destination == DesktopDestination.MANGA_BROWSE) {
            if (mangaSources.isEmpty()) {
                container.mangaRepo.fetchSources().onSuccess { fetched ->
                    mangaSources = fetched.sortedBy { it.displayName.lowercase() }
                }
            }
            if (mangaExtensions.isEmpty()) {
                container.mangaRepo.fetchExtensions().onSuccess { mangaExtensions = it }
            }
        }
    }

    LaunchedEffect(localMode) {
        if (localMode) {
            mangaServerQueueOpen = false
            withContext(Dispatchers.IO) { container.mangaRepo.ensureLocalReady() }
        }
    }

    DesktopDandelionTheme(theme = prefs.appTheme, language = prefs.appLanguage) {
        val reader = activeReader
        if (reader != null) {
            when (reader) {
                is ActiveReaderSession.Pdf -> DesktopPdfReader(
                    book = reader.book,
                    pdfFile = reader.file,
                    initialProgress = reader.progress,
                    preferences = prefs,
                    db = container.db,
                    openRouterConfig = openRouterConfig,
                    onSaveOpenRouter = container.openRouterStore::save,
                    onClearOpenRouter = container.openRouterStore::clear,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = container.libraryRepo::saveProgress,
                    onRecordSession = container.libraryRepo::recordSession,
                    onToggleFullscreen = onToggleFullscreen,
                    onClose = { activeReader = null },
                    ttsModelManager = container.ttsModelManager,
                )
                is ActiveReaderSession.Epub -> DesktopEpubReader(
                    book = reader.book,
                    epubFile = reader.file,
                    initialProgress = reader.progress,
                    preferences = prefs,
                    db = container.db,
                    openRouterConfig = openRouterConfig,
                    onSaveOpenRouter = container.openRouterStore::save,
                    onClearOpenRouter = container.openRouterStore::clear,
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = { progress ->
                        container.libraryRepo.saveProgress(progress)
                        val comicCh = reader.mangaChapter
                        if (comicCh != null) {
                            scope.launch {
                                container.mangaRepo.updateChapterState(
                                    chapter = comicCh,
                                    isRead = progress.finished,
                                    lastPageRead = progress.page,
                                )
                            }
                        }
                    },
                    onRecordSession = container.libraryRepo::recordSession,
                    onToggleFullscreen = onToggleFullscreen,
                    onClose = { activeReader = null },
                    fontsDir = container.paths.fontsDir,
                    ttsModelManager = container.ttsModelManager,
                )
                is ActiveReaderSession.Manga -> DesktopMangaReader(
                    series = reader.series,
                    chapters = reader.chapters,
                    initialChapter = reader.chapter,
                    preferences = prefs,
                    shelfNames = serverCategories.filter { category ->
                        mangaLibrary.firstOrNull { it.series.id == reader.series.id }?.categoryIds?.contains(category.id) == true
                    }.map { it.name },
                    loadPages = container.mangaRepo::loadChapterPages,
                    onUpdatePreferences = container.preferences::update,
                    onUpdateChapterProgress = { ch, read, page ->
                        scope.launch { container.mangaRepo.updateChapterState(ch, isRead = read, lastPageRead = page) }
                    },
                    onRecordSession = container.libraryRepo::recordSession,
                    onToggleFullscreen = onToggleFullscreen,
                    onClose = { activeReader = null },
                )
            }
            return@DesktopDandelionTheme
        }

        val badges = remember(books, mangaLibrary, mangaUpdates, shelfmarkStatus, bookFilter, mangaFilter, booksSyncing, mangaSyncing, prefs.mangaIncognito, prefs.appMode) {
            LeftColumnBadges(
                booksTotal = books.size,
                booksReading = books.count { it.progress != null && it.progress.started && !it.progress.finished },
                booksBrowseActive = shelfmarkStatus.activeCount,
                booksDownloaded = books.count { it.download?.state == DownloadEntity.READY },
                mangaTotal = mangaLibrary.size,
                mangaUnreadUpdates = mangaUpdates.count { !it.chapter.isRead },
                mangaDownloaded = mangaLibrary.count { it.series.downloadedCount > 0 },
                activeFilters = if (prefs.appMode == AppMode.BOOKS) bookFilter.hasActive else mangaFilter.hasActiveFilters,
                syncing = if (prefs.appMode == AppMode.BOOKS) booksSyncing else mangaSyncing,
                incognito = prefs.mangaIncognito,
            )
        }

        val activeServerLabel = when (prefs.appMode) {
            AppMode.BOOKS -> activeCalibre?.displayName ?: t("Local library", "Biblioteca local")
            AppMode.MANGA -> if (prefs.mangaLocalMode) t("Local mode", "Modo local") else activeSuwayomi?.displayName ?: t("Not connected", "Sin conexión")
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(Ink.Background)
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when {
                        ev.isCtrlPressed && ev.key == Key.B -> {
                            container.preferences.update { it.copy(sidebarCollapsed = !it.sidebarCollapsed) }
                            true
                        }
                        ev.key == Key.F11 -> {
                            onToggleFullscreen(); true
                        }
                        ev.key == Key.F5 || (ev.isCtrlPressed && ev.key == Key.R) -> {
                            scope.launch {
                                if (prefs.appMode == AppMode.BOOKS) container.libraryRepo.refresh(forceFull = true)
                                else container.mangaRepo.syncLibrary(categoryId = effectiveShelf, userInitiated = true)
                            }
                            true
                        }
                        else -> false
                    }
                },
        ) {
            // Configurable Left Column (resizable by dragging its right border, persisted across restarts)
            var leftSidebarWidthDp by remember(prefs.leftSidebarWidthDp, prefs.sidebarWidthPreset) {
                mutableStateOf(prefs.effectiveLeftSidebarWidthDp.toFloat())
            }
            ConfigurableLeftColumn(
                preferences = prefs,
                destination = destination,
                badges = badges,
                activeServerLabel = activeServerLabel,
                widthDpOverride = leftSidebarWidthDp,
                onSwitchMode = { mode ->
                    container.preferences.update { it.copy(appMode = mode) }
                    showFilterInspector = false
                    if (destination != DesktopDestination.SETTINGS) {
                        destination = if (mode == AppMode.BOOKS) DesktopDestination.BOOKS_LIBRARY else DesktopDestination.MANGA_LIBRARY
                    }
                },
                onSelectDestination = { dest ->
                    serversTab = null
                    destination = dest
                    if (dest != DesktopDestination.BOOKS_LIBRARY && dest != DesktopDestination.MANGA_LIBRARY) {
                        showFilterInspector = false
                    }
                },
                onTriggerAction = { action ->
                    when (action) {
                        SidebarItemId.ACTION_SYNC -> scope.launch {
                            if (prefs.appMode == AppMode.BOOKS) container.libraryRepo.refresh(forceFull = true)
                            else container.mangaRepo.syncLibrary(categoryId = effectiveShelf, userInitiated = true)
                        }
                        SidebarItemId.ACTION_IMPORT_PDF -> scope.launch {
                            val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickPdfFiles() }
                            for (f in picked) container.libraryRepo.importLocalPdf(f)
                        }
                        SidebarItemId.ACTION_ADD_FOLDER -> scope.launch {
                            val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickFolder() }
                            if (picked != null) container.libraryRepo.addLocalFolder(picked)
                        }
                        SidebarItemId.ACTION_IMPORT_COMIC -> scope.launch {
                            val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickComicFiles() }
                            for (f in picked) container.mangaRepo.importLocalComic(f)
                        }
                        SidebarItemId.ACTION_ADD_COMIC_FOLDER -> scope.launch {
                            val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickFolder() }
                            if (picked != null) container.mangaRepo.addLocalComicFolder(picked)
                        }
                        SidebarItemId.ACTION_FILTERS -> showFilterInspector = !showFilterInspector
                        SidebarItemId.ACTION_INCOGNITO -> container.preferences.update { it.copy(mangaIncognito = !it.mangaIncognito) }
                        SidebarItemId.ACTION_OPEN_DOWNLOADS -> WindowsPlatform.openInFileManager(container.paths.downloadsRootDir)
                        else -> {}
                    }
                },
                onToggleCollapsed = {
                    container.preferences.update { it.copy(sidebarCollapsed = !it.sidebarCollapsed) }
                },
                onOpenCustomizer = { showLeftCustomizer = true },
                onResetPanelSizes = {
                    container.preferences.update { it.withDefaultPanelSizes() }
                    leftSidebarWidthDp = DesktopAppPreferences().effectiveLeftSidebarWidthDp.toFloat()
                },
            )

            if (prefs.sidebarCollapsed) {
                StaticPanelDivider()
            } else {
                ResizablePanelDivider(
                    currentWidthDp = leftSidebarWidthDp,
                    minWidthDp = DesktopAppPreferences.MIN_LEFT_SIDEBAR_DP.toFloat(),
                    maxWidthDp = DesktopAppPreferences.MAX_LEFT_SIDEBAR_DP.toFloat(),
                    dragDirection = 1f,
                    onWidthPreview = { leftSidebarWidthDp = it },
                    onWidthCommit = { committed -> container.preferences.update { it.copy(leftSidebarWidthDp = committed) } },
                )
            }

            // Main Content Area
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                CompositionLocalProvider(LocalArtwork provides artwork) {
                    when (destination) {
                    DesktopDestination.BOOKS_LIBRARY,
                    DesktopDestination.BOOKS_READING,
                    DesktopDestination.BOOKS_DOWNLOADED,
                    -> DesktopBooksWorkspace(
                        destination = destination,
                        allBooks = books,
                        shelves = bookShelves,
                        shelfCrossRefs = bookShelfCrossRefs,
                        selectedShelfId = prefs.bookSelectedShelfId,
                        localFolders = bookLocalFolders,
                        folderSourceByBookId = folderSourceByBookId,
                        filter = bookFilter,
                        preferences = prefs,
                        syncing = booksSyncing,
                        syncError = booksSyncError,
                        syncMessage = booksSyncMessage,
                        downloadsDirLabel = container.paths.booksDownloadDir.absolutePath,
                        showFilterInspector = showFilterInspector,
                        selectedBookId = selectedBookId,
                        onSelectShelf = { shelfId ->
                            container.preferences.update { it.copy(bookSelectedShelfId = shelfId) }
                        },
                        onDismissSyncMessage = container.libraryRepo::clearSyncMessage,
                        onFilterChange = { bookFilter = it },
                        onUpdatePreferences = container.preferences::update,
                        onSelectBook = { selectedBookId = it },
                        onCloseFilterInspector = { showFilterInspector = false },
                        onOpenBook = { item ->
                            val path = item.download?.path
                            if (path != null && File(path).isFile) {
                                activeReader = bookReaderSession(item.book, File(path), item.progress)
                            } else if (item.book.readable) {
                                container.libraryRepo.enqueueDownload(item.book, item.book.defaultFormat)
                            }
                        },
                        onExportBook = { item ->
                            scope.launch {
                                val summary = withContext(Dispatchers.IO) { container.db.queryAnnotationSummary(item.book.id) }
                                pendingExportBook = item to summary
                            }
                        },
                        onDownloadBook = { book, format -> container.libraryRepo.enqueueDownload(book, format) },
                        onSwitchFormat = { book, format ->
                            scope.launch {
                                container.libraryRepo.removeDownload(book)
                                container.libraryRepo.enqueueDownload(book, format)
                            }
                        },
                        onCancelDownload = container.libraryRepo::cancelDownload,
                        onRemoveDownload = { b -> scope.launch { container.libraryRepo.removeDownload(b) } },
                        onMarkUnread = container.libraryRepo::markUnread,
                        onUpdateLocalMetadata = container.db::updateLocalBookMetadata,
                        onRefreshLocalMetadata = { id -> scope.launch { container.libraryRepo.refreshLocalBookMetadata(id) } },
                        onImportPdf = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickPdfFiles() }
                                for (f in picked) container.libraryRepo.importLocalPdf(f)
                            }
                        },
                        onAddLocalFolder = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickFolder() }
                                if (picked != null) container.libraryRepo.addLocalFolder(picked)
                            }
                        },
                        onOpenSettings = { destination = DesktopDestination.SETTINGS },
                    )

                    DesktopDestination.BOOKS_BROWSE -> DesktopShelfmarkWorkspace(
                        connected = shelfmarkConn != null,
                        libraryBooks = books,
                        librarySyncing = booksSyncing,
                        config = shelfmarkConfig,
                        status = shelfmarkStatus,
                        statusError = shelfmarkStatusError,
                        sources = shelfmarkSources,
                        searchUi = shelfmarkSearchUi,
                        releasesUi = shelfmarkReleasesUi,
                        activityPanelOpen = shelfmarkActivityOpen,
                        recentQueries = prefs.shelfmarkRecentQueries,
                        query = shelfmarkQuery,
                        preferences = prefs,
                        onUpdatePreferences = container.preferences::update,
                        onQueryChange = { shelfmarkQuery = it },
                        onSearch = { q -> runShelfmarkSearch(q) },
                        onClearSearch = {
                            shelfmarkSearchJob?.cancel()
                            shelfmarkSearchUi = DesktopShelfmarkSearchUi(sort = shelfmarkSearchUi.sort)
                        },
                        onSelectSort = { nextSort ->
                            if (shelfmarkSearchUi.sort != nextSort) {
                                shelfmarkSearchUi = shelfmarkSearchUi.copy(sort = nextSort)
                                val activeQ = shelfmarkSearchUi.query.ifBlank { shelfmarkQuery.trim() }
                                if (activeQ.isNotBlank()) runShelfmarkSearch(activeQ, sort = nextSort, page = 1, append = false)
                            }
                        },
                        onLoadMore = {
                            val cur = shelfmarkSearchUi
                            if (!cur.loading && !cur.loadingMore && cur.hasMore && cur.query.isNotBlank()) {
                                runShelfmarkSearch(cur.query, sort = cur.sort, page = cur.page + 1, append = true)
                            }
                        },
                        onRemoveRecentQuery = { q ->
                            container.preferences.update {
                                it.copy(shelfmarkRecentQueries = it.shelfmarkRecentQueries.filterNot { item -> item.equals(q, ignoreCase = true) })
                            }
                        },
                        onClearRecentQueries = {
                            container.preferences.update { it.copy(shelfmarkRecentQueries = emptyList()) }
                        },
                        onSelectBook = { b -> openShelfmarkBook(b) },
                        onCloseReleases = {
                            shelfmarkReleasesJob?.cancel()
                            shelfmarkReleasesUi = null
                        },
                        onSelectReleaseSource = { srcName ->
                            val cur = shelfmarkReleasesUi ?: return@DesktopShelfmarkWorkspace
                            if (cur.selectedSource == srcName && !cur.loading && cur.error == null) return@DesktopShelfmarkWorkspace
                            shelfmarkReleasesUi = cur.copy(
                                selectedSource = srcName,
                                expandedSearch = false,
                                formatFilter = DesktopShelfmarkReleasesUi.ALL_FILTER,
                                indexerFilter = DesktopShelfmarkReleasesUi.ALL_FILTER,
                                error = null,
                            )
                            loadShelfmarkReleases(cur.book, srcName, expand = false, forceReload = false)
                        },
                        onReloadReleases = {
                            val cur = shelfmarkReleasesUi ?: return@DesktopShelfmarkWorkspace
                            loadShelfmarkReleases(cur.book, cur.selectedSource, expand = cur.expandedSearch, forceReload = true)
                        },
                        onExpandReleaseSearch = {
                            val cur = shelfmarkReleasesUi ?: return@DesktopShelfmarkWorkspace
                            shelfmarkReleasesUi = cur.copy(expandedSearch = true, error = null)
                            loadShelfmarkReleases(cur.book, cur.selectedSource, expand = true, forceReload = true)
                        },
                        onFormatFilterChange = { fmt ->
                            val cur = shelfmarkReleasesUi ?: return@DesktopShelfmarkWorkspace
                            val nextFmt = if (cur.formatFilter == fmt) DesktopShelfmarkReleasesUi.ALL_FILTER else fmt
                            val updated = cur.copy(formatFilter = nextFmt)
                            val validIdx = updated.indexerFilter == DesktopShelfmarkReleasesUi.ALL_FILTER ||
                                updated.availableIndexers.any { it.equals(updated.indexerFilter, ignoreCase = true) }
                            shelfmarkReleasesUi = if (validIdx) updated else updated.copy(indexerFilter = DesktopShelfmarkReleasesUi.ALL_FILTER)
                            val stored = if (nextFmt == DesktopShelfmarkReleasesUi.ALL_FILTER) "ALL" else nextFmt
                            container.preferences.update { it.copy(shelfmarkFormatFilter = stored) }
                        },
                        onIndexerFilterChange = { idx ->
                            val cur = shelfmarkReleasesUi ?: return@DesktopShelfmarkWorkspace
                            val nextIdx = if (cur.indexerFilter == idx) DesktopShelfmarkReleasesUi.ALL_FILTER else idx
                            shelfmarkReleasesUi = cur.copy(indexerFilter = nextIdx)
                        },
                        onReleaseSortChange = { sort ->
                            shelfmarkReleasesUi = shelfmarkReleasesUi?.copy(releaseSort = sort)
                            container.preferences.update { it.copy(shelfmarkReleaseSort = sort.name) }
                        },
                        onQueueRelease = { b, rel ->
                            val cur = shelfmarkReleasesUi
                            if (cur != null && cur.queueingReleaseId != null) return@DesktopShelfmarkWorkspace
                            scope.launch {
                                shelfmarkReleasesUi = shelfmarkReleasesUi?.copy(queueingReleaseId = rel.sourceId)
                                container.shelfmarkRepo.queueRelease(b, rel)
                                shelfmarkReleasesUi = shelfmarkReleasesUi?.copy(queueingReleaseId = null)
                            }
                        },
                        onOpenActivityPanel = {
                            shelfmarkActivityOpen = true
                            scope.launch { container.shelfmarkRepo.refreshStatus() }
                        },
                        onCloseActivityPanel = { shelfmarkActivityOpen = false },
                        onRefreshStatus = { scope.launch { container.shelfmarkRepo.refreshStatus() } },
                        onCancelDownload = { id -> scope.launch { container.shelfmarkRepo.cancelDownload(id) } },
                        onRetryDownload = { id -> scope.launch { container.shelfmarkRepo.retryDownload(id) } },
                        onDismissActivity = { id -> scope.launch { container.shelfmarkRepo.dismissActivity(id) } },
                        onClearFinishedActivity = { scope.launch { container.shelfmarkRepo.dismissTerminalItems() } },
                        onTryAnotherRelease = { item -> tryAnotherShelfmarkRelease(item) },
                        onRefreshLibrary = { scope.launch { container.libraryRepo.refresh(forceFull = true) } },
                        onOpenInLibrary = { match ->
                            selectedBookId = match.book.id
                            destination = DesktopDestination.BOOKS_LIBRARY
                        },
                        onOpenServers = { serversTab = "Shelfmark"; destination = DesktopDestination.SERVERS },
                    )

                    DesktopDestination.MANGA_LIBRARY,
                    DesktopDestination.MANGA_UPDATES,
                    DesktopDestination.MANGA_BROWSE,
                    DesktopDestination.MANGA_DOWNLOADED,
                    -> DesktopMangaWorkspace(
                        destination = destination,
                        connected = activeSuwayomi != null,
                        localMode = localMode,
                        categories = displayMangaShelves(serverCategories, mangaLibrary),
                        library = mangaLibrary,
                        updates = mangaUpdates,
                        filter = effectiveFilter,
                        preferences = prefs,
                        syncing = mangaSyncing,
                        syncError = mangaSyncError,
                        syncMessage = mangaSyncMessage,
                        localComicFolders = mangaLocalFolders,
                        localUpdateStatus = localUpdateStatus,
                        selectedSeriesId = selectedSeriesId,
                        selectedSeries = selectedSeries,
                        selectedChapters = selectedSeriesChapters.filter { it.seriesId == selectedSeriesId },
                        sources = mangaSources,
                        extensions = mangaExtensions,
                        extensionBusyPkgs = mangaExtensionBusyPkgs,
                        hasLocalRepos = localMangaRepos.isNotEmpty(),
                        globalSearchQuery = mangaGlobalSearchQuery,
                        globalSearchActive = mangaGlobalSearchActive,
                        globalSearchResults = mangaGlobalSearchResults,
                        sourceBrowse = mangaSourceBrowse,
                        showFilterInspector = showFilterInspector,
                        downloadsDirLabel = container.paths.mangaDownloadDir.absolutePath,
                        onDismissSyncMessage = container.mangaRepo::clearSyncMessage,
                        onImportLocalComic = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickComicFiles() }
                                for (f in picked) container.mangaRepo.importLocalComic(f)
                            }
                        },
                        onAddComicFolder = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickFolder() }
                                if (picked != null) container.mangaRepo.addLocalComicFolder(picked)
                            }
                        },
                        onRemoveLocalComicSeries = { s ->
                            scope.launch {
                                container.mangaRepo.removeLocalComicSeries(s.id)
                                if (selectedSeriesId == s.id) selectedSeriesId = null
                            }
                        },
                        onFilterChange = { mangaFilter = it },
                        onUpdatePreferences = container.preferences::update,
                        onSelectSeries = { sid ->
                            selectedSeriesId = sid
                            if (sid != null) {
                                val entity = mangaLibrary.firstOrNull { it.series.id == sid }?.series
                                    ?: container.db.getMangaSeries(sid)
                                if (entity != null && !entity.isLocalComic) {
                                    scope.launch { container.mangaRepo.syncSeriesChapters(entity) }
                                }
                            }
                        },
                        onCloseFilterInspector = { showFilterInspector = false },
                        onOpenChapter = { s, ch, list ->
                            if (ch.isLocalComicEpubText && !ch.localPath.isNullOrBlank()) {
                                val epubFile = File(ch.localPath)
                                val bookId = "comic-epub:${ch.id}"
                                val syntheticBook = BookEntity(
                                    id = bookId,
                                    libraryKey = LOCAL_LIBRARY_KEY,
                                    remoteId = epubFile.name,
                                    title = ch.name.ifBlank { s.title },
                                    authors = s.author.takeIf { it.isNotBlank() }?.let(::listOf).orEmpty(),
                                    coverPath = s.coverPath,
                                    epubBytes = epubFile.length(),
                                    formats = listOf(BookFormat.EPUB.name),
                                )
                                val savedProgress = container.db.getProgress(bookId)
                                activeReader = ActiveReaderSession.Epub(
                                    book = syntheticBook,
                                    file = epubFile,
                                    progress = savedProgress,
                                    mangaChapter = ch,
                                )
                            } else {
                                activeReader = ActiveReaderSession.Manga(s, ch, list)
                            }
                        },
                        onDownloadChapter = container.mangaRepo::downloadChapterToDocuments,
                        onMarkChapterRead = { ch, r -> scope.launch { container.mangaRepo.updateChapterState(ch, isRead = r) } },
                        onToggleChapterBookmark = { ch -> scope.launch { container.mangaRepo.updateChapterState(ch, isBookmarked = !ch.isBookmarked) } },
                        onSetSeriesReaderMode = container.db::setMangaReaderModeOverride,
                        onRefreshSeriesChapters = { s -> scope.launch { container.mangaRepo.syncSeriesDetailAndChapters(s, fetchOnline = true) } },
                        onToggleSeriesInLibrary = { s ->
                            scope.launch {
                                container.mangaRepo.toggleSeriesInLibrary(s.remoteId, !s.inLibrary, seriesId = s.id)
                            }
                        },
                        onAssignSeriesCategories = { s, nextIds ->
                            scope.launch {
                                val curIds = mangaLibrary.firstOrNull { it.series.id == s.id }?.categoryIds.orEmpty()
                                val addIds = (nextIds - curIds).toList()
                                val removeIds = (curIds - nextIds).toList()
                                container.mangaRepo.updateSeriesCategories(s.remoteId, addIds, removeIds, seriesId = s.id)
                            }
                        },
                        onRefreshLibrary = {
                            scope.launch { container.mangaRepo.syncLibrary(categoryId = effectiveShelf, userInitiated = true) }
                        },
                        onOpenBrowseExtensions = {
                            requestedMangaBrowseSection = "extensions"
                            destination = DesktopDestination.MANGA_BROWSE
                        },
                        onOpenSettings = {
                            destination = DesktopDestination.SETTINGS
                        },
                        onRefreshExtensions = {
                            scope.launch {
                                container.mangaRepo.fetchExtensions(true).onSuccess { mangaExtensions = it }
                            }
                        },
                        onRunGlobalSearch = { q -> runMangaGlobalSearch(q) },
                        onClearGlobalSearch = {
                            mangaGlobalSearchJob?.cancel()
                            mangaGlobalSearchQuery = ""
                            mangaGlobalSearchActive = false
                            mangaGlobalSearchResults = emptyList()
                        },
                        onOpenSource = { src, initialQuery ->
                            val q = initialQuery?.trim().orEmpty()
                            val mode = if (q.isNotBlank()) SourceFetchType.SEARCH else SourceFetchType.POPULAR
                            mangaSourceBrowse = DesktopSourceBrowseState(source = src, mode = mode, query = q, loading = true)
                            fetchMangaSourcePage(src, mode, page = 1, query = q, append = false)
                        },
                        onCloseSource = {
                            mangaSourceBrowseJob?.cancel()
                            mangaSourceBrowse = null
                        },
                        onSwitchSourceMode = { mode, q ->
                            val cur = mangaSourceBrowse ?: return@DesktopMangaWorkspace
                            mangaSourceBrowse = cur.copy(mode = mode, query = q, page = 1, items = emptyList(), loading = true, error = null)
                            fetchMangaSourcePage(cur.source, mode, page = 1, query = q, append = false)
                        },
                        onLoadMoreSourcePage = {
                            val cur = mangaSourceBrowse ?: return@DesktopMangaWorkspace
                            if (!cur.loading && cur.hasNextPage) {
                                val nextPage = cur.page + 1
                                mangaSourceBrowse = cur.copy(loading = true, error = null)
                                fetchMangaSourcePage(cur.source, cur.mode, page = nextPage, query = cur.query, append = true)
                            }
                        },
                        onTogglePinSource = { srcId ->
                            container.preferences.update { p ->
                                val next = if (srcId in p.mangaPinnedSources) p.mangaPinnedSources - srcId else p.mangaPinnedSources + srcId
                                p.copy(mangaPinnedSources = next)
                            }
                        },
                        onOpenRemoteSeries = { remote ->
                            scope.launch {
                                container.mangaRepo.ensureRemoteSeriesSaved(remote).onSuccess { saved ->
                                    selectedSeriesId = saved.id
                                    container.mangaRepo.syncSeriesDetailAndChapters(saved, fetchOnline = true)
                                }
                            }
                        },
                        onExtensionAction = { pkg, inst, upd, uninst ->
                            if (pkg in mangaExtensionBusyPkgs) return@DesktopMangaWorkspace
                            mangaExtensionBusyPkgs = mangaExtensionBusyPkgs + pkg
                            scope.launch {
                                try {
                                    container.mangaRepo.updateExtension(pkg, inst, upd, uninst)
                                    container.mangaRepo.fetchExtensions(false).onSuccess { mangaExtensions = it }
                                    container.mangaRepo.fetchSources().onSuccess { fetched ->
                                        mangaSources = fetched.sortedBy { it.displayName.lowercase() }
                                    }
                                } finally {
                                    mangaExtensionBusyPkgs = mangaExtensionBusyPkgs - pkg
                                }
                            }
                        },
                        onOpenServers = { serversTab = "Suwayomi-Server"; destination = DesktopDestination.SERVERS },
                        initialBrowseSection = requestedMangaBrowseSection,
                        serverDownloadStatus = mangaServerDownloadStatus,
                        serverQueuePanelOpen = !localMode && mangaServerQueueOpen,
                        onToggleServerQueuePanel = if (localMode) null else {
                            {
                                val next = !mangaServerQueueOpen
                                mangaServerQueueOpen = next
                                if (next) {
                                    selectedSeriesId = null
                                    scope.launch {
                                        container.mangaRepo.fetchServerDownloadStatus().onSuccess { mangaServerDownloadStatus = it }
                                    }
                                }
                            }
                        },
                        onRefreshServerQueue = {
                            scope.launch {
                                container.mangaRepo.fetchServerDownloadStatus().onSuccess { mangaServerDownloadStatus = it }
                            }
                        },
                        onControlServerQueue = { running ->
                            val sid = activeSuwayomi?.id ?: return@DesktopMangaWorkspace
                            scope.launch {
                                runCatching { container.mangaRepo.controlQueue(sid, running) }
                                    .onSuccess { mangaServerDownloadStatus = it }
                            }
                        },
                        onDequeueServerChapter = { chRemoteId ->
                            val sid = activeSuwayomi?.id ?: return@DesktopMangaWorkspace
                            scope.launch {
                                runCatching { container.mangaRepo.dequeueChapter(sid, chRemoteId) }
                                    .onSuccess { mangaServerDownloadStatus = it }
                            }
                        },
                    )

                    DesktopDestination.STATS -> DesktopStatsView(
                        sessions = sessions,
                        onClearHistory = container.db::clearSessions,
                    )

                    DesktopDestination.SERVERS -> DesktopServersView(
                        initialTab = serversTab ?: if (prefs.appMode == AppMode.MANGA) "Suwayomi-Server" else "Calibre-Web",
                        calibreServers = calibreServers,
                        activeCalibre = activeCalibre,
                        shelfmarkConnection = shelfmarkConn,
                        suwayomiServers = suwayomiServers,
                        activeSuwayomi = activeSuwayomi,
                        onSaveCalibre = { name, rawUrl, user, pass, allowHttp ->
                            runCatching {
                                val candidates = ServerAddress.candidates(rawUrl, allowHttp)
                                var validated: Connection? = null
                                var lastErr: Throwable? = null
                                for (cand in candidates) {
                                    val draft = Connection(cand.toString(), user, pass, allowHttp, name = name)
                                    val res = container.libraryRepo.testConnection(draft)
                                    if (res.isSuccess) {
                                        validated = res.getOrThrow()
                                        break
                                    }
                                    lastErr = res.exceptionOrNull()
                                }
                                val finalConn = validated ?: throw (lastErr ?: IllegalStateException(tr("Unable to reach server.", "No se puede conectar con el servidor.")))
                                val previousServerId = container.calibreStore.connection.value?.id
                                container.calibreStore.save(finalConn, makeActive = true)
                                if (previousServerId != finalConn.id) {
                                    container.preferences.update { it.copy(bookSelectedShelfId = null) }
                                }
                                container.libraryRepo.refresh(forceFull = true)
                                Unit
                            }
                        },
                        onTestCalibre = { rawUrl, user, pass, allowHttp ->
                            runCatching {
                                val candidates = ServerAddress.candidates(rawUrl, allowHttp)
                                var lastErr: Throwable? = null
                                var ok = false
                                for (cand in candidates) {
                                    val draft = Connection(cand.toString(), user, pass, allowHttp)
                                    val res = container.libraryRepo.testConnection(draft)
                                    if (res.isSuccess) {
                                        ok = true
                                        break
                                    }
                                    lastErr = res.exceptionOrNull()
                                }
                                if (!ok) throw (lastErr ?: IllegalStateException(tr("Unable to reach server.", "No se puede conectar con el servidor.")))
                            }
                        },
                        onSelectCalibre = { id ->
                            container.calibreStore.select(id)
                            container.preferences.update { it.copy(bookSelectedShelfId = null) }
                            scope.launch { container.libraryRepo.refresh(forceFull = true) }
                        },
                        onRemoveCalibre = { id ->
                            val wasActive = container.calibreStore.connection.value?.id == id
                            container.db.deleteBookShelvesForLibrary(id)
                            if (wasActive) {
                                container.preferences.update { it.copy(bookSelectedShelfId = null) }
                            }
                            container.calibreStore.remove(id)
                        },
                        onSaveShelfmark = { name, rawUrl, apiKey, allowHttp ->
                            runCatching {
                                val parsed = ShelfmarkAddress.parse(rawUrl, allowHttp)
                                val conn = ShelfmarkConnection(parsed.toString(), apiKey, allowHttp, name)
                                container.shelfmarkRepo.testConnection(conn).getOrThrow()
                                container.shelfmarkStore.save(conn)
                            }
                        },
                        onTestShelfmark = { rawUrl, apiKey, allowHttp ->
                            runCatching {
                                val parsed = ShelfmarkAddress.parse(rawUrl, allowHttp)
                                val conn = ShelfmarkConnection(parsed.toString(), apiKey, allowHttp)
                                container.shelfmarkRepo.testConnection(conn).getOrThrow()
                                Unit
                            }
                        },
                        onClearShelfmark = container.shelfmarkStore::clear,
                        onSaveSuwayomi = { name, rawUrl, authMode, user, pass, token, allowHttp ->
                            runCatching {
                                val parsed = SuwayomiAddress.normalize(rawUrl, allowHttp)
                                val conn = SuwayomiConnection(
                                    endpoint = parsed.toString(),
                                    authMode = authMode,
                                    username = user,
                                    password = pass,
                                    bearerToken = token,
                                    allowHttp = allowHttp,
                                    name = name,
                                )
                                container.mangaRepo.testConnection(conn).getOrThrow()
                                container.suwayomiStore.save(conn, makeActive = true)
                                container.mangaRepo.syncLibrary()
                                Unit
                            }
                        },
                        onTestSuwayomi = { rawUrl, authMode, user, pass, token, allowHttp ->
                            runCatching {
                                val parsed = SuwayomiAddress.normalize(rawUrl, allowHttp)
                                val conn = SuwayomiConnection(
                                    endpoint = parsed.toString(),
                                    authMode = authMode,
                                    username = user,
                                    password = pass,
                                    bearerToken = token,
                                    allowHttp = allowHttp,
                                )
                                container.mangaRepo.testConnection(conn).getOrThrow()
                                Unit
                            }
                        },
                        onSelectSuwayomi = { id ->
                            container.suwayomiStore.select(id)
                            scope.launch { container.mangaRepo.syncLibrary() }
                        },
                        onRemoveSuwayomi = container.suwayomiStore::remove,
                    )

                    DesktopDestination.SETTINGS -> DesktopSettingsView(
                        preferences = prefs,
                        paths = container.paths,
                        activeCalibre = activeCalibre,
                        shelfmarkConnection = shelfmarkConn,
                        activeSuwayomi = activeSuwayomi,
                        openRouterConfig = openRouterConfig,
                        onSaveOpenRouter = container.openRouterStore::save,
                        onClearOpenRouter = container.openRouterStore::clear,
                        initialShowOpenRouterDialog = initialShowOpenRouterDialog,
                        initialOpenRouterModelsOverride = initialOpenRouterModelsOverride,
                        updateState = updateState,
                        onCheckForUpdates = container.appUpdater::checkForUpdates,
                        onInstallUpdate = { container.appUpdater.downloadAndInstall(onRequestAppExit) },
                        onUpdatePreferences = container.preferences::update,
                        onOpenLeftColumnCustomizer = { showLeftCustomizer = true },
                        onOpenServers = { serversTab = null; destination = DesktopDestination.SERVERS },
                        onOpenShelfmark = { serversTab = "Shelfmark"; destination = DesktopDestination.SERVERS },
                        onOpenHistory = { destination = DesktopDestination.STATS },
                        categories = serverCategories,
                        mangaLibrary = mangaLibrary,
                        selectedShelf = effectiveShelf,
                        mangaRepo = container.mangaRepo,
                        localRepos = localMangaRepos,
                        repoBusy = repoBusy,
                        repoError = repoError,
                        onAddLocalRepo = ::addLocalRepo,
                        onRemoveLocalRepo = ::removeLocalRepo,
                        onClearRepoError = { repoError = null },
                        removableBooks = books.filter { !it.book.isLocal && it.download?.state == DownloadEntity.READY },
                        onRemoveBooks = { list -> list.forEach { container.libraryRepo.removeDownload(it.book) } },
                        onImportPdf = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickPdfFiles() }
                                for (f in picked) container.libraryRepo.importLocalPdf(f)
                            }
                        },
                        bookLocalFolders = bookLocalFolders,
                        onAddBookFolder = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickFolder() }
                                if (picked != null) container.libraryRepo.addLocalFolder(picked)
                            }
                        },
                        onRemoveBookFolder = { id ->
                            scope.launch { container.libraryRepo.removeLocalFolder(id) }
                        },
                        onRescanBookFolders = {
                            scope.launch { container.libraryRepo.scanLocalFolders() }
                        },
                        mangaLocalFolders = mangaLocalFolders,
                        onImportLocalComic = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickComicFiles() }
                                for (f in picked) container.mangaRepo.importLocalComic(f)
                            }
                        },
                        onAddComicFolder = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickFolder() }
                                if (picked != null) container.mangaRepo.addLocalComicFolder(picked)
                            }
                        },
                        onRemoveComicFolder = { id ->
                            scope.launch { container.mangaRepo.removeLocalComicFolder(id) }
                        },
                        onRescanComicFolders = {
                            scope.launch { container.mangaRepo.scanLocalComicFolders() }
                        },
                        initialScrollPx = initialSettingsScrollPx,
                        initialCategory = initialSettingsCategory,
                    )
                    }
                }
            }
        }

        if (showLeftCustomizer) {
            LeftColumnCustomizerDialog(
                preferences = prefs,
                onUpdatePreferences = container.preferences::update,
                onDismiss = { showLeftCustomizer = false },
            )
        }

        pendingExportBook?.let { (item, summary) ->
            val sourcePath = item.download?.path
            val sourceFile = sourcePath?.let(::File)?.takeIf { it.isFile }
            val format = if (sourceFile != null) BookFormat.fromPath(sourceFile.path) else item.format
            fun runDesktopExport(includeAnnotations: Boolean) {
                pendingExportBook = null
                val src = sourceFile ?: return
                scope.launch(Dispatchers.IO) {
                    val defaultName = sanitizeFileName(item.book.title, maxLen = 100, fallback = "book") + ".${format.extension}"
                    val dest = WindowsPlatform.pickExportBookFile(
                        defaultName = defaultName,
                        format = format,
                        initialDir = container.paths.booksDownloadDir,
                    ) ?: return@launch
                    runCatching {
                        DesktopPdfAnnotationExporter.exportBook(
                            bookId = item.book.id,
                            sourceFile = src,
                            destinationFile = dest,
                            includeAnnotations = includeAnnotations,
                            db = container.db,
                        )
                    }.onSuccess {
                        WindowsPlatform.openInFileManager(dest)
                    }
                }
            }
            ExportAnnotationsChoiceDialog(
                isShare = false,
                format = format,
                bookTitle = item.book.title,
                summary = summary,
                onChooseWithAnnotations = { runDesktopExport(true) },
                onChooseRawFile = { runDesktopExport(false) },
                onDismiss = { pendingExportBook = null },
            )
        }
    }
}
