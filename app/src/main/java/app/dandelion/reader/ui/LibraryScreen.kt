package app.dandelion.reader.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.dandelion.reader.R
import app.dandelion.reader.data.*
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import app.dandelion.reader.i18n.t
import app.dandelion.reader.i18n.tr
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import java.io.File
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    vm: LibraryViewModel,
    shelfmarkVm: ShelfmarkViewModel,
    onSettings: () -> Unit,
    onDetails: (String) -> Unit,
    onFilters: () -> Unit,
    onOpenLocalPdf: () -> Unit = {},
    onAddLocalFolder: () -> Unit = {},
    onConnectShelfmark: () -> Unit = {},
    onSwitchMode: ((AppMode) -> Unit)? = null,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val prefs by vm.preferences.collectAsStateWithLifecycle()
    val status by vm.sync.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val importingLocal by vm.importingLocal.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val shelfmarkStatus by shelfmarkVm.status.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val topProtection = Ink.Background.copy(alpha = .96f)
    val destinations = Destination.entries
    val pagerState = rememberPagerState(initialPage = destination.ordinal) { destinations.size }
    val latestDestination by rememberUpdatedState(destination)
    var programmaticTarget by remember { mutableStateOf<Int?>(null) }

    val animateToTab: (Int) -> Unit = { target ->
        scope.launch {
            programmaticTarget = target
            try {
                if (ValueAnimator.areAnimatorsEnabled()) pagerState.animateScrollToPage(target)
                else pagerState.scrollToPage(target)
            } finally {
                if (programmaticTarget == target) programmaticTarget = null
            }
        }
    }

    // Sync user swipes -> ViewModel synchronously as currentPage changes, without echoing back into pagerState.
    LaunchedEffect(pagerState) {
        snapshotFlow { Triple(pagerState.currentPage, pagerState.settledPage, pagerState.isScrollInProgress) }
            .distinctUntilChanged()
            .collect { (current, settled, scrolling) ->
                if (programmaticTarget == null) {
                    val page = if (scrolling) current else settled
                    val swiped = destinations[page]
                    if (swiped != latestDestination) {
                        focusManager.clearFocus()
                        vm.destination(swiped)
                    }
                }
            }
    }
    // Sync external programmatic destination changes (e.g. Settings -> Manage downloads, filter/server switches) -> Pager.
    LaunchedEffect(destination) {
        val target = destination.ordinal
        if (programmaticTarget != target && !pagerState.isScrollInProgress && pagerState.currentPage != target) {
            animateToTab(target)
        }
    }

    val pagerFling = PagerDefaults.flingBehavior(
        state = pagerState,
        snapPositionalThreshold = 0.22f,
        snapAnimationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
    )

    val continueReading = remember(ui.allBooks, ui.selectedShelfId, ui.shelfBookIds) {
        val allowed = ui.selectedShelfId?.let { ui.shelfBookIds[it].orEmpty() }
        ui.allBooks
            .filter { item ->
                (allowed == null || item.book.id in allowed) &&
                    item.progress?.let { p -> p.started && !p.finished } == true
            }
            .maxByOrNull { it.progress?.lastRead ?: 0 }
    }
    val activeTab = destinations[programmaticTarget ?: pagerState.currentPage]
    Scaffold(
        containerColor = Ink.Background,
        bottomBar = {
            LibraryTabs(
                selected = activeTab,
                browseActiveDownloads = shelfmarkStatus.activeCount,
                browseFailedDownloads = shelfmarkStatus.errorCount,
            ) { chosen ->
                focusManager.clearFocus()
                vm.destination(chosen)
                val target = chosen.ordinal
                if (pagerState.currentPage != target || pagerState.currentPageOffsetFraction != 0f) {
                    animateToTab(target)
                }
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 2,
                flingBehavior = pagerFling,
                key = { destinations[it].name },
                modifier = Modifier.fillMaxSize().consumeWindowInsets(insets),
            ) { page ->
                val pageDestination = destinations[page]
                if (pageDestination == Destination.BROWSE) {
                    ShelfmarkBrowseTab(
                        vm = shelfmarkVm,
                        isActivePage = activeTab == Destination.BROWSE,
                        insets = insets,
                        libraryBooks = ui.allBooks,
                        onOpenLibraryBook = { book ->
                            if (book.book.readable || book.download?.state == DownloadEntity.READY) vm.open(book)
                            else onDetails(book.book.id)
                        },
                        onSettings = onSettings,
                        onConnectShelfmark = onConnectShelfmark,
                        onSwitchMode = onSwitchMode,
                        mangaLocalMode = prefs.mangaLocalMode,
                    )
                } else {
                    val pullState = rememberSmoothPullToRefreshState(
                        isRefreshing = status.active,
                        isRefreshingNow = { vm.sync.value.active },
                    )
                    val pageBooks = ui.booksFor(pageDestination)
                    val gridColumns = ui.gridColumns
                    val isListLayout = gridColumns == 0
                    val gridState = rememberSaveable(pageDestination, saver = LazyGridState.Saver) { LazyGridState() }
                    val listState = rememberSaveable(pageDestination, saver = LazyListState.Saver) { LazyListState() }
                    val showSeriesGroups = ui.query.groupBySeries &&
                        pageDestination != Destination.READING &&
                        ui.query.text.isBlank() &&
                        ui.query.effectiveSeries.isBlank() &&
                        pageBooks.any { it.book.series.isNotBlank() }
                    val lang = LocalAppLanguage.current
                    val standaloneLabel = tr("Standalone", "Independientes", lang)
                    val groupedBooks = remember(pageBooks, showSeriesGroups, standaloneLabel) {
                        if (!showSeriesGroups) emptyList()
                        else {
                            val withSeries = pageBooks.filter { it.book.series.isNotBlank() }
                                .groupBy { it.book.series.trim() }
                                .entries
                                .sortedBy { normalizeSearch(it.key) }
                                .map { it.key to it.value }
                            val standalone = pageBooks.filter { it.book.series.isBlank() }
                            if (standalone.isNotEmpty()) withSeries + (standaloneLabel to standalone) else withSeries
                        }
                    }

                    val headerContent: @Composable () -> Unit = {
                        var addMenuExpanded by remember { mutableStateOf(false) }
                        Column(Modifier.fillMaxWidth()) {
                            AppScreenHeader(
                                title = pageDestination.localizedLabel(),
                                activeMode = AppMode.BOOKS,
                                onSwitchMode = onSwitchMode,
                                mangaLocalMode = prefs.mangaLocalMode,
                                leadingActions = if (connection == null || importingLocal) {
                                    {
                                        Box {
                                            IconButton({ addMenuExpanded = true }, enabled = !importingLocal) {
                                                if (importingLocal) CircularProgressIndicator(Modifier.size(19.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                                                else Icon(Symbols.Add, t("Add local books or folder", "Añadir libros o carpeta local"), tint = Ink.Accent, modifier = Modifier.size(22.dp))
                                            }
                                            DropdownMenu(
                                                expanded = addMenuExpanded,
                                                onDismissRequest = { addMenuExpanded = false },
                                                containerColor = Ink.Raised,
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text(t("Import PDF / EPUB", "Importar PDF / EPUB"), color = Ink.Text) },
                                                    leadingIcon = { Icon(Symbols.File, null, Modifier.size(18.dp), tint = Ink.Muted) },
                                                    onClick = { addMenuExpanded = false; onOpenLocalPdf() },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text(t("Add local folder", "Añadir carpeta local"), color = Ink.Text) },
                                                    leadingIcon = { Icon(Symbols.FolderAdd, null, Modifier.size(18.dp), tint = Ink.Accent) },
                                                    onClick = { addMenuExpanded = false; onAddLocalFolder() },
                                                )
                                            }
                                        }
                                    }
                                } else null,
                                trailingActions = {
                                    IconButton(onSettings) { Icon(Symbols.Settings, t("Settings", "Ajustes"), tint = Ink.Text, modifier = Modifier.size(22.dp)) }
                                },
                            )
                            Spacer(Modifier.height(16.dp))
                            SearchField(
                                state = vm.searchState,
                                placeholder = t("Search your library", "Buscar en tu biblioteca"),
                                onFilters = onFilters,
                                filterActive = ui.query.hasActiveFilters || ui.query.groupBySeries,
                            )

                            if (ui.shelves.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                val allLabel = t("All", "Todos")
                                val shelfTabs = remember(ui.shelves, ui.allBooks, ui.shelfBookIds, pageDestination, allLabel) {
                                    buildList {
                                        add(
                                            EditorialTab(
                                                key = "all",
                                                label = allLabel,
                                                count = ui.shelfBookCount(null, pageDestination),
                                            ),
                                        )
                                        ui.shelves.forEach { shelf ->
                                            add(
                                                EditorialTab(
                                                    key = shelf.id,
                                                    label = shelf.name,
                                                    count = ui.shelfBookCount(shelf.id, pageDestination),
                                                ),
                                            )
                                        }
                                    }
                                }
                                EditorialScrollableTabBar(
                                    tabs = shelfTabs,
                                    selectedKey = ui.selectedShelfId ?: "all",
                                    onSelect = { key ->
                                        vm.selectShelf(if (key == "all") null else key)
                                    },
                                )
                            }

                            val showOfflineLine = !ui.online && connection != null
                            if (ui.query.hasActiveFilters || showOfflineLine || status.error != null || (status.active && (ui.allBooks.isEmpty() || !status.statusMessage.isNullOrBlank()))) {
                                Spacer(Modifier.height(12.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (ui.query.hasActiveFilters) {
                                        val lang = LocalAppLanguage.current
                                        val activeFilters = buildList {
                                            if (ui.query.effectiveStatus != BookStatusFilter.ALL) {
                                                add(
                                                    ActiveFilterItem(
                                                        label = ui.query.effectiveStatus.localizedLabel(),
                                                        clearDescription = tr("Clear status filter", "Quitar filtro de estado", lang),
                                                        onClear = { vm.setStatusFilter(BookStatusFilter.ALL) },
                                                    ),
                                                )
                                            }
                                            if (ui.query.downloadedOnly) {
                                                add(
                                                    ActiveFilterItem(
                                                        label = tr("Downloaded", "Descargados", lang),
                                                        clearDescription = tr("Clear downloaded filter", "Quitar filtro de descargados", lang),
                                                        onClear = { vm.setDownloadedOnly(false) },
                                                    ),
                                                )
                                            }
                                            if (ui.query.hideNonPdf) {
                                                add(
                                                    ActiveFilterItem(
                                                        label = tr("PDF & EPUB", "PDF y EPUB", lang),
                                                        clearDescription = tr("Clear format filter", "Quitar filtro de formato", lang),
                                                        onClear = { vm.setBookHideNonPdf(false) },
                                                    ),
                                                )
                                            }
                                            if (ui.query.effectiveAuthor.isNotBlank()) {
                                                add(
                                                    ActiveFilterItem(
                                                        label = ui.query.effectiveAuthor,
                                                        clearDescription = tr("Clear author filter", "Quitar filtro de autor", lang),
                                                        onClear = { vm.setAuthorFilter("") },
                                                    ),
                                                )
                                            }
                                            if (ui.query.effectiveSeries.isNotBlank()) {
                                                add(
                                                    ActiveFilterItem(
                                                        label = tr("Series: ${ui.query.effectiveSeries}", "Serie: ${ui.query.effectiveSeries}", lang),
                                                        clearDescription = tr("Clear series filter", "Quitar filtro de serie", lang),
                                                        onClear = { vm.setSeriesFilter("") },
                                                    ),
                                                )
                                            }
                                            if (ui.query.effectiveTag.isNotBlank()) {
                                                add(
                                                    ActiveFilterItem(
                                                        label = ui.query.effectiveTag,
                                                        clearDescription = tr("Clear tag filter", "Quitar filtro de etiqueta", lang),
                                                        onClear = { vm.setTagFilter("") },
                                                    ),
                                                )
                                            }
                                        }
                                        InlineActiveFilterBar(activeFilters)
                                    }
                                    if (showOfflineLine) StatusLine(Symbols.CloudOff, t("Offline · saved library", "Sin conexión · biblioteca guardada"))
                                    else if (status.error != null) Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(status.error.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                        TextButton(if (status.needsAuthentication) { { vm.editConnection(true) } } else vm.repository::refresh) { Text(if (status.needsAuthentication) t("Sign in", "Iniciar sesión") else t("Retry", "Reintentar")) }
                                    } else if (status.active && (ui.allBooks.isEmpty() || !status.statusMessage.isNullOrBlank())) {
                                        StatusLine(Symbols.Refresh, status.statusMessage ?: t("Finding your books…", "Buscando tus libros…"))
                                    }
                                }
                            }

                            if (pageDestination == Destination.LIBRARY && ui.query.text.isBlank() && !ui.query.hasActiveFilters && continueReading != null) {
                                Spacer(Modifier.height(16.dp))
                                ContinueReading(continueReading, context, {
                                    if (continueReading.book.readable || continueReading.download?.state == DownloadEntity.READY) vm.open(continueReading)
                                    else onDetails(continueReading.book.id)
                                }, { onDetails(continueReading.book.id) })
                            }

                            Spacer(Modifier.height(16.dp))
                            val sortLabel = if (pageDestination == Destination.READING && ui.query.sort == BookSort.ALPHABETICAL && ui.query.ascending) {
                                t("Recent", "Recientes")
                            } else {
                                ui.query.sort.localizedLabel()
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(when {
                                    ui.query.text.isNotEmpty() -> t("Search results", "Resultados de búsqueda")
                                    pageDestination == Destination.LIBRARY -> when {
                                        showSeriesGroups -> t("By series", "Por serie")
                                        ui.selectedShelf != null -> ui.selectedShelf!!.name
                                        else -> t("All books", "Todos los libros")
                                    }
                                    pageDestination == Destination.READING -> t("In progress", "En curso")
                                    else -> t("On this device", "En este dispositivo")
                                }, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text("${pageBooks.size} · $sortLabel", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    val emptyContent: @Composable () -> Unit = {
                        Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(when {
                                ui.query.text.isNotBlank() || ui.query.hasActiveFilters -> t("No books found", "No se han encontrado libros")
                                ui.selectedShelf != null -> t("This shelf is quiet", "Esta estantería está vacía")
                                status.active -> t("Your library is on its way", "Tu biblioteca está en camino")
                                pageDestination == Destination.READING -> t("A fresh page awaits", "Te espera una página en blanco")
                                pageDestination == Destination.DOWNLOADED -> t("Ready when you are", "Listo cuando quieras")
                                else -> t("Your shelves are quiet", "Tus estanterías están vacías")
                            }, style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                            Spacer(Modifier.height(10.dp))
                            Text(when {
                                ui.query.text.isNotBlank() || ui.query.hasActiveFilters -> t("Try clearing a filter or searching another title.", "Prueba a quitar algún filtro o buscar otro título.")
                                ui.selectedShelf != null && pageDestination == Destination.READING -> t("No books in progress on this shelf.", "No hay libros en curso en esta estantería.")
                                ui.selectedShelf != null && pageDestination == Destination.DOWNLOADED -> t("No downloaded books on this shelf yet.", "Todavía no hay libros descargados en esta estantería.")
                                ui.selectedShelf != null -> t("No books are on \"${ui.selectedShelf!!.name}\" yet.", "Todavía no hay libros en \"${ui.selectedShelf!!.name}\".")
                                pageDestination == Destination.READING -> t("Books you start will appear here.", "Los libros que empieces aparecerán aquí.")
                                pageDestination == Destination.DOWNLOADED -> t("Open a PDF or EPUB to keep it for offline reading.", "Abre un PDF o EPUB para guardarlo y leerlo sin conexión.")
                                status.active -> t("You can browse as books arrive.", "Puedes ir explorando mientras llegan los libros.")
                                connection == null && ui.localFolders.isNotEmpty() -> t("No PDF or EPUB files found in your local folders yet. Pull down to rescan.", "Aún no se han encontrado archivos PDF ni EPUB en tus carpetas locales. Desliza hacia abajo para reescanear.")
                                connection == null -> t("Add a local folder, import a PDF/EPUB, or connect a Calibre-Web server.", "Añade una carpeta local, importa un PDF/EPUB o conecta un servidor Calibre-Web.")
                                else -> t("Pull down to refresh your library.", "Desliza hacia abajo para actualizar tu biblioteca.")
                            }, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                            if (ui.query.hasActiveFilters) {
                                Spacer(Modifier.height(14.dp))
                                TextButton({ vm.clearFilters() }) { Text(t("Clear filters", "Quitar filtros")) }
                            } else if (ui.selectedShelf != null) {
                                Spacer(Modifier.height(14.dp))
                                TextButton({ vm.selectShelf(null) }) { Text(t("Show all books", "Mostrar todos los libros")) }
                            } else if (connection == null && pageDestination == Destination.LIBRARY) {
                                Spacer(Modifier.height(16.dp))
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        FilledTonalButton(onClick = onAddLocalFolder, shape = RoundedCornerShape(12.dp)) {
                                            Icon(Symbols.FolderAdd, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(t("Add folder", "Añadir carpeta"))
                                        }
                                        FilledTonalButton(onClick = onOpenLocalPdf, shape = RoundedCornerShape(12.dp)) {
                                            Icon(Symbols.File, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(t("Import book", "Importar libro"))
                                        }
                                    }
                                    OutlinedButton(onClick = { vm.addServer(true) }, shape = RoundedCornerShape(12.dp)) {
                                        Text(t("Connect server", "Conectar servidor"))
                                    }
                                }
                            }
                        }
                    }

                    val openBook: (LibraryBook) -> Unit = { item ->
                        if (item.book.readable || item.download?.state == DownloadEntity.READY) vm.open(item)
                        else onDetails(item.book.id)
                    }

                    val fastScrollBooks = remember(pageBooks, groupedBooks, showSeriesGroups) {
                        if (!showSeriesGroups) pageBooks else groupedBooks.flatMap { it.second }
                    }
                    val fastScrollIndexMap = remember(groupedBooks, showSeriesGroups) {
                        if (!showSeriesGroups) null
                        else {
                            val indices = ArrayList<Int>()
                            var cursor = 1 // header item at 0
                            for ((_, groupList) in groupedBooks) {
                                cursor += 1 // series_header
                                repeat(groupList.size) {
                                    indices += cursor
                                    cursor += 1
                                }
                            }
                            indices
                        }
                    }

                    val listContainer: @Composable () -> Unit = {
                        Box(Modifier.fillMaxSize()) {
                            if (isListLayout) {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize().imePadding(),
                                    contentPadding = PaddingValues(
                                        start = 20.dp,
                                        end = 20.dp,
                                        top = insets.calculateTopPadding() + 14.dp,
                                        bottom = insets.calculateBottomPadding() + 24.dp,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    item(key = "header", contentType = "header") { headerContent() }
                                    if (pageBooks.isEmpty()) {
                                        item(key = "empty", contentType = "empty") { emptyContent() }
                                    } else if (showSeriesGroups) {
                                        groupedBooks.forEach { (seriesName, booksInSeries) ->
                                            item(key = "series:$seriesName", contentType = "series_header") {
                                                SeriesSectionHeader(
                                                    title = seriesName,
                                                    count = booksInSeries.size,
                                                    onClick = if (seriesName != standaloneLabel) { { vm.setSeriesFilter(seriesName) } } else null,
                                                )
                                            }
                                            items(booksInSeries, key = { it.book.id }, contentType = { "book_row" }) { item ->
                                                BookListRow(item, context, onClick = { openBook(item) }, onDetails = { onDetails(item.book.id) })
                                            }
                                        }
                                    } else {
                                        items(pageBooks, key = { it.book.id }, contentType = { "book_row" }) { item ->
                                            BookListRow(item, context, onClick = { openBook(item) }, onDetails = { onDetails(item.book.id) })
                                        }
                                    }
                                }
                                LazyListFastScrollbar(
                                    state = listState,
                                    itemCount = fastScrollBooks.size,
                                    headerCount = 1,
                                    listIndexForItem = fastScrollIndexMap?.let { map -> { idx -> map.getOrElse(idx) { idx + 1 } } },
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(top = insets.calculateTopPadding() + 12.dp, bottom = insets.calculateBottomPadding() + 12.dp),
                                    labelForItem = { idx ->
                                        val b = fastScrollBooks.getOrNull(idx) ?: return@LazyListFastScrollbar ""
                                        fastScrollLabelForBook(b, ui.query.sort, showSeriesGroups, lang)
                                    },
                                )
                            } else {
                                LazyVerticalGrid(
                                    columns = GridCells.Fixed(gridColumns.coerceIn(2, 4)),
                                    state = gridState,
                                    modifier = Modifier.fillMaxSize().imePadding(),
                                    contentPadding = PaddingValues(
                                        start = 20.dp,
                                        end = 20.dp,
                                        top = insets.calculateTopPadding() + 14.dp,
                                        bottom = insets.calculateBottomPadding() + 24.dp,
                                    ),
                                    horizontalArrangement = Arrangement.spacedBy(if (gridColumns >= 4) 10.dp else 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(18.dp),
                                ) {
                                    item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") { headerContent() }
                                    if (pageBooks.isEmpty()) {
                                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") { emptyContent() }
                                    } else if (showSeriesGroups) {
                                        groupedBooks.forEach { (seriesName, booksInSeries) ->
                                            item(key = "series:$seriesName", span = { GridItemSpan(maxLineSpan) }, contentType = "series_header") {
                                                SeriesSectionHeader(
                                                    title = seriesName,
                                                    count = booksInSeries.size,
                                                    onClick = if (seriesName != standaloneLabel) { { vm.setSeriesFilter(seriesName) } } else null,
                                                )
                                            }
                                            items(booksInSeries, key = { it.book.id }, contentType = { "book" }) { item ->
                                                BookTile(item, context, dense = gridColumns >= 4, onClick = { openBook(item) }, onLongClick = { onDetails(item.book.id) })
                                            }
                                        }
                                    } else {
                                        items(pageBooks, key = { it.book.id }, contentType = { "book" }) { item ->
                                            BookTile(item, context, dense = gridColumns >= 4, onClick = { openBook(item) }, onLongClick = { onDetails(item.book.id) })
                                        }
                                    }
                                }
                                LazyGridFastScrollbar(
                                    state = gridState,
                                    itemCount = fastScrollBooks.size,
                                    headerCount = 1,
                                    listIndexForItem = fastScrollIndexMap?.let { map -> { idx -> map.getOrElse(idx) { idx + 1 } } },
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(top = insets.calculateTopPadding() + 12.dp, bottom = insets.calculateBottomPadding() + 12.dp),
                                    labelForItem = { idx ->
                                        val b = fastScrollBooks.getOrNull(idx) ?: return@LazyGridFastScrollbar ""
                                        fastScrollLabelForBook(b, ui.query.sort, showSeriesGroups, lang)
                                    },
                                )
                            }
                        }
                    }

                    val canRefresh = connection != null || ui.localFolders.isNotEmpty()
                    if (canRefresh) {
                        PullToRefreshBox(
                            isRefreshing = status.active,
                            onRefresh = vm.repository::refresh,
                            state = pullState,
                            modifier = Modifier.fillMaxSize(),
                            indicator = {
                                PullToRefreshDefaults.Indicator(
                                    state = pullState,
                                    isRefreshing = status.active,
                                    modifier = Modifier.align(Alignment.TopCenter).padding(top = insets.calculateTopPadding()),
                                    containerColor = Ink.Raised,
                                    color = Ink.Accent,
                                )
                            },
                        ) {
                            listContainer()
                        }
                    } else {
                        listContainer()
                    }
                }
            }
            Spacer(Modifier.align(Alignment.TopCenter).fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(topProtection))
        }
    }
}

@Composable
fun SearchField(
    state: TextFieldState,
    placeholder: String,
    onFilters: (() -> Unit)? = null,
    filterActive: Boolean = false,
    onSearch: (() -> Unit)? = null,
    onClear: (() -> Unit)? = null,
    containerColor: androidx.compose.ui.graphics.Color = Ink.Surface,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(containerColor)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Symbols.Search, null, Modifier.size(21.dp), tint = Ink.Muted)
        Spacer(Modifier.width(10.dp))
        BasicTextField(
            state = state,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 15.dp)
                .semantics { contentDescription = placeholder },
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Ink.Text),
            cursorBrush = SolidColor(Ink.Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            onKeyboardAction = {
                focus.clearFocus()
                onSearch?.invoke()
            },
            decorator = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (state.text.isEmpty()) {
                        Text(
                            placeholder,
                            color = Ink.Muted,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    field()
                }
            },
        )
        if (state.text.isNotEmpty()) {
            IconButton({
                state.clearText()
                onClear?.invoke()
            }) {
                Icon(Symbols.Cancel, t("Clear search", "Borrar búsqueda"), Modifier.size(19.dp), tint = Ink.Muted)
            }
        }
        when {
            trailing != null -> trailing()
            onFilters != null -> IconButton(onFilters) {
                Icon(Symbols.Filter, t("Display, sort and filter", "Vista, orden y filtros"), Modifier.size(22.dp), tint = if (filterActive) Ink.Accent else Ink.Muted)
            }
            else -> Spacer(Modifier.width(12.dp))
        }
    }
}

@Composable
private fun StatusLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, Modifier.size(15.dp), tint = Ink.Muted); Spacer(Modifier.width(8.dp)); Text(text, color = Ink.Muted, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun SeriesSectionHeader(title: String, count: Int, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = if (onClick != null) Ink.Warm else Ink.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = Ink.Muted,
        )
    }
}

private fun fastScrollLabelForBook(item: LibraryBook, sort: BookSort, groupedBySeries: Boolean, lang: AppLanguage): String {
    if (groupedBySeries) return item.book.series.trim().ifBlank { tr("Standalone", "Independientes", lang) }
    return when (sort) {
        BookSort.AUTHOR -> item.book.author.trim().take(1).uppercase().ifBlank { "#" }
        BookSort.SERIES -> item.book.series.trim().ifBlank { tr("Standalone", "Independientes", lang) }
        BookSort.UNREAD_FIRST -> when {
            item.progress == null || !item.progress.started -> tr("Unread", "Sin leer", lang)
            !item.progress.finished -> tr("Reading", "Leyendo", lang)
            else -> tr("Finished", "Terminados", lang)
        }
        BookSort.LAST_READ -> if (item.progress?.started == true) tr("Read", "Leído", lang) else tr("Unread", "Sin leer", lang)
        BookSort.RECENTLY_ADDED -> item.book.title.trim().take(1).uppercase().ifBlank { "#" }
        BookSort.ALPHABETICAL -> item.book.title.trim().take(1).uppercase().ifBlank { "#" }
    }
}

private fun unavailableFormatLabel(book: BookEntity, lang: AppLanguage): String {
    val other = book.formats.filterNot { it.equals("PDF", ignoreCase = true) || it.equals("EPUB", ignoreCase = true) }
    return if (other.isNotEmpty()) tr("${other.joinToString("/")} only", "Solo ${other.joinToString("/")}", lang)
    else tr("Format unavailable", "Formato no disponible", lang)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookListRow(
    item: LibraryBook,
    context: android.content.Context,
    onClick: () -> Unit,
    onDetails: () -> Unit,
) {
    val progress = item.progress
    val downloaded = item.download?.state == DownloadEntity.READY
    val downloadFailed = item.download?.state == DownloadEntity.FAILED
    val downloadActive = item.download?.active == true
    val lang = LocalAppLanguage.current
    val rowDescription = buildString {
        append(item.book.title)
        if (item.book.author.isNotBlank()) append(", ${item.book.author}")
        if (downloaded) append(tr(", offline", ", sin conexión", lang))
        if (downloadFailed) append(tr(", download failed", ", error de descarga", lang))
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onDetails, onLongClickLabel = t("Book details", "Detalles del libro"))
                .semantics(mergeDescendants = true) { contentDescription = rowDescription }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                BookCover(item.book, context, Modifier.width(44.dp).height(64.dp))
                if (downloadActive) {
                    val dl = item.download!!
                    if (dl.total > 0) {
                        LinearProgressIndicator(
                            progress = { (dl.bytes.toFloat() / dl.total).coerceIn(0f, 1f) },
                            modifier = Modifier.align(Alignment.BottomStart).width(44.dp).height(3.dp),
                            color = Ink.Warm,
                            trackColor = Ink.Line,
                            drawStopIndicator = {},
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.align(Alignment.BottomStart).width(44.dp).height(3.dp),
                            color = Ink.Warm,
                            trackColor = Ink.Line,
                        )
                    }
                }
            }
            Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                Text(item.book.title, color = Ink.Text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val localFallback = if (item.format == BookFormat.EPUB) t("Local EPUB", "EPUB local") else t("Local PDF", "PDF local")
                val meta = buildList {
                    val primary = item.book.author.ifBlank { item.book.publisher.ifBlank { if (item.book.isLocal) localFallback else "" } }
                    if (primary.isNotBlank()) add(primary)
                    if (item.book.series.isNotBlank()) add(item.book.series)
                }.joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(meta, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!item.book.readable && !downloaded) {
                        Text(unavailableFormatLabel(item.book, lang), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    } else if (downloadActive) {
                        Text(t("Downloading…", "Descargando…"), color = Ink.Warm, style = MaterialTheme.typography.labelSmall)
                    } else if (downloadFailed) {
                        Text(t("Download failed", "Error de descarga"), color = Ink.Error, style = MaterialTheme.typography.labelSmall)
                    } else if (progress?.started == true) {
                        Text(if (progress.finished) t("Finished", "Terminado") else t("${(progress.fraction * 100).roundToInt()}% read", "${(progress.fraction * 100).roundToInt()}% leído"), color = Ink.Accent, style = MaterialTheme.typography.labelSmall)
                    }
                    if (downloaded) {
                        Text(t("Offline", "Sin conexión"), color = Ink.Warm, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            IconButton(onClick = onDetails) {
                Icon(Symbols.More, t("Book details", "Detalles del libro"), Modifier.size(18.dp), tint = Ink.Muted)
            }
        }
        HorizontalDivider(color = Ink.Line.copy(alpha = .4f), thickness = .5.dp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookTile(
    item: LibraryBook,
    context: android.content.Context,
    dense: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val progress = item.progress
    val downloaded = item.download?.state == DownloadEntity.READY
    val downloadFailed = item.download?.state == DownloadEntity.FAILED
    val lang = LocalAppLanguage.current
    val label = buildString {
        append(item.book.title); if (item.book.author.isNotEmpty()) append(", ${item.book.author}")
        if (downloaded) append(tr(", downloaded", ", descargado", lang))
        if (downloadFailed) append(tr(", download failed", ", error de descarga", lang))
        if (!item.book.readable && !downloaded) append(", ${unavailableFormatLabel(item.book, lang)}")
        if (progress?.started == true) append(if (progress.finished) tr(", finished", ", terminado", lang) else tr(", ${(progress.fraction * 100).roundToInt()} percent read", ", ${(progress.fraction * 100).roundToInt()} por ciento leído", lang))
    }
    Column(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = t("Book details", "Detalles del libro"))
        .semantics(mergeDescendants = true) { contentDescription = label }) {
        Box {
            BookCover(item.book, context, Modifier.fillMaxWidth().aspectRatio(2f / 3))
            if (downloaded) {
                CoverCornerTag(
                    shape = RoundedCornerShape(topEnd = 6.dp, bottomStart = 6.dp),
                    modifier = Modifier.align(Alignment.TopEnd),
                ) {
                    Icon(Symbols.Downloaded, null, Modifier.size(if (dense) 11.dp else 13.dp), tint = Ink.Accent)
                }
            } else if (downloadFailed) {
                CoverCornerTag(
                    shape = RoundedCornerShape(topEnd = 6.dp, bottomStart = 6.dp),
                    modifier = Modifier.align(Alignment.TopEnd),
                ) {
                    Icon(Symbols.Close, null, Modifier.size(if (dense) 11.dp else 12.dp), tint = Ink.Error)
                }
            }
            if (progress?.started == true) LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp), color = Ink.Accent, trackColor = Ink.Background.copy(alpha = .4f), drawStopIndicator = {})
            if (item.download?.active == true) {
                if (item.download.total > 0) {
                    LinearProgressIndicator(progress = { (item.download.bytes.toFloat() / item.download.total).coerceIn(0f, 1f) },
                        modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp), color = Ink.Warm, trackColor = Ink.Line, drawStopIndicator = {})
                } else {
                    LinearProgressIndicator(modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp), color = Ink.Warm, trackColor = Ink.Line)
                }
            }
        }
        Spacer(Modifier.height(if (dense) 7.dp else 9.dp))
        Text(item.book.title, color = Ink.Text, fontSize = if (dense) 11.5.sp else 13.sp, lineHeight = if (dense) 15.sp else 17.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!dense) {
            val localFallback = if (item.format == BookFormat.EPUB) t("Local EPUB", "EPUB local") else t("Local PDF", "PDF local")
            val subtitle = item.book.author.ifBlank {
                item.book.publisher.ifBlank { if (item.book.isLocal) localFallback else "" }
            }
            if (subtitle.isNotEmpty()) {
                Text(subtitle, Modifier.padding(top = 3.dp), color = Ink.Muted, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!item.book.readable && !downloaded) Text(unavailableFormatLabel(item.book, lang), Modifier.padding(top = 3.dp), color = Ink.Muted, fontSize = 10.sp, lineHeight = 14.sp)
        else if (downloadFailed) Text(t("Download failed", "Error de descarga"), Modifier.padding(top = 3.dp), color = Ink.Error, fontSize = 10.sp, lineHeight = 14.sp)
        else if (progress?.finished == true) Text(t("Finished", "Terminado"), Modifier.padding(top = 3.dp), color = Ink.Accent.copy(alpha = .85f), fontSize = 10.sp, lineHeight = 14.sp)
    }
}

@Composable
fun BookCover(book: BookEntity, context: android.content.Context, modifier: Modifier = Modifier) {
    val hasCoverFile = remember(book.coverPath) { book.coverPath?.let { File(it).isFile } == true }
    var loaded by remember(book.id, book.coverPath, book.revision) { mutableStateOf(false) }
    val request = remember(book.id, book.coverPath, book.revision, context) {
        ImageRequest.Builder(context).data(book.coverPath?.let(::File)).memoryCacheKey("${book.id}:${book.revision}:${book.coverPath}")
            .crossfade(if (ValueAnimator.areAnimatorsEnabled()) 160 else 0).build()
    }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Ink.Raised).border(.5.dp, Ink.Line.copy(alpha = .55f), RoundedCornerShape(6.dp))) {
        if (!loaded) {
            if (!hasCoverFile) {
                EditorialBookCoverFallback(
                    title = book.title,
                    subtitle = book.author.ifBlank { book.publisher },
                    seedKey = book.id,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(36.dp), alpha = 0.45f)
                }
            }
        }
        if (hasCoverFile) {
            AsyncImage(
                request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { loaded = true },
                onError = { loaded = false },
                onLoading = { loaded = false },
            )
        }
    }
}

