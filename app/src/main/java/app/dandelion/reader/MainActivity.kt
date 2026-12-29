package app.dandelion.reader

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.dandelion.reader.data.AppMode
import app.dandelion.reader.data.BookAnnotationSummary
import app.dandelion.reader.data.DownloadEntity
import app.dandelion.reader.data.LibraryBook
import app.dandelion.reader.data.MangaUpdateNotifier
import app.dandelion.reader.data.PdfExport
import app.dandelion.reader.data.findMatchingLibraryBook
import app.dandelion.reader.data.format
import app.dandelion.reader.data.readable
import app.dandelion.reader.i18n.tr
import app.dandelion.reader.reader.MangaReaderActivity
import app.dandelion.reader.reader.ReaderActivity
import app.dandelion.reader.ui.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val incomingPdfUri = MutableStateFlow<Uri?>(null)
    private val incomingMangaNotification = MutableStateFlow<Pair<Boolean, String?>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        handleLaunchIntent(intent)
        setContent {
            DandelionTheme {
                DandelionApp(
                    incomingPdfUri = incomingPdfUri,
                    incomingMangaNotification = incomingMangaNotification,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(MangaUpdateNotifier.EXTRA_OPEN_MANGA_UPDATES, false) == true) {
            val seriesId = intent.getStringExtra(MangaUpdateNotifier.EXTRA_OPEN_MANGA_SERIES_ID)
            incomingMangaNotification.value = true to seriesId
            intent.removeExtra(MangaUpdateNotifier.EXTRA_OPEN_MANGA_UPDATES)
            intent.removeExtra(MangaUpdateNotifier.EXTRA_OPEN_MANGA_SERIES_ID)
            return
        }
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            else -> null
        }
        if (uri != null) {
            incomingPdfUri.value = uri
            intent?.data = null
            intent?.removeExtra(Intent.EXTRA_STREAM)
        }
    }
}

