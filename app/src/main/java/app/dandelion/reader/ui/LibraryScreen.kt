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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.dandelion.reader.R
import app.dandelion.reader.data.*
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
    onConnectShelfmark: () -> Unit = {},
    onSwitchMode: ((AppMode) -> Unit)? = null,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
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

    val continueReading = remember(ui.allBooks) { ui.allBooks.filter { it.progress?.let { p -> p.started && !p.finished } == true }.maxByOrNull { it.progress?.lastRead ?: 0 } }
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
                            if (book.book.pdfUrl != null || book.download?.state == DownloadEntity.READY) vm.open(book)
                            else onDetails(book.book.id)
                        },
                        onSettings = onSettings,
                        onConnectShelfmark = onConnectShelfmark,
                        onSwitchMode = onSwitchMode,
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
                    val groupedBooks = remember(pageBooks, showSeriesGroups) {
                        if (!showSeriesGroups) emptyList()
                        else {
                            val withSeries = pageBooks.filter { it.book.series.isNotBlank() }
                                .groupBy { it.book.series.trim() }
                                .entries
                                .sortedBy { normalizeSearch(it.key) }
                                .map { it.key to it.value }
                            val standalone = pageBooks.filter { it.book.series.isBlank() }
                            if (standalone.isNotEmpty()) withSeries + ("Standalone" to standalone) else withSeries
                        }
                    }

                    val headerContent: @Composable () -> Unit = {
                        Column(Modifier.fillMaxWidth()) {
                            AppScreenHeader(
                                title = pageDestination.label,
                                activeMode = AppMode.BOOKS,
                                onSwitchMode = onSwitchMode,
                                leadingActions = if (connection == null || importingLocal) {
                                    {
                                        IconButton(onOpenLocalPdf, enabled = !importingLocal) {
                                            if (importingLocal) CircularProgressIndicator(Modifier.size(19.dp), color = Ink.Accent, strokeWidth = 1.8.dp)
                                            else Icon(Symbols.Add, "Open local PDF", tint = Ink.Accent, modifier = Modifier.size(22.dp))
                                        }
                                    }
                                } else null,
                                trailingActions = {
                                    IconButton(onSettings) { Icon(Symbols.Settings, "Settings", tint = Ink.Text, modifier = Modifier.size(22.dp)) }
                                },
                            )
                            Spacer(Modifier.height(16.dp))
                            SearchField(
                                state = vm.searchState,
                                placeholder = "Search your library",
                                onFilters = onFilters,
                                filterActive = ui.query.hasActiveFilters || ui.query.groupBySeries,
                            )

                            if (ui.query.hasActiveFilters || !ui.online || status.error != null || (status.active && ui.allBooks.isEmpty())) {
                                Spacer(Modifier.height(12.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (ui.query.hasActiveFilters) {
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            if (ui.query.effectiveStatus != BookStatusFilter.ALL) {
                                                InputChip(
                                                    selected = true,
                                                    onClick = { vm.setStatusFilter(BookStatusFilter.ALL) },
                                                    label = { Text(ui.query.effectiveStatus.label) },
                                                    trailingIcon = { Icon(Symbols.Close, "Clear status filter", Modifier.size(14.dp)) },
                                                )
                                            }
                                            if (ui.query.downloadedOnly) {
                                                InputChip(
                                                    selected = true,
                                                    onClick = { vm.setDownloadedOnly(false) },
                                                    label = { Text("Downloaded") },
                                                    trailingIcon = { Icon(Symbols.Close, "Clear downloaded filter", Modifier.size(14.dp)) },
                                                )
                                            }
                                            if (ui.query.hideNonPdf) {
                                                InputChip(
                                                    selected = true,
                                                    onClick = { vm.setBookHideNonPdf(false) },
                                                    label = { Text("PDF only") },
                                                    trailingIcon = { Icon(Symbols.Close, "Clear PDF-only filter", Modifier.size(14.dp)) },
                                                )
                                            }
                                            if (ui.query.effectiveAuthor.isNotBlank()) {
                                                InputChip(
                                                    selected = true,
                                                    onClick = { vm.setAuthorFilter("") },
                                                    label = { Text(ui.query.effectiveAuthor) },
                                                    trailingIcon = { Icon(Symbols.Close, "Clear author filter", Modifier.size(14.dp)) },
                                                )
                                            }
                                            if (ui.query.effectiveSeries.isNotBlank()) {
                                                InputChip(
                                                    selected = true,
                                                    onClick = { vm.setSeriesFilter("") },
                                                    label = { Text("Series: ${ui.query.effectiveSeries}") },
                                                    trailingIcon = { Icon(Symbols.Close, "Clear series filter", Modifier.size(14.dp)) },
                                                )
                                            }
                                            if (ui.query.effectiveTag.isNotBlank()) {
                                                InputChip(
                                                    selected = true,
                                                    onClick = { vm.setTagFilter("") },
                                                    label = { Text(ui.query.effectiveTag) },
                                                    trailingIcon = { Icon(Symbols.Close, "Clear tag filter", Modifier.size(14.dp)) },
                                                )
                                            }
                                        }
                                    }
                                    if (!ui.online) StatusLine(Symbols.CloudOff, "Offline · saved library")
                                    else if (status.error != null) Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(status.error.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                        TextButton(if (status.needsAuthentication) { { vm.editConnection(true) } } else vm.repository::refresh) { Text(if (status.needsAuthentication) "Sign in" else "Retry") }
                                    } else if (status.active && ui.allBooks.isEmpty()) StatusLine(Symbols.Refresh, "Finding your books…")
                                }
                            }

                            if (pageDestination == Destination.LIBRARY && ui.query.text.isBlank() && !ui.query.hasActiveFilters && continueReading != null) {
                                Spacer(Modifier.height(16.dp))
                                ContinueReading(continueReading, context, {
                                    if (continueReading.book.pdfUrl != null || continueReading.download?.state == DownloadEntity.READY) vm.open(continueReading)
                                    else onDetails(continueReading.book.id)
                                }, { onDetails(continueReading.book.id) })
                            }

                            Spacer(Modifier.height(16.dp))
                            val sortLabel = if (pageDestination == Destination.READING && ui.query.sort == BookSort.ALPHABETICAL && ui.query.ascending) {
                                "Recent"
                            } else {
                                ui.query.sort.label
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(when {
                                    ui.query.text.isNotEmpty() -> "Search results"
                                    pageDestination == Destination.LIBRARY -> if (showSeriesGroups) "By series" else "All books"
                                    pageDestination == Destination.READING -> "In progress"
                                    else -> "On this device"
                                }, style = MaterialTheme.typography.titleMedium, color = Ink.Text, modifier = Modifier.weight(1f))
                                Text("${pageBooks.size} · $sortLabel", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    val emptyContent: @Composable () -> Unit = {
                        Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(when {
                                ui.query.text.isNotBlank() || ui.query.hasActiveFilters -> "No books found"
                                status.active -> "Your library is on its way"
                                pageDestination == Destination.READING -> "A fresh page awaits"
                                pageDestination == Destination.DOWNLOADED -> "Ready when you are"
                                else -> "Your shelves are quiet"
                            }, style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                            Spacer(Modifier.height(10.dp))
                            Text(when {
                                ui.query.text.isNotBlank() || ui.query.hasActiveFilters -> "Try clearing a filter or searching another title."
                                pageDestination == Destination.READING -> "Books you start will appear here."
                                pageDestination == Destination.DOWNLOADED -> "Open a PDF to keep it for offline reading."
                                status.active -> "You can browse as books arrive."
                                connection == null -> "Import a local PDF or connect a Calibre-Web server."
                                else -> "Pull down to refresh your library."
                            }, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                            if (ui.query.hasActiveFilters) {
                                Spacer(Modifier.height(14.dp))
                                TextButton(vm::clearFilters) { Text("Clear filters") }
                            } else if (connection == null && pageDestination == Destination.LIBRARY) {
                                Spacer(Modifier.height(16.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    FilledTonalButton(onClick = onOpenLocalPdf, shape = RoundedCornerShape(12.dp)) {
                                        Icon(Symbols.File, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Import PDF")
                                    }
                                    OutlinedButton(onClick = { vm.addServer(true) }, shape = RoundedCornerShape(12.dp)) {
                                        Text("Connect server")
                                    }
                                }
                            }
                        }
                    }

                    val openBook: (LibraryBook) -> Unit = { item ->
                        if (item.book.pdfUrl != null || item.download?.state == DownloadEntity.READY) vm.open(item)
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
                                                    onClick = if (seriesName != "Standalone") { { vm.setSeriesFilter(seriesName) } } else null,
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
                                        fastScrollLabelForBook(b, ui.query.sort, showSeriesGroups)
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
                                                    onClick = if (seriesName != "Standalone") { { vm.setSeriesFilter(seriesName) } } else null,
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
                                        fastScrollLabelForBook(b, ui.query.sort, showSeriesGroups)
                                    },
                                )
                            }
                        }
                    }

                    if (connection != null) {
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
                Icon(Symbols.Cancel, "Clear search", Modifier.size(19.dp), tint = Ink.Muted)
            }
        }
        when {
            trailing != null -> trailing()
            onFilters != null -> IconButton(onFilters) {
                Icon(Symbols.Filter, "Display, sort and filter", Modifier.size(22.dp), tint = if (filterActive) Ink.Accent else Ink.Muted)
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

private fun fastScrollLabelForBook(item: LibraryBook, sort: BookSort, groupedBySeries: Boolean): String {
    if (groupedBySeries) return item.book.series.trim().ifBlank { "Standalone" }
    return when (sort) {
        BookSort.AUTHOR -> item.book.author.trim().take(1).uppercase().ifBlank { "#" }
        BookSort.SERIES -> item.book.series.trim().ifBlank { "Standalone" }
        BookSort.UNREAD_FIRST -> when {
            item.progress == null || !item.progress.started -> "Unread"
            !item.progress.finished -> "Reading"
            else -> "Finished"
        }
        BookSort.LAST_READ -> if (item.progress?.started == true) "Read" else "Unread"
        BookSort.RECENTLY_ADDED -> item.book.title.trim().take(1).uppercase().ifBlank { "#" }
        BookSort.ALPHABETICAL -> item.book.title.trim().take(1).uppercase().ifBlank { "#" }
    }
}

private fun unavailableFormatLabel(book: BookEntity): String {
    val nonPdf = book.formats.filterNot { it.equals("PDF", ignoreCase = true) }
    return if (nonPdf.isNotEmpty()) "${nonPdf.joinToString("/")} only" else "PDF unavailable"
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
    val rowDescription = buildString {
        append(item.book.title)
        if (item.book.author.isNotBlank()) append(", ${item.book.author}")
        if (downloaded) append(", offline")
        if (downloadFailed) append(", download failed")
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.Surface.copy(alpha = .65f))
            .combinedClickable(onClick = onClick, onLongClick = onDetails, onLongClickLabel = "Book details")
            .semantics(mergeDescendants = true) { contentDescription = rowDescription }
            .padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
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
            val meta = buildList {
                if (item.book.author.isNotBlank()) add(item.book.author) else if (item.book.isLocal) add("Local PDF")
                if (item.book.series.isNotBlank()) add(item.book.series)
            }.joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(meta, color = Ink.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (item.book.pdfUrl == null && !downloaded) {
                    Text(unavailableFormatLabel(item.book), color = Ink.Muted, style = MaterialTheme.typography.labelSmall)
                } else if (downloadActive) {
                    Text("Downloading…", color = Ink.Warm, style = MaterialTheme.typography.labelSmall)
                } else if (downloadFailed) {
                    Text("Download failed", color = Ink.Error, style = MaterialTheme.typography.labelSmall)
                } else if (progress?.started == true) {
                    Text(if (progress.finished) "Finished" else "${(progress.fraction * 100).roundToInt()}% read", color = Ink.Accent, style = MaterialTheme.typography.labelSmall)
                }
                if (downloaded) {
                    Text("Offline", color = Ink.Warm, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        IconButton(onClick = onDetails) {
            Icon(Symbols.More, "Book details", Modifier.size(18.dp), tint = Ink.Muted)
        }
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
    val label = buildString {
        append(item.book.title); if (item.book.author.isNotEmpty()) append(", ${item.book.author}")
        if (downloaded) append(", downloaded")
        if (downloadFailed) append(", download failed")
        if (item.book.pdfUrl == null && !downloaded) append(", ${unavailableFormatLabel(item.book)}")
        if (progress?.started == true) append(if (progress.finished) ", finished" else ", ${(progress.fraction * 100).roundToInt()} percent read")
    }
    Column(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Book details")
        .semantics(mergeDescendants = true) { contentDescription = label }) {
        Box {
            BookCover(item.book, context, Modifier.fillMaxWidth().aspectRatio(2f / 3))
            if (downloaded) Surface(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(if (dense) 20.dp else 24.dp), color = Ink.Background.copy(alpha = .88f), shape = RoundedCornerShape(50)) {
                Box(contentAlignment = Alignment.Center) { Icon(Symbols.Downloaded, null, Modifier.size(if (dense) 12.dp else 14.dp), tint = Ink.Accent) }
            } else if (downloadFailed) Surface(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(if (dense) 20.dp else 24.dp), color = Ink.Background.copy(alpha = .92f), shape = RoundedCornerShape(50)) {
                Box(contentAlignment = Alignment.Center) { Icon(Symbols.Close, null, Modifier.size(if (dense) 11.dp else 13.dp), tint = Ink.Error) }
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
            if (item.book.author.isNotEmpty()) Text(item.book.author, Modifier.padding(top = 3.dp), color = Ink.Muted, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            else if (item.book.isLocal) Text("Local PDF", Modifier.padding(top = 3.dp), color = Ink.Muted, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.book.pdfUrl == null && !downloaded) Text(unavailableFormatLabel(item.book), Modifier.padding(top = 3.dp), color = Ink.Muted, fontSize = 10.sp, lineHeight = 14.sp)
        else if (downloadFailed) Text("Download failed", Modifier.padding(top = 3.dp), color = Ink.Error, fontSize = 10.sp, lineHeight = 14.sp)
        else if (progress?.started == true) Text(if (progress.finished) "Finished" else "${(progress.fraction * 100).roundToInt()}% read", Modifier.padding(top = 3.dp), color = Ink.Accent.copy(alpha = .85f), fontSize = 10.sp, lineHeight = 14.sp)
    }
}

@Composable
fun BookCover(book: BookEntity, context: android.content.Context, modifier: Modifier = Modifier) {
    var loaded by remember(book.id, book.coverPath, book.revision) { mutableStateOf(false) }
    val request = remember(book.id, book.coverPath, book.revision, context) {
        ImageRequest.Builder(context).data(book.coverPath?.let(::File)).memoryCacheKey("${book.id}:${book.revision}:${book.coverPath}")
            .crossfade(if (ValueAnimator.areAnimatorsEnabled()) 160 else 0).build()
    }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Ink.Raised).border(.5.dp, Ink.Line.copy(alpha = .55f), RoundedCornerShape(6.dp))) {
        if (!loaded) Column(Modifier.fillMaxSize().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(52.dp))
            if (book.coverPath == null) Text(book.title, color = Ink.Text.copy(alpha = .8f), style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Serif, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        AsyncImage(request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            onSuccess = { loaded = true }, onError = { loaded = false }, onLoading = { loaded = false })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueReading(item: LibraryBook, context: android.content.Context, open: () -> Unit, details: () -> Unit) {
    Column {
        Text("Continue reading", color = Ink.Muted, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().combinedClickable(onClick = open, onLongClick = details, onLongClickLabel = "Book details"), verticalAlignment = Alignment.CenterVertically) {
            BookCover(item.book, context, Modifier.width(54.dp).height(78.dp))
            Column(Modifier.weight(1f).padding(start = 16.dp, end = 4.dp)) {
                Text(item.book.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(5.dp))
                Text("Page ${(item.progress?.page ?: 0) + 1} · ${((item.progress?.fraction ?: 0f) * 100).roundToInt()}% read", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = details) {
                Icon(Symbols.More, "Book details", Modifier.size(18.dp), tint = Ink.Muted)
            }
            Icon(Symbols.Forward, "Resume reading", Modifier.size(20.dp), tint = Ink.Accent)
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
                        Text(destination.label, color = if (active) Ink.Accent else Ink.Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

private fun Modifier.selectableTab(active: Boolean, action: () -> Unit): Modifier =
    this.then(Modifier.clickable(role = Role.Tab, onClick = action).semantics { selected = active })
