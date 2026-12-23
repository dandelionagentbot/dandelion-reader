package app.dandelion.reader.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.network.*
import app.dandelion.reader.reader.*
import app.dandelion.reader.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

class DesktopAppContainer(
    val paths: DesktopPaths = DesktopPaths(),
) : AutoCloseable {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
    val db: DesktopDatabase
    val covers: DesktopCovers
    val preferences: DesktopPreferences
    val vault: DesktopSecretVault
    val calibreStore: DesktopConnectionStore
    val shelfmarkStore: DesktopShelfmarkStore
    val suwayomiStore: DesktopSuwayomiStore
    val libraryRepo: DesktopLibraryRepository
    val shelfmarkRepo: DesktopShelfmarkRepository
    val mangaRepo: DesktopMangaRepository
    val appUpdater: DesktopAppUpdater

    init {
        paths.ensureDirectories()
        db = DesktopDatabase(paths.databaseFile)
        preferences = DesktopPreferences(paths.preferencesFile)
        vault = DesktopSecretVault(paths.secretsDir)
        calibreStore = DesktopConnectionStore(vault).apply { load() }
        shelfmarkStore = DesktopShelfmarkStore(vault).apply { load() }
        suwayomiStore = DesktopSuwayomiStore(vault).apply { load() }
        covers = DesktopCovers(paths, db)
        libraryRepo = DesktopLibraryRepository(paths, db, calibreStore, preferences, scope, covers)
        shelfmarkRepo = DesktopShelfmarkRepository(shelfmarkStore, scope) {
            scope.launch { libraryRepo.refresh(forceFull = true) }
        }
        mangaRepo = DesktopMangaRepository(paths, db, suwayomiStore, preferences, scope, covers)
        appUpdater = DesktopAppUpdater(paths, scope)
        libraryRepo.reconcileDownloads()
        mangaRepo.startPeriodicUpdateChecker()
    }

    override fun close() {
        scope.cancel()
        covers.clearMemoryCache()
        db.close()
    }
}

sealed interface ActiveReaderSession {
    data class Pdf(val book: BookEntity, val file: File, val progress: ReadingProgress?) : ActiveReaderSession
    data class Manga(val series: MangaSeriesEntity, val chapter: MangaChapterEntity, val chapters: List<MangaChapterEntity>) : ActiveReaderSession
}

