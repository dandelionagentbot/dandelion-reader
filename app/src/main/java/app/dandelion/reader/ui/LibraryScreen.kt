package app.dandelion.reader.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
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
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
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
    val density = LocalDensity.current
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
                        onSettings = onSettings,
                        onConnectShelfmark = onConnectShelfmark,
                        onRefreshLibrary = { vm.repository.refresh(forceFull = false) },
                        onOpenLibraryTab = {
                            vm.destination(Destination.LIBRARY)
                            animateToTab(Destination.LIBRARY.ordinal)
                        },
                        onSwitchMode = onSwitchMode,
                    )
                } else {
                    val pullState = rememberPullToRefreshState()
                    val pageBooks = ui.booksFor(pageDestination)
                    val gridState = rememberSaveable(pageDestination, saver = LazyGridState.Saver) { LazyGridState() }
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
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive((108 * density.fontScale.coerceIn(1f, 1.65f)).dp),
                            state = gridState,
                            modifier = Modifier.fillMaxSize().imePadding(),
                            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = insets.calculateTopPadding() + 14.dp, bottom = insets.calculateBottomPadding() + 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            item(key = "heading", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
                                Column(Modifier.fillMaxWidth()) {
                                    AppScreenHeader(
                                        title = pageDestination.label,
                                        activeMode = AppMode.BOOKS,
                                        onSwitchMode = onSwitchMode,
                                        leadingActions = if (connection == null) {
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
                                    SearchField(vm.searchState, "Search your library", onFilters = onFilters, filterActive = ui.query.filter.isNotEmpty())
                                }
                            }
                            if (ui.query.filter.isNotBlank() || !ui.online || status.error != null || status.active && ui.allBooks.isEmpty()) {
                                item(key = "status", span = { GridItemSpan(maxLineSpan) }, contentType = "status") {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        if (ui.query.filter.isNotBlank()) {
                                            val filterLabel = if (ui.query.filterKind == "status") statusFilterLabel(ui.query.filter) else ui.query.filter
                                            InputChip(selected = true, onClick = { vm.filter() }, label = { Text(filterLabel) }, trailingIcon = { Icon(Symbols.Close, "Clear filter", Modifier.size(16.dp)) })
                                        }
                                        if (!ui.online) StatusLine(Symbols.CloudOff, "Offline · saved library")
                                        else if (status.error != null) Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(status.error.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Ink.Muted)
                                            TextButton(if (status.needsAuthentication) { { vm.editConnection(true) } } else vm.repository::refresh) { Text(if (status.needsAuthentication) "Sign in" else "Retry") }
                                        } else if (status.active && ui.allBooks.isEmpty()) StatusLine(Symbols.Refresh, "Finding your books…")
                                    }
                                }
                            }
                            if (pageDestination == Destination.LIBRARY && ui.query.text.isBlank() && ui.query.filter.isBlank() && continueReading != null) {
                                item(key = "continue", span = { GridItemSpan(maxLineSpan) }, contentType = "continue") {
                                    ContinueReading(continueReading, context, {
                                        if (continueReading.book.pdfUrl != null || continueReading.download?.state == DownloadEntity.READY) vm.open(continueReading)
                                        else onDetails(continueReading.book.id)
                                    }, { onDetails(continueReading.book.id) })
                                }
                            }
                            item(key = "count", span = { GridItemSpan(maxLineSpan) }, contentType = "count") {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(when {
                                        ui.query.text.isNotEmpty() -> "Search results"
                                        pageDestination == Destination.LIBRARY -> "All books"
                                        pageDestination == Destination.READING -> "In progress"
                                        else -> "On this device"
                                    }, style = MaterialTheme.typography.titleMedium, color = Ink.Text)
                                    Spacer(Modifier.weight(1f))
                                    Text(pageBooks.size.toString(), color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (pageBooks.isEmpty()) {
                                item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                                    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(when {
                                            ui.query.text.isNotBlank() || ui.query.filter.isNotBlank() -> "No books found"
                                            status.active -> "Your library is on its way"
                                            pageDestination == Destination.READING -> "A fresh page awaits"
                                            pageDestination == Destination.DOWNLOADED -> "Ready when you are"
                                            else -> "Your shelves are quiet"
                                        }, style = MaterialTheme.typography.headlineMedium, color = Ink.Text)
                                        Spacer(Modifier.height(10.dp))
                                        Text(when {
                                            ui.query.text.isNotBlank() || ui.query.filter.isNotBlank() -> "Try a title, author, or tag."
                                            pageDestination == Destination.READING -> "Books you start will appear here."
                                            pageDestination == Destination.DOWNLOADED -> "Open a PDF to keep it for offline reading."
                                            status.active -> "You can browse as books arrive."
                                            else -> "Refresh to look for books."
                                        }, color = Ink.Muted, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                            items(pageBooks, key = { it.book.id }, contentType = { "book" }) { item ->
                                BookTile(item, context, onClick = {
                                    if (item.book.pdfUrl != null || item.download?.state == DownloadEntity.READY) vm.open(item) else onDetails(item.book.id)
                                }, onLongClick = { onDetails(item.book.id) })
                            }
                        }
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
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(Ink.Surface)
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
                Icon(Symbols.Filter, "Filter by author or tag", Modifier.size(22.dp), tint = if (filterActive) Ink.Accent else Ink.Muted)
            }
            else -> Spacer(Modifier.width(12.dp))
        }
    }
}