@Composable
private fun EditorialBookCoverFallback(
    title: String,
    subtitle: String,
    seedKey: String,
    modifier: Modifier = Modifier,
) {
    val toneIdx = (seedKey.hashCode() and 0x7FFFFFFF) % 5
    val (bgTop, bgBot, inkCol) = when (toneIdx) {
        0 -> Triple(Color(0xFFB5B28E), Color(0xFF9C9975), Color(0xFF282B20))
        1 -> Triple(Color(0xFF47646E), Color(0xFF334B54), Color(0xFFE7EFEF))
        2 -> Triple(Color(0xFFC4926C), Color(0xFFA97754), Color(0xFF2B1C13))
        3 -> Triple(Color(0xFF5D6E5C), Color(0xFF425243), Color(0xFFE9F0E6))
        else -> Triple(Color(0xFF6B5B73), Color(0xFF4F4156), Color(0xFFF0EAF4))
    }
    BoxWithConstraints(
        modifier = modifier
            .background(Brush.verticalGradient(listOf(bgTop, bgBot)))
            .padding(5.dp),
    ) {
        val compact = maxWidth < 60.dp
        val medium = maxWidth < 115.dp
        Box(
            modifier = Modifier
                .fillMaxSize()
                .border(0.75.dp, inkCol.copy(alpha = 0.25f), RoundedCornerShape(2.dp))
                .padding(if (compact) 4.dp else 8.dp),
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Column {
                    if (!medium) {
                        Text(
                            text = "DANDELION EDITIONS",
                            fontSize = 6.5.sp,
                            letterSpacing = 0.7.sp,
                            color = inkCol.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    Text(
                        text = title.uppercase(),
                        fontFamily = FontFamily.Serif,
                        fontSize = when {
                            compact -> 8.5.sp
                            medium -> 11.sp
                            else -> 13.sp
                        },
                        lineHeight = when {
                            compact -> 10.5.sp
                            medium -> 13.5.sp
                            else -> 16.sp
                        },
                        color = inkCol,
                        maxLines = if (compact) 3 else 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (subtitle.isNotBlank() && !compact) {
                    Text(
                        text = subtitle.uppercase(),
                        fontSize = if (medium) 6.5.sp else 7.5.sp,
                        letterSpacing = 0.45.sp,
                        color = inkCol.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueReading(item: LibraryBook, context: android.content.Context, open: () -> Unit, details: () -> Unit) {
    Column {
        Text(t("Continue reading", "Seguir leyendo"), color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().combinedClickable(onClick = open, onLongClick = details, onLongClickLabel = t("Book details", "Detalles del libro")), verticalAlignment = Alignment.CenterVertically) {
            BookCover(item.book, context, Modifier.width(54.dp).height(78.dp))
            Column(Modifier.weight(1f).padding(start = 16.dp, end = 4.dp)) {
                Text(item.book.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(5.dp))
                Text(
                    t(
                        "Page ${(item.progress?.page ?: 0) + 1} · ${((item.progress?.fraction ?: 0f) * 100).roundToInt()}% read",
                        "Página ${(item.progress?.page ?: 0) + 1} · ${((item.progress?.fraction ?: 0f) * 100).roundToInt()}% leído",
                    ),
                    color = Ink.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton(onClick = details) {
                Icon(Symbols.More, t("Book details", "Detalles del libro"), Modifier.size(18.dp), tint = Ink.Muted)
            }
            Icon(Symbols.Forward, t("Resume reading", "Seguir leyendo"), Modifier.size(20.dp), tint = Ink.Accent)
        }
    }
}

@Composable
private fun LibraryTabs(
    selected: Destination,
    browseActiveDownloads: Int = 0,
    browseFailedDownloads: Int = 0,
    select: (Destination) -> Unit,
) {
    Surface(color = Ink.Background.copy(alpha = .98f)) {
        Column {
            HorizontalDivider(color = Ink.Line.copy(alpha = .6f), thickness = .5.dp)
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp)) {
                Destination.entries.forEach { destination ->
                    val active = selected == destination
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).selectableTab(active) { select(destination) }
                        .padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            Icon(when (destination) {
                                Destination.LIBRARY -> Symbols.Library
                                Destination.READING -> Symbols.Book
                                Destination.DOWNLOADED -> Symbols.Download
                                Destination.BROWSE -> Symbols.Browse
                            }, null, Modifier.size(22.dp), tint = if (active) Ink.Accent else Ink.Muted)
                            if (destination == Destination.BROWSE && (browseFailedDownloads > 0 || browseActiveDownloads > 0)) {
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = 5.dp, y = (-3).dp)
                                        .size(7.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(if (browseFailedDownloads > 0) Ink.Error else Ink.Warm),
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(destination.localizedLabel(), color = if (active) Ink.Accent else Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

private fun Modifier.selectableTab(active: Boolean, action: () -> Unit): Modifier =
    this.then(Modifier.clickable(role = Role.Tab, onClick = action).semantics { selected = active })