@Composable
fun DandelionApp(
    vm: LibraryViewModel = viewModel(),
    shelfmarkVm: ShelfmarkViewModel = viewModel(),
    mangaVm: MangaViewModel = viewModel(),
    incomingPdfUri: MutableStateFlow<Uri?> = remember { MutableStateFlow(null) },
    incomingMangaNotification: MutableStateFlow<Pair<Boolean, String?>?> = remember { MutableStateFlow(null) },
) {
    val ready by vm.initialized.collectAsStateWithLifecycle()
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val appMode = preferences.appMode

    // Books state
    val connection by vm.connection.collectAsStateWithLifecycle()
    val hasLocalBooks by vm.hasLocalBooks.collectAsStateWithLifecycle()
    val hasLocalFolders by vm.hasLocalFolders.collectAsStateWithLifecycle()
    val editing by vm.editingConnection.collectAsStateWithLifecycle()
    val adding by vm.addingServer.collectAsStateWithLifecycle()
    val connecting by vm.connectionBusy.collectAsStateWithLifecycle()
    val error by vm.connectionError.collectAsStateWithLifecycle()
    val connectionTestResult by vm.connectionTestResult.collectAsStateWithLifecycle()
    val open by vm.openReader.collectAsStateWithLifecycle()
    val pendingShare by vm.shareIntent.collectAsStateWithLifecycle()
    val download by vm.downloadFocus.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val history by vm.readingHistory.collectAsStateWithLifecycle()
    val allSessions by vm.allSessions.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()

    // Shelfmark state
    val shelfmarkConnection by shelfmarkVm.connection.collectAsStateWithLifecycle()
    val shelfmarkEditing by shelfmarkVm.editingConnection.collectAsStateWithLifecycle()
    val shelfmarkConnecting by shelfmarkVm.connectionBusy.collectAsStateWithLifecycle()
    val shelfmarkError by shelfmarkVm.connectionError.collectAsStateWithLifecycle()
    val shelfmarkTestResult by shelfmarkVm.connectionTestResult.collectAsStateWithLifecycle()
    val shelfmarkReleases by shelfmarkVm.releasesUi.collectAsStateWithLifecycle()
    val shelfmarkActivityOpen by shelfmarkVm.activitySheetOpen.collectAsStateWithLifecycle()
    val shelfmarkMessage by shelfmarkVm.message.collectAsStateWithLifecycle()
    val librarySync by vm.sync.collectAsStateWithLifecycle()

    // Manga state
    val mangaConnection by mangaVm.connection.collectAsStateWithLifecycle()
    val mangaEditing by mangaVm.editingConnection.collectAsStateWithLifecycle()
    val mangaAdding by mangaVm.addingServer.collectAsStateWithLifecycle()
    val mangaConnecting by mangaVm.connectionBusy.collectAsStateWithLifecycle()
    val mangaError by mangaVm.connectionError.collectAsStateWithLifecycle()
    val mangaTestResult by mangaVm.connectionTestResult.collectAsStateWithLifecycle()
    val mangaOpenChapter by mangaVm.openChapter.collectAsStateWithLifecycle()
    val mangaOpenEpubComic by mangaVm.openEpubComic.collectAsStateWithLifecycle()
    val mangaUi by mangaVm.libraryUi.collectAsStateWithLifecycle()
    val mangaMessage by mangaVm.message.collectAsStateWithLifecycle()

    val pendingExternalUri by incomingPdfUri.collectAsStateWithLifecycle()
    val pendingMangaNotification by incomingMangaNotification.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var onboardingCalibre by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val openLocalPdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            vm.appMode(AppMode.BOOKS)
            vm.importLocalPdfs(uris)
        }
    }
    val openLocalPdf = { openLocalPdfLauncher.launch(arrayOf("application/pdf", "application/epub+zip")) }
    val openLocalFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            vm.appMode(AppMode.BOOKS)
            vm.addLocalFolder(uri)
        }
    }
    val openLocalFolder = { openLocalFolderLauncher.launch(null) }
    val openLocalComicLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            vm.appMode(AppMode.MANGA)
            mangaVm.importLocalComics(uris)
        }
    }
    val openLocalComic = { openLocalComicLauncher.launch(arrayOf("*/*")) }
    val openLocalComicFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            vm.appMode(AppMode.MANGA)
            mangaVm.addLocalComicFolder(uri)
        }
    }
    val openLocalComicFolder = { openLocalComicFolderLauncher.launch(null) }
    var pendingExportBookId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExportIncludeAnnotations by rememberSaveable { mutableStateOf(false) }
    var pendingBookChoice by remember { mutableStateOf<Triple<LibraryBook, Boolean, BookAnnotationSummary>?>(null) }
    val exportPdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val bookId = pendingExportBookId
        val withAnnots = pendingExportIncludeAnnotations
        pendingExportBookId = null
        val book = bookId?.let { id -> ui.allBooks.firstOrNull { it.book.id == id } }
        if (uri != null && book != null) {
            vm.exportPdfToUri(book, uri, includeAnnotations = withAnnots)
        }
    }
    val runExportBook: (LibraryBook, Boolean) -> Unit = { book, includeAnnotations ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vm.exportPdfToDownloads(book, includeAnnotations = includeAnnotations)
        } else {
            pendingExportBookId = book.book.id
            pendingExportIncludeAnnotations = includeAnnotations
            exportPdfLauncher.launch(PdfExport.sanitizeBookFileName(book.book.title, book.format))
        }
    }
    val scope = rememberCoroutineScope()
    val requestShareBook: (LibraryBook) -> Unit = { book ->
        scope.launch {
            val summary = vm.annotationSummary(book.book.id)
            pendingBookChoice = Triple(book, true, summary)
        }
    }
    val requestExportBook: (LibraryBook) -> Unit = { book ->
        scope.launch {
            val summary = vm.annotationSummary(book.book.id)
            pendingBookChoice = Triple(book, false, summary)
        }
    }

    DisposableEffect(lifecycle, vm, shelfmarkVm, mangaVm) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    vm.onResume()
                    shelfmarkVm.onResume()
                    mangaVm.onResume()
                    (context.applicationContext as? DandelionApplication)?.appUpdater?.onHostResumed()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    shelfmarkVm.onPause()
                }
                else -> {}
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(ready, pendingExternalUri) {
        if (ready && pendingExternalUri != null) {
            val uri = pendingExternalUri!!
            incomingPdfUri.value = null
            vm.appMode(AppMode.BOOKS)
            vm.importLocalPdf(uri)
        }
    }
    LaunchedEffect(ready, pendingMangaNotification) {
        if (ready && pendingMangaNotification != null) {
            val (_, seriesId) = pendingMangaNotification!!
            incomingMangaNotification.value = null
            vm.appMode(AppMode.MANGA)
            if (!seriesId.isNullOrBlank()) {
                mangaVm.openSeriesDetail(seriesId)
            } else {
                mangaVm.destination(MangaDestination.UPDATES)
            }
        }
    }
    LaunchedEffect(open) {
        open?.let { id ->
            context.startActivity(Intent(context, ReaderActivity::class.java).putExtra("bookId", id))
            vm.openReader.value = null
        }
    }
    LaunchedEffect(pendingShare) {
        pendingShare?.let { intent ->
            vm.shareIntent.value = null
            runCatching { context.startActivity(intent) }
                .onFailure { vm.message.value = tr("No app found to share this PDF.", "No se ha encontrado ninguna aplicación para compartir este PDF.") }
        }
    }
    LaunchedEffect(mangaOpenChapter) {
        mangaOpenChapter?.let { (seriesId, chapterId) ->
            context.startActivity(
                Intent(context, MangaReaderActivity::class.java)
                    .putExtra("seriesId", seriesId)
                    .putExtra("chapterId", chapterId),
            )
            mangaVm.openChapter.value = null
        }
    }
    LaunchedEffect(mangaOpenEpubComic) {
        mangaOpenEpubComic?.let { launch ->
            context.startActivity(
                Intent(context, ReaderActivity::class.java)
                    .putExtra("bookId", launch.chapterId)
                    .putExtra("comicFilePath", launch.filePath)
                    .putExtra("mangaChapterId", launch.chapterId)
                    .putExtra("comicTitle", launch.title)
                    .putExtra("comicAuthor", launch.author),
            )
            mangaVm.openEpubComic.value = null
        }
    }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it); vm.message.value = null } }
    LaunchedEffect(shelfmarkMessage) { shelfmarkMessage?.let { snackbar.showSnackbar(it); shelfmarkVm.message.value = null } }
    LaunchedEffect(mangaMessage) { mangaMessage?.let { snackbar.showSnackbar(it); mangaVm.message.value = null } }

    val openLibraryBookFromShelfmark: (app.dandelion.reader.data.LibraryBook) -> Unit = { book ->
        shelfmarkVm.closeBook()
        shelfmarkVm.closeActivitySheet()
        if (book.book.readable || book.download?.state == DownloadEntity.READY) {
            vm.open(book)
        } else {
            vm.destination(Destination.LIBRARY)
            sheet = "book:${book.book.id}"
        }
    }

    val isFreshInstall = connection == null && !hasLocalBooks && !hasLocalFolders && shelfmarkConnection == null && mangaConnection == null && error == null && shelfmarkError == null

    when {
        !ready -> Box(Modifier.fillMaxSize().background(Ink.Background), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Ink.Accent)
        }

        appMode == AppMode.MANGA -> {
            if ((!preferences.mangaLocalMode && mangaConnection == null) || mangaEditing || mangaAdding) {
                val target = if (mangaAdding) null else mangaConnection
                Box(Modifier.fillMaxSize()) {
                    SuwayomiConnectionScreen(
                        existing = target,
                        canGoBack = true,
                        isAdding = mangaAdding,
                        busy = mangaConnecting,
                        error = mangaError,
                        testResult = mangaTestResult,
                        onBack = {
                            if (mangaConnection != null || preferences.mangaLocalMode) {
                                mangaVm.editConnection(false)
                                mangaVm.addServer(false)
                            } else {
                                onboardingCalibre = false
                                vm.appMode(AppMode.BOOKS)
                            }
                        },
                        onSwitchToBooks = { onboardingCalibre = false; vm.appMode(AppMode.BOOKS) },
                        onUseLocalMode = if (target == null && !mangaAdding) {
                            { mangaVm.setLocalMode(true) }
                        } else null,
                        onConnect = { routes, authMode, user, pass, token, name ->
                            mangaVm.connect(routes, authMode, user, pass, token, target?.id, name)
                        },
                        onTestConnection = { routes, authMode, user, pass, token ->
                            mangaVm.testConnection(routes, authMode, user, pass, token)
                        },
                        onRemove = target?.let { server -> { mangaVm.removeServer(server.id) } },
                    )
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp))
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                    MangaMainScreen(
                        vm = mangaVm,
                        onSwitchMode = { chosen -> sheet = null; vm.appMode(chosen) },
                        onSettings = { sheet = "manga-settings" },
                        onDisplayFilter = { sheet = "manga-display" },
                        onImportLocalComic = openLocalComic,
                        onAddLocalComicFolder = openLocalComicFolder,
                    )
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 76.dp))
                    when (sheet) {
                        "manga-settings" -> MangaSettingsSheet(
                            vm = mangaVm,
                            ui = mangaUi,
                            history = history,
                            onOpenStats = { sheet = "stats" },
                            onManageShelves = { sheet = "manga-shelves" },
                            onImportLocalComic = { sheet = null; openLocalComic() },
                            onAddLocalComicFolder = { sheet = null; openLocalComicFolder() },
                            dismiss = { sheet = null },
                        )
                        "manga-display" -> MangaDisplayFilterSheet(
                            vm = mangaVm,
                            ui = mangaUi,
                            dismiss = { sheet = null },
                        )
                        "manga-shelves" -> ManageShelvesSheet(
                            vm = mangaVm,
                            ui = mangaUi,
                            dismiss = { sheet = null },
                        )
                        "stats" -> ReadingStatsSheet(
                            history = history,
                            books = ui.allBooks,
                            allSessions = allSessions,
                            onOpenBook = { book -> sheet = null; vm.appMode(AppMode.BOOKS); vm.open(book) },
                            onOpenMangaSeries = { sid -> sheet = null; mangaVm.openSeriesDetail(sid) },
                            onClearHistory = vm::clearReadingHistory,
                            dismiss = { sheet = null },
                        )
                    }
                }
            }
        }

        shelfmarkEditing -> {
            Box(Modifier.fillMaxSize()) {
                ShelfmarkConnectionScreen(
                    existing = shelfmarkConnection,
                    busy = shelfmarkConnecting,
                    error = shelfmarkError,
                    testResult = shelfmarkTestResult,
                    onBack = { shelfmarkVm.editConnection(false) },
                    onConnect = { routes, apiKey, name ->
                        shelfmarkVm.connect(routes, apiKey, name) {
                            vm.destination(Destination.BROWSE)
                        }
                    },
                    onTestConnection = { routes, apiKey ->
                        shelfmarkVm.testConnection(routes, apiKey)
                    },
                    onRemove = shelfmarkConnection?.let { { shelfmarkVm.disconnect() } },
                )
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp))
            }
        }

        isFreshInstall && !onboardingCalibre && !editing && !adding -> {
            Box(Modifier.fillMaxSize()) {
                OnboardingScreen(
                    onConnectCalibre = { onboardingCalibre = true },
                    onConnectSuwayomi = { vm.appMode(AppMode.MANGA) },
                    onOpenLocalPdf = openLocalPdf,
                    onAddLocalFolder = openLocalFolder,
                    onConnectShelfmark = { shelfmarkVm.editConnection(true) },
                )
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp))
            }
        }

        (connection == null && !hasLocalBooks && !hasLocalFolders && shelfmarkConnection == null) || editing || adding -> {
            val target = if (adding) null else connection
            val canGoBackFromConnection = connection != null || hasLocalBooks || hasLocalFolders || shelfmarkConnection != null || onboardingCalibre || mangaConnection != null
            Box(Modifier.fillMaxSize()) {
                ConnectionScreen(
                    existing = target,
                    canGoBack = canGoBackFromConnection,
                    isAdding = adding,
                    busy = connecting,
                    error = error,
                    testResult = connectionTestResult,
                    onBack = {
                        if (connection != null || hasLocalBooks || hasLocalFolders || shelfmarkConnection != null) {
                            vm.editConnection(false)
                            vm.addServer(false)
                        } else if (onboardingCalibre) {
                            onboardingCalibre = false
                        } else if (mangaConnection != null) {
                            vm.appMode(AppMode.MANGA)
                        }
                    },
                    onConnect = { routes, user, pass, name ->
                        onboardingCalibre = false
                        vm.connect(routes, user, pass, target?.id, name)
                    },
                    onTestConnection = { routes, user, pass ->
                        vm.testConnection(routes, user, pass)
                    },
                    onRemove = target?.let { server -> { vm.removeServer(server.id) } },
                    onOpenLocalPdf = openLocalPdf,
                    onAddLocalFolder = openLocalFolder,
                    onConnectShelfmark = { shelfmarkVm.editConnection(true) },
                    onSwitchToManga = { vm.appMode(AppMode.MANGA) },
                    mangaLocalMode = preferences.mangaLocalMode,
                )
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp))
            }
        }

        else -> Box(Modifier.fillMaxSize()) {
            LibraryScreen(
                vm = vm,
                shelfmarkVm = shelfmarkVm,
                onSettings = { sheet = "settings" },
                onDetails = { sheet = "book:$it" },
                onFilters = { sheet = "filters" },
                onOpenLocalPdf = openLocalPdf,
                onAddLocalFolder = openLocalFolder,
                onConnectShelfmark = { shelfmarkVm.editConnection(true) },
                onSwitchMode = { chosen -> sheet = null; vm.appMode(chosen) },
            )
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 76.dp))
            when {
                sheet == "settings" -> SettingsSheet(
                    vm = vm,
                    shelfmarkVm = shelfmarkVm,
                    stats = ui.stats,
                    history = history,
                    onOpenStats = { sheet = "stats" },
                    onOpenLocalPdf = { sheet = null; openLocalPdf() },
                    onAddLocalFolder = { sheet = null; openLocalFolder() },
                    dismiss = { sheet = null },
                )
                sheet == "stats" -> ReadingStatsSheet(
                    history = history,
                    books = ui.allBooks,
                    allSessions = allSessions,
                    onOpenBook = { book -> sheet = null; vm.open(book) },
                    onOpenMangaSeries = { sid -> sheet = null; vm.appMode(AppMode.MANGA); mangaVm.openSeriesDetail(sid) },
                    onClearHistory = vm::clearReadingHistory,
                    dismiss = { sheet = null },
                )
                sheet == "filters" -> FilterSheet(vm = vm, ui = ui, dismiss = { sheet = null })
                sheet?.startsWith("book:") == true -> ui.allBooks.firstOrNull { it.book.id == sheet?.removePrefix("book:") }?.let { selectedBook ->
                    LaunchedEffect(selectedBook.book.id, selectedBook.download?.state) {
                        if (selectedBook.download?.state == DownloadEntity.READY) {
                            (context.applicationContext as? DandelionApplication)?.pdfPrewarmer?.prewarm(selectedBook.book.id)
                        }
                    }
                    BookDetailSheet(
                        item = selectedBook,
                        vm = vm,
                        shelves = ui.shelvesByBookId[selectedBook.book.id].orEmpty(),
                        folderSource = ui.folderSourceByBookId[selectedBook.book.id],
                        onSharePdf = requestShareBook,
                        onExportPdf = requestExportBook,
                        dismiss = { sheet = null },
                    )
                }
            }
            pendingBookChoice?.let { (book, isShare, summary) ->
                ExportAnnotationsChoiceDialog(
                    isShare = isShare,
                    format = book.format,
                    bookTitle = book.book.title,
                    summary = summary,
                    onChooseWithAnnotations = {
                        pendingBookChoice = null
                        if (isShare) vm.sharePdf(book, includeAnnotations = true)
                        else runExportBook(book, true)
                    },
                    onChooseRawFile = {
                        pendingBookChoice = null
                        if (isShare) vm.sharePdf(book, includeAnnotations = false)
                        else runExportBook(book, false)
                    },
                    onDismiss = { pendingBookChoice = null },
                )
            }
            if (sheet == null) {
                shelfmarkReleases?.let { relUi ->
                    ShelfmarkReleasesSheet(
                        ui = relUi,
                        vm = shelfmarkVm,
                        libraryBooks = ui.allBooks,
                        onOpenLibraryBook = openLibraryBookFromShelfmark,
                        onOpenActivity = shelfmarkVm::openActivitySheet,
                        dismiss = shelfmarkVm::closeBook,
                    )
                }
                if (shelfmarkReleases == null && shelfmarkActivityOpen) {
                    ShelfmarkActivitySheet(
                        vm = shelfmarkVm,
                        libraryBooks = ui.allBooks,
                        librarySyncing = librarySync.active,
                        onRefreshLibrary = { vm.repository.refresh(forceFull = false) },
                        onOpenLibraryBook = openLibraryBookFromShelfmark,
                        onFallbackToSearch = {
                            vm.destination(Destination.BROWSE)
                        },
                        dismiss = shelfmarkVm::closeActivitySheet,
                    )
                }
                if (shelfmarkReleases == null && !shelfmarkActivityOpen) {
                    download?.let { id -> ui.allBooks.firstOrNull { it.book.id == id }?.let { DownloadSheet(it, vm, vm::dismissDownload) } }
                }
            }
        }
    }
}