@Composable
private fun StatusLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) { Icon(icon, null, Modifier.size(15.dp), tint = Ink.Muted); Spacer(Modifier.width(8.dp)); Text(text, color = Ink.Muted, style = MaterialTheme.typography.bodySmall) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookTile(item: LibraryBook, context: android.content.Context, onClick: () -> Unit, onLongClick: () -> Unit) {
    val progress = item.progress
    val downloaded = item.download?.state == DownloadEntity.READY
    val label = buildString {
        append(item.book.title); if (item.book.author.isNotEmpty()) append(", ${item.book.author}")
        if (downloaded) append(", downloaded")
        if (item.book.pdfUrl == null && !downloaded) append(", PDF unavailable")
        if (progress?.started == true) append(if (progress.finished) ", finished" else ", ${(progress.fraction * 100).roundToInt()} percent read")
    }
    Column(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Book details")
        .semantics(mergeDescendants = true) { contentDescription = label }) {
        Box {
            BookCover(item.book, context, Modifier.fillMaxWidth().aspectRatio(2f / 3))
            if (downloaded) Surface(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(24.dp), color = Ink.Background.copy(alpha = .88f), shape = RoundedCornerShape(50)) {
                Box(contentAlignment = Alignment.Center) { Icon(Symbols.Downloaded, null, Modifier.size(14.dp), tint = Ink.Accent) }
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
        Spacer(Modifier.height(9.dp))
        Text(item.book.title, color = Ink.Text, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (item.book.author.isNotEmpty()) Text(item.book.author, Modifier.padding(top = 3.dp), color = Ink.Muted, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        else if (item.book.isLocal) Text("Local PDF", Modifier.padding(top = 3.dp), color = Ink.Muted, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (item.book.pdfUrl == null && !downloaded) Text("PDF unavailable", Modifier.padding(top = 4.dp), color = Ink.Muted, fontSize = 10.sp, lineHeight = 14.sp)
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
    Box(modifier.clip(RoundedCornerShape(5.dp)).background(Ink.Raised).border(.5.dp, Ink.Line.copy(alpha = .55f), RoundedCornerShape(5.dp))) {
        if (!loaded) Column(Modifier.fillMaxSize().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Image(painterResource(R.drawable.dandelion_mark), null, Modifier.size(52.dp))
            if (book.coverPath == null) Text(book.title, color = Ink.Text.copy(alpha = .8f), style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Serif, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        AsyncImage(request, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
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
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(item.book.title, style = MaterialTheme.typography.titleMedium, color = Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(5.dp))
                Text("Page ${(item.progress?.page ?: 0) + 1} · ${((item.progress?.fraction ?: 0f) * 100).roundToInt()}% read", color = Ink.Muted, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Symbols.Forward, "Resume reading", Modifier.size(22.dp), tint = Ink.Accent)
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