@Composable
fun DandelionDesktopApp(
    container: DesktopAppContainer,
    initialPdfFiles: List<File> = emptyList(),
    onToggleFullscreen: () -> Unit = {},
    onRequestAppExit: () -> Unit = {},
    initialDestination: DesktopDestination? = null,
    initialShowLeftCustomizer: Boolean = false,
    initialSelectedBookId: String? = null,
    initialSelectedSeriesId: String? = null,
    initialActiveReader: ActiveReaderSession? = null,
    updateStateOverride: AppUpdateState? = null,
) {
    val scope = rememberCoroutineScope()
    val prefs by container.preferences.values.collectAsState()
    val books by container.libraryRepo.books.collectAsState(initial = emptyList())
    val sessions by container.libraryRepo.sessions.collectAsState(initial = emptyList())
    val booksSyncing by container.libraryRepo.syncing.collectAsState()
    val booksSyncError by container.libraryRepo.syncError.collectAsState()

    val calibreServers by container.calibreStore.servers.collectAsState()
    val activeCalibre by container.calibreStore.connection.collectAsState()
    val shelfmarkConn by container.shelfmarkStore.connection.collectAsState()
    val shelfmarkStatus by container.shelfmarkRepo.status.collectAsState()
    val shelfmarkSources by container.shelfmarkRepo.sources.collectAsState()

    val suwayomiServers by container.suwayomiStore.servers.collectAsState()
    val activeSuwayomi by container.suwayomiStore.connection.collectAsState()
    val artwork = remember(activeCalibre, activeSuwayomi, shelfmarkConn) {
        DesktopArtwork(container.covers, activeCalibre, activeSuwayomi?.let(::SuwayomiClient), shelfmarkConn?.let(::ShelfmarkClient))
    }
    val mangaCategories by container.mangaRepo.categories.collectAsState(initial = emptyList())
    val mangaLibrary by container.mangaRepo.library.collectAsState(initial = emptyList())
    val mangaUpdates by container.mangaRepo.updates.collectAsState(initial = emptyList())
    val mangaSyncing by container.mangaRepo.syncing.collectAsState()
    val mangaSyncError by container.mangaRepo.syncError.collectAsState()
    val liveUpdateState by container.appUpdater.state.collectAsState()
    val updateState = updateStateOverride ?: liveUpdateState

    var destination by remember {
        mutableStateOf(
            initialDestination ?: if (prefs.appMode == AppMode.MANGA) DesktopDestination.MANGA_LIBRARY else DesktopDestination.BOOKS_LIBRARY,
        )
    }
    var activeReader by remember { mutableStateOf<ActiveReaderSession?>(initialActiveReader) }
    var showLeftCustomizer by remember { mutableStateOf(initialShowLeftCustomizer) }
    var showFilterInspector by remember { mutableStateOf(false) }
    var serversTab by remember { mutableStateOf<String?>(null) }

    // Books state
    var bookFilter by remember { mutableStateOf(DesktopBookFilter()) }
    var selectedBookId by remember { mutableStateOf<String?>(initialSelectedBookId) }

    // Shelfmark state
    var shelfmarkQuery by remember { mutableStateOf("") }
    var shelfmarkResults by remember { mutableStateOf<List<ShelfmarkBook>>(emptyList()) }
    var shelfmarkSelected by remember { mutableStateOf<ShelfmarkBook?>(null) }
    var shelfmarkReleases by remember { mutableStateOf<List<ShelfmarkRelease>>(emptyList()) }
    var shelfmarkSearching by remember { mutableStateOf(false) }
    var shelfmarkLoadingRel by remember { mutableStateOf(false) }

    // Manga state
    var mangaFilter by remember(activeSuwayomi?.id) {
        mutableStateOf(
            MangaLibraryFilter(
                categoryId = prefs.mangaSelectedCategoryId,
                sort = prefs.mangaSort,
                ascending = prefs.mangaSortAscending,
                pushCaughtUpToBottom = prefs.mangaPushCaughtUpToBottom,
            ),
        )
    }
    val serverCategories = mangaCategories.filter { it.serverId == activeSuwayomi?.id }
    val effectiveShelf = effectiveMangaShelf(serverCategories, mangaLibrary, mangaFilter.categoryId, prefs.mangaShowAllShelf)
    val effectiveFilter = mangaFilter.copy(categoryId = effectiveShelf)
    var selectedSeriesId by remember { mutableStateOf<String?>(initialSelectedSeriesId) }
    val selectedSeriesChapters by remember(selectedSeriesId) {
        if (selectedSeriesId == null) flowOf(emptyList())
        else container.db.observeMangaChapters(selectedSeriesId!!)
    }.collectAsState(initial = emptyList())
    var mangaSources by remember { mutableStateOf<List<RemoteMangaSource>>(emptyList()) }
    var mangaExtensions by remember { mutableStateOf<List<RemoteMangaExtension>>(emptyList()) }
    var browseResults by remember { mutableStateOf<List<RemoteMangaSeries>>(emptyList()) }
    var browseBusy by remember { mutableStateOf(false) }

    // Handle CLI PDF files passed on launch ("Open with Dandelion Reader")
    LaunchedEffect(initialPdfFiles) {
        for (file in initialPdfFiles) {
            container.libraryRepo.importLocalPdf(file).onSuccess { imported ->
                val path = imported.download?.path ?: file.absolutePath
                activeReader = ActiveReaderSession.Pdf(imported.book, File(path), imported.progress)
            }
        }
    }

    LaunchedEffect(destination, activeSuwayomi) {
        if (activeSuwayomi != null && destination == DesktopDestination.MANGA_BROWSE) {
            if (mangaSources.isEmpty()) container.mangaRepo.fetchSources().onSuccess { mangaSources = it }
            if (mangaExtensions.isEmpty()) container.mangaRepo.fetchExtensions().onSuccess { mangaExtensions = it }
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
                    onUpdatePreferences = container.preferences::update,
                    onSaveProgress = container.libraryRepo::saveProgress,
                    onRecordSession = container.libraryRepo::recordSession,
                    onToggleFullscreen = onToggleFullscreen,
                    onClose = { activeReader = null },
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
            AppMode.MANGA -> activeSuwayomi?.displayName ?: t("Not connected", "Sin conexión")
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
                        else -> false
                    }
                },
        ) {
            // Configurable Left Column (all top & bottom navigation/action buttons live here!)
            ConfigurableLeftColumn(
                preferences = prefs,
                destination = destination,
                badges = badges,
                activeServerLabel = activeServerLabel,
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
                            if (prefs.appMode == AppMode.BOOKS) container.libraryRepo.refresh()
                            else container.mangaRepo.syncLibrary()
                        }
                        SidebarItemId.ACTION_IMPORT_PDF -> scope.launch {
                            val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickPdfFiles() }
                            for (f in picked) container.libraryRepo.importLocalPdf(f)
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
            )

            VerticalDivider(color = Ink.Line)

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
                        filter = bookFilter,
                        preferences = prefs,
                        syncing = booksSyncing,
                        syncError = booksSyncError,
                        downloadsDirLabel = container.paths.booksDownloadDir.absolutePath,
                        showFilterInspector = showFilterInspector,
                        selectedBookId = selectedBookId,
                        onFilterChange = { bookFilter = it },
                        onUpdatePreferences = container.preferences::update,
                        onSelectBook = { selectedBookId = it },
                        onCloseFilterInspector = { showFilterInspector = false },
                        onOpenBook = { item ->
                            val path = item.download?.path
                            if (path != null && File(path).isFile) {
                                activeReader = ActiveReaderSession.Pdf(item.book, File(path), item.progress)
                            } else if (item.book.hasPdf) {
                                container.libraryRepo.enqueueDownload(item.book)
                            }
                        },
                        onDownloadBook = container.libraryRepo::enqueueDownload,
                        onCancelDownload = container.libraryRepo::cancelDownload,
                        onRemoveDownload = { b -> scope.launch { container.libraryRepo.removeDownload(b) } },
                        onMarkUnread = container.libraryRepo::markUnread,
                        onUpdateLocalMetadata = container.db::updateLocalBookMetadata,
                        onImportPdf = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickPdfFiles() }
                                for (f in picked) container.libraryRepo.importLocalPdf(f)
                            }
                        },
                    )

                    DesktopDestination.BOOKS_BROWSE -> DesktopShelfmarkWorkspace(
                        connected = shelfmarkConn != null,
                        libraryBooks = books,
                        status = shelfmarkStatus,
                        sources = shelfmarkSources,
                        searchResults = shelfmarkResults,
                        selectedBook = shelfmarkSelected,
                        releases = shelfmarkReleases,
                        searching = shelfmarkSearching,
                        loadingReleases = shelfmarkLoadingRel,
                        query = shelfmarkQuery,
                        formatFilter = prefs.shelfmarkFormatFilter,
                        onQueryChange = { shelfmarkQuery = it },
                        onSearch = { q ->
                            scope.launch {
                                shelfmarkSearching = true
                                container.shelfmarkRepo.search(q).onSuccess { shelfmarkResults = it.books }
                                shelfmarkSearching = false
                            }
                        },
                        onSelectBook = { b ->
                            shelfmarkSelected = b
                            scope.launch {
                                shelfmarkLoadingRel = true
                                val src = shelfmarkSources.firstOrNull()?.name ?: "direct_download"
                                container.shelfmarkRepo.fetchReleases(b, src).onSuccess { shelfmarkReleases = it.releases }
                                shelfmarkLoadingRel = false
                            }
                        },
                        onFormatFilterChange = { fmt -> container.preferences.update { it.copy(shelfmarkFormatFilter = fmt) } },
                        onQueueRelease = { b, rel -> scope.launch { container.shelfmarkRepo.queueRelease(b, rel) } },
                        onCancelDownload = { id -> scope.launch { container.shelfmarkRepo.cancelDownload(id) } },
                        onRetryDownload = { id -> scope.launch { container.shelfmarkRepo.retryDownload(id) } },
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
                        categories = displayMangaShelves(serverCategories, mangaLibrary),
                        library = mangaLibrary,
                        updates = mangaUpdates,
                        filter = effectiveFilter,
                        preferences = prefs,
                        syncing = mangaSyncing,
                        syncError = mangaSyncError,
                        selectedSeriesId = selectedSeriesId,
                        selectedChapters = selectedSeriesChapters.filter { it.seriesId == selectedSeriesId },
                        sources = mangaSources,
                        extensions = mangaExtensions,
                        browseResults = browseResults,
                        browseBusy = browseBusy,
                        showFilterInspector = showFilterInspector,
                        downloadsDirLabel = container.paths.mangaDownloadDir.absolutePath,
                        onFilterChange = { mangaFilter = it },
                        onUpdatePreferences = container.preferences::update,
                        onSelectSeries = { sid ->
                            selectedSeriesId = sid
                            if (sid != null) {
                                mangaLibrary.firstOrNull { it.series.id == sid }?.series?.let { s ->
                                    scope.launch { container.mangaRepo.syncSeriesChapters(s) }
                                }
                            }
                        },
                        onCloseFilterInspector = { showFilterInspector = false },
                        onOpenChapter = { s, ch, list -> activeReader = ActiveReaderSession.Manga(s, ch, list) },
                        onDownloadChapter = container.mangaRepo::downloadChapterToDocuments,
                        onMarkChapterRead = { ch, r -> scope.launch { container.mangaRepo.updateChapterState(ch, isRead = r) } },
                        onToggleChapterBookmark = { ch -> scope.launch { container.mangaRepo.updateChapterState(ch, isBookmarked = !ch.isBookmarked) } },
                        onSetSeriesReaderMode = container.db::setMangaReaderModeOverride,
                        onRefreshSeriesChapters = { s -> scope.launch { container.mangaRepo.syncSeriesChapters(s, fetchOnline = true) } },
                        onBrowseSource = { srcId, type, q ->
                            scope.launch {
                                browseBusy = true
                                container.mangaRepo.browseSource(srcId, type, q).onSuccess { browseResults = it.mangas }
                                browseBusy = false
                            }
                        },
                        onAddRemoteToLibrary = { m -> scope.launch { container.mangaRepo.toggleSeriesInLibrary(m.remoteId, !m.inLibrary) } },
                        onExtensionAction = { pkg, inst, upd, uninst ->
                            scope.launch {
                                container.mangaRepo.updateExtension(pkg, inst, upd, uninst)
                                container.mangaRepo.fetchExtensions(true).onSuccess { mangaExtensions = it }
                            }
                        },
                        onOpenServers = { serversTab = "Suwayomi-Server"; destination = DesktopDestination.SERVERS },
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
                                container.calibreStore.save(finalConn, makeActive = true)
                                container.libraryRepo.refresh(forceFull = true)
                                Unit
                            }
                        },
                        onSelectCalibre = { id ->
                            container.calibreStore.select(id)
                            scope.launch { container.libraryRepo.refresh() }
                        },
                        onRemoveCalibre = container.calibreStore::remove,
                        onSaveShelfmark = { name, rawUrl, apiKey, allowHttp ->
                            runCatching {
                                val parsed = ShelfmarkAddress.parse(rawUrl, allowHttp)
                                val conn = ShelfmarkConnection(parsed.toString(), apiKey, allowHttp, name)
                                container.shelfmarkRepo.testConnection(conn).getOrThrow()
                                container.shelfmarkStore.save(conn)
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
                        removableBooks = books.filter { !it.book.isLocal && it.download?.state == DownloadEntity.READY },
                        onRemoveBooks = { list -> list.forEach { container.libraryRepo.removeDownload(it.book) } },
                        onImportPdf = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) { WindowsPlatform.pickPdfFiles() }
                                for (f in picked) container.libraryRepo.importLocalPdf(f)
                            }
                        },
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
    }
}
